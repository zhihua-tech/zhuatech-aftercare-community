package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.*;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * 服务工单查询、渠道与工程师汇总，三种视图共用权限和筛选口径。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
@RestController
@RequestMapping("/api/reports/service")
public class ServiceReports {
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final Set<String> STATES =
            Set.of(
                    "NEW",
                    "ASSIGNED",
                    "ACCEPTED",
                    "IN_PROGRESS",
                    "WAITING_PARTS",
                    "PENDING_REVIEW",
                    "CLOSED",
                    "CANCELLED");
    static final String OVERDUE =
            "(sch.end_at<? AND r.status NOT IN ('CLOSED','CANCELLED','PENDING_REVIEW'))";
    final Store s;
    final Accounts accounts;
    final Business business;

    public ServiceReports(Store s, Accounts accounts, Business business) {
        this.s = s;
        this.accounts = accounts;
        this.business = business;
    }

    record Query(String from, String where, List<Object> args, String view, String basis, long now) {}

    Query query(User user, Map<String, String> params) {
        allow(user.is("ADMIN", "DISPATCHER", "REVIEWER", "FINANCE", "ENGINEER", "SUPPLIER"));
        business.read(user, "orders");
        String start = params.getOrDefault("start", ""),
                end = params.getOrDefault("end", ""),
                basis = params.getOrDefault("basis", "created"),
                view = params.getOrDefault("view", "orders"),
                status = params.getOrDefault("status", ""),
                supplier = params.getOrDefault("supplier", ""),
                engineer = params.getOrDefault("engineer", ""),
                channel = params.getOrDefault("channel", ""),
                source = params.getOrDefault("source", ""),
                overdue = params.getOrDefault("overdue", "");
        LocalDate first, last;
        try {
            first = LocalDate.parse(start);
            last = LocalDate.parse(end);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("请输入有效的起止日期");
        }
        check(!last.isBefore(first) && ChronoUnit.DAYS.between(first, last) <= 366, "查询区间须为1至367天");
        check(Set.of("created", "closed").contains(basis), "时间口径无效");
        check(Set.of("orders", "engineers", "channels").contains(view), "报表视图无效");
        check(status.isBlank() || STATES.contains(status), "工单状态无效");
        check(supplier.length() <= 120, "服务商编号过长");
        check(
                engineer.isBlank()
                        || engineer.equals("__UNASSIGNED__")
                        || engineer.matches("[a-zA-Z0-9_-]{1,36}"),
                "工程师筛选无效");
        check(
                channel.isBlank()
                        || channel.equals("__NONE__")
                        || channel.matches("[a-zA-Z0-9_-]{1,36}"),
                "渠道筛选无效");
        check(Set.of("", "LOCAL", "EXTERNAL").contains(source), "工单来源无效");
        check(Set.of("", "true").contains(overdue), "超时筛选无效");
        List<Object> args = new ArrayList<>(List.of(user.tenant()));
        String scope = s.scope(user, "orders", args);
        String from =
                " FROM (SELECT * FROM ac_record WHERE tenant=? AND kind='orders'"
                        + scope
                        + ") r LEFT JOIN ac_user u ON u.id=r.owner_id AND u.tenant=r.tenant LEFT"
                        + " JOIN ac_reference cr ON cr.source_id=r.id AND cr.tenant=r.tenant AND"
                        + " cr.field_name='channelId' LEFT JOIN ac_record ch ON"
                        + " ch.id=cr.target_value AND ch.tenant=r.tenant AND ch.kind='channels'"
                        + " LEFT JOIN ac_schedule sch ON sch.order_id=r.id AND sch.tenant=r.tenant"
                        + " LEFT JOIN (SELECT record_id,MIN(source) AS source_name FROM ac_external"
                        + " GROUP BY record_id) ext ON ext.record_id=r.id LEFT JOIN (SELECT"
                        + " target_id,MAX(CASE WHEN action='CLOSE_orders' THEN created_at END) AS"
                        + " closed_at,SUM(CASE WHEN action='RETURN_orders' THEN 1 ELSE 0 END) AS"
                        + " return_count FROM ac_audit WHERE tenant=? AND action IN"
                        + " ('CLOSE_orders','RETURN_orders') GROUP BY target_id) history ON"
                        + " history.target_id=r.id";
        args.add(user.tenant());
        String time = basis.equals("closed") ? "history.closed_at" : "r.created_at";
        String where = " WHERE " + time + ">=? AND " + time + "<?";
        args.add(first.atStartOfDay(ZONE).toInstant().toEpochMilli());
        args.add(last.plusDays(1).atStartOfDay(ZONE).toInstant().toEpochMilli());
        if (basis.equals("closed")) where += " AND r.status='CLOSED'";
        if (!status.isBlank()) {
            where += " AND r.status=?";
            args.add(status);
        }
        if (!supplier.isBlank()) {
            where += " AND r.supplier=?";
            args.add(supplier);
        }
        if (!engineer.isBlank()) {
            where += " AND r.owner_id=?";
            args.add(engineer.equals("__UNASSIGNED__") ? "" : engineer);
        }
        if (channel.equals("__NONE__")) where += " AND cr.target_value IS NULL";
        else if (!channel.isBlank()) {
            where += " AND cr.target_value=?";
            args.add(channel);
        }
        if (source.equals("LOCAL")) where += " AND ext.record_id IS NULL";
        else if (source.equals("EXTERNAL")) where += " AND ext.record_id IS NOT NULL";
        long now = System.currentTimeMillis();
        if (overdue.equals("true")) {
            where += " AND " + OVERDUE;
            args.add(now);
        }
        return new Query(from, where, args, view, basis, now);
    }

