package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/**
 * 工单过程记录：归属随工单迁移，记录更正保留原文，不自动计费。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
@RestController
@RequestMapping("/api/orders/{orderId}/notes")
public class WorkOrderNotes {
    final Store s;
    final Accounts accounts;
    final Business business;
    static final Set<String> CATEGORIES =
            Set.of("PROGRESS", "DIAGNOSIS", "COMMUNICATION", "FOLLOW_UP");

    public WorkOrderNotes(Store s, Accounts accounts, Business business) {
        this.s = s;
        this.accounts = accounts;
        this.business = business;
    }

    Item order(User user, String id) {
        business.read(user, "orders");
        return business.related(user, id, "orders");
    }

    static boolean writable(User user, Item order) {
        return text(order.data(), "pendingHandoverId").isBlank()
                && !Set.of("CLOSED", "CANCELLED", "PENDING_REVIEW").contains(order.status())
                && (user.is("ADMIN", "DISPATCHER")
                        || user.is("ENGINEER")
                                && user.id().equals(order.owner())
                                && Set.of("ACCEPTED", "IN_PROGRESS", "WAITING_PARTS")
                                        .contains(order.status()));
    }

    String where() {
        return " WHERE r.tenant=? AND r.kind='worklogs' AND r.id IN (SELECT source_id FROM"
                + " ac_reference WHERE tenant=? AND field_name='orderId' AND target_value=?)";
    }

    /** 只按当前工单权限分页读取；不向原工程师继续暴露交接后的工单。 */
    @GetMapping
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object list(
            HttpServletRequest request,
            @PathVariable String orderId,
            @RequestParam(defaultValue = "1") int page) {
        User user = accounts.auth(request);
        Item order = order(user, orderId);
        check(page > 0 && page <= 100000, "页码无效");
        long total =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record r" + where(),
                        Long.class,
                        user.tenant(),
                        user.tenant(),
                        orderId);
        var rows =
                s.db.query(
                        "SELECT r.* FROM ac_record r"
                                + where()
                                + " ORDER BY r.created_at DESC,r.id DESC LIMIT 20 OFFSET ?",
                        (r, n) -> s.row(r),
                        user.tenant(),
                        user.tenant(),
                        orderId,
                        (page - 1) * 20);
        return Map.of(
                "items",
                rows,
                "total",
                total,
                "page",
                page,
                "pageSize",
                20,
                "canWrite",
                writable(user, order),
                "orderVersion",
                order.version());
    }

    /** 使用工单版本、幂等凭据及同一事务保存记录、证据快照、原文更正和工单审计。 */
    @PostMapping
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Object append(
            HttpServletRequest request,
            @PathVariable String orderId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody Map<String, Object> input) {
        User user = accounts.auth(request);
        allow(user.is("ADMIN", "DISPATCHER", "ENGINEER"));
        check(key != null && key.matches("[a-zA-Z0-9_-]{16,80}"), "缺少有效的重复提交保护标识");
        Set<String> permitted =
                Set.of(
                        "orderVersion",
                        "category",
                        "note",
                        "attachments",
                        "correctsId",
                        "correctionVersion",
                        "correctionReason");
        check(
                permitted.containsAll(input.keySet())
                        && input.keySet()
                                .containsAll(
                                        Set.of("orderVersion", "category", "note", "attachments")),
                "处理记录字段无效");
        check(s.json(input).length() <= 15000, "处理记录内容过长");
        String category = required(input, "category", 30), note = required(input, "note", 3000);
        check(CATEGORIES.contains(category), "处理记录分类无效");
        s.lock();
        user = accounts.auth(request);
        Item order = order(user, orderId);
        String digest = hash("order-notes/" + orderId + "/" + s.json(input));
        var receipts =
                s.db.queryForList(
                        "SELECT request_hash,response_json FROM ac_receipt WHERE actor_id=? AND"
                                + " request_key=?",
                        user.id(),
                        key);
        if (!receipts.isEmpty()) {
            check(digest.equals(receipts.getFirst().get("request_hash")), "提交标识已用于其他请求");
            return s.map(receipts.getFirst().get("response_json").toString());
        }
        allow(writable(user, order));
        if (order.version() != Business.integer(input, "orderVersion", 0, Long.MAX_VALUE))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "工单已变化，请刷新后补充处理记录");
        var evidence = attachments(user, order, input.get("attachments"));
        Item original = null;
        String correctsId = text(input, "correctsId"), correctionReason = "";
        if (!correctsId.isBlank()) {
            original = s.find(user, correctsId);
            check(
                    original.kind().equals("worklogs")
                            && text(original.data(), "orderId").equals(orderId),
                    "不能更正其他工单的处理记录");
            allow(original.owner().equals(user.id()));
            check(original.status().equals("RECORDED"), "该记录已有后续更正，请从最新记录继续更正");
            if (original.version()
                    != Business.integer(input, "correctionVersion", 0, Long.MAX_VALUE))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "处理记录已变化，请刷新");
            correctionReason = required(input, "correctionReason", 1000);
        } else
            check(
                    !input.containsKey("correctionVersion")
                            && !input.containsKey("correctionReason"),
                    "更正必须指定原记录");
        var data = new LinkedHashMap<String, Object>();
        data.put("orderId", orderId);
        data.put("category", category);
        data.put("note", note);
        data.put("evidence", evidence);
        data.put("authorName", user.name());
        data.put("authorRole", user.role());
        data.put("orderState", order.status());
        if (original != null) {
            data.put("correctsId", original.id());
            data.put("correctionReason", correctionReason);
        }
        Item created =
                s.insert(user, "worklogs", "工单处理记录", "RECORDED", user.id(), order.supplier(), data);
        if (original != null) {
            var old = new LinkedHashMap<>(original.data());
            old.put("supersededBy", created.id());
            s.save(user, original, "SUPERSEDED", original.owner(), old, "WORKLOG_SUPERSEDED");
        }
        var orderData = new LinkedHashMap<>(order.data());
        orderData.put("lastProgressAt", created.createdAt());
        orderData.put("lastProgressBy", user.id());
        // 工单审计不复制过程记录正文，避免把上一业务处理说明错误显示成记录内容。
        Item updated =
                s.save(user, order, order.status(), order.owner(), orderData, "WORKLOG_ADDED");
        var response = Map.of("item", created, "orderVersion", updated.version());
        s.db.update(
                "INSERT INTO ac_receipt VALUES (?,?,?,?,?)",
                key,
                user.id(),
                digest,
                s.json(response),
                System.currentTimeMillis());
        return response;
    }

    /** 证据只能引用本工单既有文件，不读取其他单据内容或伪造外部链接。 */
    List<Map<String, Object>> attachments(User user, Item order, Object value) {
        return OrderEvidence.snapshot(s, user, order, value);
    }
}
