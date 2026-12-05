package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import java.util.List;

/**
 * 归属标识与 Java 详情鉴权使用相同的精确匹配；保留标题检索及外部单号原有语义。
 * 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 */
public class V15__Exact_business_scope extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        var connection = context.getConnection();
        String driver = connection.getMetaData().getDatabaseProductName();
        if ("H2".equals(driver)) return; // 交付配置下 VARCHAR 已区分大小写和重音。
        if (!"MySQL".equals(driver)) throw new IllegalStateException("归属迁移仅支持标准配置 H2 或 MySQL 8");
        // 均为历次迁移定义的 NOT NULL 无默认值列；每张表合并一次 DDL，不转换表数据内容。
        try (var ddl = connection.createStatement()) {
            for (String table : List.of("ac_record","ac_user","ac_audit","ac_attachment","ac_reference",
                    "ac_projection","ac_schedule","ac_integration_job","ac_payment_callback","ac_payment_check",
                    "ac_wechat_identity","ac_wechat_oauth","ac_coverage_lookup","ac_part_return_lot")) {
                int length = List.of("ac_reference","ac_coverage_lookup").contains(table) ? 120 : 36;
                String scope = " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL";
                String fields = "MODIFY COLUMN tenant VARCHAR(" + length + ")" + scope;
                if (table.equals("ac_record") || table.equals("ac_user")) {
                    fields += ", MODIFY COLUMN supplier VARCHAR(120)" + scope;
                }
                ddl.execute("ALTER TABLE " + table + " " + fields);
            }
        }
    }
}
