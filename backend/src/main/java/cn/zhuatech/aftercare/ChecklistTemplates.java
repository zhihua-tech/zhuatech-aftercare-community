package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

import java.text.Normalizer;
import java.util.*;

/**
 * 履约检查模板独立审核及版本应用；修改模板不追溯历史工单。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
@RestController
@RequestMapping("/api/checklist-templates")
public class ChecklistTemplates {
    static final String KIND = "checklistTemplates";
    static final Set<String> STATES =
            Set.of("DRAFT", "PENDING", "ACTIVE", "SUPERSEDED", "REJECTED", "CANCELLED", "DISABLED");
    final Store s;
    final Accounts accounts;
    final ServiceChecklist checklist;

    public ChecklistTemplates(Store s, Accounts accounts, ServiceChecklist checklist) {
        this.s = s;
        this.accounts = accounts;
        this.checklist = checklist;
    }

    static String titleKey(String title) {
        return Normalizer.normalize(title, Normalizer.Form.NFKC)
                .replaceAll("\\s+", " ")
                .strip()
                .toUpperCase(Locale.ROOT);
    }

    Item find(User user, String id) {
        Item item = s.find(user, id);
        check(item.kind().equals(KIND), "检查模板不存在");
        return item;
    }

    List<String> actions(User user, Item item) {
        if (!user.is("ADMIN")) return List.of();
        var out = new ArrayList<String>();
        if (item.owner().equals(user.id()) && Set.of("DRAFT", "REJECTED").contains(item.status())) {
            out.add("EDIT");
            out.add("CANCEL");
            if (item.status().equals("DRAFT")) out.add("SUBMIT");
        }
        if (item.status().equals("PENDING") && !item.owner().equals(user.id())) {
            out.add("APPROVE");
            out.add("REJECT");
        }
        if (item.status().equals("PENDING") && item.owner().equals(user.id())) out.add("CANCEL");
        if (item.status().equals("ACTIVE")) out.add("DISABLE");
        if (Set.of("ACTIVE", "DISABLED").contains(item.status())) out.add("REVISE");
        return out;
    }

    @GetMapping
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object list(
            HttpServletRequest request,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "") String status,
            @RequestParam(defaultValue = "") String q) {
        User user = accounts.auth(request);
        allow(user.is("ADMIN", "DISPATCHER"));
        check(page > 0 && page <= 100000 && q.length() <= 120, "查询参数无效");
        check(status.isBlank() || STATES.contains(status), "模板状态无效");
        if (!user.is("ADMIN")) status = "ACTIVE";
        String where = "tenant=? AND kind=?";
        var args = new ArrayList<Object>(List.of(user.tenant(), KIND));
        if (!status.isBlank()) {
            where += " AND status=?";
            args.add(status);
        }
        if (!q.isBlank()) {
            where +=
                    " AND (LOWER(title) LIKE ? ESCAPE '!' OR id IN (SELECT source_id FROM"
                            + " ac_reference WHERE tenant=? AND field_name='code' AND"
                            + " LOWER(target_value) LIKE ? ESCAPE '!'))";
            String pattern =
                    "%"
                            + q.strip()
                                    .toLowerCase(Locale.ROOT)
                                    .replace("!", "!!")
                                    .replace("%", "!%")
                                    .replace("_", "!_")
                            + "%";
            args.add(pattern);
            args.add(user.tenant());
            args.add(pattern);
        }
        long total =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record WHERE " + where,
                        Long.class,
                        args.toArray());
        args.add((page - 1) * 20);
        var items =
                s.db.query(
                        "SELECT * FROM ac_record WHERE "
                                + where
                                + " ORDER BY created_at DESC,id DESC LIMIT 20 OFFSET ?",
                        (r, n) -> s.row(r),
                        args.toArray());
        return Map.of(
                "items",
                items.stream().map(x -> Map.of("item", x, "actions", actions(user, x))).toList(),
                "total",
                total,
                "page",
                page);
    }

    @GetMapping("/{id}")
    public Object detail(HttpServletRequest request, @PathVariable String id) {
        User user = accounts.auth(request);
        allow(user.is("ADMIN", "DISPATCHER"));
        Item item = find(user, id);
        allow(user.is("ADMIN") || item.status().equals("ACTIVE"));
        return Map.of("item", item, "actions", actions(user, item));
    }

    List<Map<String, Object>> rows(Object supplied) {
        check(supplied instanceof List<?>, "模板检查项须为列表");
        var input = (List<?>) supplied;
        check(!input.isEmpty() && input.size() <= 20, "每份模板须包含1至20条检查项");
        var result = new ArrayList<Map<String, Object>>();
        var names = new HashSet<String>();
        for (Object raw : input) {
            check(raw instanceof Map<?, ?>, "检查项格式无效");
            var row = s.map(s.json(raw));
            ServiceChecklist.fields(
                    row, Set.of("title", "instruction", "required", "evidenceRequired"));
            String title = required(row, "title", 160),
                    instruction = required(row, "instruction", 2000);
            check(names.add(titleKey(title)), "模板内检查项名称不可重复");
            check(
                    row.get("required") instanceof Boolean
                            && row.get("evidenceRequired") instanceof Boolean,
                    "须明确填写必做及证据要求");
            result.add(
                    Map.of(
                            "title",
                            title,
                            "instruction",
                            instruction,
                            "required",
                            row.get("required"),
                            "evidenceRequired",
                            row.get("evidenceRequired")));
        }
        return result;
    }

    @PostMapping
    public Object create(
            HttpServletRequest request,
            @RequestHeader("Idempotency-Key") String key,
            @RequestBody Map<String, Object> input) {
        return accounts.write(request, user -> change(user, key, null, "CREATE", input));
    }

    @PostMapping("/{id}/{action}")
    public Object act(
            HttpServletRequest request,
            @PathVariable String id,
            @PathVariable String action,
            @RequestHeader("Idempotency-Key") String key,
            @RequestBody Map<String, Object> input) {
        return accounts.write(request, user -> change(user, key, id, action, input));
    }

    Object change(User user, String key, String id, String action, Map<String, Object> input) {
        allow(user.is("ADMIN"));
        ServiceChecklist.validateKey(key);
        check(s.json(input).length() <= 60000, "模板请求过大");
        String digest = hash("checklist-template/" + id + "/" + action + "/" + s.json(input));
        Object prior = checklist.prior(user, key, digest);
        if (prior != null) return prior;
        String reason = required(input, "reason", 1000);
        Item result;
        if (action.equals("CREATE")) {
            ServiceChecklist.fields(
                    input,
                    Set.of(
                            "code",
                            "title",
                            "description",
                            "rows",
                            "sourceId",
                            "sourceVersion",
                            "reason"));
            String code = required(input, "code", 40).toUpperCase(Locale.ROOT);
            check(code.matches("[A-Z0-9][A-Z0-9_-]{1,39}"), "模板编码须为2至40位字母、数字、下划线或连字符");
            var data = new LinkedHashMap<String, Object>();
            String sourceId = text(input, "sourceId");
            if (sourceId.isBlank()) {
                check(s.referencing(user, KIND, "code", code).isEmpty(), "模板编码已存在，请修订原模板");
                check(
                        Business.integer(input, "sourceVersion", 0, Long.MAX_VALUE) == 0,
                        "新建模板来源版本应为0");
                data.put("templateFamilyId", UUID.randomUUID().toString());
                data.put("revisionNumber", 1);
            } else {
                Item source = find(user, sourceId);
                ServiceChecklist.version(source, input, "sourceVersion");
                check(Set.of("ACTIVE", "DISABLED").contains(source.status()), "仅可修订当前生效或已停用版本");
                check(code.equals(text(source.data(), "code")), "修订不能修改模板编码");
                var family =
                        s.referencing(
                                user,
                                KIND,
                                "templateFamilyId",
                                text(source.data(), "templateFamilyId"));
                check(
                        family.stream()
                                .noneMatch(
                                        x ->
                                                Set.of("DRAFT", "PENDING", "REJECTED")
                                                        .contains(x.status())),
                        "该模板已有待处理修订，请先完成或撤销");
                check(
                        family.stream()
                                .noneMatch(
                                        x ->
                                                Business.integer(
                                                                        x.data(),
                                                                        "revisionNumber",
                                                                        1,
                                                                        100000)
                                                                > Business.integer(
                                                                        source.data(),
                                                                        "revisionNumber",
                                                                        1,
                                                                        100000)
                                                        && !x.status().equals("CANCELLED")),
                        "请基于最新模板版本修订");
                data.put("templateFamilyId", text(source.data(), "templateFamilyId"));
                data.put(
                        "revisionNumber",
                        family.stream()
                                        .mapToLong(
                                                x ->
                                                        Business.integer(
                                                                x.data(),
                                                                "revisionNumber",
                                                                1,
                                                                100000))
                                        .max()
                                        .orElse(0)
                                + 1);
                data.put("sourceId", source.id());
                data.put("sourceVersion", source.version());
            }
            data.put("code", code);
            data.put("description", required(input, "description", 2000));
            data.put("rows", rows(input.get("rows")));
            data.put("lastReason", reason);
            data.put("createdByName", user.name());
            result =
                    s.insert(
                            user,
                            KIND,
                            required(input, "title", 160),
                            "DRAFT",
                            user.id(),
                            "",
                            data);
        } else {
            Item current = find(user, id);
            ServiceChecklist.version(current, input, "version");
            allow(actions(user, current).contains(action));
            var data = new LinkedHashMap<>(current.data());
            data.put("lastReason", reason);
            String status;
            String title = current.title();
            if (action.equals("EDIT")) {
                ServiceChecklist.fields(
                        input, Set.of("version", "title", "description", "rows", "reason"));
                title = required(input, "title", 160);
                data.put("description", required(input, "description", 2000));
                data.put("rows", rows(input.get("rows")));
                status = "DRAFT";
            } else {
                ServiceChecklist.fields(input, Set.of("version", "reason"));
                status =
                        switch (action) {
                            case "SUBMIT" -> "PENDING";
                            case "REJECT" -> "REJECTED";
                            case "CANCEL" -> "CANCELLED";
                            case "DISABLE" -> "DISABLED";
                            case "APPROVE" -> "ACTIVE";
                            default -> throw new IllegalArgumentException("模板操作无效");
                        };
                if (action.equals("APPROVE")) {
                    String sourceId = text(data, "sourceId");
                    if (!sourceId.isBlank()) {
                        Item source = find(user, sourceId);
                        ServiceChecklist.version(source, data, "sourceVersion");
                        check(
                                Set.of("ACTIVE", "DISABLED").contains(source.status()),
                                "原模板已变化，请撤销后重新修订");
                        var old = new LinkedHashMap<>(source.data());
                        old.put("replacedBy", current.id());
                        old.put("lastReason", reason);
                        s.save(
                                user,
                                source,
                                "SUPERSEDED",
                                source.owner(),
                                old,
                                "CHECKLIST_TEMPLATE_SUPERSEDED");
                    }
                    data.put("approvedByName", user.name());
                    data.put("approvedAt", System.currentTimeMillis());
                }
            }
            result =
                    s.saveNamed(
                            user,
                            current,
                            title,
                            status,
                            current.owner(),
                            data,
                            "CHECKLIST_TEMPLATE_" + action);
        }
        return receipt(user, key, digest, Map.of("item", result, "actions", actions(user, result)));
    }

    Object receipt(User user, String key, String digest, Object response) {
        s.db.update(
                "INSERT INTO ac_receipt VALUES(?,?,?,?,?)",
                key,
                user.id(),
                digest,
                s.json(response),
                System.currentTimeMillis());
        return response;
    }

    @PostMapping("/{id}/apply-to-order/{orderId}")
    public Object apply(
            HttpServletRequest request,
            @PathVariable String id,
            @PathVariable String orderId,
            @RequestHeader("Idempotency-Key") String key,
            @RequestBody Map<String, Object> input) {
        return accounts.write(
                request,
                user -> {
                    allow(user.is("ADMIN", "DISPATCHER"));
                    ServiceChecklist.validateKey(key);
                    ServiceChecklist.fields(input, Set.of("version", "orderVersion", "reason"));
                    Item template = find(user, id), order = checklist.order(user, orderId);
                    String digest =
                            hash(
                                    "checklist-template-apply/"
                                            + id
                                            + "/"
                                            + orderId
                                            + "/"
                                            + s.json(input));
                    Object prior = checklist.prior(user, key, digest);
                    if (prior != null) return prior;
                    check(template.status().equals("ACTIVE"), "仅可应用已生效模板");
                    ServiceChecklist.version(template, input, "version");
                    ServiceChecklist.version(order, input, "orderVersion");
                    check(
                            ServiceChecklist.open(order)
                                    && Set.of("NEW", "ASSIGNED", "ACCEPTED")
                                            .contains(order.status()),
                            "模板须在开工前应用，交接冻结期间不能应用");
                    String reason = required(input, "reason", 1000);
                    var existing = ServiceChecklist.tasks(s, user, order);
                    var rows = rows(template.data().get("rows"));
                    check(existing.size() + rows.size() <= 50, "应用后检查项超过每单50条上限（含取消记录）");
                    check(
                            existing.stream()
                                    .noneMatch(
                                            x ->
                                                    text(x.data(), "templateFamilyId")
                                                            .equals(
                                                                    text(
                                                                            template.data(),
                                                                            "templateFamilyId"))),
                            "此工单已应用该模板系列，不能重复应用或覆盖历史版本");
                    var names = new HashSet<String>();
                    existing.stream()
                            .filter(x -> !x.status().equals("CANCELLED"))
                            .forEach(x -> names.add(text(x.data(), "titleKey")));
                    for (var row : rows)
                        check(names.add(titleKey(text(row, "title"))), "模板含工单已有的同名检查项，未添加任何检查项");
                    for (var row : rows) {
                        var data = new LinkedHashMap<>(row);
                        data.remove("title");
                        data.put("orderId", order.id());
                        data.put("titleKey", titleKey(text(row, "title")));
                        data.put("lastReason", reason);
                        data.put("createdByName", user.name());
                        data.put("templateId", template.id());
                        data.put("templateFamilyId", text(template.data(), "templateFamilyId"));
                        data.put("templateCode", text(template.data(), "code"));
                        data.put("templateTitle", template.title());
                        data.put("templateRevision", template.data().get("revisionNumber"));
                        s.insert(
                                user,
                                "servicetasks",
                                text(row, "title"),
                                "TODO",
                                user.id(),
                                order.supplier(),
                                data);
                    }
                    var data = new LinkedHashMap<>(order.data());
                    data.put("checklistUpdatedAt", System.currentTimeMillis());
                    data.put("checklistLastReason", reason);
                    data.put("checklistLastTask", template.title() + "（" + rows.size() + "项）");
                    Item updated =
                            s.save(
                                    user,
                                    order,
                                    order.status(),
                                    order.owner(),
                                    data,
                                    "CHECKLIST_TEMPLATE_APPLIED");
                    return receipt(
                            user,
                            key,
                            digest,
                            Map.of("appliedCount", rows.size(), "orderVersion", updated.version()));
                });
    }
}
