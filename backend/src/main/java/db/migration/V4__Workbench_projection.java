package db.migration;

import cn.zhuatech.aftercare.RecordProjection;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

import tools.jackson.databind.ObjectMapper;

import java.util.Map;

/** 无损回填历史业务统计。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
public class V4__Workbench_projection extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        var db = context.getConnection();
        try (var statement = db.createStatement()) {
            statement.execute(
                    "CREATE TABLE ac_projection (tenant VARCHAR(36) NOT NULL,record_id VARCHAR(36)"
                        + " PRIMARY KEY,amount_value DECIMAL(20,2),created_by VARCHAR(36) NOT"
                        + " NULL,payee_type VARCHAR(20) NOT NULL,allocation_id VARCHAR(36) NOT"
                        + " NULL,ship_due BIGINT NOT NULL,inspect_due BIGINT NOT NULL,use_due"
                        + " BIGINT NOT NULL)");
            statement.execute(
                    "CREATE INDEX ix_projection_tenant ON ac_projection"
                        + " (tenant,payee_type,allocation_id)");
        }
        var mapper = new ObjectMapper();
        try (var read = db.createStatement();
                var rows = read.executeQuery("SELECT id,tenant,body FROM ac_record");
                var write =
                        db.prepareStatement(
                                "INSERT INTO ac_projection VALUES (?,?,?,?,?,?,?,?,?)")) {
            while (rows.next()) {
                var values =
                        RecordProjection.values(
                                rows.getString("tenant"),
                                rows.getString("id"),
                                mapper.readValue(rows.getString("body"), Map.class));
                for (int i = 0; i < values.length; i++) write.setObject(i + 1, values[i]);
                write.executeUpdate();
            }
        }
    }
}
