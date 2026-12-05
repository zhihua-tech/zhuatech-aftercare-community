package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/** 权限内关联单据分页，不把所有下游JSON加载到内存。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@RestController
public class RelatedRecords {
    private final Store s;
    private final Accounts accounts;
    private final Business business;

    public RelatedRecords(Store s, Accounts accounts, Business business) {
        this.s = s;
        this.accounts = accounts;
        this.business = business;
    }

    @GetMapping("/api/entities/{kind}/{id}/related")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> related(
            HttpServletRequest req,
            @PathVariable String kind,
            @PathVariable String id,
            @RequestParam(defaultValue = "1") int page) {
        User user = accounts.auth(req);
        business.read(user, kind);
        return page(s, business, user, business.related(user, id, kind), page, 20);
    }

    static Map<String, String> children(String kind) {
        return switch (kind) {
            case "projects" -> Map.of("contracts", "projectId");
            case "contracts" -> Map.of("assets", "contractId", "orders", "contractId");
            case "assets" -> Map.of("orders", "assetId");
            case "orders" -> Map.of("parts", "orderId", "fees", "orderId");
            case "stock" -> Map.of("parts", "stockId");
            case "formulas" -> Map.of("orders", "formulaId", "fees", "formulaId");
            case "fees" -> Map.of("bills", "feeIds", "withdrawals", "feeIds");
            case "channels" -> Map.of("orders", "channelId");
            default -> Map.of();
        };
    }

    /** Only business foreign keys are navigable; codes, user IDs and family IDs are not documents. */
    private static Map<String, String> parents(String kind, Item source) {
        return switch (kind) {
            case "contracts" -> Map.of("projectId", "projects");
            case "assets" -> Map.of("contractId", "contracts");
            case "orders" -> Map.of("assetId","assets", "contractId","contracts", "channelId","channels", "formulaId","formulas");
            case "parts" -> Map.of("orderId","orders", "stockId","stock");
            case "formulas" -> Map.of("supersedesFormulaId","formulas", "supersededByFormulaId","formulas");
            case "fees" -> Map.of("orderId","orders", "formulaId","formulas", "lastCorrectedBillId","bills",
                    "allocationId", "PERSON".equals(text(source.data(),"payeeType")) ? "withdrawals" : "bills");
            case "withdrawals", "bills" -> Map.of("feeIds","fees");
            default -> Map.of();
        };
    }

    /** Inner query must apply fee-level permissions before following the second link. */
    private static String sourceFees(Store s, User user, String field, String value, List<Object> args) {
        args.addAll(List.of(user.tenant(), user.tenant(), field, value));
        return "SELECT id FROM ac_record WHERE tenant=? AND kind='fees' AND id IN"
                + " (SELECT source_id FROM ac_reference WHERE tenant=? AND field_name=? AND target_value=?)"
                + s.scope(user, "fees", args);
    }

    static Map<String, Object> page(
            Store s, Business business, User user, Item source, int page, int size) {
        check(page >= 1 && page <= 100000 && size >= 1 && size <= 100, "关联单据页码无效");
        List<Object> args = new ArrayList<>(List.of(user.tenant()));
        List<String> candidates = new ArrayList<>();
        var refs = RecordReferences.values(source.data());
        for (var parent : parents(source.kind(), source).entrySet()) {
            var ids = refs.getOrDefault(parent.getKey(), Set.of());
            if (ids.isEmpty() || !business.readable(user, parent.getValue())) continue;
            candidates.add("(kind=? AND id IN (" + String.join(",", Collections.nCopies(ids.size(), "?")) + "))");
            args.add(parent.getValue());
            args.addAll(ids);
        }
        for (var child : children(source.kind()).entrySet()) {
            if (!business.readable(user, child.getKey())) continue;
            candidates.add(
                    "(kind=? AND id IN (SELECT source_id FROM ac_reference WHERE tenant=? AND"
                        + " field_name=? AND target_value=?))");
            args.addAll(List.of(child.getKey(), user.tenant(), child.getValue(), source.id()));
            if (child.getKey().equals("fees")) {
                args.add(user.tenant());
                candidates.add("(kind IN ('bills','withdrawals') AND id IN (SELECT target_value"
                        + " FROM ac_reference WHERE tenant=? AND field_name='allocationId' AND source_id IN ("
                        + sourceFees(s,user,child.getValue(),source.id(),args) + ")))");
                // Document lines survive release, correction and a subsequent re-allocation.
                args.add(user.tenant());
                candidates.add("(kind IN ('bills','withdrawals') AND id IN (SELECT source_id"
                        + " FROM ac_reference WHERE tenant=? AND field_name='feeIds' AND target_value IN ("
                        + sourceFees(s,user,child.getValue(),source.id(),args) + ")))");
            }
        }
        if (Set.of("bills","withdrawals").contains(source.kind()) && business.readable(user,"fees")
                && business.readable(user,"orders")) {
            args.addAll(List.of(user.tenant(), user.tenant(), user.tenant(), source.id()));
            String scope = s.scope(user,"fees",args);
            candidates.add("(kind='orders' AND id IN (SELECT target_value FROM ac_reference WHERE tenant=?"
                    + " AND field_name='orderId' AND source_id IN (SELECT id FROM ac_record WHERE tenant=?"
                    + " AND kind='fees' AND id IN (SELECT target_value FROM ac_reference WHERE tenant=?"
                    + " AND source_id=? AND field_name='feeIds')" + scope + ")))");
        }
        if (candidates.isEmpty())
            return Map.of("items", List.of(), "total", 0L, "page", page, "pageSize", size);
        List<String> visible = new ArrayList<>();
        for (String kind : Business.KINDS)
            if (business.readable(user, kind)) {
                args.add(kind);
                visible.add("(kind=?" + s.scope(user, kind, args) + ")");
            }
        String where =
                " WHERE tenant=? AND ("
                        + String.join(" OR ", candidates)
                        + ") AND ("
                        + String.join(" OR ", visible)
                        + ")";
        long total =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record" + where, Long.class, args.toArray());
        args.add(size);
        args.add((page - 1) * size);
        var items =
                s.db.queryForList(
                        "SELECT id,kind,title,status FROM ac_record"
                                + where
                                + " ORDER BY created_at,id LIMIT ? OFFSET ?",
                        args.toArray());
        return Map.of("items", items, "total", total, "page", page, "pageSize", size);
    }
}
