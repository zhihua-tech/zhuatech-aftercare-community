package cn.zhuatech.aftercare;

import java.util.Map;
import java.util.Optional;

/** 正式报告只取本工单关单时的记录；历史单不得用当前正文补作审批证据。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
record ApprovedReport(long closedAt, Map<?,?> orderData, Map<?,?> content, boolean versioned) {
    static Optional<ApprovedReport> find(Store s, String tenant, Store.Item order) {
        if (!"orders".equals(order.kind()) || !"CLOSED".equals(order.status())) return Optional.empty();
        var rows = s.db.queryForList("SELECT created_at,after_json FROM ac_audit WHERE tenant=? AND target_id=?"
                + " AND action='CLOSE_orders' ORDER BY created_at DESC,id DESC LIMIT 1", tenant, order.id());
        if (rows.isEmpty()) return Optional.empty();
        var row = rows.getFirst();
        var image = s.map(row.get("after_json").toString());
        if (!order.id().equals(image.get("id")) || !"CLOSED".equals(image.get("status"))
                || !(image.get("data") instanceof Map<?,?> data)) return Optional.empty();
        boolean versioned = data.containsKey("submittedReport");
        Object source = versioned ? data.get("submittedReport") : data;
        if (!(source instanceof Map<?,?> report) || !(report.get("report") instanceof String body)
                || body.isBlank()) return Optional.empty();
        return Optional.of(new ApprovedReport(((Number)row.get("created_at")).longValue(),data,report,versioned));
    }
}
