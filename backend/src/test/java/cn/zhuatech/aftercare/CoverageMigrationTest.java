package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.DriverManager;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

/** 已安装的 V12 数据库升级验证。知华科技 https://www.zhuatech.cn/ */
class CoverageMigrationTest {
    @Test
    void backfillKeepsBusinessVersionAndDoesNotInventMissingLimits() throws Exception {
        String url="jdbc:h2:mem:coverage-migration;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        Flyway.configure().dataSource(url,"sa","").target("12").load().migrate();
        try(var c=DriverManager.getConnection(url,"sa",""); var st=c.prepareStatement("INSERT INTO ac_record VALUES(?, 'default', ?, '原单','ACTIVE','','',7,1,2,?)")) {
            for(var row: new String[][]{{"a","assets","{\"selfSold\":true}"},{"b","assetEvidence","{\"conclusion\":\"NOT_AUTHENTIC\"}"},
                    {"c","contracts","{\"startDate\":\"2026-01-01\",\"endDate\":\"2026-12-31\",\"maxServices\":2}"},{"d","contracts","{}"}}) {
                st.setString(1,row[0]); st.setString(2,row[1]); st.setString(3,row[2]); st.executeUpdate();
            }
        }
        Flyway.configure().dataSource(url,"sa","").load().migrate();
        try(var c=DriverManager.getConnection(url,"sa",""); var st=c.createStatement();
                var rs=st.executeQuery("SELECT SUM(self_sold),SUM(negative_proof),SUM(max_services),COUNT(max_services),COUNT(*) FROM ac_coverage_lookup l JOIN ac_record r ON l.record_id=r.id WHERE r.version=7 AND r.updated_at=2")) {
            assertTrue(rs.next());
            assertArrayEquals(new int[]{1,1,2,1,4},new int[]{rs.getInt(1),rs.getInt(2),rs.getInt(3),rs.getInt(4),rs.getInt(5)});
        }
    }
}
