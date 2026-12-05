package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;
import java.math.BigDecimal;
import java.util.*;

/** 个人结费的原单、费用占用和提现申请须相符。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
final class WithdrawalFees {
    private WithdrawalFees() {}

    /** 不以单头清单代替反向占用；只返回当前租户且属于同一收款人的费用。 */
    static List<Item> allocated(Store s, User actor, Item withdrawal) {
        Object raw = withdrawal.data().get("feeIds");
        check(raw instanceof List<?> ids && !ids.isEmpty() && ids.size() <= 100, "提现费用清单缺失或笔数异常");
        List<?> ids = (List<?>) raw;
        Set<?> expected = new HashSet<>(ids);
        check(expected.size() == ids.size() && ids.stream().allMatch(i -> i instanceof String id && !id.isBlank()), "提现费用编号无效或重复");
        check(s.referenceCount(actor,"fees","allocationId",withdrawal.id(),"") == ids.size(), "提现费用笔数与实际占用不一致");
        var fees = s.referencing(actor,"fees","allocationId",withdrawal.id());
        check(fees.size() == ids.size(), "提现费用缺失或归属不一致");
        BigDecimal total = BigDecimal.ZERO;
        for (Item fee : fees) {
            check(expected.contains(fee.id()) && !withdrawal.owner().isBlank() && withdrawal.owner().equals(fee.owner())
                    && fee.status().equals("CONFIRMED") && text(fee.data(),"payeeType").equals("PERSON")
                    && withdrawal.id().equals(text(fee.data(),"allocationId")), "提现费用状态、收款人或占用不一致");
            total=total.add(positiveAmount(fee.data()));
        }
        check(total.compareTo(positiveAmount(withdrawal.data()))==0,"提现金额与占用费用合计不一致");
        return fees;
    }

    private static BigDecimal positiveAmount(Map<String,Object> data) {
        try {
            BigDecimal value=Business.amount(data,"amount");
            check(value.signum()>0,"提现或费用金额必须大于零");
            return value;
        } catch (IllegalArgumentException ex) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,"提现或费用金额无效");
        }
    }

    /** 只在批准或首次付款前核验来源；已发请求绝不因历史工单异常而禁止查单。 */
    static void verifySource(Store s, User actor, Item withdrawal, List<Item> fees) {
        FrozenFeeLines.verify(withdrawal,fees);
        var ids=fees.stream().map(f->text(f.data(),"orderId")).distinct().toList();
        check(ids.size()==fees.size(), "同一来源工单不能重复结费提现");
        var args=new ArrayList<Object>(List.of(actor.tenant(),withdrawal.owner()));
        args.addAll(ids);
        long count=s.db.queryForObject("SELECT COUNT(*) FROM ac_record WHERE tenant=? AND owner_id=?"
                +" AND kind='orders' AND status='CLOSED' AND id IN ("+String.join(",",Collections.nCopies(ids.size(),"?"))+")",Long.class,args.toArray());
        check(count==ids.size(),"来源工单缺失、未关单或工程师与收款人不一致");
        check(FeeSource.allMatch(s,actor,fees.stream().map(Item::id).toList()),FeeSource.BLOCK);
    }
}
