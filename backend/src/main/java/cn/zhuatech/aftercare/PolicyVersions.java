package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** 配置草稿、独立审批与生效版本。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@RestController
@RequestMapping("/api/config/policies")
public class PolicyVersions {
    final Store s;
    final Accounts accounts;

    public PolicyVersions(Store s, Accounts accounts) {
        this.s = s;
        this.accounts = accounts;
    }

    @GetMapping
    Object list(
            HttpServletRequest request,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "") String status) {
        return list(accounts.auth(request), page, status);
    }

    Map<String, Object> list(User u, int page) {
        return list(u, page, "");
    }

    Map<String, Object> list(User u, int page, String status) {
        allow(u.is("ADMIN"));
        check(page > 0 && page <= 100000, "页码无效");
        check(
                status.isBlank()
                        || Set.of(
                                        "DRAFT",
                                        "PENDING",
                                        "ACTIVE",
                                        "SUPERSEDED",
                                        "REJECTED",
                                        "CANCELLED")
                                .contains(status),
                "配置状态无效");
        String where = "tenant=? AND kind='policies'" + (status.isBlank() ? "" : " AND status=?");
        List<Object> args = new ArrayList<>(List.of(u.tenant()));
        if (!status.isBlank()) args.add(status);
        long total =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record WHERE " + where,
                        Long.class,
                        args.toArray());
        args.add((page - 1) * 20);
        return Map.of(
                "current",
                BusinessPolicy.current(s, u.tenant()),
                "items",
                s.db.query(
                        "SELECT * FROM ac_record WHERE "
                                + where
                                + " ORDER BY created_at DESC,id LIMIT 20 OFFSET ?",
                        (r, n) -> s.row(r),
                        args.toArray()),
                "total",
                total,
                "page",
                page);
    }

    @GetMapping("/{id}")
    Object detail(HttpServletRequest request, @PathVariable String id) {
        return detail(accounts.auth(request), id);
    }

    Item detail(User user, String id) {
        allow(user.is("ADMIN"));
        Item item = s.find(user, id);
        check(item.kind().equals("policies"), "配置版本不存在");
        return item;
    }

    @PostMapping
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Object create(
            HttpServletRequest request,
            @RequestHeader("Idempotency-Key") String key,
            @RequestBody Map<String, Object> body) {
        return accounts.write(request, u -> change(u, key, null, "CREATE", body));
    }

    @PostMapping("/{id}/{action}")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Object act(
            HttpServletRequest request,
            @PathVariable String id,
            @PathVariable String action,
            @RequestHeader("Idempotency-Key") String key,
            @RequestBody Map<String, Object> body) {
        return accounts.write(request, u -> change(u, key, id, action, body));
    }

    @Transactional
    public Object change(User u, String key, String id, String action, Map<String, Object> body) {
        allow(u.is("ADMIN"));
        check(key != null && key.matches("[a-zA-Z0-9_-]{16,80}"), "重复提交标识无效");
        check(s.json(body).length() <= 10000, "配置请求过大");
        s.lock();
        String digest = hash("policy/" + id + "/" + action + "/" + s.json(body));
        var previous =
                s.db.queryForList(
                        "SELECT * FROM ac_receipt WHERE actor_id=? AND request_key=?", u.id(), key);
        if (!previous.isEmpty()) {
            check(digest.equals(previous.getFirst().get("request_hash")), "提交标识已用于其他请求");
            return s.map(previous.getFirst().get("response_json").toString());
        }
        String reason = required(body, "reason", 1000);
        Item result;
        if (id == null) {
            var values = new LinkedHashMap<>(body);
            values.remove("title");
            values.remove("reason");
            var data = BusinessPolicy.validate(values);
            data.put("createdBy", u.id());
            data.put("lastReason", reason);
            data.put("basePolicyId", BusinessPolicy.current(s, u.tenant()).get("policyId"));
            result =
                    s.insert(
                            u, "policies", required(body, "title", 120), "DRAFT", u.id(), "", data);
        } else {
            Item current = s.find(u, id);
            check(current.kind().equals("policies"), "配置不存在");
            if (Business.integer(body, "version", 0, Long.MAX_VALUE) != current.version())
                throw new ResponseStatusException(HttpStatus.CONFLICT, "配置版本已变化，请刷新");
            var data = new LinkedHashMap<>(current.data());
            data.put("lastReason", reason);
            String status;
            switch (action) {
                case "SUBMIT" -> {
                    Business.state(current, "DRAFT");
                    allow(current.owner().equals(u.id()));
                    status = "PENDING";
                }
                case "APPROVE" -> {
                    Business.state(current, "PENDING");
                    check(!current.owner().equals(u.id()), "配置须由另一位管理员审批");
                    String activeId = text(BusinessPolicy.current(s, u.tenant()), "policyId");
                    check(activeId.equals(text(data, "basePolicyId")), "生效配置已变更，请基于最新配置重新建版");
                    for (Item old : BusinessPolicy.active(s, u.tenant()))
                        s.save(u, old, "SUPERSEDED", old.owner(), old.data(), "SUPERSEDE_policy");
                    data.put("approvedBy", u.id());
                    data.put("approvedAt", System.currentTimeMillis());
                    status = "ACTIVE";
                }
                case "REJECT" -> {
                    Business.state(current, "PENDING");
                    check(!current.owner().equals(u.id()), "配置须由另一位管理员审批");
                    status = "REJECTED";
                }
                case "CANCEL" -> {
                    Business.state(current, "DRAFT", "PENDING");
                    allow(current.owner().equals(u.id()));
                    status = "CANCELLED";
                }
                default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的配置操作");
            }
            result = s.save(u, current, status, current.owner(), data, action + "_policy");
        }
        s.db.update(
                "INSERT INTO ac_receipt"
                        + " (actor_id,request_key,request_hash,response_json,created_at) VALUES"
                        + " (?,?,?,?,?)",
                u.id(),
                key,
                digest,
                s.json(result),
                System.currentTimeMillis());
        return result;
    }
}
