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
 * 批量派单采用单事务，任何一条校验失败均不改变其余工单。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
@RestController
@RequestMapping("/api/orders")
public class BatchDispatch {
    private final Store s;
    private final Accounts accounts;
    private final Business business;

    public BatchDispatch(Store s, Accounts accounts, Business business) {
        this.s = s;
        this.accounts = accounts;
        this.business = business;
    }

    /** 退回后仍是同一张待派工单，不新建工单；仅调度与管理员看到退回原因。 */
    @GetMapping("/dispatch-queue")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> queue(HttpServletRequest request,@RequestParam(defaultValue="") String q,
            @RequestParam(defaultValue="ALL") String view,@RequestParam(defaultValue="1") int page) {
        User u=accounts.auth(request);
        allow(u.is("ADMIN","DISPATCHER"));
        check(Set.of("ALL","RETURNED").contains(view) && page>=1 && page<=100000,"派单队列参数无效");
        var search=new RecordSearch(s,u,"orders",q,"NEW");
        String where=search.where;
        if(view.equals("RETURNED")) where+=" AND EXISTS (SELECT 1 FROM ac_audit a WHERE a.tenant=ac_record.tenant"
                +" AND a.target_id=ac_record.id AND a.action='DECLINE_orders')";
        long total=s.db.queryForObject("SELECT COUNT(*) FROM ac_record"+where,Long.class,search.args.toArray());
        var args=new ArrayList<>(search.args);args.add((page-1)*20);
        var rows=s.db.query("SELECT * FROM ac_record"+where+" ORDER BY updated_at DESC,id LIMIT 20 OFFSET ?",
                (r,n)->{
                    Item order=s.row(r);
                    var fields=Business.copy(order.data(),"priority","appointmentStart","appointmentEnd","lastDeclineReason",
                            "lastDeclinedAt","declineCount");
                    Object problem=RecordListView.summary(order).data().get("problem");
                    if(problem!=null) fields.put("problem",problem);
                    return Map.of("id",order.id(),"title",order.title(),"supplier",order.supplier(),"version",order.version(),"data",fields);
                },args.toArray());
        return Map.of("items",rows,"total",total,"page",page,"pageSize",20);
    }

    /** 在锁后读取最新版本与预约，避免 MySQL 一致性快照绕过并发冲突检查。 */
    @PostMapping("/batch-assign")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Object assign(
            HttpServletRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody Map<String, Object> body) {
        User user = accounts.auth(request);
        allow(user.is("ADMIN", "DISPATCHER"));
        check(key != null && key.matches("[a-zA-Z0-9_-]{16,80}"), "缺少有效的重复提交保护标识");
        check(s.json(body).length() <= 20000, "请求内容过大");
        check(body.keySet().equals(Set.of("reason", "assignments")), "批量派单参数无效");
        String reason = required(body, "reason", 1000);
        check(body.get("assignments") instanceof List<?>, "请选择待派单工单");
        List<?> rows = (List<?>) body.get("assignments");
        check(!rows.isEmpty() && rows.size() <= 50, "每批须包含1至50条工单");
        List<Map<String, Object>> assignments = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (Object row : rows) {
            check(row instanceof Map<?, ?>, "派单明细格式无效");
            Map<?, ?> raw = (Map<?, ?>) row;
            check(raw.keySet().equals(Set.of("orderId", "engineerId", "version")), "派单明细字段无效");
            Map<String, Object> entry = new LinkedHashMap<>();
            raw.forEach((k, v) -> entry.put(k.toString(), v));
            check(ids.add(required(entry, "orderId", 36)), "同一工单不能重复选择");
            required(entry, "engineerId", 36);
            Business.integer(entry, "version", 0, Long.MAX_VALUE);
            assignments.add(entry);
        }
        s.lock();
        user = accounts.auth(request);
        allow(user.is("ADMIN", "DISPATCHER"));
        String digest = hash("orders/batch-assign/" + s.json(body));
        var old =
                s.db.queryForList(
                        "SELECT * FROM ac_receipt WHERE actor_id=? AND request_key=?",
                        user.id(),
                        key);
        if (!old.isEmpty()) {
            check(digest.equals(old.getFirst().get("request_hash")), "提交标识已用于其他请求");
            return s.map(old.getFirst().get("response_json").toString());
        }
        List<Map<String, Object>> results = new ArrayList<>();
        String batchSupplier=null;
        for (int index = 0; index < assignments.size(); index++) {
            Map<String, Object> row = assignments.get(index);
            Item order = business.related(user, text(row, "orderId"), "orders");
            if(batchSupplier==null) batchSupplier=order.supplier();
            check(!batchSupplier.isBlank() && batchSupplier.equals(order.supplier()),
                    "第"+(index+1)+"条工单服务商不一致或未登记，请按服务商分批派单");
            if (order.version() != Business.integer(row, "version", 0, Long.MAX_VALUE))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "第" + (index + 1) + "条工单已变化，整批未提交，请刷新");
            Item assigned;
            try {
                assigned =
                        business.act(
                                user,
                                order,
                                "ASSIGN",
                                Map.of("reason", reason, "engineerId", text(row, "engineerId")));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException(
                        "第" + (index + 1) + "条工单：" + ex.getMessage() + "；整批未提交");
            } catch (ResponseStatusException ex) {
                if (ex.getStatusCode().equals(HttpStatus.BAD_REQUEST))
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "第" + (index + 1) + "条工单：" + ex.getReason() + "；整批未提交");
                throw ex;
            }
            results.add(
                    Map.of(
                            "id",
                            assigned.id(),
                            "title",
                            assigned.title(),
                            "version",
                            assigned.version(),
                            "status",
                            assigned.status(),
                            "engineerId",
                            assigned.owner()));
        }
        Map<String, Object> result = Map.of("items", results, "count", results.size());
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
