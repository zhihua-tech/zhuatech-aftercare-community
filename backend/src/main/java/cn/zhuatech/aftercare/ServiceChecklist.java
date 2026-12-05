package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.text.Normalizer;
import java.util.*;

/**
 * 工单履约检查与独立豁免审核，必做项直接约束报告提交及关单。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
@RestController
@RequestMapping("/api/orders/{orderId}/checklist")
public class ServiceChecklist {
    final Store s;
    final Accounts accounts;
    final Business business;

    public ServiceChecklist(Store s, Accounts accounts, Business business) {
        this.s = s;
        this.accounts = accounts;
        this.business = business;
    }

    Item order(User user, String id) {
        business.read(user, "orders");
        return business.related(user, id, "orders");
    }

    static boolean open(Item order) {
        return Set.of("NEW", "ASSIGNED", "ACCEPTED", "IN_PROGRESS", "WAITING_PARTS")
                        .contains(order.status())
                && text(order.data(), "pendingHandoverId").isBlank();
    }

    static boolean operator(User user, Item order) {
        return user.is("ENGINEER")
                && user.id().equals(order.owner())
                && Set.of("IN_PROGRESS", "WAITING_PARTS").contains(order.status());
    }

    static List<Item> tasks(Store s, User user, Item order) {
        var tasks = s.referencing(s.internal(user), "servicetasks", "orderId", order.id());
        check(tasks.size() <= 50, "此工单检查项超过50条，请联系管理员核实历史数据");
        return tasks;
    }

    static long pending(List<Item> tasks) {
        return tasks.stream()
                .filter(
                        t ->
                                t.status().equals("WAIVER_PENDING")
                                        || Boolean.TRUE.equals(t.data().get("required"))
                                                && !Set.of("DONE", "WAIVED", "CANCELLED")
                                                        .contains(t.status()))
                .count();
    }

    /** 同一业务事务中检查必做项，不依赖前端按钮隐藏。 */
    static List<Map<String, Object>> readySnapshot(Store s, User user, Item order) {
        var tasks = tasks(s, user, order);
        check(pending(tasks) == 0, "履约检查仍有必做项未完成或豁免待审，请先处理");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Item task : tasks) {
            var row = new LinkedHashMap<String, Object>();
            row.put("id", task.id());
            row.put("title", task.title());
            row.put("status", task.status());
            row.put("version", task.version());
            for (String key :
                    List.of(
                            "instruction",
                            "templateId",
                            "templateCode",
                            "templateTitle",
                            "templateRevision",
                            "required",
                            "evidenceRequired",
                            "result",
                            "evidence",
                            "completedByName",
                            "completedAt",
                            "waiverReason",
                            "waiverRequestedByName",
                            "reviewedByName",
                            "reviewedAt",
                            "lastReason"))
                if (task.data().containsKey(key)) row.put(key, task.data().get(key));
            rows.add(row);
        }
        return rows;
    }

    List<String> actions(User user, Item order, Item task) {
        if (!open(order)) return List.of();
        List<String> actions = new ArrayList<>();
        if (task.status().equals("TODO")) {
            if (operator(user, order)) {
                actions.add("COMPLETE");
                actions.add("REQUEST_WAIVER");
            }
            if (user.is("ADMIN", "DISPATCHER")
                    && Set.of("NEW", "ASSIGNED", "ACCEPTED").contains(order.status()))
                actions.add("CANCEL");
        }
        if (task.status().equals("WAIVER_PENDING")
                && user.is("ADMIN", "REVIEWER")
                && !user.id().equals(text(task.data(), "waiverRequestedBy"))) {
            actions.add("APPROVE_WAIVER");
            actions.add("REJECT_WAIVER");
        }
        if (Set.of("DONE", "WAIVED").contains(task.status()) && user.is("ADMIN", "REVIEWER"))
            actions.add("REOPEN");
        return actions;
    }

    @GetMapping
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object list(HttpServletRequest request, @PathVariable String orderId) {
        User user = accounts.auth(request);
        Item order = order(user, orderId);
        var tasks = tasks(s, user, order);
        var rows =
                tasks.stream()
                        .map(t -> Map.of("item", t, "actions", actions(user, order, t)))
                        .toList();
        return Map.of(
                "items",
                rows,
                "total",
                tasks.size(),
                "pending",
                pending(tasks),
                "orderVersion",
                order.version(),
                "canCreate",
                open(order) && user.is("ADMIN", "DISPATCHER") && tasks.size() < 50);
    }

    @PostMapping
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Object create(
            HttpServletRequest request,
            @PathVariable String orderId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody Map<String, Object> input) {
        User user = accounts.auth(request);
        allow(user.is("ADMIN", "DISPATCHER"));
        validateKey(key);
        fields(
                input,
                Set.of(
                        "orderVersion",
                        "title",
                        "instruction",
                        "required",
                        "evidenceRequired",
                        "reason"));
        String title = required(input, "title", 160),
                instruction = required(input, "instruction", 2000),
                reason = required(input, "reason", 1000);
        check(
                input.get("required") instanceof Boolean
                        && input.get("evidenceRequired") instanceof Boolean,
                "必做和证据要求必须明确选择");
        s.lock();
        user = accounts.auth(request);
        allow(user.is("ADMIN", "DISPATCHER"));
        Item order = order(user, orderId);
        String digest = hash("checklist-create/" + orderId + "/" + s.json(input));
        Object prior = prior(user, key, digest);
        if (prior != null) return prior;
        allow(open(order));
        version(order, input, "orderVersion");
        var tasks = tasks(s, user, order);
        check(tasks.size() < 50, "每个工单最多50条检查项（含取消记录）");
        String code =
                Normalizer.normalize(title, Normalizer.Form.NFKC)
                        .replaceAll("\\s+", " ")
                        .strip()
                        .toUpperCase(Locale.ROOT);
        check(
                tasks.stream()
                        .filter(t -> !t.status().equals("CANCELLED"))
                        .noneMatch(t -> text(t.data(), "titleKey").equals(code)),
                "本工单已有同名有效检查项");
        var data = new LinkedHashMap<String, Object>();
        data.put("orderId", order.id());
        data.put("instruction", instruction);
        data.put("required", input.get("required"));
        data.put("evidenceRequired", input.get("evidenceRequired"));
        data.put("titleKey", code);
        data.put("lastReason", reason);
        data.put("createdByName", user.name());
        Item task =
                s.insert(user, "servicetasks", title, "TODO", user.id(), order.supplier(), data);
        return finish(user, order, task, key, digest, "CHECKLIST_ADD", reason);
    }

    @PostMapping("/{taskId}/{action}")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Object act(
            HttpServletRequest request,
            @PathVariable String orderId,
            @PathVariable String taskId,
            @PathVariable String action,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody Map<String, Object> input) {
        User user = accounts.auth(request);
        validateKey(key);
        Set<String> allowed =
                action.equals("COMPLETE")
                        ? Set.of("orderVersion", "version", "reason", "result", "attachments")
                        : Set.of("orderVersion", "version", "reason");
        fields(input, allowed);
        String reason = required(input, "reason", 1000);
        s.lock();
        user = accounts.auth(request);
        Item order = order(user, orderId);
        Item task = task(user, order, taskId);
        String digest =
                hash(
                        "checklist-action/"
                                + orderId
                                + "/"
                                + taskId
                                + "/"
                                + action
                                + "/"
                                + s.json(input));
        Object prior = prior(user, key, digest);
        if (prior != null) return prior;
        allow(actions(user, order, task).contains(action));
        version(order, input, "orderVersion");
        version(task, input, "version");
        var data = new LinkedHashMap<>(task.data());
        String status;
        long now = System.currentTimeMillis();
        switch (action) {
            case "COMPLETE" -> {
                for (String name :
                        List.of(
                                "waiverRequestedBy",
                                "waiverRequestedByName",
                                "waiverRequestedAt",
                                "waiverReason",
                                "reviewedBy",
                                "reviewedByName",
                                "reviewedAt")) data.remove(name);
                data.put("result", required(input, "result", 2000));
                var evidence = OrderEvidence.snapshot(s, user, order, input.get("attachments"));
                check(
                        !Boolean.TRUE.equals(data.get("evidenceRequired")) || !evidence.isEmpty(),
                        "本检查项要求至少一份本工单证据附件");
                data.put("evidence", evidence);
                data.put("completedBy", user.id());
                data.put("completedByName", user.name());
                data.put("completedAt", now);
                status = "DONE";
            }
            case "REQUEST_WAIVER" -> {
                for (String name : List.of("reviewedBy", "reviewedByName", "reviewedAt"))
                    data.remove(name);
                data.put("waiverRequestedBy", user.id());
                data.put("waiverRequestedByName", user.name());
                data.put("waiverRequestedAt", now);
                data.put("waiverReason", reason);
                status = "WAIVER_PENDING";
            }
            case "APPROVE_WAIVER", "REJECT_WAIVER" -> {
                data.put("reviewedBy", user.id());
                data.put("reviewedByName", user.name());
                data.put("reviewedAt", now);
                status = action.equals("APPROVE_WAIVER") ? "WAIVED" : "TODO";
            }
            case "REOPEN" -> {
                for (String name :
                        List.of(
                                "result",
                                "evidence",
                                "completedBy",
                                "completedByName",
                                "completedAt",
                                "waiverRequestedBy",
                                "waiverRequestedByName",
                                "waiverRequestedAt",
                                "waiverReason",
                                "reviewedBy",
                                "reviewedByName",
                                "reviewedAt")) data.remove(name);
                status = "TODO";
            }
            case "CANCEL" -> status = "CANCELLED";
            default -> throw new IllegalArgumentException("不支持的检查项操作");
        }
        data.put("lastReason", reason);
        data.put("lastHandledByName", user.name());
        data.put("lastHandledAt", now);
        Item updated = s.save(user, task, status, task.owner(), data, "CHECKLIST_" + action);
        return finish(user, order, updated, key, digest, "CHECKLIST_" + action, reason);
    }

    Item task(User user, Item order, String id) {
        Item task = s.find(user, id);
        check(
                task.kind().equals("servicetasks")
                        && text(task.data(), "orderId").equals(order.id()),
                "检查项不属于本工单");
        return task;
    }

    Object finish(
            User user,
            Item order,
            Item task,
            String key,
            String digest,
            String action,
            String reason) {
        var data = new LinkedHashMap<>(order.data());
        data.put("checklistUpdatedAt", System.currentTimeMillis());
        data.put("checklistLastReason", reason);
        data.put("checklistLastTask", task.title());
        Item updated = s.save(user, order, order.status(), order.owner(), data, action);
        var response = Map.of("item", task, "orderVersion", updated.version());
        s.db.update(
                "INSERT INTO ac_receipt VALUES(?,?,?,?,?)",
                key,
                user.id(),
                digest,
                s.json(response),
                System.currentTimeMillis());
        return response;
    }

    Object prior(User user, String key, String digest) {
        var rows =
                s.db.queryForList(
                        "SELECT request_hash,response_json FROM ac_receipt WHERE actor_id=? AND"
                                + " request_key=?",
                        user.id(),
                        key);
        if (rows.isEmpty()) return null;
        check(digest.equals(rows.getFirst().get("request_hash")), "提交标识已用于其他请求");
        return s.map(rows.getFirst().get("response_json").toString());
    }

    static void validateKey(String key) {
        check(key != null && key.matches("[a-zA-Z0-9_-]{16,80}"), "缺少有效的重复提交保护标识");
    }

    static void fields(Map<String, Object> input, Set<String> expected) {
        check(input.keySet().equals(expected), "检查项提交字段无效");
    }

    static void version(Item item, Map<String, Object> input, String field) {
        if (item.version() != Business.integer(input, field, 0, Long.MAX_VALUE))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "工单或检查项已变化，请刷新后重试");
    }

    /** 只返回本工单检查项的前后业务状态和办理内容，不泄露其他模块审计。 */
    @GetMapping("/{taskId}/history")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object history(
            HttpServletRequest request,
            @PathVariable String orderId,
            @PathVariable String taskId,
            @RequestParam(defaultValue = "1") int page) {
        User user = accounts.auth(request);
        Item order = order(user, orderId);
        task(user, order, taskId);
        check(page >= 1 && page <= 100000, "页码无效");
        long total =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE tenant=? AND target_id=?",
                        Long.class,
                        user.tenant(),
                        taskId);
        var records =
                s.db.queryForList(
                        "SELECT"
                            + " a.id,a.action,a.created_at,a.before_json,a.after_json,COALESCE(u.name,a.actor_id)"
                            + " actor_name FROM ac_audit a LEFT JOIN ac_user u ON u.id=a.actor_id"
                            + " AND u.tenant=a.tenant WHERE a.tenant=? AND a.target_id=? ORDER BY"
                            + " a.created_at DESC,a.id DESC LIMIT 20 OFFSET ?",
                        user.tenant(),
                        taskId,
                        (page - 1) * 20);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (var record : records) {
            var before = s.map(record.get("before_json").toString());
            var after = s.map(record.get("after_json").toString());
            var data =
                    after.get("data") instanceof Map<?, ?> map
                            ? s.map(s.json(map))
                            : Map.<String, Object>of();
            var row = new LinkedHashMap<String, Object>();
            row.put("id", record.get("id"));
            row.put("action", record.get("action"));
            row.put("time", record.get("created_at"));
            row.put("actor", record.get("actor_name"));
            row.put("before", text(before, "status"));
            row.put("after", text(after, "status"));
            row.put("reason", text(data, "lastReason"));
            row.put("result", text(data, "result"));
            row.put("evidence", data.getOrDefault("evidence", List.of()));
            rows.add(row);
        }
        return Map.of("items", rows, "total", total, "page", page, "pageSize", 20);
    }
}
