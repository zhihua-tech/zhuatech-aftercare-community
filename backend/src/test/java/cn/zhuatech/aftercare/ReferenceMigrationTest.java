package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

import java.sql.DriverManager;

/** 历史单据升级不丢关联。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
class ReferenceMigrationTest {
    @Test
    void backfillsExistingRecords() throws Exception {
        String url =
                "jdbc:h2:mem:reference-migration;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        Flyway.configure().dataSource(url, "sa", "").target("2").load().migrate();
        try (var connection = DriverManager.getConnection(url, "sa", "");
                var statement = connection.createStatement()) {
            statement.executeUpdate(
                    "INSERT INTO ac_record VALUES"
                        + " ('legacy','default','bills','历史账单','PENDING','','SUP',0,1,1,'{\"feeIds\":[\"fee-a\",\"fee-b\"]}')");
        }
        Flyway.configure().dataSource(url, "sa", "").load().migrate();
        try (var connection = DriverManager.getConnection(url, "sa", "");
                var statement = connection.createStatement();
                var rows =
                        statement.executeQuery(
                                "SELECT COUNT(*) FROM ac_reference WHERE source_id='legacy' AND"
                                        + " field_name='feeIds'")) {
            assertTrue(rows.next());
            assertEquals(2, rows.getInt(1));
        }
        try (var connection = DriverManager.getConnection(url, "sa", "");
                var statement = connection.createStatement();
                var rows =
                        statement.executeQuery(
                                "SELECT COUNT(*) FROM ac_projection WHERE record_id='legacy' AND"
                                    + " allocation_id=''")) {
            assertTrue(rows.next());
            assertEquals(1, rows.getInt(1));
        }
    }
}
