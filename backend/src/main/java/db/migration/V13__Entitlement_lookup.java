package db.migration;

import cn.zhuatech.aftercare.EntitlementLookup;
import java.util.Map;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import tools.jackson.databind.ObjectMapper;

/** 只生成查询投影，不修改历史合同、服务档案、凭证或工单。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
public class V13__Entitlement_lookup extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        var db = context.getConnection();
        try (var ddl = db.createStatement()) {
            ddl.execute("CREATE TABLE ac_coverage_lookup (tenant VARCHAR(120) NOT NULL, record_id VARCHAR(36) NOT NULL,"
                    + " self_sold SMALLINT NOT NULL, start_day BIGINT, end_day BIGINT, max_services BIGINT,"
                    + " negative_proof SMALLINT NOT NULL, PRIMARY KEY(tenant,record_id))");
        }
        var mapper = new ObjectMapper();
        try (var read = db.prepareStatement("SELECT id,tenant,kind,body FROM ac_record WHERE id>? AND kind IN "
                    + "('assets','contracts','assetEvidence') ORDER BY id LIMIT 500");
                var write = db.prepareStatement(EntitlementLookup.INSERT)) {
            String cursor = "";
            while (true) {
                read.setString(1, cursor);
                int count = 0;
                try (var rows = read.executeQuery()) {
                    while (rows.next()) {
                        cursor = rows.getString("id");
                        Object[] values = EntitlementLookup.values(rows.getString("tenant"), cursor, rows.getString("kind"),
                                mapper.readValue(rows.getString("body"), Map.class));
                        for (int i=0; i<values.length; i++) write.setObject(i+1, values[i]);
                        write.addBatch();
                        count++;
                    }
                }
                if (count == 0) break;
                write.executeBatch();
                write.clearBatch();
            }
        }
    }
}
