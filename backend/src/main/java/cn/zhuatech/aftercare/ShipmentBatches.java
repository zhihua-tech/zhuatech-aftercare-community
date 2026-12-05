package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/**
 * 发货批次与物流更正，数量永不通过物流接口变更。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
@RestController
@RequestMapping("/api")
public class ShipmentBatches {
    private final Store s;
    private final Accounts accounts;
    private final Business business;

    public ShipmentBatches(Store s, Accounts accounts, Business business) {
        this.s = s;
        this.accounts = accounts;
        this.business = business;
    }

    /** 必须在原SHIP事务内调用，库存失败则批次和审计一并回滚。 */
    static Item record(Store s, User user, Item part, Map<String, Object> input, long quantity) {
        String carrier = text(input, "carrier");
        check(carrier.length() <= 100, "承运商最多100字");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("partId", part.id());
        data.put("orderId", text(part.data(), "orderId"));
        data.put("stockId", text(part.data(), "stockId"));
        data.put("quantity", quantity);
        data.put("carrier", carrier);
        data.put("tracking", required(input, "tracking", 160));
        data.put("shippedAt", System.currentTimeMillis());
        data.put("shippedBy", user.id());
        data.put("lastReason", required(input, "reason", 1000));
        return s.insert(
                user,
                "shipments",
                "发货批次｜" + part.title().substring(0, Math.min(170, part.title().length())),
                "SHIPPED",
                part.owner(),
                part.supplier(),
                data);
    }

    Item part(User user, String id) {
        business.read(user, "parts");
        return business.related(user, id, "parts");
    }

    Item batch(User user, String partId, String id) {
        part(user, partId);
        Item record = s.find(user, id);
        if (!record.kind().equals("shipments") || !text(record.data(), "partId").equals(partId))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "发货批次不存在");
        return record;
    }

    /** 工单上的发货视图按当前备件归属授权；批次创建时的旧负责人不能代替当前权限。 */
    @GetMapping("/orders/{orderId}/shipments")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> forOrder(HttpServletRequest request, @PathVariable String orderId,
            @RequestParam(defaultValue = "1") int page) {
        User user = accounts.auth(request);
        business.read(user, "orders");
        business.related(user, orderId, "orders");
        business.read(user, "parts");
        check(page > 0 && page <= 100000, "页码无效");
        var args = new ArrayList<Object>(List.of(orderId, user.tenant(), user.tenant()));
        String from = " FROM ac_record sh JOIN ac_reference sp ON sp.tenant=sh.tenant"
                + " AND sp.source_id=sh.id AND sp.field_name='partId'"
                + " JOIN ac_record p ON p.tenant=sp.tenant AND p.id=sp.target_value AND p.kind='parts'"
                + " JOIN ac_reference po ON po.tenant=p.tenant AND po.source_id=p.id"
                + " AND po.field_name='orderId' AND po.target_value=?"
                + " WHERE sh.tenant=? AND sh.kind='shipments' AND p.id IN"
                + " (SELECT id FROM ac_record WHERE tenant=? AND kind='parts'" + s.scope(user,"parts",args) + ")";
        long total = s.db.queryForObject("SELECT COUNT(*)"+from, Long.class, args.toArray());
        args.add((page-1)*20);
        var rows = s.db.query("SELECT sh.id,sh.body,p.id part_id,p.title part_title"+from
                        +" ORDER BY sh.created_at DESC,sh.id LIMIT 20 OFFSET ?",
                (r,n)->{
                    var d=s.map(r.getString("body"));
                    return Map.of("id",r.getString("id"),"partId",r.getString("part_id"),
                            "partTitle",r.getString("part_title"),"quantity",d.get("quantity"),
                            "shippedAt",d.get("shippedAt"),"carrier",text(d,"carrier"),
                            "tracking",text(d,"tracking"));
                },args.toArray());
        return Map.of("items",rows,"page",page,"pageSize",20,"total",total);
    }

    @GetMapping("/parts/{partId}/shipments")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Object list(
            HttpServletRequest request,
            @PathVariable String partId,
            @RequestParam(defaultValue = "1") int page) {
        User user = accounts.auth(request);
        part(user, partId);
        check(page > 0 && page <= 100000, "页码无效");
        String where =
                " WHERE r.tenant=? AND r.kind='shipments' AND r.id IN (SELECT source_id FROM"
                    + " ac_reference WHERE tenant=? AND field_name='partId' AND target_value=?)";
        long total =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record r" + where,
                        Long.class,
                        user.tenant(),
                        user.tenant(),
                        partId);
        var rows =
                s.db.query(
                        "SELECT r.* FROM ac_record r"
                                + where
                                + " ORDER BY created_at DESC,id LIMIT 20 OFFSET ?",
                        (r, n) -> s.row(r),
                        user.tenant(),
                        user.tenant(),
                        partId,
                        (page - 1) * 20);
        return Map.of("items", rows, "total", total, "page", page, "pageSize", 20);
    }

    @GetMapping("/parts/{partId}/shipments/{id}/history")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Object history(
            HttpServletRequest request,
            @PathVariable String partId,
            @PathVariable String id,
            @RequestParam(defaultValue = "1") int page) {
        User user = accounts.auth(request);
        batch(user, partId, id);
        check(page > 0 && page <= 100000, "页码无效");
        long total =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE tenant=? AND target_id=?",
                        Long.class,
                        user.tenant(),
                        id);
        var rows =
                s.db.queryForList(
                        "SELECT a.*,COALESCE(u.name,a.actor_id) actor_name FROM ac_audit a LEFT"
                            + " JOIN ac_user u ON u.id=a.actor_id AND u.tenant=a.tenant WHERE"
                            + " a.tenant=? AND a.target_id=? ORDER BY a.created_at DESC,a.id LIMIT"
                            + " 20 OFFSET ?",
                        user.tenant(),
                        id,
                        (page - 1) * 20);
        var items = new ArrayList<Map<String, Object>>();
        for (var row : rows) {
            var before = content(s.map(row.get("before_json").toString()));
            var after = content(s.map(row.get("after_json").toString()));
            items.add(
                    Map.of(
                            "id",
                            row.get("id"),
                            "action",
                            row.get("action"),
                            "actor",
                            row.get("actor_name"),
                            "time",
                            row.get("created_at"),
                            "before",
                            logistics(before),
                            "after",
                            logistics(after),
                            "reason",
                            text(after, "lastReason")));
        }
        return Map.of("items", items, "total", total, "page", page, "pageSize", 20);
    }

    private Map<String, Object> content(Map<String, Object> item) {
        return item.get("data") instanceof Map<?, ?> data ? s.map(s.json(data)) : Map.of();
    }

    private Map<String, Object> logistics(Map<String, Object> data) {
        return Map.of("carrier", text(data, "carrier"), "tracking", text(data, "tracking"));
    }

    @PostMapping("/parts/{partId}/shipments/{id}/correct")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Object correct(
            HttpServletRequest request,
            @PathVariable String partId,
            @PathVariable String id,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody Map<String, Object> input) {
        User user = accounts.auth(request);
        allow(user.is("ADMIN", "WAREHOUSE"));
        check(key != null && key.matches("[a-zA-Z0-9_-]{16,80}"), "缺少有效的重复提交保护标识");
        check(
                input.keySet().equals(Set.of("version", "reason", "carrier", "tracking")),
                "物流更正只允许修改承运商和运单号");
        check(s.json(input).length() <= 5000, "物流内容过长");
        String carrier = required(input, "carrier", 100),
                tracking = required(input, "tracking", 160),
                reason = required(input, "reason", 1000);
        s.lock();
        user = accounts.auth(request);
        allow(user.is("ADMIN", "WAREHOUSE"));
        String digest = hash("shipments/" + partId + "/" + id + "/" + s.json(input));
        part(user, partId);
        var old =
                s.db.queryForList(
                        "SELECT * FROM ac_receipt WHERE actor_id=? AND request_key=?",
                        user.id(),
                        key);
        if (!old.isEmpty()) {
            check(digest.equals(old.getFirst().get("request_hash")), "提交标识已用于其他请求");
            return s.map(old.getFirst().get("response_json").toString());
        }
        Item batch = batch(user, partId, id);
        if (Business.integer(input, "version", 0, Long.MAX_VALUE) != batch.version())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "批次已变化，请刷新后修改");
        check(
                !carrier.equals(text(batch.data(), "carrier"))
                        || !tracking.equals(text(batch.data(), "tracking")),
                "物流信息未变化");
        var data = new LinkedHashMap<>(batch.data());
        data.put("carrier", carrier);
        data.put("tracking", tracking);
        data.put("lastReason", reason);
        Item result = s.save(user, batch, batch.status(), batch.owner(), data, "SHIPMENT_CORRECT");
        s.db.update(
                "INSERT INTO ac_receipt VALUES (?,?,?,?,?)",
                key,
                user.id(),
                digest,
                s.json(result),
                System.currentTimeMillis());
        return result;
    }
}
