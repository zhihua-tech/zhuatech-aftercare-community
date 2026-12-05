package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** 来源按签发身份精确比较，并容纳接口已准许的中文批次。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
public class V16__Integration_envelopes extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        var connection = context.getConnection();
        String product = connection.getMetaData().getDatabaseProductName();
        if ("H2".equals(product)) return;
        if (!"MySQL".equals(product)) throw new IllegalStateException("仅支持本项目交付的 H2 / MySQL 8");
        String source = "MODIFY COLUMN source VARCHAR(80) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL";
        try (var ddl = connection.createStatement()) {
            ddl.execute("ALTER TABLE ac_integration_job " + source + ", MODIFY COLUMN payload MEDIUMTEXT NOT NULL");
            ddl.execute("ALTER TABLE ac_external " + source);
        }
    }
}