    static String ownerName() {
        return "COALESCE(NULLIF(u.name,''),NULLIF(r.owner_id,''),'未分派')";
    }

    static String channelId() {
        return "COALESCE(cr.target_value,'')";
    }

    static String channelName() {
        return "COALESCE(NULLIF(ch.title,''),cr.target_value,'未指定渠道')";
    }

    static String groupId(Query q) {
        return q.view().equals("engineers") ? "r.owner_id" : channelId();
    }

    static String groupLabel(Query q) {
        return q.view().equals("engineers") ? ownerName() : channelName();
    }

    static String aggregates() {
        return "COUNT(*) AS total,SUM(CASE WHEN r.status='CLOSED' THEN 1 ELSE 0 END) AS"
                   + " closed_count,SUM(CASE WHEN r.status='CANCELLED' THEN 1 ELSE 0 END) AS"
                   + " cancelled_count,SUM(CASE WHEN r.status='WAITING_PARTS' THEN 1 ELSE 0 END) AS"
                   + " waiting_count,SUM(CASE WHEN "
                + OVERDUE
                + " THEN 1 ELSE 0 END) AS overdue_count,COALESCE(SUM(history.return_count),0) AS"
                + " returned_count,AVG(CASE WHEN r.status='CLOSED' AND"
                + " history.closed_at>=r.created_at THEN (history.closed_at-r.created_at)/3600000.0"
                + " END) AS average_hours,SUM(CASE WHEN r.status='CLOSED' AND history.closed_at IS"
                + " NULL THEN 1 ELSE 0 END) AS missing_close_time,SUM(CASE WHEN r.status='CLOSED'"
                + " AND history.closed_at<r.created_at THEN 1 ELSE 0 END) AS invalid_close_time";
    }

    Map<String, Object> summary(java.sql.ResultSet r) throws java.sql.SQLException {
        var result = new LinkedHashMap<String, Object>();
        result.put("total", r.getLong("total"));
        result.put("closed", r.getLong("closed_count"));
        result.put("cancelled", r.getLong("cancelled_count"));
        result.put("waitingParts", r.getLong("waiting_count"));
        result.put("overdue", r.getLong("overdue_count"));
        result.put("returned", r.getLong("returned_count"));
        BigDecimal avg = r.getBigDecimal("average_hours");
        result.put(
                "averageHours",
                avg == null ? null : avg.setScale(2, java.math.RoundingMode.HALF_UP));
        result.put("missingCloseTime", r.getLong("missing_close_time"));
        result.put("invalidCloseTime", r.getLong("invalid_close_time"));
        return result;
    }

    List<Object> aggregateArgs(Query q) {
        var args = new ArrayList<Object>();
        args.add(q.now());
        args.addAll(q.args());
        return args;
    }

    Map<String, Object> totals(Query q) {
        return s.db.queryForObject(
                "SELECT " + aggregates() + q.from() + q.where(),
                (r, n) -> summary(r),
                aggregateArgs(q).toArray());
    }

    String grouping(Query q) {
        return " GROUP BY " + groupId(q) + "," + groupLabel(q);
    }

    long count(Query q) {
        String sql =
                q.view().equals("orders")
                        ? "SELECT COUNT(*)" + q.from() + q.where()
                        : "SELECT COUNT(*) FROM (SELECT "
                                + groupId(q)
                                + q.from()
                                + q.where()
                                + grouping(q)
                                + ") grouped";
        return s.db.queryForObject(sql, Long.class, q.args().toArray());
    }

    String selection(Query q) {
        if (!q.view().equals("orders"))
            return "SELECT "
                    + groupId(q)
                    + " AS group_id,"
                    + groupLabel(q)
                    + " AS group_label,"
                    + aggregates()
                    + q.from()
                    + q.where()
                    + grouping(q)
                    + " ORDER BY total DESC,group_id";
        return "SELECT r.id,r.title,r.status,r.supplier,r.owner_id,r.created_at,"
                + ownerName()
                + " AS owner_name,"
                + channelId()
                + " AS channel_id,"
                + channelName()
                + " AS channel_name,COALESCE(ext.source_name,'') AS"
                + " external_source,history.closed_at,COALESCE(history.return_count,0) AS"
                + " return_count,sch.end_at,CASE WHEN "
                + OVERDUE
                + " THEN 1 ELSE 0 END AS overdue_value"
                + q.from()
                + q.where()
                + (q.basis().equals("closed") ? " ORDER BY history.closed_at DESC,r.id" : " ORDER BY r.created_at DESC,r.id");
    }

