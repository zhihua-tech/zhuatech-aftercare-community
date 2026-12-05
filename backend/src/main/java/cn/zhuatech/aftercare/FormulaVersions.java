package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Business.*;
import static cn.zhuatech.aftercare.Store.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * 结费公式版本与可复算的明细。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
final class FormulaVersions {
    private FormulaVersions() {}

    static final Set<String> ACTIONS =
            Set.of("UPDATE_DRAFT", "REVISE", "CANCEL_DRAFT", "ACTIVATE", "DISABLE");

    static Map<String, Object> values(Map<String, Object> body) {
        var values = new LinkedHashMap<String, Object>();
        for (String field : List.of("base", "hourRate", "kmRate"))
            values.put(field, amount(body, field));
        values.put("description", required(body, "description", 1000));
        return values;
    }

    static Map<String, Object> initial(User user, Map<String, Object> body) {
        var data = new LinkedHashMap<>(values(body));
        data.put("formulaFamilyId", UUID.randomUUID().toString());
        data.put("ruleVersion", 1);
        data.put("createdBy", user.id());
        data.put("lastEditedBy", user.id());
        return data;
    }

    static String family(Item item) {
        String family = text(item.data(), "formulaFamilyId");
        return family.isBlank() ? item.id() : family;
    }

    static long number(Item item) {
        return item.data().containsKey("ruleVersion")
                ? integer(item.data(), "ruleVersion", 1, 100000)
                : 1;
    }

    static List<Item> family(Store s, User user, Item item) {
        String family = family(item);
        var rows =
                s.db.query(
                        "SELECT * FROM ac_record WHERE tenant=? AND kind='formulas' AND (id=? OR id"
                            + " IN (SELECT source_id FROM ac_reference WHERE tenant=? AND"
                            + " field_name='formulaFamilyId' AND target_value=?)) LIMIT 1001",
                        (r, n) -> s.row(r),
                        user.tenant(),
                        family,
                        user.tenant(),
                        family);
        check(rows.size() <= 1000, "公式系列超过1000个版本，请联系管理员核实历史数据，不截断版本链");
        return rows;
    }

    static Item latestPublished(List<Item> items) {
        return items.stream()
                .filter(i -> Set.of("ACTIVE", "DISABLED", "SUPERSEDED").contains(i.status()))
                .max(Comparator.comparingLong(FormulaVersions::number))
                .orElse(null);
    }

    /** 在 Business 的写事务与同一锁内执行，启用与旧版替换不可分离。 */
    static Item change(Store s, User user, Item item, String action, Map<String, Object> body) {
        allow(user.is("ADMIN", "FINANCE"));
        String reason = required(body, "reason", 1000);
        var data = new LinkedHashMap<>(item.data());
        data.put("lastReason", reason);
        switch (action) {
            case "UPDATE_DRAFT" -> {
                state(item, "DRAFT");
                data.putAll(values(body));
                data.put("lastEditedBy", user.id());
                data.put("lastEditedAt", System.currentTimeMillis());
                return s.save(
                        user, item, item.status(), item.owner(), data, "UPDATE_DRAFT_formulas");
            }
            case "REVISE" -> {
                state(item, "ACTIVE", "DISABLED");
                var versions = family(s, user, item);
                check(versions.size() < 1000, "同一规则最多1000个版本，请整理规则系列后再创建");
                check(
                        versions.stream().noneMatch(i -> i.status().equals("DRAFT")),
                        "此公式已有待处理草稿，请先修改或撤销该草稿");
                Item latest = latestPublished(versions);
                check(latest != null && latest.id().equals(item.id()), "请从最新已发布版本创建修订，不能从旧版分叉");
                var next = initial(user, body);
                next.put("formulaFamilyId", family(item));
                next.put(
                        "ruleVersion",
                        versions.stream().mapToLong(FormulaVersions::number).max().orElse(1) + 1);
                next.put("supersedesFormulaId", item.id());
                next.put("lastReason", reason);
                return s.insert(user, "formulas", item.title(), "DRAFT", "", "", next);
            }
            case "CANCEL_DRAFT" -> {
                state(item, "DRAFT");
                data.put("cancelledBy", user.id());
                return s.save(user, item, "CANCELLED", item.owner(), data, "CANCEL_DRAFT_formulas");
            }
            case "ACTIVATE" -> {
                state(item, "DRAFT");
                allow(
                        !user.id().equals(text(data, "createdBy"))
                                && !user.id().equals(text(data, "lastEditedBy")));
                values(data);
                var versions = family(s, user, item);
                String predecessor = text(data, "supersedesFormulaId");
                if (!predecessor.isBlank()) {
                    Item latest = latestPublished(versions);
                    check(latest != null && latest.id().equals(predecessor), "原版本已发生变化，请重新核对修订链");
                }
                for (Item previous : versions) {
                    if (previous.id().equals(item.id()) || !previous.status().equals("ACTIVE"))
                        continue;
                    check(previous.id().equals(predecessor), "此系列已存在其他生效公式，不能覆盖");
                    var old = new LinkedHashMap<>(previous.data());
                    old.put("supersededByFormulaId", item.id());
                    old.put("supersededAt", System.currentTimeMillis());
                    old.put("lastReason", reason);
                    s.save(
                            user,
                            previous,
                            "SUPERSEDED",
                            previous.owner(),
                            old,
                            "SUPERSEDE_formulas");
                }
                data.put("activatedBy", user.id());
                data.put("activatedAt", System.currentTimeMillis());
                return s.save(user, item, "ACTIVE", item.owner(), data, "ACTIVATE_formulas");
            }
            case "DISABLE" -> {
                state(item, "ACTIVE", "SUPERSEDED");
                data.put("disabledBy", user.id());
                data.put("disabledAt", System.currentTimeMillis());
                return s.save(user, item, "DISABLED", item.owner(), data, "DISABLE_formulas");
            }
            default -> throw new IllegalArgumentException("公式操作无效");
        }
    }

    /** 金额使用十进制；只对合计按人民币分四舍五入，不执行任意公式表达式。 */
    static Map<String, Object> calculate(Map<String, Object> rule, Map<String, Object> input) {
        BigDecimal base = amount(rule, "base"),
                hours = amount(input, "hours"),
                distance = amount(input, "distance"),
                extra = amount(input, "extra");
        BigDecimal labor = amount(rule, "hourRate").multiply(hours),
                travel = amount(rule, "kmRate").multiply(distance);
        BigDecimal total = base.add(labor).add(travel).add(extra).setScale(2, RoundingMode.HALF_UP);
        check(total.compareTo(new BigDecimal("100000000")) <= 0, "结费金额超出范围");
        return Map.of(
                "base",
                base,
                "hours",
                hours,
                "distance",
                distance,
                "labor",
                labor,
                "travel",
                travel,
                "extra",
                extra,
                "amount",
                total,
                "currency",
                "CNY",
                "rounding",
                "合计四舍五入至分");
    }

    static void usableForOrder(Item rule, Item order) {
        String configured = text(order.data(), "formulaId");
        check(configured.isBlank() || rule.id().equals(configured), "必须使用工单已配置的结费公式版本");
        check(
                rule.status().equals("ACTIVE")
                        || rule.status().equals("SUPERSEDED")
                                && rule.id().equals(text(order.data(), "formulaId")),
                "公式未生效或已停用，请由财务重新确认工单结费配置");
    }
}
