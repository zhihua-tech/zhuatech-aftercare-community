package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/**
 * 服务报告提交快照及复核历史，仅沿用当前工单数据权限，不返回原始审计JSON。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
@RestController
@RequestMapping("/api/orders/{orderId}/reports")
public class ServiceReportHistory {
    private static final String EVENTS = "('SUBMIT_orders','RETURN_orders','CLOSE_orders')";
    final Store s;
    final Accounts accounts;
    final Business business;

    public ServiceReportHistory(Store s, Accounts accounts, Business business) {
        this.s = s;
        this.accounts = accounts;
        this.business = business;
    }

    /** 在工单提交事务内保存，失败时随工单回滚；后续上传和重办不改写本次快照。 */
    static void capture(Store s, User user, Item order, Map<String, Object> data) {
        long revision =
                data.containsKey("reportRevision")
                        ? Business.integer(data, "reportRevision", 1, 999999) + 1
                        : 1;
        var snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("revision", revision);
        snapshot.put("submittedAt", System.currentTimeMillis());
        snapshot.put("submittedBy", user.id());
        snapshot.put("submittedByName", user.name());
        snapshot.put("report", data.get("report"));
        snapshot.put("hours", data.get("hours"));
        snapshot.put("distance", data.get("distance"));
        snapshot.put("checklist", data.getOrDefault("serviceChecklist", List.of()));
        snapshot.put(
                "attachments",
                s.db.queryForList(
                        "SELECT id,name,mime,size_bytes FROM ac_attachment WHERE tenant=? AND"
                            + " record_id=? ORDER BY created_at,id",
                        user.tenant(),
                        order.id()));
        data.put("reportRevision", revision);
        data.put("submittedReport", snapshot);
    }

    User authorized(HttpServletRequest request, String orderId) {
        User user = accounts.auth(request);
        business.read(user, "orders");
        business.related(user, orderId, "orders");
        return user;
    }

    @GetMapping
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object list(
            HttpServletRequest request,
            @PathVariable String orderId,
            @RequestParam(defaultValue = "1") int page) {
        User user = authorized(request, orderId);
        check(page > 0 && page <= 100000, "报告历史页码无效");
        String where = " WHERE a.tenant=? AND a.target_id=? AND a.action IN " + EVENTS;
        long total =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit a" + where,
                        Long.class,
                        user.tenant(),
                        orderId);
        var rows =
                s.db.queryForList(
                        "SELECT a.id,a.action,a.created_at,COALESCE(u.name,a.actor_id) actor_name"
                            + " FROM ac_audit a LEFT JOIN ac_user u ON u.id=a.actor_id AND"
                            + " u.tenant=a.tenant"
                                + where
                                + " ORDER BY a.created_at DESC,a.id DESC LIMIT 20 OFFSET ?",
                        user.tenant(),
                        orderId,
                        (page - 1) * 20);
        return Map.of("items", rows, "page", page, "pageSize", 20, "total", total);
    }

    @GetMapping("/{eventId}")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object detail(
            HttpServletRequest request,
            @PathVariable String orderId,
            @PathVariable String eventId) {
        User user = authorized(request, orderId);
        check(eventId.matches("[a-zA-Z0-9_-]{1,36}"), "报告历史编号无效");
        var rows =
                s.db.queryForList(
                        "SELECT a.id,a.action,a.created_at,a.after_json,COALESCE(u.name,a.actor_id)"
                            + " actor_name FROM ac_audit a LEFT JOIN ac_user u ON u.id=a.actor_id"
                            + " AND u.tenant=a.tenant WHERE a.tenant=? AND a.target_id=? AND a.id=?"
                            + " AND a.action IN "
                                + EVENTS,
                        user.tenant(),
                        orderId,
                        eventId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "报告历史不存在");
        var row = rows.getFirst();
        var record = s.map(row.get("after_json").toString());
        var data =
                record.get("data") instanceof Map<?, ?> map
                        ? s.map(s.json(map))
                        : Map.<String, Object>of();
        boolean legacy = !(data.get("submittedReport") instanceof Map<?, ?>);
        Map<String, Object> report = legacy ? data : s.map(s.json(data.get("submittedReport")));
        var safe = new LinkedHashMap<String, Object>();
        // 显式白名单，不能把收款配置、内部路径、密钥等其他业务字段混入历史接口。
        for (String key :
                List.of(
                        "revision",
                        "submittedAt",
                        "submittedByName",
                        "report",
                        "hours",
                        "distance")) if (report.containsKey(key)) safe.put(key, report.get(key));
        safe.put("checklist", legacy ? List.of() : report.getOrDefault("checklist", List.of()));
        safe.put("attachments", legacy ? List.of() : report.getOrDefault("attachments", List.of()));
        return Map.of(
                "id",
                eventId,
                "action",
                row.get("action"),
                "time",
                row.get("created_at"),
                "actor",
                row.get("actor_name"),
                "orderVersion",
                record.getOrDefault("version", -1),
                "reason",
                text(data, "lastReason"),
                "legacy",
                legacy,
                "report",
                safe);
    }
}