    Map<String, Object> row(java.sql.ResultSet r, Query q) throws java.sql.SQLException {
        if (!q.view().equals("orders")) {
            var result = summary(r);
            result.put("id", r.getString("group_id"));
            result.put("name", r.getString("group_label"));
            return result;
        }
        var result = new LinkedHashMap<String, Object>();
        for (String key :
                List.of(
                        "id",
                        "title",
                        "status",
                        "supplier",
                        "owner_id",
                        "owner_name",
                        "channel_id",
                        "channel_name",
                        "external_source")) result.put(key, r.getString(key));
        result.put("createdAt", r.getLong("created_at"));
        result.put("closedAt", r.getObject("closed_at"));
        result.put("appointmentEnd", r.getObject("end_at"));
        result.put("returned", r.getLong("return_count"));
        result.put("overdue", r.getInt("overdue_value") == 1);
        return result;
    }

    @GetMapping
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object report(HttpServletRequest req, @RequestParam Map<String, String> params) {
        return report(accounts.auth(req), params);
    }

    Map<String, Object> report(User user, Map<String, String> params) {
        Query q = query(user, params);
        int page;
        try {
            page = Integer.parseInt(params.getOrDefault("page", "1"));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("页码无效");
        }
        check(page >= 1 && page <= 100000, "页码无效");
        var args = aggregateArgs(q);
        args.add((page - 1) * 20);
        var rows =
                s.db.query(
                        selection(q) + " LIMIT 20 OFFSET ?", (r, n) -> row(r, q), args.toArray());
        return Map.of(
                "items",
                rows,
                "total",
                count(q),
                "page",
                page,
                "pageSize",
                20,
                "summary",
                totals(q),
                "view",
                q.view(),
                "asOf",
                q.now(),
                "basis",
                "日期按北京时间；按创建时间查看期间创建工单的当前状态，按关单时间仅统计有关闭审计的已关闭工单。工程师按当前负责人归属（含交接后），不是历史人员绩效分摊。平均历时=创建至关闭的自然小时，不是实际工时；退回为累计复核退回次数，超时仅指预约已过期且仍待处理。");
    }

    @GetMapping("/export")
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public ResponseEntity<byte[]> export(
            HttpServletRequest req, @RequestParam Map<String, String> params) {
        User user = accounts.auth(req);
        Query q = query(user, params);
        long count = count(q);
        check(count <= 100000, "结果超过100000条，请缩小查询范围；没有截断数据");
        StringBuilder csv =
                new StringBuilder(
                        q.view().equals("orders")
                                ? "\ufeff工单编号,工单名称,状态,服务商编号,工程师编号,工程师,渠道,外部来源,创建时间（北京时间）,关闭时间（北京时间）,预约超时,累计退回次数\r\n"
                                : "\ufeff分组编号,分组名称,工单数,已关闭,已取消,等待备件,预约超时,累计退回次数,平均历时（小时）,缺少关闭审计,关闭早于创建\r\n");
        s.db.query(
                selection(q),
                (org.springframework.jdbc.core.RowCallbackHandler)
                        r -> {
                            var item = row(r, q);
                            List<?> cells =
                                    q.view().equals("orders")
                                            ? Arrays.asList(
                                                    item.get("id"),
                                                    item.get("title"),
                                                    item.get("status"),
                                                    item.get("supplier"),
                                                    item.get("owner_id"),
                                                    item.get("owner_name"),
                                                    item.get("channel_name"),
                                                    "".equals(item.get("external_source")) ? "本地创建" : item.get("external_source"),
                                                    time(item.get("createdAt")),
                                                    time(item.get("closedAt")),
                                                    Boolean.TRUE.equals(item.get("overdue"))
                                                            ? "是"
                                                            : "否",
                                                    item.get("returned"))
                                            : Arrays.asList(
                                                    item.get("id"),
                                                    item.get("name"),
                                                    item.get("total"),
                                                    item.get("closed"),
                                                    item.get("cancelled"),
                                                    item.get("waitingParts"),
                                                    item.get("overdue"),
                                                    item.get("returned"),
                                                    item.get("averageHours"),
                                                    item.get("missingCloseTime"), item.get("invalidCloseTime"));
                            csv.append(
                                            String.join(
                                                    ",",
                                                    cells.stream()
                                                            .map(
                                                                    v ->
                                                                            Api.csv(
                                                                                    Objects
                                                                                            .toString(
                                                                                                    v,
                                                                                                    "")))
                                                            .toList()))
                                    .append("\r\n");
                            check(csv.length() <= 32000000, "导出内容超过32MB字符限制，请缩小查询范围");
                        },
                aggregateArgs(q).toArray());
        s.audit(
                user,
                "EXPORT_SERVICE_REPORT",
                "orders",
                Map.of(),
                Map.of("filters", params, "rows", count, "view", q.view()));
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=service-report.csv")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    static String time(Object value) {
        return value instanceof Number n
                ? Instant.ofEpochMilli(n.longValue()).atZone(ZONE).toLocalDateTime().toString()
                : "";
    }
}
