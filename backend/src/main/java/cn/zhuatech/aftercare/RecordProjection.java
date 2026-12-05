package cn.zhuatech.aftercare;

import java.math.BigDecimal;
import java.util.Map;

/** 待办及金额聚合的事务内投影。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
public final class RecordProjection {
    private RecordProjection() {}

    public static Object[] values(String tenant, String id, Map<?, ?> data) {
        return new Object[] {
            tenant,
            id,
            monetaryValue(data.get("amount")),
            text(data, "createdBy"),
            text(data, "payeeType"),
            text(data, "allocationId"),
            number(data, "requested").subtract(number(data, "shipped")).longValueExact(),
            number(data, "returned")
                    .subtract(number(data, "restocked"))
                    .subtract(number(data, "writtenOff"))
                    .longValueExact(),
            number(data, "shipped")
                    .subtract(number(data, "used"))
                    .subtract(number(data, "returned"))
                    .longValueExact()
        };
    }

    /** 原始单笔金额不能交给 DECIMAL 列暗中取整。异常报表值为空，不改变原始单据。 */
    public static BigDecimal monetaryValue(Object value) {
        if (!(value instanceof Number || value instanceof String)) return null;
        String text=value.toString().strip();
        if(text.length()>30 || !text.matches("[0-9]+(?:\\.[0-9]{1,2})?"))return null;
        BigDecimal amount=new BigDecimal(text);
        return amount.compareTo(new BigDecimal("100000000"))<=0?amount.setScale(2):null;
    }

    private static BigDecimal number(Map<?, ?> data, String key) {
        return new BigDecimal(data.get(key) == null ? "0" : data.get(key).toString());
    }

    private static String text(Map<?, ?> data, String key) {
        return data.get(key) == null ? "" : data.get(key).toString();
    }
}
