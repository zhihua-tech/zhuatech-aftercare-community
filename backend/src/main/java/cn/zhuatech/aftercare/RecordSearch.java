package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import java.util.*;

/** 列表与导出共用过滤条件，避免展示和导出范围不同。知华科技 https://www.zhuatech.cn/ */
final class RecordSearch {
    final List<Object> args;
    final String where;

    RecordSearch(Store s, User user, String kind, String query, String status) {
        check(query.length() <= 120 && status.length() <= 30, "筛选内容过长");
        args = new ArrayList<>(List.of(user.tenant(), kind));
        String sql = " WHERE tenant=? AND kind=?" + s.scope(user, kind, args);
        if (!query.isBlank()) {
            sql +=
                    " AND (LOWER(title) LIKE ? ESCAPE '!' OR LOWER(id) LIKE ? ESCAPE '!' OR"
                        + " LOWER(supplier) LIKE ? ESCAPE '!' OR EXISTS (SELECT 1 FROM ac_reference"
                        + " r WHERE r.source_id=ac_record.id AND r.tenant=ac_record.tenant AND"
                        + " r.field_name IN ('serial','sku','code') AND LOWER(r.target_value) LIKE ?"
                        + " ESCAPE '!')";
            String value = pattern(query);
            args.addAll(List.of(value, value, value, value));
            if(kind.equals("orders")){
                sql+=" OR EXISTS (SELECT 1 FROM ac_reference asset JOIN ac_record device ON device.id=asset.target_value"
                    +" AND device.tenant=asset.tenant AND device.kind='assets' JOIN ac_reference serial ON serial.source_id=device.id"
                    +" AND serial.tenant=device.tenant AND serial.field_name='serial' WHERE asset.tenant=ac_record.tenant"
                    +" AND asset.source_id=ac_record.id AND asset.field_name='assetId' AND LOWER(serial.target_value) LIKE ? ESCAPE '!')";
                args.add(value);
            }
            if (Set.of("projects", "contracts", "orders").contains(kind)) {
                sql += " OR EXISTS (SELECT 1 FROM ac_external e WHERE e.record_id=ac_record.id"
                        + " AND (LOWER(e.external_id) LIKE ? ESCAPE '!' OR LOWER(e.source) LIKE ? ESCAPE '!'))";
                args.addAll(List.of(value, value));
            }
            sql += ")";
        }
        if (!status.isBlank()) {
            sql += " AND status=?";
            args.add(status);
        }
        where = sql;
    }

    static String pattern(String query) {
        return "%"
                + query.toLowerCase(Locale.ROOT)
                        .replace("!", "!!")
                        .replace("%", "!%")
                        .replace("_", "!_")
                + "%";
    }
}
