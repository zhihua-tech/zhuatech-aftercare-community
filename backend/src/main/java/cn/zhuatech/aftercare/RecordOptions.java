package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/** 服务端搜索关联单据，分页不会丢失早期数据。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@RestController
public class RecordOptions {
    final Store s;
    final Accounts accounts;
    final Business business;

    public RecordOptions(Store s, Accounts accounts, Business business) {
        this.s = s;
        this.accounts = accounts;
        this.business = business;
    }

    @GetMapping("/api/options/{kind}")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object options(
            HttpServletRequest req,
            @PathVariable String kind,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "") String purpose,
            @RequestParam(defaultValue = "") String recordId,
            @RequestParam(defaultValue = "") String firstFee,
            @RequestParam(defaultValue = "") String selected,
            @RequestParam(defaultValue = "") String orderIds) {
        User u = accounts.auth(req);
        check(page >= 1 && page <= 100000, "页码无效");
        check(
                q.length() <= 100
                        && recordId.length() <= 36
                        && firstFee.length() <= 36
                        && selected.length() <= 4000
                        && orderIds.length() <= 1850
                        && purpose.length() <= 30,
                "查询条件过长");
        List<String> ids =
                selected.isBlank()
                        ? List.of()
                        : Arrays.stream(selected.split(",")).distinct().toList();
        check(
                ids.size() <= 100 && ids.stream().allMatch(id -> id.matches("[a-zA-Z0-9_-]{1,36}")),
                "选中编号无效");
        List<Object> args = new ArrayList<>();
        if (!orderIds.isEmpty() || purpose.equals("batch"))
            check(kind.equals("engineers") && purpose.equals("batch") && recordId.isEmpty() && !orderIds.isEmpty(),
                    "批量工程师查询须提供本批工单编号");
        String from, filter, eligible, order;
        if (kind.equals("engineers")) {
            allow(u.is("ADMIN", "DISPATCHER"));
            from = "ac_user";
            filter = " WHERE tenant=? AND role='ENGINEER'";
            args.add(u.tenant());
            eligible = " AND status='ACTIVE'";
            order = "name,id";
            if (!recordId.isBlank() || !orderIds.isEmpty()) {
                var orderKeys=orderIds.isEmpty() ? List.of(recordId) : List.of(orderIds.split(",",-1));
                check(orderKeys.size()<=50 && new HashSet<>(orderKeys).size()==orderKeys.size()
                                && orderKeys.stream().allMatch(id->id.matches("[a-zA-Z0-9_-]{1,36}")),
                        "请选择1至50张不同工单");
                eligible += Appointments.candidateFilter(s,u,purpose,orderKeys,args);
            }
        } else {
            allow(
                    business.readable(u, kind)
                            || kind.equals("stock") && u.is("ENGINEER", "DISPATCHER"));
            check(
                    Set.of(
                                    "projects",
                                    "contracts",
                                    "assets",
                                    "orders",
                                    "stock",
                                    "formulas",
                                    "fees",
                                    "channels")
                            .contains(kind),
                    "不支持该关联类型");
            from = "ac_record";
            args.add(u.tenant());
            args.add(kind);
            filter = " WHERE tenant=? AND kind=?" + s.scope(u, kind, args);
            order = "created_at DESC,id";
            eligible = " AND status NOT IN ('DISABLED','REJECTED')";
            if (Set.of("projects", "contracts", "assets", "stock", "formulas", "channels")
                    .contains(kind)) eligible = " AND status='ACTIVE'";
            if (kind.equals("contracts") && purpose.equals("assets"))
                eligible += activeProject("ac_record");
            if (kind.equals("assets") && purpose.equals("orders")) {
                check(ids.size()<=1,"建单每次只能选择一个服务档案");
                eligible += EntitlementLookup.availableForOrder();
                args.add(java.time.LocalDate.now(SettlementReports.ZONE).toEpochDay());
            }
            if (kind.equals("orders") && purpose.equals("parts"))
                eligible = " AND status IN ('ACCEPTED','IN_PROGRESS','WAITING_PARTS')"
                        + " AND NOT EXISTS (SELECT 1 FROM ac_reference h WHERE h.tenant=ac_record.tenant"
                        + " AND h.source_id=ac_record.id AND h.field_name='pendingHandoverId')";
            if (kind.equals("orders") && purpose.equals("fees")) {
                allow(u.is("FINANCE", "ADMIN"));
                eligible = " AND status='CLOSED' AND NOT EXISTS (SELECT 1 FROM ac_reference l"
                        + " JOIN ac_record f ON f.tenant=l.tenant AND f.id=l.source_id"
                        + " WHERE l.tenant=ac_record.tenant AND l.target_value=ac_record.id"
                        + " AND l.field_name='orderId' AND f.kind='fees' AND f.status<>'REJECTED')";
            }
            if (kind.equals("formulas") && purpose.equals("fees") && !recordId.isBlank()) {
                allow(u.is("FINANCE", "ADMIN"));
                Item feeOrder = business.related(u, recordId, "orders");
                String configured = text(feeOrder.data(), "formulaId");
                if (!configured.isBlank()) {
                    eligible = " AND id=? AND status IN ('ACTIVE','SUPERSEDED')";
                    args.add(configured);
                }
            }
            if (kind.equals("fees") && Set.of("bills", "withdrawals").contains(purpose)) {
                eligible =
                        " AND status='CONFIRMED' AND EXISTS (SELECT 1 FROM ac_projection p WHERE"
                                + " p.record_id=ac_record.id AND p.tenant=ac_record.tenant AND"
                                + " p.allocation_id='' AND p.payee_type=?)";
                args.add(purpose.equals("bills") ? "SUPPLIER" : "PERSON");
                eligible += " AND "+FeeSource.eligible("ac_record");
                if (!firstFee.isBlank()) {
                    Item fee = business.related(u, firstFee, "fees");
                    eligible += " AND supplier=?";
                    args.add(fee.supplier());
                }
            }
        }
        String column = kind.equals("engineers") ? "name" : "title";
        String where = filter + eligible;
        // 先固定可选范围，再加搜索；选中项不受关键词影响，但仍受权限与业务状态限制。
        var selectedArgs = new ArrayList<>(args);
        List<Map<String, Object>> chosen = List.of();
        if (!ids.isEmpty()) {
            selectedArgs.addAll(ids);
            chosen =
                    query(
                            kind, purpose,
                            from,
                            where
                                    + " AND id IN ("
                                    + String.join(",", Collections.nCopies(ids.size(), "?"))
                                    + ")",
                            order,
                            selectedArgs);
            if(kind.equals("assets") && purpose.equals("orders") && !chosen.isEmpty()){
                var choice=chosen.getFirst();
                var assessment=business.entitlement(u,business.related(u,ids.getFirst(),"assets"),"");
                choice.put("orderAllowed",assessment.get("newServiceAllowed"));
                choice.put("serviceBlocks",assessment.get("serviceBlocks"));
            }
        }
        if (!q.isBlank()) {
            String value = RecordSearch.pattern(q);
            if (kind.equals("engineers")) {
                where +=
                        " AND (LOWER(name) LIKE ? ESCAPE '!' OR LOWER(username) LIKE ? ESCAPE '!')";
                args.addAll(List.of(value, value));
            } else {
                where +=
                        " AND (LOWER(title) LIKE ? ESCAPE '!' OR LOWER(id) LIKE ? ESCAPE '!' OR"
                            + " EXISTS (SELECT 1 FROM ac_reference r WHERE r.source_id=ac_record.id"
                            + " AND r.tenant=ac_record.tenant AND r.field_name IN"
                            + " ('serial','sku','code') AND LOWER(r.target_value) LIKE ? ESCAPE"
                            + " '!'))";
                args.addAll(List.of(value, value, value));
            }
        }
        long total =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM " + from + where, Long.class, args.toArray());
        args.add(50);
        args.add((page - 1) * 50);
        return Map.of(
                "items",
                query(kind, purpose, from, where, order + " LIMIT ? OFFSET ?", args),
                "selected",
                chosen,
                "total",
                total,
                "page",
                page,
                "pageSize",
                50);
    }

    /** 关联条件只拼入本类固定 SQL 别名；查询相同企业内的有效项目。 */
    static String activeProject(String contractAlias) {
        return " AND EXISTS (SELECT 1 FROM ac_reference cr JOIN ac_record p"
                + " ON p.id=cr.target_value AND p.tenant=cr.tenant WHERE cr.tenant="
                + contractAlias + ".tenant AND cr.source_id=" + contractAlias + ".id"
                + " AND cr.field_name='projectId' AND p.kind='projects' AND p.status='ACTIVE')";
    }

    List<Map<String, Object>> query(
            String kind, String purpose, String from, String where, String order, List<Object> args) {
        boolean feeOrders = kind.equals("orders") && purpose.equals("fees");
        String cols =
                kind.equals("engineers")
                        ? "id,name,supplier,status"
                        : "id,title,supplier,status" + (kind.equals("channels") || feeOrders ? ",body" : "");
        return s.db.query(
                "SELECT " + cols + " FROM " + from + where + " ORDER BY " + order,
                (r, n) -> {
                    var row = new LinkedHashMap<String,Object>(Map.of(
                                "value",
                                r.getString("id"),
                                "label",
                                r.getString(kind.equals("engineers") ? "name" : "title")
                                        + (kind.equals("channels")
                                                ? " · " + text(s.map(r.getString("body")), "code")
                                                : ""),
                                "status",
                                r.getString("status"),
                                "supplier",
                                r.getString("supplier")));
                    if (feeOrders) {
                        var data = s.map(r.getString("body"));
                        row.put("formulaId", text(data, "formulaId"));
                        row.put("payeeType", text(data, "payeeType"));
                    }
                    return row;
                },
                args.toArray());
    }
}
