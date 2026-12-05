package db.migration;

import cn.zhuatech.aftercare.RecordReferences;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

import tools.jackson.databind.ObjectMapper;

import java.util.Map;

/** 保留旧单据并回填可查询关联。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
public class V3__Business_references extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        var db = context.getConnection();
        try (var statement = db.createStatement()) {
            statement.execute(
                    "CREATE TABLE ac_reference (tenant VARCHAR(120) NOT NULL, source_id VARCHAR(36)"
                        + " NOT NULL, field_name VARCHAR(40) NOT NULL, target_value VARCHAR(200)"
                        + " NOT NULL, PRIMARY KEY (source_id,field_name,target_value))");
            statement.execute(
                    "CREATE INDEX ix_reference_target ON ac_reference"
                        + " (tenant,field_name,target_value)");
        }
        var mapper = new ObjectMapper();
        try (var read = db.createStatement();
                var rows = read.executeQuery("SELECT id,tenant,body FROM ac_record");
                var insert = db.prepareStatement("INSERT INTO ac_reference VALUES (?,?,?,?)")) {
            while (rows.next()) {
                var values =
                        RecordReferences.values(
                                mapper.readValue(rows.getString("body"), Map.class));
                for (var entry : values.entrySet())
                    for (String target : entry.getValue()) {
                        insert.setString(1, rows.getString("tenant"));
                        insert.setString(2, rows.getString("id"));
                        insert.setString(3, entry.getKey());
                        insert.setString(4, target);
                        insert.executeUpdate();
                    }
            }
        }
    }
}
