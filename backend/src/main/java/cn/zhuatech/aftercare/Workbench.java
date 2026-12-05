package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/** 依业务状态实时计算角色待办，无手工标记完成。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@Service
public class Workbench {
    private final Store s;
    private final Business b;

    public Workbench(Store s, Business b) {
        this.s = s;
        this.b = b;
    }

    record Queue(String key, String label, String kind, String condition, List<Object> args) {}

    // 与 OrderHandovers.guard 使用同一条 pendingHandoverId 业务关联，不复制待办状态。
    private static final String ORDER_AVAILABLE =
            " AND NOT EXISTS (SELECT 1 FROM ac_reference hold WHERE hold.tenant=ac_record.tenant"
            + " AND hold.source_id=ac_record.id AND hold.field_name='pendingHandoverId')";
    private static final String PART_AVAILABLE =
            " AND NOT EXISTS (SELECT 1 FROM ac_reference parent JOIN ac_reference hold"
            + " ON hold.tenant=parent.tenant AND hold.source_id=parent.target_value"
            + " AND hold.field_name='pendingHandoverId' WHERE parent.tenant=ac_record.tenant"
            + " AND parent.source_id=ac_record.id AND parent.field_name='orderId')";

    /** 待办只提供导航所需字段，付款和业务详情必须走原单据接口。 */
    public record TaskItem(String id, String kind, String title, String status, long updatedAt) {}

    List<Queue> queues(User u) {
        List<Queue> q = new ArrayList<>();
        if (u.is("ADMIN", "DISPATCHER")) {
            q.add(new Queue("disabledEngineerOrders","负责人已停用的在途工单","orders",EngineerContinuity.ORDER_QUEUE,List.of()));
            q.add(new Queue("disabledEngineerTransfers","账号停用导致受阻的交接单","handovers",EngineerContinuity.HANDOVER_QUEUE,List.of()));
        }
        if (u.is("ADMIN"))
            q.add(
                    new Queue(
                            "checklistTemplateApprove",
                            "待审批履约检查模板",
                            ChecklistTemplates.KIND,
                            "status='PENDING' AND owner_id<>?",
                            List.of(u.id())));
        if (u.is("ADMIN", "REVIEWER"))
            q.add(
                    new Queue(
                            "checklistWaiver",
                            "待审核履约检查豁免",
                            "orders",
                            "status IN ('IN_PROGRESS','WAITING_PARTS') AND NOT EXISTS (SELECT 1"
                                + " FROM ac_reference h WHERE h.tenant=ac_record.tenant AND"
                                + " h.source_id=ac_record.id AND h.field_name='pendingHandoverId')"
                                + " AND id IN (SELECT l.target_value FROM ac_reference l JOIN"
                                + " ac_record t ON t.id=l.source_id AND t.tenant=l.tenant WHERE"
                                + " l.tenant=ac_record.tenant AND l.field_name='orderId' AND"
                                + " t.kind='servicetasks' AND t.status='WAIVER_PENDING' AND NOT"
                                + " EXISTS (SELECT 1 FROM ac_reference requester WHERE"
                                + " requester.tenant=t.tenant AND requester.source_id=t.id AND"
                                + " requester.field_name='waiverRequestedBy' AND"
                                + " requester.target_value=?))",
                            List.of(u.id())));
        if (u.is("ADMIN", "DISPATCHER"))
            q.add(
                    new Queue(
                            "handoverProgress",
                            "进行中的工单交接",
                            "handovers",
                            "status IN ('REQUESTED','WAIT_RECEIPT','DISPUTED')",
                            List.of()));
        if (u.is("ENGINEER")) {
            q.add(
                    new Queue(
                            "handoverRelease",
                            "待移交/收回确认",
                            "handovers",
                            "owner_id=? AND status IN ('REQUESTED','DISPUTED')",
                            List.of(u.id())));
            q.add(
                    new Queue(
                            "handoverReceive",
                            "待接收工单及备件",
                            "handovers",
                            "status='WAIT_RECEIPT' AND id IN (SELECT source_id FROM ac_reference"
                                    + " WHERE tenant=ac_record.tenant AND"
                                    + " field_name='incomingEngineerId' AND target_value=?)",
                            List.of(u.id())));
        }
        if (u.is("ADMIN", "REVIEWER"))
            q.add(
                    new Queue(
                            "evidenceReview",
                            "待复核厂商凭证",
                            "assets",
                            "id IN (SELECT l.target_value FROM ac_reference l JOIN ac_record p ON"
                                    + " p.id=l.source_id WHERE l.tenant=ac_record.tenant AND"
                                    + " l.field_name='assetId' AND p.kind='assetEvidence' AND"
                                    + " p.status='PENDING' AND p.owner_id<>?)",
                            List.of(u.id())));
        if (u.is("ADMIN"))
            q.add(
                    new Queue(
                            "policyApprove",
                            "待审批业务配置",
                            "policies",
                            "status='PENDING' AND owner_id<>?",
                            List.of(u.id())));
        if (u.is("ADMIN", "DISPATCHER", "ENGINEER", "SUPPLIER"))
            q.add(
                    new Queue(
                            "overdue",
                            "预约已超时",
                            "orders",
                            "status NOT IN ('CLOSED','CANCELLED','PENDING_REVIEW') AND id IN"
                                    + " (SELECT order_id FROM ac_schedule WHERE end_at<?)",
                            List.of(System.currentTimeMillis())));
        if (u.is("ADMIN", "DISPATCHER"))
            q.add(new Queue("dispatch", "待派单", "orders", "status='NEW'", List.of()));
        if (u.is("ENGINEER")) {
            q.add(new Queue("accept", "待接单", "orders", "status='ASSIGNED'", List.of()));
            q.add(
                    new Queue(
                            "service",
                            "待处理工单",
                            "orders",
                            "status IN ('ACCEPTED','IN_PROGRESS','WAITING_PARTS')" + ORDER_AVAILABLE,
                            List.of()));
            q.add(
                    new Queue(
                            "use",
                            "待使用/退返",
                            "parts",
                            "status='SHIPPED' AND id IN (SELECT record_id FROM ac_projection WHERE"
                                    + " use_due>0)" + PART_AVAILABLE,
                            List.of()));
        }
        if (u.is("ADMIN", "REVIEWER"))
            q.add(
                    new Queue(
                            "review",
                            "待复核关单",
                            "orders",
                            "status='PENDING_REVIEW' AND owner_id<>?",
                            List.of(u.id())));
        if (u.is("ADMIN", "WAREHOUSE")) {
            q.add(new Queue("partsApprove", "待审核备件", "parts", "status='REQUESTED'" + PART_AVAILABLE, List.of()));
            q.add(
                    new Queue(
                            "ship",
                            "待发货",
                            "parts",
                            "status IN ('APPROVED','SHIPPED') AND id IN (SELECT record_id FROM"
                                    + " ac_projection WHERE ship_due>0)" + PART_AVAILABLE,
                            List.of()));
            q.add(
                    new Queue(
                            "inspect",
                            "待退件质检",
                            "parts",
                            "status='SHIPPED' AND id IN (SELECT record_id FROM ac_projection WHERE"
                                    + " inspect_due>0)" + PART_AVAILABLE,
                            List.of()));
        }
        if (u.is("ADMIN", "FINANCE")) {
            q.add(
                    new Queue(
                            "billCorrectionReview",
                            "待协作账单更正",
                            "bills",
                            "status='CORRECTION_REVIEW'",
                            List.of()));
            q.add(
                    new Queue(
                            "feeCreate",
                            "待生成结费",
                            "orders",
                            "status='CLOSED' AND NOT EXISTS (SELECT 1 FROM ac_reference l JOIN"
                                + " ac_record f ON f.id=l.source_id WHERE l.tenant=ac_record.tenant"
                                + " AND l.field_name='orderId' AND l.target_value=ac_record.id AND"
                                + " f.kind='fees' AND f.status<>'REJECTED')",
                            List.of()));
            q.add(
                    new Queue(
                            "feeApprove",
                            "待审核费用",
                            "fees",
                            "status='DRAFT' AND id IN (SELECT record_id FROM ac_projection WHERE"
                                    + " created_by<>?)",
                            List.of(u.id())));
            q.add(
                    new Queue(
                            "feeRevise",
                            "已驳回待修订费用",
                            "fees",
                            "status='REJECTED' AND EXISTS (SELECT 1 FROM ac_reference own WHERE"
                                + " own.tenant=ac_record.tenant AND own.source_id=ac_record.id AND"
                                + " own.field_name='orderId' AND NOT EXISTS (SELECT 1 FROM"
                                + " ac_reference other_ref JOIN ac_record f ON"
                                + " f.id=other_ref.source_id AND f.tenant=other_ref.tenant WHERE"
                                + " other_ref.tenant=own.tenant AND other_ref.field_name='orderId'"
                                + " AND other_ref.target_value=own.target_value AND f.kind='fees'"
                                + " AND f.status<>'REJECTED'))",
                            List.of()));
            q.add(
                    new Queue(
                            "ruleApprove",
                            "待启用规则",
                            "formulas",
                            "status='DRAFT' AND id IN (SELECT record_id FROM ac_projection WHERE"
                                + " created_by<>?) AND NOT EXISTS (SELECT 1 FROM ac_reference ref"
                                + " WHERE ref.tenant=ac_record.tenant AND"
                                + " ref.source_id=ac_record.id AND ref.field_name='lastEditedBy'"
                                + " AND ref.target_value=?)",
                            List.of(u.id(), u.id())));
            q.add(new Queue("claim", "待处理费用申诉", "fees", "status='DISPUTED'", List.of()));
            q.add(new Queue("billClaim", "待处理账单申诉", "bills", "status='DISPUTED'", List.of()));
            q.add(new Queue("channelPackReview","渠道结费资料待复核","bills",
                    "status='CONFIRMED' AND EXISTS (SELECT 1 FROM ac_reference p WHERE p.tenant=ac_record.tenant AND p.source_id=ac_record.id"
                    +" AND p.field_name='channelPackState' AND p.target_value='REVIEW') AND EXISTS (SELECT 1 FROM ac_reference m"
                    +" WHERE m.tenant=ac_record.tenant AND m.source_id=ac_record.id AND m.field_name='channelPackMaker' AND m.target_value<>?)",List.of(u.id())));
            q.add(new Queue("channelReceiptReview","渠道回执待核对","bills",
                    "status='CONFIRMED' AND EXISTS (SELECT 1 FROM ac_reference r WHERE r.tenant=ac_record.tenant AND r.source_id=ac_record.id"
                    +" AND r.field_name='channelReceiptState' AND r.target_value='REVIEW') AND EXISTS (SELECT 1 FROM ac_reference m"
                    +" WHERE m.tenant=ac_record.tenant AND m.source_id=ac_record.id AND m.field_name='channelReceiptMaker' AND m.target_value<>?)",List.of(u.id())));
            q.add(
                    new Queue(
                            "billCreate",
                            "待归集账单",
                            "fees",
                            "status='CONFIRMED' AND id IN (SELECT record_id FROM ac_projection"
                                    + " WHERE payee_type='SUPPLIER' AND allocation_id='') AND "+FeeSource.eligible("ac_record"),
                            List.of()));
            q.add(
                    new Queue(
                            "withdrawApprove",
                            "待审核提现",
                            "withdrawals",
                            "status='PENDING'",
                            List.of()));
            q.add(
                    new Queue(
                            "paymentFollow",
                            "待付款/查单",
                            "withdrawals",
                            "status IN"
                                + " ('APPROVED_NOT_CONFIGURED','PAYMENT_PENDING','PAYMENT_UNKNOWN','WAIT_USER_CONFIRM','PAYMENT_FAILED')",
                            List.of()));
        }
        if (u.is("ENGINEER", "SUPPLIER")) {
            q.add(
                    new Queue(
                            "feeConfirm",
                            "待确认费用",
                            "fees",
                            "status='APPROVED' AND id IN (SELECT record_id FROM ac_projection WHERE"
                                    + " payee_type=?)",
                            List.of(u.is("ENGINEER") ? "PERSON" : "SUPPLIER")));
        }
        if (u.is("ENGINEER")) {
            q.add(
                    new Queue(
                            "withdrawCreate",
                            "可申请提现",
                            "fees",
                            "status='CONFIRMED' AND id IN (SELECT record_id FROM ac_projection"
                                    + " WHERE payee_type='PERSON' AND allocation_id='') AND "+FeeSource.eligible("ac_record"),
                            List.of()));
            q.add(new Queue("withdrawConfirm", "待本人确认收款", "withdrawals",
                    "status='WAIT_USER_CONFIRM'", List.of()));
        }
        if (u.is("SUPPLIER")) {
            q.add(new Queue("billConfirm", "待确认账单", "bills", "status='PENDING'", List.of()));
            q.add(
                    new Queue(
                            "billCorrectionConfirm",
                            "待确认账单更正",
                            "bills",
                            "status='CORRECTION_CONFIRM'",
                            List.of()));
        }
        return q;
    }

    private String filter(User u, Queue queue, List<Object> args) {
        args.add(u.tenant());
        args.add(queue.kind());
        args.addAll(queue.args());
        return "tenant=? AND kind=? AND ("
                + queue.condition()
                + ")"
                + s.scope(u, queue.kind(), args);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> tasks(User u, String selected, int page) {
        check(page > 0 && page <= 100000, "页码无效");
        List<Queue> queues = queues(u);
        check(
                selected.isBlank() || queues.stream().anyMatch(q -> q.key().equals(selected)),
                "待办类型不存在或没有权限");
        List<Map<String, Object>> counters = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        List<String> filters = new ArrayList<>();
        for (Queue q : queues) {
            List<Object> countArgs = new ArrayList<>();
            String where = filter(u, q, countArgs);
            long count =
                    s.db.queryForObject(
                            "SELECT COUNT(*) FROM ac_record WHERE " + where,
                            Long.class,
                            countArgs.toArray());
            counters.add(Map.of("key", q.key(), "label", q.label(), "count", count));
            if (selected.isBlank() || q.key().equals(selected))
                filters.add("(" + filter(u, q, args) + ")");
        }
        if (filters.isEmpty())
            return Map.of(
                    "queues",
                    counters,
                    "items",
                    List.of(),
                    "total",
                    0,
                    "page",
                    page,
                    "pageSize",
                    20);
        String where = String.join(" OR ", filters);
        long total =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record WHERE " + where,
                        Long.class,
                        args.toArray());
        args.add((page - 1) * 20);
        var items =
                s.db.query(
                        "SELECT id,kind,title,status,updated_at FROM ac_record WHERE ("
                                + where
                                + ") ORDER BY updated_at,id LIMIT 20 OFFSET ?",
                        (r, n) -> new TaskItem(r.getString("id"), r.getString("kind"),
                                r.getString("title"), r.getString("status"), r.getLong("updated_at")),
                        args.toArray());
        return Map.of(
                "queues", counters, "items", items, "total", total, "page", page, "pageSize", 20);
    }

    public Map<String, Object> reports(User u) {
        List<Object> orderArgs = new ArrayList<>(List.of(u.tenant(), "orders"));
        String orderWhere = "tenant=? AND kind=?" + s.scope(u, "orders", orderArgs);
        Map<String, Long> states = new TreeMap<>();
        s.db.query(
                "SELECT status,COUNT(*) AS n FROM ac_record WHERE "
                        + orderWhere
                        + " GROUP BY status",
                (org.springframework.jdbc.core.RowCallbackHandler)
                        r -> states.put(r.getString("status"), r.getLong("n")),
                orderArgs.toArray());
        List<Object> partArgs = new ArrayList<>(List.of(u.tenant(), "parts"));
        String partWhere = "tenant=? AND kind=?" + s.scope(u, "parts", partArgs);
        long parts =
                b.readable(u, "parts")
                        ? s.db.queryForObject(
                                "SELECT COUNT(*) FROM ac_record WHERE "
                                        + partWhere
                                        + " AND status NOT IN ('COMPLETE','REJECTED')",
                                Long.class,
                                partArgs.toArray())
                        : 0;
        record Amount(java.math.BigDecimal known,long unknown){}
        var confirmed = new Amount(java.math.BigDecimal.ZERO,0);
        if (b.readable(u, "fees")) {
            List<Object> feeArgs = new ArrayList<>(List.of(u.tenant(), "fees"));
            String feeWhere = "tenant=? AND kind=?" + s.scope(u, "fees", feeArgs);
            confirmed =
                    s.db.queryForObject(
                            "SELECT "+SettlementReports.KNOWN_SUM+","+SettlementReports.UNKNOWN_COUNT
                                    +" FROM (SELECT id,tenant FROM ac_record WHERE "+feeWhere
                                    +" AND status='CONFIRMED') f LEFT JOIN ac_projection p ON p.record_id=f.id AND p.tenant=f.tenant",
                            (r,i)->new Amount(r.getBigDecimal(1),r.getLong(2)),
                            feeArgs.toArray());
        }
        var report = new LinkedHashMap<String,Object>(Map.of(
                "orders",
                states.values().stream().mapToLong(Long::longValue).sum(),
                "closed",
                states.getOrDefault("CLOSED", 0L),
                "pendingParts",
                parts,
                "confirmedKnownAmount",confirmed.known(),
                "confirmedUnknownCount",confirmed.unknown(),
                "states",
                states,
                "limitNote",
                "按当前账号数据权限统计全部业务记录；已确认金额包含已被账单或提现占用的费用，不代表可提现余额。"));
        report.put("confirmedAmount",confirmed.unknown()==0?confirmed.known():null);
        report.put("confirmedKnownAmountText",confirmed.known().toPlainString());
        return report;
    }
}
