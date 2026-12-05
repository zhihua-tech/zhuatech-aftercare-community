package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Business.*;
import static cn.zhuatech.aftercare.Store.*;

import java.math.*;
import java.util.*;

/**
 * 按单非标费用明细及凭证，金额由服务端复算后进入原有独立审核和归集流程。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
final class FeeExpenses {
    private FeeExpenses() {}

    static final Set<String> CATEGORIES = Set.of("TRANSPORT", "LODGING", "MATERIAL", "OTHER");

    static Item change(Store s, User user, Item fee, Map<String, Object> input) {
        allow(user.is("ADMIN", "FINANCE"));
        check(Set.of("version", "reason", "lines").containsAll(input.keySet()), "费用请求包含不支持的字段");
        state(fee, "DRAFT");
        check(text(fee.data(), "allocationId").isBlank(), "费用已被归集，不能修改明细");
        String reason = required(input, "reason", 1000);
        check(input.get("lines") instanceof List<?>, "费用明细必须是数组");
        List<?> supplied = (List<?>) input.get("lines");
        check(supplied.size() <= 30, "每单最多30条非标费用明细");
        List<Map<String, Object>> lines = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        for (int i = 0; i < supplied.size(); i++) {
            check(supplied.get(i) instanceof Map<?, ?>, "第" + (i + 1) + "条明细格式错误");
            var line = s.map(s.json(supplied.get(i)));
            check(
                    Set.of(
                                    "category",
                                    "description",
                                    "quantity",
                                    "unitPrice",
                                    "attachmentIds",
                                    "evidenceNote")
                            .containsAll(line.keySet()),
                    "费用明细包含不支持的字段");
            String category = required(line, "category", 30),
                    description = required(line, "description", 200);
            check(CATEGORIES.contains(category), "费用类别无效");
            BigDecimal quantity = amount(line, "quantity"), price = amount(line, "unitPrice");
            check(
                    quantity.signum() > 0 && quantity.compareTo(new BigDecimal("1000000")) <= 0,
                    "数量须大于0且不超过1000000");
            BigDecimal value = quantity.multiply(price).setScale(2, RoundingMode.HALF_UP);
            check(
                    value.signum() > 0 && value.compareTo(new BigDecimal("100000000")) <= 0,
                    "每条费用须大于0且不超过100000000元");
            check(line.get("attachmentIds") instanceof List<?>, "请选择凭证附件或明确填写无凭证说明");
            List<?> ids = (List<?>) line.get("attachmentIds");
            check(ids.size() <= 3, "每条费用最多3份凭证");
            var unique = new HashSet<String>();
            var evidence = new ArrayList<Map<String, Object>>();
            for (Object raw : ids) {
                check(
                        raw instanceof String
                                && raw.toString().matches("[a-zA-Z0-9_-]{1,36}")
                                && unique.add(raw.toString()),
                        "附件编号无效或重复");
                var files =
                        s.db.queryForList(
                                "SELECT id,name,size_bytes FROM ac_attachment WHERE tenant=? AND"
                                        + " record_id=? AND id=?",
                                user.tenant(),
                                fee.id(),
                                raw);
                check(!files.isEmpty(), "费用凭证必须是本结费单的附件");
                evidence.add(files.getFirst());
            }
            String note = text(line, "evidenceNote");
            check(
                    note.length() <= 500 && (!ids.isEmpty() || !note.isBlank()),
                    "没有凭证附件时必须填写说明，最多500字");
            lines.add(
                    Map.of(
                            "lineNo",
                            i + 1,
                            "category",
                            category,
                            "description",
                            description,
                            "quantity",
                            quantity,
                            "unitPrice",
                            price,
                            "amount",
                            value,
                            "attachments",
                            evidence,
                            "evidenceNote",
                            note));
            total = total.add(value);
            check(total.compareTo(new BigDecimal("100000000")) <= 0, "非标费用合计超出范围");
        }
        var data = new LinkedHashMap<>(fee.data());
        check(data.get("formulaSnapshot") instanceof Map<?, ?>, "缺少原结费公式快照，不能改写费用");
        var rule = s.map(s.json(data.get("formulaSnapshot")));
        var calculation =
                FormulaVersions.calculate(
                        rule,
                        Map.of(
                                "hours",
                                amount(data, "hours"),
                                "distance",
                                amount(data, "distance"),
                                "extra",
                                total));
        check(((BigDecimal) calculation.get("amount")).signum() > 0, "结费总额须大于0");
        data.put("expenseLines", lines);
        data.put("extra", total);
        data.put("extraReason", reason);
        data.put("calculation", calculation);
        data.put("amount", calculation.get("amount"));
        data.remove("resolution");
        data.put("createdBy", user.id());
        data.put("expenseEditedBy", user.id());
        data.put("expenseEditedAt", System.currentTimeMillis());
        data.put("lastReason", reason);
        return s.save(user, fee, fee.status(), fee.owner(), data, "EDIT_EXPENSE_LINES_fees");
    }

    static String describe(Object value) {
        if (!(value instanceof List<?> lines)) return "";
        List<String> rows = new ArrayList<>();
        for (Object entry : lines) {
            if (entry instanceof Map<?, ?> row)
                rows.add(
                        row.get("lineNo")
                                + ". "
                                + row.get("description")
                                + "（"
                                + row.get("quantity")
                                + " × "
                                + row.get("unitPrice")
                                + " = "
                                + row.get("amount")
                                + " 元）");
        }
        return String.join("；", rows);
    }
}
