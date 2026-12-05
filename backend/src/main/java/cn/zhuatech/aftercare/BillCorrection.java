package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import java.math.BigDecimal;
import java.util.*;

/**
 * 已确认但未结算账单的更正协作，不是退款或已支付账单冲销。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
final class BillCorrection {
    static final Set<String> ACTIONS =
            Set.of(
                    "CORRECTION_REQUEST",
                    "CORRECTION_APPROVE",
                    "CORRECTION_REJECT",
                    "CORRECTION_CANCEL",
                    "CORRECTION_CONFIRM",
                    "CORRECTION_DECLINE");

    private BillCorrection() {}

    /** 申诉可以针对整单或一笔冻结明细。服务端自行定位行，不接收客户端的工单或金额。 */
    static void identifyClaim(Map<String,Object> data, String feeId) {
        data.remove("claimFeeId");
        data.remove("claimLine");
        if (feeId.isBlank()) {
            data.put("claimLine", "整张账单");
            return;
        }
        check(data.get("feeIds") instanceof List<?> ids && ids.contains(feeId)
                        && data.get("feeLines") instanceof List<?>, "请选择本账单的费用明细");
        int index = 0;
        for (Object value : (List<?>)data.get("feeLines")) {
            index++;
            if (value instanceof Map<?,?> row && feeId.equals(row.get("feeId"))) {
                check(!data.containsKey("claimFeeId"), "冻结明细存在重复费用，请提交整单申诉");
                data.put("claimFeeId", feeId);
                data.put("claimLine", "第 " + index + " 笔");
            }
        }
        check(data.containsKey("claimFeeId"), "请选择本账单的费用明细");
    }

    /** 独立复核与服务商确认后原子释放占用，原账单金额和明细快照始终保留。 */
    static Item change(Store s, User user, Item bill, String action, Map<String, Object> body) {
        var data = new LinkedHashMap<>(bill.data());
        String reason = required(body, "reason", 1000);
        String status;
        if (action.equals("CORRECTION_REQUEST")) {
            allow(user.is("ADMIN", "FINANCE"));
            Business.state(bill, "CONFIRMED");
            requireUnsettled(s,user,bill);
            acknowledge(body);
            validateFees(s, user, bill);
            ChannelPacket.invalidateOnCorrection(data);
            data.put("correctionRequestedBy", user.id());
            data.put("correctionRequester", user.name());
            data.put("correctionRequestedAt", System.currentTimeMillis());
            data.put("correctionReason", reason);
            data.put(
                    "correctionRound",
                    ((Number) data.getOrDefault("correctionRound", 0)).longValue() + 1);
            for (String key :
                    List.of(
                            "correctionReviewedBy",
                            "correctionReviewer",
                            "correctionReviewedAt",
                            "correctionConfirmedBy",
                            "correctionConfirmedAt",
                            "correctionOutcome")) data.remove(key);
            status = "CORRECTION_REVIEW";
        } else if (action.equals("CORRECTION_APPROVE") || action.equals("CORRECTION_REJECT")) {
            allow(
                    user.is("ADMIN", "FINANCE")
                            && !user.id().equals(text(data, "correctionRequestedBy")));
            Business.state(bill, "CORRECTION_REVIEW");
            if (action.equals("CORRECTION_APPROVE")) {
                requireUnsettled(s,user,bill);
                acknowledge(body);
                validateFees(s, user, bill);
                status = "CORRECTION_CONFIRM";
            } else status = "CONFIRMED";
            data.put("correctionReviewedBy", user.id());
            data.put("correctionReviewer", user.name());
            data.put("correctionReviewedAt", System.currentTimeMillis());
        } else if (action.equals("CORRECTION_CANCEL")) {
            allow(
                    user.is("ADMIN", "FINANCE")
                            && user.id().equals(text(data, "correctionRequestedBy")));
            Business.state(bill, "CORRECTION_REVIEW", "CORRECTION_CONFIRM");
            status = "CONFIRMED";
        } else {
            check(Set.of("CORRECTION_CONFIRM", "CORRECTION_DECLINE").contains(action), "账单更正操作无效");
            allow(user.is("SUPPLIER") && user.supplier().equals(bill.supplier()));
            Business.state(bill, "CORRECTION_CONFIRM");
            if (action.equals("CORRECTION_CONFIRM")) {
                requireUnsettled(s,user,bill);
                acknowledge(body);
                List<Item> fees = validateFees(s, user, bill);
                for (Item fee : fees) {
                    var value = new LinkedHashMap<>(fee.data());
                    value.remove("allocationId");
                    value.put("lastCorrectedBillId", bill.id());
                    s.save(user, fee, fee.status(), fee.owner(), value, "CORRECTION_RELEASE_FEE");
                }
                data.put("correctionConfirmedBy", user.id());
                data.put("correctionConfirmedAt", System.currentTimeMillis());
                status = "CORRECTED";
            } else status = "CONFIRMED";
        }
        data.put("correctionOutcome", action);
        data.put("correctionLastReason", reason);
        data.put("lastReason", reason);
        return s.save(user, bill, status, bill.owner(), data, action + "_bills");
    }

    private static void acknowledge(Map<String, Object> body) {
        check("true".equals(text(body, "unsettledConfirmed")), "须核实并确认该账单未付款、未发送外部结算；本操作不是退款");
    }

    static void requireUnsettled(Store s, User user, Item bill) {
        var data=bill.data();
        requireNoExternalMarkers(data);
        check(Set.of("","REJECTED").contains(text(data,"channelReceiptState")) && text(data,"channelConfirmedReceiptId").isEmpty()
                && s.referenceCount(user,ChannelReceipts.KIND,"receiptBillId",bill.id(),"REJECTED")==0,
                "已有待复核或已核实的渠道回执，不能按未发送账单释放费用");
    }

    static void requireNoExternalMarkers(Map<String,Object> data) {
        for (String key : List.of("paymentStatus", "externalStatus", "settlementStatus"))
            check(
                    text(data, key).isBlank() || text(data, key).equals("NOT_SENT"),
                    "存在外部结算或付款记录，不允许通过账单更正释放费用");
        for (String key : List.of("providerBillNo", "externalBillNo", "paymentTransactionId"))
            check(text(data, key).isBlank(), "存在外部结算流水，不允许更正释放费用");
    }

    /** 验证费用仍归属此账单。未确认作废只释放已验证的原占用，可纠正金额差异。 */
    static List<Item> allocatedFees(Store s, User user, Item bill) {
        Object raw = bill.data().get("feeIds");
        check(raw instanceof List<?>, "账单缺少费用明细，请核对历史数据");
        List<?> ids = (List<?>) raw;
        check(
                !ids.isEmpty() && ids.size() <= 100 && new HashSet<>(ids).size() == ids.size(),
                "账单费用明细不完整");
        List<Object> args = new ArrayList<>(List.of(user.tenant()));
        args.addAll(ids);
        String marks = String.join(",",Collections.nCopies(ids.size(),"?"));
        var fees = s.db.query("SELECT * FROM ac_record WHERE tenant=? AND kind='fees' AND id IN ("+marks+")"
                        +s.scope(user,"fees",args)+" ORDER BY id",(r,n)->s.row(r),args.toArray());
        check(fees.size()==ids.size(),"账单费用缺失或归属不符，不能变更占用");
        long allocated=s.referenceCount(s.internal(user),"fees","allocationId",bill.id(),"");
        check(allocated==ids.size(),"账单归集笔数与实际占用不一致");
        for (Item fee : fees) {
            check(
                    fee.kind().equals("fees")
                            && fee.status().equals("CONFIRMED")
                            && bill.supplier().equals(fee.supplier())
                            && text(fee.data(), "payeeType").equals("SUPPLIER")
                            && bill.id().equals(text(fee.data(), "allocationId")),
                    "账单费用占用或状态不一致");
        }
        return fees;
    }

    static List<Item> validateFees(Store s, User user, Item bill) {
        var fees=allocatedFees(s,user,bill);
        matchSnapshot(s,user,bill,fees);
        return fees;
    }

    static void matchSnapshot(Store s, User user, Item bill,List<Item> fees) {
        FrozenFeeLines.verify(bill,fees);
        check(FeeSource.allMatch(s,user,fees.stream().map(Item::id).toList()),FeeSource.BLOCK);
    }
}
