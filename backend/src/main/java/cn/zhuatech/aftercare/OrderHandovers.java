package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/**
 * 工单与备件责任交接，双方逐项核实后再转移办理权限。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
@RestController
@RequestMapping("/api/handovers")
public class OrderHandovers {
    static final Set<String> OPEN = Set.of("REQUESTED", "WAIT_RECEIPT", "DISPUTED");
    static final Set<String> STATES =
            Set.of("REQUESTED", "WAIT_RECEIPT", "DISPUTED", "COMPLETE", "CANCELLED", "REJECTED");
    private final Store s;
    private final Accounts accounts;

    public OrderHandovers(Store s, Accounts accounts) {
        this.s = s;
        this.accounts = accounts;
    }

    static void guard(Item order) {
        check(text(order.data(), "pendingHandoverId").isBlank(), "工单正在交接，请先完成或结束交接，不能同时办理工单及备件");
    }

    static void read(User user) {
        allow(user.is("ADMIN", "DISPATCHER", "ENGINEER", "REVIEWER", "SUPPLIER"));
    }

    /** 交接记录是独立授权对象；接收方未完成接收前不能读取或办理原工单。 */
    Item accessible(User user, String id) {
        read(user);
        Item item = s.find(s.internal(user), id);
        check(item.kind().equals("handovers"), "交接记录类型错误");
        if (user.is("ENGINEER")
                        && !item.owner().equals(user.id())
                        && !text(item.data(), "incomingEngineerId").equals(user.id())
                || user.is("SUPPLIER") && !item.supplier().equals(user.supplier()))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "交接记录不存在");
        return item;
    }

    @GetMapping
    @Transactional(readOnly = true)
    Object list(
            HttpServletRequest req,
            @RequestParam(defaultValue = "") String status,
            @RequestParam(defaultValue = "") String orderId,
            @RequestParam(defaultValue = "1") int page) {
        return list(accounts.auth(req), status, orderId, page);
    }

    Map<String, Object> list(User user, String status, String orderId, int page) {
        read(user);
        check(page > 0 && page <= 100000, "页码无效");
        check(status.isBlank() || STATES.contains(status), "交接状态无效");
        check(orderId.length() <= 36, "工单编号无效");
        var args = new ArrayList<Object>(List.of(user.tenant()));
        String where = " WHERE tenant=? AND kind='handovers'";
        if (user.is("ENGINEER")) {
            where +=
                    " AND (owner_id=? OR id IN (SELECT source_id FROM ac_reference WHERE tenant=?"
                            + " AND field_name='incomingEngineerId' AND target_value=?))";
            args.addAll(List.of(user.id(), user.tenant(), user.id()));
        }
        if (user.is("SUPPLIER")) {
            where += " AND supplier=?";
            args.add(user.supplier());
        }
        if (!status.isBlank()) {
            where += " AND status=?";
            args.add(status);
        }
        if (!orderId.isBlank()) {
            where +=
                    " AND id IN (SELECT source_id FROM ac_reference WHERE tenant=? AND"
                            + " field_name='orderId' AND target_value=?)";
            args.addAll(List.of(user.tenant(), orderId));
        }
        long total =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record" + where, Long.class, args.toArray());
        args.add((page - 1) * 20);
        var items =
                s.db.query(
                        "SELECT * FROM ac_record"
                                + where
                                + " ORDER BY created_at DESC,id LIMIT 20 OFFSET ?",
                        (r, n) -> s.row(r),
                        args.toArray());
        return Map.of("items", items, "total", total, "page", page, "pageSize", 20);
    }

    @GetMapping("/{id}")
    Object detail(HttpServletRequest req, @PathVariable String id) {
        return detail(accounts.auth(req), id);
    }

    Map<String, Object> detail(User user, String id) {
        Item item = accessible(user, id);
        var history =
                s.db.queryForList(
                        "SELECT a.id,a.action,a.created_at,COALESCE(u.name,a.actor_id) AS"
                            + " actor_name FROM ac_audit a LEFT JOIN ac_user u ON u.id=a.actor_id"
                            + " AND u.tenant=a.tenant WHERE a.tenant=? AND a.target_id=? ORDER BY"
                            + " a.created_at,a.id",
                        user.tenant(),
                        id);
        boolean releaseBlocked = item.status().equals("REQUESTED") && s.db.queryForObject(
                "SELECT COUNT(*) FROM ac_user WHERE tenant=? AND id=? AND role='ENGINEER' AND status='ACTIVE' AND supplier=?",
                Long.class,user.tenant(),text(item.data(),"incomingEngineerId"),item.supplier()) == 0;
        String discrepancy = "";
        if (Set.of("REQUESTED","WAIT_RECEIPT").contains(item.status())) {
            try { checkParts(user,item,true); }
            catch (ResponseStatusException | IllegalArgumentException ex) {
                discrepancy = "备件交接清单与原单或退返记录不一致，请调度和仓库核对后再交接。";
            }
        }
        return Map.of("item", item, "history", history, "releaseBlocked",releaseBlocked, "partsBlocker",discrepancy,
                "handlerDisabled", EngineerContinuity.needsFollowUp(s,user,item));
    }

    @PostMapping
    @Transactional(isolation = Isolation.READ_COMMITTED)
    Object create(HttpServletRequest req, @RequestBody Map<String, Object> body) {
        return accounts.write(
                req, u -> mutate(u, req.getHeader("Idempotency-Key"), null, "CREATE", body));
    }

    @PostMapping("/{id}/{action}")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    Object act(
            HttpServletRequest req,
            @PathVariable String id,
            @PathVariable String action,
            @RequestBody Map<String, Object> body) {
        return accounts.write(
                req, u -> mutate(u, req.getHeader("Idempotency-Key"), id, action, body));
    }

    /** 所有状态和费用/库存关联检查处于同一写事务，重放不重复转移。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Object mutate(
            User user, String key, String id, String action, Map<String, Object> body) {
        read(user);
        check(key != null && key.matches("[a-zA-Z0-9_-]{16,80}"), "缺少有效重复提交标识");
        check(s.json(body).length() <= 20000, "交接说明过长");
        s.lock();
        String digest = hash("handover/" + id + "/" + action + "/" + s.json(body));
        var previous =
                s.db.queryForList(
                        "SELECT request_hash,response_json FROM ac_receipt WHERE actor_id=? AND"
                                + " request_key=?",
                        user.id(),
                        key);
        if (!previous.isEmpty()) {
            check(previous.getFirst().get("request_hash").equals(digest), "提交标识已用于其他请求");
            return s.map(previous.getFirst().get("response_json").toString());
        }
        Item result =
                id == null ? request(user, body) : change(user, accessible(user, id), action, body);
        s.db.update(
                "INSERT INTO ac_receipt VALUES (?,?,?,?,?)",
                key,
                user.id(),
                digest,
                s.json(result),
                System.currentTimeMillis());
        return result;
    }

    Item request(User user, Map<String, Object> body) {
        allow(user.is("ADMIN", "DISPATCHER"));
        Item order = s.find(user, required(body, "orderId", 36));
        check(order.kind().equals("orders"), "必须关联工单");
        Business.state(order, "ACCEPTED", "IN_PROGRESS", "WAITING_PARTS");
        guard(order);
        version(order, body);
        String to = required(body, "engineerId", 36);
        check(!order.owner().isBlank() && !to.equals(order.owner()), "请选择不同的接收工程师");
        String fromName = engineer(user, order.owner(), order.supplier()),
                toName = engineer(user, to, order.supplier());
        Appointments.checkSlot(s, user, order.id(), to, order.data());
        var parts = parts(user, order, true);
        var lines = new ArrayList<Map<String, Object>>();
        for (Item part : parts) {
            check(part.owner().equals(order.owner()), "备件责任人与原工程师不一致，交接未创建");
            var balance = OrderPartsClearance.checkedBalance(part);
            var line = new LinkedHashMap<String, Object>();
            line.put("id", part.id());
            line.put("title", part.title());
            line.put("version", part.version());
            line.put("status", part.status());
            line.put("sku",text(part.data(),"sku"));
            line.put("requested",balance.requested());
            line.put("shipped",balance.shipped());
            line.put("used",balance.used());
            line.put("returned",balance.returned());
            line.put("restocked",balance.restocked());
            line.put("writtenOff",balance.writtenOff());
            line.put("handoverQuantity",balance.held());
            line.put("pendingInspection",balance.pendingInspection());
            lines.add(line);
        }
        var data = new LinkedHashMap<String, Object>();
        data.put("orderId", order.id());
        data.put("orderTitle", order.title());
        data.put("orderStatus", order.status());
        data.put("outgoingEngineerId", order.owner());
        data.put("outgoingEngineerName", fromName);
        data.put("incomingEngineerId", to);
        data.put("incomingEngineerName", toName);
        data.put("requestedBy", user.id());
        data.put("requestedByName", user.name());
        data.put("reason", required(body, "reason", 1000));
        data.put("progress", required(body, "progress", 4000));
        data.put("parts", lines);
        data.put("lastReason", text(data, "reason"));
        data.put("settlementNotice", "交接后工单负责人及后续个人结费对象为接收工程师；本系统不自动拆分多人费用，请双方核对结费安排后确认。");
        Item handover =
                s.insert(
                        user,
                        "handovers",
                        order.title() + " / 工单交接",
                        "REQUESTED",
                        order.owner(),
                        order.supplier(),
                        data);
        var orderData = new LinkedHashMap<>(order.data());
        orderData.put("pendingHandoverId", handover.id());
        s.save(user, order, order.status(), order.owner(), orderData, "HANDOVER_REQUEST_orders");
        return handover;
    }

    Item change(User user, Item item, String action, Map<String, Object> body) {
        version(item, body);
        check(OPEN.contains(item.status()), "交接已结束，不能再次办理");
        Item order = s.find(s.internal(user), text(item.data(), "orderId"));
        check(
                item.id().equals(text(order.data(), "pendingHandoverId"))
                        && order.owner().equals(item.owner()),
                "工单交接占用不一致");
        Business.state(order, "ACCEPTED", "IN_PROGRESS", "WAITING_PARTS");
        String reason = required(body, "reason", 1000), status;
        var data = new LinkedHashMap<>(item.data());
        boolean sender = user.is("ENGINEER") && user.id().equals(item.owner());
        boolean receiver =
                user.is("ENGINEER") && user.id().equals(text(data, "incomingEngineerId"));
        switch (action) {
            case "RELEASE" -> {
                allow(sender);
                Business.state(item, "REQUESTED");
                engineer(user,text(data,"incomingEngineerId"),order.supplier());
                acknowledge(body);
                checkParts(user, item, true);
                status = "WAIT_RECEIPT";
                data.put("releasedBy", user.id());
                data.put("releasedAt", System.currentTimeMillis());
            }
            case "ACCEPT" -> {
                allow(receiver);
                Business.state(item, "WAIT_RECEIPT");
                acknowledge(body);
                engineer(user, user.id(), order.supplier());
                Appointments.checkSlot(s, user, order.id(), user.id(), order.data());
                var parts = checkParts(user, item, true);
                for (Item part : parts)
                    s.save(user, part, part.status(), user.id(), part.data(), "HANDOVER_parts");
                var orderData = new LinkedHashMap<>(order.data());
                orderData.remove("pendingHandoverId");
                orderData.put("lastHandoverId", item.id());
                orderData.put("previousEngineerId", order.owner());
                // 服务状态与累计数量不回退；履约责任转移不创建新的合同占用或费用。
                s.save(
                        user,
                        order,
                        order.status(),
                        user.id(),
                        orderData,
                        "HANDOVER_COMPLETE_orders");
                status = "COMPLETE";
                data.put("receivedBy", user.id());
                data.put("receivedAt", System.currentTimeMillis());
            }
            case "DECLINE" -> {
                allow(sender);
                Business.state(item, "REQUESTED");
                status = "REJECTED";
            }
            case "CANCEL" -> {
                allow(user.is("ADMIN", "DISPATCHER"));
                Business.state(item, "REQUESTED");
                status = "CANCELLED";
            }
            case "DISPUTE" -> {
                allow(receiver);
                Business.state(item, "WAIT_RECEIPT");
                acknowledge(body);
                status = "DISPUTED";
                data.put("disputedBy", user.id());
                data.put("disputedAt", System.currentTimeMillis());
            }
            case "RECALL" -> {
                allow(sender);
                Business.state(item, "DISPUTED");
                acknowledge(body);
                checkParts(user, item, false);
                status = "CANCELLED";
                data.put("recalledBy", user.id());
                data.put("recalledAt", System.currentTimeMillis());
            }
            default -> throw new IllegalArgumentException("不支持的交接操作");
        }
        if (Set.of("CANCELLED", "REJECTED").contains(status)) {
            var orderData = new LinkedHashMap<>(order.data());
            orderData.remove("pendingHandoverId");
            s.save(user, order, order.status(), order.owner(), orderData, "HANDOVER_END_orders");
        }
        data.put("lastReason", reason);
        data.put("lastActor", user.name());
        return s.save(user, item, status, item.owner(), data, "HANDOVER_" + action);
    }

    /** 冻结期间仍再次核对全部版本与数量；异常记录不能绕过交接直接过账。 */
    List<Item> checkParts(User user, Item handover, boolean checkLedger) {
        var order = s.find(s.internal(user), text(handover.data(), "orderId"));
        var parts = parts(user, order, checkLedger);
        check(handover.data().get("parts") instanceof List<?>, "交接清单缺失，请核对原申请");
        List<?> snapshot = (List<?>) handover.data().get("parts");
        check(parts.size() == snapshot.size(), "备件清单已变化，不能完成交接");
        var expected = new HashMap<String, Map<?, ?>>();
        for (Object value : snapshot) {
            check(value instanceof Map<?,?> entry && entry.get("id") instanceof String, "交接清单缺少备件单号");
            var row = (Map<?, ?>) value;
            expected.put(row.get("id").toString(), row);
        }
        for (Item part : parts) {
            var row = expected.get(part.id());
            check(
                    row != null
                            && row.get("version") instanceof Number version && version.longValue() == part.version()
                            && part.owner().equals(handover.owner()),
                    "备件版本或责任人已变化，不能完成交接");
            if (checkLedger) {
                var b=OrderPartsClearance.checkedBalance(part);
                check(Map.of("requested",b.requested(),"shipped",b.shipped(),"used",b.used(),
                            "returned",b.returned(),"restocked",b.restocked(),"writtenOff",b.writtenOff(),
                            "handoverQuantity",b.held()).entrySet().stream()
                        .allMatch(e -> row.get(e.getKey()) instanceof Number n && n.toString().equals(e.getValue().toString())),
                        "清单数量与原备件单不符，请核对后再交接");
            }
        }
        return parts;
    }

    String engineer(User user, String id, String supplier) {
        var rows =
                s.db.queryForList(
                        "SELECT name FROM ac_user WHERE tenant=? AND id=? AND role='ENGINEER' AND"
                                + " status='ACTIVE' AND supplier=?",
                        user.tenant(),
                        id,
                        supplier);
        check(rows.size() == 1, "双方均须为同一服务商已开通的工程师");
        return rows.getFirst().get("name").toString();
    }

    static boolean custodyMatches(Item order, Item part) {
        return "REJECTED".equals(part.status())
                || (part.owner().equals(order.owner()) && part.supplier().equals(order.supplier()));
    }

    List<Item> parts(User user, Item order, boolean checkLedger) {
        var all = s.referencing(s.internal(user),"parts","orderId",order.id());
        if (checkLedger) {
            var clearance = OrderPartsClearance.inspect(s,user,order.id(),all,p -> {});
            check(clearance.anomalies()==0, "备件状态、数量或退返批次待核对，不能移交责任");
            check(all.stream().allMatch(p -> custodyMatches(order,p)), "备件责任人或服务商与工单不一致，不能移交责任");
        }
        var rows = all.stream().filter(p -> !"REJECTED".equals(p.status())).toList();
        check(rows.size() <= 100, "单次交接最多100条备件申请，请先核对工单拆分，不会截断交接清单");
        return rows;
    }

    static void version(Item item, Map<String, Object> body) {
        if (Business.integer(body, "version", 0, Long.MAX_VALUE) != item.version())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "交接或工单已变化，请刷新");
    }

    static void acknowledge(Map<String, Object> body) {
        check(Boolean.TRUE.equals(body.get("acknowledged")), "须核对全部备件及工作进度后明确确认");
    }
}
