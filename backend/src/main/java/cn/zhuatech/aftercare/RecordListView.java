package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import java.util.*;

/**
 * 列表摘要仅投影实际展示字段，完整数据仍由原权限详情接口提供。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
final class RecordListView {
    private RecordListView() {}

    static Map<String, Object> compact(Map<String, Object> result) {
        var response = new LinkedHashMap<>(result);
        var rows = (List<?>) result.get("items");
        response.put("items", rows.stream().map(row -> summary((Item) row)).toList());
        response.put("summary", true);
        return response;
    }

    static Item summary(Item item) {
        var fields = new LinkedHashMap<String, Object>();
        if ("contracts".equals(item.kind())) {
            for (String field : List.of("startDate","endDate")) {
                String date=text(item.data(),field);
                if(date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) fields.put(field,date);
            }
        }
        for (String name : List.of("problem", "reason", "description")) {
            if (item.data().get(name) instanceof String value) {
                int count = value.codePointCount(0, value.length());
                fields.put(
                        name,
                        count > 240
                                ? value.substring(0, value.offsetByCodePoints(0, 240)) + "…"
                                : value);
            }
        }
        // 原始数值不转换为浮点或格式化字符串，保持金额精度及零库存。
        Object amount = item.data().get("amount");
        if (amount instanceof Number || amount instanceof String) fields.put("amount",amount);
        if ("stock".equals(item.kind())) {
            var balance=StockReservations.balance(item);
            fields.put("available",balance.onHand());
            fields.put("reserved",balance.reserved());
            fields.put("allocatable",balance.allocatable());
        }
        return new Item(
                item.id(),
                item.kind(),
                item.title(),
                item.status(),
                item.owner(),
                item.supplier(),
                item.version(),
                item.createdAt(),
                item.updatedAt(),
                fields);
    }
}
