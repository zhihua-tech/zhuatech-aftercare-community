package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.DriverManager;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

/** 已有业务原文、归属和审计不因历史小数校正改变。知华科技 https://www.zhuatech.cn/ */
class SettlementAmountMigrationTest {
    @Test
    void roundedStaleAmountsAreMarkedUnknownWithoutChangingOrdersOrOtherTenants() throws Exception {
        String url="jdbc:h2:mem:settlement-projection-upgrade;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        Flyway.configure().dataSource(url,"sa","").target("16").load().migrate();
        try(var db=DriverManager.getConnection(url,"sa","");var sql=db.createStatement()){
            sql.executeUpdate("INSERT INTO ac_record VALUES ('a','local','fees','原单','CONFIRMED','owner','',7,1,2,'{\"amount\":1.234}'),"
                    +"('b','local','bills','账单','PENDING','','s',3,1,2,'{\"amount\":\"8.90\"}'),"
                    +"('c','local','withdrawals','提现','PENDING','owner','',2,1,2,'{\"amount\":0}'),"
                    +"('d','local','fees','其他租户投影','CONFIRMED','owner','',1,1,2,'{\"amount\":3}'),"
                    +"('e','local','fees','无投影','DRAFT','','',1,1,2,'{}')");
            sql.executeUpdate("INSERT INTO ac_projection VALUES ('local','a',1.23,'','PERSON','freeze',0,0,0),"
                    +"('local','b',0,'','','',0,0,0),('local','c',NULL,'','','',0,0,0),('other','d',100,'','','',0,0,0)");
        }
        Flyway.configure().dataSource(url,"sa","").load().migrate();
        try(var db=DriverManager.getConnection(url,"sa","");var sql=db.createStatement();var rs=sql.executeQuery(
                "SELECT r.id,r.body,r.version,p.amount_value,p.allocation_id,p.tenant FROM ac_record r LEFT JOIN ac_projection p ON p.record_id=r.id ORDER BY r.id")){
            assertTrue(rs.next());assertNull(rs.getBigDecimal(4));assertEquals("freeze",rs.getString(5));assertEquals(7,rs.getInt(3));assertEquals("{\"amount\":1.234}",rs.getString(2));
            assertTrue(rs.next());assertEquals("8.90",rs.getBigDecimal(4).toPlainString());
            assertTrue(rs.next());assertEquals("0.00",rs.getBigDecimal(4).toPlainString());
            assertTrue(rs.next());assertEquals("other",rs.getString(6));assertEquals("100.00",rs.getBigDecimal(4).toPlainString());
            assertTrue(rs.next());assertNull(rs.getString(6));
        }
    }
}
