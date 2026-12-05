package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.*;

/**
 * 仅回填渠道派生索引；不重命名、不删除历史重复渠道或业务单据。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
public class V12__Channel_code_lookup extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        var connection = context.getConnection();
        var mapper = new ObjectMapper();
        try (var statement = connection.createStatement();
                var rows =
                        statement.executeQuery(
                                "SELECT id,tenant,body FROM ac_record WHERE kind='channels'");
                var delete =
                        connection.prepareStatement(
                                "DELETE FROM ac_reference WHERE tenant=? AND source_id=? AND"
                                    + " field_name IN ('code','channelCodeKey')");
                var insert =
                        connection.prepareStatement("INSERT INTO ac_reference VALUES(?,?,?,?)")) {
            while (rows.next()) {
                Map<?, ?> body = mapper.readValue(rows.getString("body"), Map.class);
                Object raw = body.get("code");
                if (!(raw instanceof String value)
                        || value.isBlank()
                        || value.strip().length() > 80)
                    throw new IllegalStateException("历史渠道编码格式异常，请先核查渠道档案；迁移不会改写原单据");
                String code = value.strip();
                String key =
                        HexFormat.of()
                                .formatHex(
                                        MessageDigest.getInstance("SHA-256")
                                                .digest(
                                                        Normalizer.normalize(
                                                                        code, Normalizer.Form.NFKC)
                                                                .toUpperCase(Locale.ROOT)
                                                                .getBytes(StandardCharsets.UTF_8)));
                delete.setString(1, rows.getString("tenant"));
                delete.setString(2, rows.getString("id"));
                delete.executeUpdate();
                for (var entry : Map.of("code", code, "channelCodeKey", key).entrySet()) {
                    insert.setString(1, rows.getString("tenant"));
                    insert.setString(2, rows.getString("id"));
                    insert.setString(3, entry.getKey());
                    insert.setString(4, entry.getValue());
                    insert.executeUpdate();
                }
            }
        }
    }
}
