package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** 管理员账号查询及注册资料审核视图，不输出密码散列/会话。知华科技 https://www.zhuatech.cn/ */
@RestController
public class AccountDirectory {
    final Store s;
    final Accounts accounts;

    public AccountDirectory(Store s, Accounts accounts) {
        this.s = s;
        this.accounts = accounts;
    }

    @GetMapping("/api/users/search")
    public Object list(
            HttpServletRequest req,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "") String role,
            @RequestParam(defaultValue = "") String status,
            @RequestParam(defaultValue = "1") int page) {
        User u = accounts.auth(req);
        allow(u.is("ADMIN"));
        check(q.length() <= 100 && page > 0 && page <= 100000, "筛选条件无效");
        check(
                role.isEmpty()
                        || Set.of(
                                        "ADMIN",
                                        "DISPATCHER",
                                        "ENGINEER",
                                        "REVIEWER",
                                        "WAREHOUSE",
                                        "FINANCE",
                                        "SUPPLIER")
                                .contains(role),
                "角色无效");
        check(
                status.isEmpty()
                        || Set.of("PENDING", "ACTIVE", "REJECTED", "DISABLED").contains(status),
                "账号状态无效");
        String filter = " WHERE tenant=?";
        var args = new ArrayList<Object>(List.of(u.tenant()));
        if (!q.isBlank()) {
            filter +=
                    " AND (LOWER(username) LIKE ? ESCAPE '!' OR LOWER(name) LIKE ? ESCAPE '!'"
                            + " OR LOWER(supplier) LIKE ? ESCAPE '!')";
            String term = RecordSearch.pattern(q);
            args.addAll(List.of(term, term, term));
        }
        if (!role.isEmpty()) {
            filter += " AND role=?";
            args.add(role);
        }
        if (!status.isEmpty()) {
            filter += " AND status=?";
            args.add(status);
        }
        long total =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_user" + filter, Long.class, args.toArray());
        args.add((page - 1) * 50);
        return Map.of(
                "items",
                s.db.queryForList(
                        "SELECT id,username,name,role,supplier,status,version FROM ac_user"
                                + filter
                                + " ORDER BY username,id LIMIT 50 OFFSET ?",
                        args.toArray()),
                "total",
                total,
                "page",
                page,
                "pageSize",
                50);
    }

    @GetMapping("/api/users/{id}")
    public Object detail(HttpServletRequest req, @PathVariable String id) {
        User u = accounts.auth(req);
        allow(u.is("ADMIN"));
        var rows =
                s.db.queryForList(
                        "SELECT id,username,name,role,supplier,status,version,profile FROM ac_user"
                                + " WHERE tenant=? AND id=?",
                        u.tenant(),
                        id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "账号不存在");
        var item = new LinkedHashMap<>(rows.getFirst());
        item.put("profile", s.map(item.get("profile").toString()));
        var history =
                s.db.queryForList(
                        "SELECT"
                            + " a.id,a.action,a.created_at,a.before_json,a.after_json,COALESCE(u.name,a.actor_id)"
                            + " AS actor_name FROM ac_audit a LEFT JOIN ac_user u ON"
                            + " u.id=a.actor_id AND u.tenant=a.tenant WHERE a.tenant=? AND"
                            + " a.target_id=? AND a.action LIKE 'ACCOUNT_%' ORDER BY a.created_at"
                            + " DESC,a.id LIMIT 100",
                        u.tenant(), id);
        return Map.of("item", item, "history", history, "workImpact",
                "ENGINEER".equals(item.get("role")) ? EngineerContinuity.impact(s,u.tenant(),id) : Map.of());
    }
}
