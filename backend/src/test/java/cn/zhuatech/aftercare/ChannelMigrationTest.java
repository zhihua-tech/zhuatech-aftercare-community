package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

import java.sql.DriverManager;

/** 历史重复渠道保留原档案和关联，只回填派生索引。知华科技 https://www.zhuatech.cn/ */
class ChannelMigrationTest {
    @Test
    void v11UpgradeKeepsDuplicateHistoryAndBackfillsNormalizedLookup() throws Exception {
        String url =
                "jdbc:h2:mem:channel-migration;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        Flyway.configure().dataSource(url, "sa", "").target("11").load().migrate();
        try (var c = DriverManager.getConnection(url, "sa", "");
                var insert =
                        c.prepareStatement("INSERT INTO ac_record VALUES(?,?,?,?,?,?,?,?,?,?,?)")) {
            for (String id : new String[] {"old-a", "old-b"}) {
                insert.setString(1, id);
                insert.setString(2, "default");
                insert.setString(3, "channels");
                insert.setString(4, "历史重复渠道");
                insert.setString(5, id.equals("old-a") ? "ACTIVE" : "DISABLED");
                insert.setString(6, "");
                insert.setString(7, "");
                insert.setLong(8, 7);
                insert.setLong(9, 1);
                insert.setLong(10, 2);
                insert.setString(
                        11,
                        id.equals("old-a") ? "{\"code\":\"ABC-001\"}" : "{\"code\":\"ＡＢＣ－００１\"}");
                insert.executeUpdate();
            }
        }
        Flyway.configure().dataSource(url, "sa", "").load().migrate();
        try (var c = DriverManager.getConnection(url, "sa", "");
                var st = c.createStatement()) {
            try (var rows =
                    st.executeQuery(
                            "SELECT COUNT(*) FROM ac_record WHERE version=7 AND updated_at=2")) {
                assertTrue(rows.next());
                assertEquals(2, rows.getInt(1));
            }
            try (var rows =
                    st.executeQuery(
                            "SELECT COUNT(*),COUNT(DISTINCT target_value) FROM ac_reference WHERE"
                                + " field_name='channelCodeKey'")) {
                assertTrue(rows.next());
                assertEquals(2, rows.getInt(1));
                assertEquals(1, rows.getInt(2));
            }
            try (var rows =
                    st.executeQuery(
                            "SELECT target_value FROM ac_reference WHERE source_id='old-b' AND"
                                + " field_name='code'")) {
                assertTrue(rows.next());
                assertEquals("ＡＢＣ－００１", rows.getString(1));
            }
            try (var rows = st.executeQuery("SELECT COUNT(*) FROM ac_audit")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getInt(1));
            }
        }
    }
}
