package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** 单据历史分页，仅暴露当前业务数据权限内的操作摘要。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@RestController
public class RecordHistory {
    private final Store s;
    private final Accounts accounts;
    private final Business business;

    public RecordHistory(Store s, Accounts accounts, Business business) {
        this.s = s;
        this.accounts = accounts;
        this.business = business;
    }

    private void authorize(User user, String kind, String id) {
        if (kind.equals(ChecklistTemplates.KIND)) {
            allow(user.is("ADMIN"));
            check(s.find(user, id).kind().equals(kind), "模板历史不存在");
        } else {
            business.read(user, kind);
            business.related(user, id, kind);
        }
    }

    /** 不返回完整审计前后值，避免借单据历史读取隐藏的资金或账号字段。 */
    @GetMapping("/api/entities/{kind}/{id}/history")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> list(
            HttpServletRequest req,
            @PathVariable String kind,
            @PathVariable String id,
            @RequestParam(defaultValue = "1") int page) {
        User user = accounts.auth(req);
        authorize(user, kind, id);
        check(page >= 1 && page <= 100000, "历史记录页码无效");
        long total =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE tenant=? AND target_id=?",
                        Long.class,
                        user.tenant(),
                        id);
        var items =
                s.db.queryForList(
                        "SELECT a.id,a.action,a.created_at,a.actor_id,COALESCE(u.name,a.actor_id)"
                            + " AS actor_name FROM ac_audit a LEFT JOIN ac_user u ON"
                            + " u.id=a.actor_id AND u.tenant=a.tenant WHERE a.tenant=? AND"
                            + " a.target_id=? ORDER BY a.created_at DESC,a.id DESC LIMIT 20 OFFSET"
                            + " ?",
                        user.tenant(),
                        id,
                        (page - 1) * 20);
        return Map.of("items", items, "total", total, "page", page, "pageSize", 20);
    }

    /** 按需读取单条办理说明，不把完整业务快照、收款标识或附件内容返回给操作历史。 */
    @GetMapping("/api/entities/{kind}/{id}/history/{historyId}")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> detail(
            HttpServletRequest req,
            @PathVariable String kind,
            @PathVariable String id,
            @PathVariable String historyId) {
        User user = accounts.auth(req);
        authorize(user, kind, id);
        check(historyId.matches("[a-zA-Z0-9_-]{1,36}"), "操作记录编号无效");
        var rows =
                s.db.queryForList(
                        "SELECT"
                            + " a.action,a.created_at,a.before_json,a.after_json,COALESCE(u.name,a.actor_id)"
                            + " actor_name FROM ac_audit a LEFT JOIN ac_user u ON u.id=a.actor_id"
                            + " AND u.tenant=a.tenant WHERE a.tenant=? AND a.target_id=? AND"
                            + " a.id=?",
                        user.tenant(),
                        id,
                        historyId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "操作记录不存在");
        var row = rows.getFirst();
        Map<String, Object> before = s.map(row.get("before_json").toString()),
                after = s.map(row.get("after_json").toString());
        String action = row.get("action").toString(), reason = "";
        String claimLine = "";
        if (after.get("data") instanceof Map<?, ?> raw) {
            var data = s.map(s.json(raw));
            if (kind.equals("bills") && (action.equals("DISPUTE_bills") || action.equals("RESOLVE_bills")
                    || action.equals("VOID_bills") && "DISPUTED".equals(text(before,"status"))))
                claimLine = text(data, "claimLine");
            // 只取该次人工业务操作写入的说明，内部占用/自动付款不能复用旧的lastReason。
            if (kind.equals(ChecklistTemplates.KIND)
                    && (action.equals("CREATE_" + kind)
                            || action.startsWith("CHECKLIST_TEMPLATE_")))
                reason = text(data, "lastReason");
            else if (action.equals("CREATE_" + kind)) reason = text(data, "reason");
            else if (action.startsWith("CHECKLIST_")) reason = text(data, "checklistLastReason");
            else if (!action.equals("HANDOVER_parts") && action.endsWith("_" + kind)) reason = text(data, "lastReason");
        }
        if (reason.length() > 1000) reason = reason.substring(0, 1000);
        var result = new LinkedHashMap<String,Object>(Map.of(
                "id",
                historyId,
                "action",
                action,
                "actor",
                row.get("actor_name"),
                "time",
                row.get("created_at"),
                "statusBefore",
                text(before, "status"),
                "statusAfter",
                text(after, "status"),
                "versionBefore",
                version(before),
                "versionAfter",
                version(after),
                "reason",
                reason));
        if ("整张账单".equals(claimLine) || claimLine.matches("第 [1-9][0-9]{0,2} 笔"))
            result.put("claimLine",claimLine);
        return result;
    }

    private static long version(Map<String, Object> record) {
        return record.get("version") instanceof Number number ? number.longValue() : -1;
    }
}
