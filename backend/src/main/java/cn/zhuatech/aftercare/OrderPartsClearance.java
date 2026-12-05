package cn.zhuatech.aftercare;

import java.util.List;
import java.util.StringJoiner;
import java.util.function.Consumer;
import cn.zhuatech.aftercare.domain.SpareBalance;
import org.springframework.web.server.ResponseStatusException;

/** 根据申请状态及实物余额核对工单，不改写历史库存。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
record OrderPartsClearance(int pending, int anomalies, int unshipped, int held, int inspection,
        long used, boolean everShipped) {
    static OrderPartsClearance inspect(Store s,Store.User u,String orderId,List<Store.Item> parts, Consumer<Store.Item> onPending) {
        var mismatches=PartReturns.mismatched(s,u,orderId,parts);
        int pending = 0, anomalies = 0, unshipped = 0, held = 0, inspection = 0;
        long used = 0;
        boolean everShipped = false;
        for (var part : parts) {
            try {
                var b = checkedBalance(part);
                Store.check(!mismatches.contains(part.id()),PartReturns.MISMATCH);
                used += b.used();
                everShipped |= b.shipped() > 0;
                if ("REJECTED".equals(part.status()) || "COMPLETE".equals(part.status())) {
                    continue;
                } else {
                    if (b.shipped() < b.requested()) unshipped++;
                    if (b.held() > 0) held++;
                    if (b.pendingInspection() > 0) inspection++;
                }
            } catch (IllegalArgumentException | ResponseStatusException invalidQuantity) {
                // 缺原始申请量或数量损坏，不推测库存，也不能把异常记录当成已清账。
                anomalies++;
            }
            pending++;
            onPending.accept(part);
        }
        return new OrderPartsClearance(pending, anomalies, unshipped, held, inspection, used, everShipped);
    }

    static SpareBalance checkedBalance(Store.Item part) {
        var b = Business.balance(part);
        boolean consistent = switch (part.status()) {
            case "REJECTED", "REQUESTED", "APPROVED" -> b.shipped() == 0;
            case "COMPLETE" -> b.shipped() == b.requested() && b.allShippedAccountedFor();
            case "SHIPPED" -> b.shipped() > 0
                    && (b.shipped() < b.requested() || !b.allShippedAccountedFor());
            default -> false;
        };
        Store.check(consistent, "备件状态与数量不一致，请先核对原始单据");
        return b;
    }

    String blocker() {
        return blocker(false);
    }

    String blocker(boolean alreadyClosed) {
        if (pending == 0) return "";
        var details = new StringJoiner("；");
        if (unshipped > 0) details.add("仓库待审核、发货或取消未发余量 " + unshipped + " 单");
        if (held > 0) details.add("工程师待使用或退返 " + held + " 单");
        if (inspection > 0) details.add("仓库待质检 " + inspection + " 单");
        if (anomalies > 0) details.add("状态或数量异常，须核对原始备件单 " + anomalies + " 单");
        return "备件未结清（" + pending + " 单）：" + details
                + (alreadyClosed ? "。核对结清前不能补建工单费用。" : "。结清后才能提交复核或关单。");
    }
}
