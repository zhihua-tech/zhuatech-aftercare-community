package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.*;
import java.util.*;

/** 审计按业务权限隔离；复核员不能通过日志看到资金/账号数据。知华科技 https://www.zhuatech.cn/ */
@RestController
public class AuditTrail {
    final Store s;
    final Accounts accounts;

    public AuditTrail(Store s, Accounts accounts) {
        this.s = s;
        this.accounts = accounts;
    }

    String scope(User u, List<Object> args) {
        allow(u.is("ADMIN", "REVIEWER"));
        args.add(u.tenant());
        return " WHERE a.tenant=?"
                + (u.is("REVIEWER")
                        ? " AND EXISTS (SELECT 1 FROM ac_record r WHERE r.id=a.target_id AND"
                              + " r.tenant=a.tenant AND r.kind IN"
                              + " ('projects','contracts','assets','orders','parts','assetEvidence','handovers'))"
                        : "");
    }

    @GetMapping("/api/audit")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object list(
            HttpServletRequest req,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "") String action,
            @RequestParam(defaultValue = "") String target,
            @RequestParam(defaultValue = "") String actor,
            @RequestParam(defaultValue = "") String start,
            @RequestParam(defaultValue = "") String end) {
        User u = accounts.auth(req);
        check(
                page >= 1
                        && page <= 100000
                        && action.length() <= 80
                        && target.length() <= 80
                        && actor.length() <= 120,
                "审计查询条件无效");
        List<Object> args = new ArrayList<>();
        String where = scope(u, args);
        if (!action.isBlank()) {
            where += " AND a.action=?";
            args.add(action);
        }
        if (!target.isBlank()) {
            where += " AND a.target_id=?";
            args.add(target);
        }
        if (!actor.isBlank()) {
            where += " AND (a.actor_id=? OR u.name=?)";
            args.add(actor);
            args.add(actor);
        }
        if (!start.isBlank() || !end.isBlank()) {
            check(!start.isBlank() && !end.isBlank(), "请同时填写审计开始和结束日期");
            LocalDate from = LocalDate.parse(start), to = LocalDate.parse(end);
            check(!to.isBefore(from) && !to.isAfter(from.plusDays(366)), "审计日期范围最多366天");
            where += " AND a.created_at>=? AND a.created_at<?";
            args.add(from.atStartOfDay(SettlementReports.ZONE).toInstant().toEpochMilli());
            args.add(
                    to.plusDays(1).atStartOfDay(SettlementReports.ZONE).toInstant().toEpochMilli());
        }
        String from =
                " FROM ac_audit a LEFT JOIN ac_user u ON u.id=a.actor_id AND u.tenant=a.tenant";
        long total =
                s.db.queryForObject("SELECT COUNT(*)" + from + where, Long.class, args.toArray());
        args.add((page - 1) * 30);
        return Map.of(
                "items",
                s.db.queryForList(
                        "SELECT a.id,a.action,a.target_id,a.actor_id,COALESCE(u.name,a.actor_id) AS"
                            + " actor_name,a.created_at"
                                + from
                                + where
                                + " ORDER BY a.created_at DESC,a.id LIMIT 30 OFFSET ?",
                        args.toArray()),
                "total",
                total,
                "page",
                page,
                "pageSize",
                30);
    }

    @GetMapping("/api/audit/{id}")
    public Object detail(HttpServletRequest req, @PathVariable String id) {
        User u = accounts.auth(req);
        var args = new ArrayList<Object>();
        String where = scope(u, args) + " AND a.id=?";
        args.add(id);
        var rows =
                s.db.queryForList(
                        "SELECT a.*,COALESCE(u.name,a.actor_id) AS actor_name FROM ac_audit a LEFT"
                            + " JOIN ac_user u ON u.id=a.actor_id AND u.tenant=a.tenant"
                                + where,
                        args.toArray());
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "审计记录不存在或不可访问");
        var result = new LinkedHashMap<>(rows.getFirst());
        result.put("before", redact(s.map(result.remove("before_json").toString())));
        result.put("after", redact(s.map(result.remove("after_json").toString())));
        return result;
    }

    static Object redact(Object value) {
        if (value instanceof Map<?, ?> map) {
            var clean = new LinkedHashMap<String, Object>();
            map.forEach(
                    (key, v) -> {
                        String name = key.toString();
                        boolean sensitive =
                                name.toLowerCase(Locale.ROOT)
                                        .matches(
                                                ".*(password|secret|token|privatekey|signature|signedstatement|packageinfo|paymentpayload|verificationcode|servicecode).*");
                        clean.put(name, sensitive ? "[受保护字段]" : redact(v));
                    });
            return clean;
        }
        if (value instanceof List<?> list) return list.stream().map(AuditTrail::redact).toList();
        return value;
    }
}
