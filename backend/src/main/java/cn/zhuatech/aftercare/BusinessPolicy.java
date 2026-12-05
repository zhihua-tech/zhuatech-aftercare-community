package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import java.math.BigDecimal;
import java.util.*;

/** 非敏感业务规则及订单快照。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
public final class BusinessPolicy {
    private BusinessPolicy() {}

    static Map<String, Object> defaults() {
        return Map.of(
                "registrationEnabled",
                true,
                "appointmentRequired",
                false,
                "reportAttachmentRequired",
                false,
                "withdrawalMinimum",
                "0.01",
                "withdrawalMaximum",
                "100000000.00");
    }

    static List<Item> active(Store s, String tenant) {
        return s.db.query(
                "SELECT * FROM ac_record WHERE tenant=? AND kind='policies' AND status='ACTIVE'",
                (r, n) -> s.row(r),
                tenant);
    }

    static Map<String, Object> current(Store s, String tenant) {
        var rows = active(s, tenant);
        check(rows.size() <= 1, "业务配置存在多个生效版本，请联系管理员");
        var data = new LinkedHashMap<String, Object>();
        var source = rows.isEmpty() ? defaults() : rows.getFirst().data();
        defaults().keySet().forEach(key -> data.put(key, source.get(key)));
        data.put("policyId", rows.isEmpty() ? "DEFAULT" : rows.getFirst().id());
        return data;
    }

    static Map<String, Object> validate(Map<String, Object> input) {
        check(input.keySet().equals(defaults().keySet()), "配置字段不完整或包含不支持的字段");
        var result = new LinkedHashMap<String, Object>();
        for (String key :
                List.of("registrationEnabled", "appointmentRequired", "reportAttachmentRequired")) {
            check(input.get(key) instanceof Boolean, "配置必须是开关值: " + key);
            result.put(key, input.get(key));
        }
        var min = Business.amount(input, "withdrawalMinimum");
        var max = Business.amount(input, "withdrawalMaximum");
        check(min.signum() > 0 && max.compareTo(min) >= 0, "提现下限须大于0，上限不得小于下限");
        result.put("withdrawalMinimum", min.toPlainString());
        result.put("withdrawalMaximum", max.toPlainString());
        return result;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> orderPolicy(Item order) {
        Object snapshot = order.data().get("businessPolicy");
        return snapshot instanceof Map<?, ?> ? (Map<String, Object>) snapshot : defaults();
    }

    static void checkWithdrawal(Map<String, Object> policy, BigDecimal amount) {
        check(
                amount.compareTo(new BigDecimal(text(policy, "withdrawalMinimum"))) >= 0
                        && amount.compareTo(new BigDecimal(text(policy, "withdrawalMaximum"))) <= 0,
                "提现金额须在业务配置的 "
                        + text(policy, "withdrawalMinimum")
                        + "—"
                        + text(policy, "withdrawalMaximum")
                        + " 元范围内；不替代支付渠道限额");
    }
}
