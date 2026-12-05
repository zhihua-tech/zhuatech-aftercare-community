package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;

/** 报表隔离、金额及导出回归。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:settlement_reports;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Report-Test-Password-382!"
        })
@Transactional
class SettlementReportsTest {
    @Autowired Store s;
    @Autowired Accounts accounts;
    @Autowired SettlementReports reports;
    @Autowired Workbench workbench;
    final User admin = new User("report-admin", "default", "admin", "管理员", "ADMIN", "");
    final long start =
            LocalDate.of(2026, 11, 1)
                    .atStartOfDay(SettlementReports.ZONE)
                    .toInstant()
                    .toEpochMilli();

    MockHttpServletRequest request(String role, String supplier, String id) {
        s.db.update(
                "INSERT INTO ac_user"
                    + " (id,tenant,username,name,password_hash,role,supplier,status,profile) VALUES"
                    + " (?,?,?,?,?,?,?,?,?)",
                id,
                "default",
                id,
                "测试",
                "unused",
                role,
                supplier,
                "ACTIVE",
                "{}");
        String token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO ac_session VALUES (?,?,?)",
                hash(token),
                id,
                System.currentTimeMillis() + 60000);
        var req = new MockHttpServletRequest();
        req.addHeader("Authorization", "Bearer " + token);
        return req;
    }

    Item fee(
            String title,
            String status,
            String owner,
            String supplier,
            String amount,
            String allocation,
            long at) {
        Item x =
                s.insert(
                        admin,
                        "fees",
                        title,
                        status,
                        owner,
                        supplier,
                        Map.of(
                                "amount",
                                amount,
                                "payeeType",
                                supplier.isBlank() ? "PERSON" : "SUPPLIER",
                                "allocationId",
                                allocation,
                                "orderId",
                                s.insert(admin,"orders","已完成现场服务","CLOSED",owner,supplier,Map.of()).id()));
        s.db.update("UPDATE ac_record SET created_at=? WHERE id=?", at, x.id());
        return x;
    }

    Map<String, Object> result(
            MockHttpServletRequest req, String status, String payee, String supplier, int page) {
        return s.map(
                s.json(
                        reports.report(
                                req, "2026-11-01", "2026-11-30", status, payee, supplier, page)));
    }

    @Test
    void unknownAndMissingProjectionsRemainTraceableWithoutBecomingZeroOrDisclosingAnotherTenant() {
        var finance=request("FINANCE","","mixed-audit");
        fee("已知金额","CONFIRMED","a","", "12.13","",start);
        fee("零元原单","CONFIRMED","a","", "0.00","",start);
        var missing=fee("缺金额原单","CONFIRMED","a","","20.00","",start);
        s.db.update("UPDATE ac_projection SET amount_value=NULL WHERE record_id=?",missing.id());
        var lost=fee("缺本租户投影","CONFIRMED","a","","55.55","",start);
        s.db.update("UPDATE ac_projection SET tenant=? WHERE record_id=?","other-tenant",lost.id());
        var invalid=fee("历史金额异常","CONFIRMED","a","","-1.00","",start);
        var out=result(finance,"CONFIRMED","","",1);
        assertEquals(5,out.get("total"));
        var rows=(List<Map<String,Object>>)out.get("items");
        assertEquals(5,rows.size());
        for(var test:List.of(missing,lost,invalid)){
            var row=rows.stream().filter(r->test.id().equals(r.get("id"))).findFirst().orElseThrow();
            var data=(Map<?,?>)row.get("data");
            assertNull(data.get("amount"));
            assertEquals(false,data.get("ready"));
            assertEquals(!test.id().equals(lost.id()),data.get("allocationKnown"));
        }
        var sum=(Map<?,?>)((List<?>)out.get("summary")).getFirst();
        assertEquals(3,sum.get("unknownAmountCount")); assertNull(sum.get("amount"));
        assertEquals("12.13",sum.get("knownAmountText")); assertEquals("12.13",sum.get("unallocatedText"));
        assertEquals(4,result(finance,"CONFIRMED","PERSON","",1).get("total"));
        var dash=workbench.reports(admin);
        assertNull(dash.get("confirmedAmount")); assertEquals(3L,dash.get("confirmedUnknownCount"));
        assertEquals("12.13",dash.get("confirmedKnownAmountText"));
        String csv=new String(reports.export(finance,"2026-11-01","2026-11-30","","","").getBody(),StandardCharsets.UTF_8);
        assertTrue(csv.lines().anyMatch(line->line.contains("缺本租户投影")&&line.contains("归集待核对")));
        assertTrue(csv.lines().anyMatch(line->line.contains("缺金额原单")&&line.contains("\"待核对\"")));
        assertTrue(csv.lines().anyMatch(line->line.contains("零元原单")&&line.contains("\"0.00\"")));
    }

    @Test
    void ownAndCompanyScopeAlsoAppliesToSummaryAndExport() {
        var engineer = request("ENGINEER", "", "engineer-a");
        var supplier = request("SUPPLIER", "vendor-a", "supplier-a");
        fee("个人自己", "CONFIRMED", "engineer-a", "", "11.12", "", start);
        fee("他人费用", "CONFIRMED", "engineer-b", "", "99.90", "", start);
        fee("本企业", "CONFIRMED", "engineer-b", "vendor-a", "30.00", "bill-a", start);
        fee("其他企业", "CONFIRMED", "engineer-c", "vendor-b", "700.00", "", start);
        var legacyPersonal = s.insert(admin, "fees", "历史个人费用", "CONFIRMED", "engineer-b",
                "vendor-a", Map.of("amount", "185.00", "payeeType", "PERSON", "orderId", "order-test"));
        s.db.update("UPDATE ac_record SET created_at=? WHERE id=?", start, legacyPersonal.id());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> s.find(new User("supplier-a", admin.tenant(), "supplier-a", "服务商",
                        "SUPPLIER", "vendor-a"), legacyPersonal.id()));
        assertEquals(1, result(engineer, "", "", "", 1).get("total"));
        assertEquals(0, result(engineer, "", "", "vendor-a", 1).get("total"));
        var own = result(supplier, "", "", "", 1);
        assertEquals(1, own.get("total"));
        String summary = s.json(own.get("summary"));
        assertTrue(summary.contains("30.0"));
        assertFalse(summary.contains("700"));
        String csv =
                new String(
                        reports.export(supplier, "2026-11-01", "2026-11-30", "", "", "").getBody(),
                        StandardCharsets.UTF_8);
        assertTrue(csv.contains("本企业"));
        assertFalse(csv.contains("他人费用"));
        assertFalse(csv.contains("其他企业"));
        assertFalse(csv.contains("历史个人费用"));
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE action='EXPORT_SETTLEMENT_REPORT'",
                        Integer.class));
    }

    @Test
    void inclusiveBeijingDatesFiltersPaginationAndFormulaSafeExport() {
        var req = request("FINANCE", "", "finance-r");
        fee("早于边界", "CONFIRMED", "e", "", "50.00", "", start - 1);
        fee("=HYPERLINK(1)", "CONFIRMED", "e", "", "0.10", "", start);
        fee("第二笔", "CONFIRMED", "e", "", "0.20", "w1", start + 1);
        fee("已付款", "PAID", "e", "", "100.00", "w2", start + 2);
        long last =
                LocalDate.of(2026, 12, 1)
                        .atStartOfDay(SettlementReports.ZONE)
                        .toInstant()
                        .toEpochMilli();
        fee("最后一毫秒", "DRAFT", "e", "", "5.00", "", last - 1);
        fee("次月", "DRAFT", "e", "", "6.00", "", last);
        assertEquals(4, result(req, "", "", "", 1).get("total"));
        var confirmed = result(req, "CONFIRMED", "PERSON", "", 1);
        assertEquals(2, confirmed.get("total"));
        var summary = (List<?>) confirmed.get("summary");
        var row = s.map(s.json(summary.getFirst()));
        assertEquals(
                0,
                new java.math.BigDecimal(row.get("amount").toString())
                        .compareTo(new java.math.BigDecimal("0.30")));
        assertEquals(
                0,
                new java.math.BigDecimal(row.get("unallocated").toString())
                        .compareTo(new java.math.BigDecimal("0.10")));
        assertTrue(((List<?>) result(req, "", "", "", 2).get("items")).isEmpty());
        String csv =
                new String(
                        reports.export(req, "2026-11-01", "2026-11-30", "CONFIRMED", "PERSON", "")
                                .getBody(),
                        StandardCharsets.UTF_8);
        assertTrue(csv.contains("'=HYPERLINK(1)"));
        assertFalse(csv.contains("次月"));
    }

    @Test
    void reportUsesVisibleDownstreamDocumentAndExportsTheActualPayee() {
        var engineer=request("ENGINEER","","e-ref");
        var company=request("SUPPLIER","vendor-ref","supplier-ref");
        Item bill=s.insert(admin,"bills","账单","DISPUTED","","vendor-ref",Map.of());
        var fee=fee("同一工程师经办的服务商费用","CONFIRMED","e-ref","vendor-ref","33.30",bill.id(),start);
        var legacy=new HashMap<>(fee.data());
        legacy.put("orderId","order-test"); // 不存在的历史工单不得成为可打开的链接。
        s.save(admin,fee,fee.status(),fee.owner(),legacy,"TEST_MISSING_ORDER");
        assertTrue(((List<?>)result(engineer,"","","",1).get("items")).isEmpty());
        var shared=s.json(result(company,"","","",1).get("items"));
        assertTrue(shared.contains(bill.id()) && shared.contains("DISPUTED"));
        var csv=new String(reports.export(engineer,"2026-11-01","2026-11-30","","","").getBody(),StandardCharsets.UTF_8);
        assertFalse(csv.contains(bill.id()) || csv.contains("order-test") || csv.contains("DISPUTED"));
        assertFalse(csv.contains("vendor-ref")||csv.contains("33.30"));
        var companyCsv=new String(reports.export(company,"2026-11-01","2026-11-30","","","").getBody(),StandardCharsets.UTF_8);
        assertTrue(companyCsv.contains("\"vendor-ref\",\"vendor-ref\"")&&!companyCsv.contains("order-test"));
    }

    @Test
    void onlyConfirmedUnoccupiedFeesCountAsAvailableAfterRelease() {
        var engineer=request("ENGINEER","","e-funds");
        var withdrawal=s.insert(admin,"withdrawals","本人提现","WAIT_USER_CONFIRM","e-funds","",Map.of());
        var allocated=fee("已归集","CONFIRMED","e-funds","","20.50",withdrawal.id(),start);
        fee("未审核","DRAFT","e-funds","","10","",start);
        var before=result(engineer,"","","",1);
        assertTrue(s.json(before.get("items")).contains("WAIT_USER_CONFIRM"));
        for(Object row:(List<?>)before.get("summary"))
            assertEquals(0,new java.math.BigDecimal(((Map<?,?>)row).get("unallocated").toString()).signum());
        var released=new HashMap<>(allocated.data());
        released.remove("allocationId");
        s.save(admin,allocated,"CONFIRMED",allocated.owner(),released,"TEST_RELEASE");
        var after=result(engineer,"CONFIRMED","","",1);
        assertFalse(s.json(after.get("items")).contains(withdrawal.id()));
        var summary=(Map<?,?>)((List<?>)after.get("summary")).getFirst();
        assertEquals(0,new java.math.BigDecimal(summary.get("unallocated").toString()).compareTo(new java.math.BigDecimal("20.50")));
    }

    @Test
    void exportDoesNotSilentlyTruncateAtFiveThousand() {
        var req = request("FINANCE", "", "finance-bulk");
        List<Object[]> rows = new ArrayList<>();
        List<Object[]> projection = new ArrayList<>();
        for (int i = 0; i < 5001; i++) {
            String id = UUID.randomUUID().toString();
            var data = Map.of("amount", "1.00", "payeeType", "PERSON");
            rows.add(
                    new Object[] {
                        id,
                        "default",
                        "fees",
                        "明细" + i,
                        "CONFIRMED",
                        "e",
                        "",
                        0,
                        start,
                        start,
                        s.json(data)
                    });
            projection.add(RecordProjection.values("default", id, data));
        }
        s.db.batchUpdate("INSERT INTO ac_record VALUES (?,?,?,?,?,?,?,?,?,?,?)", rows);
        s.db.batchUpdate("INSERT INTO ac_projection VALUES (?,?,?,?,?,?,?,?,?)", projection);
        assertEquals(5001, result(req, "", "", "", 1).get("total"));
        String csv =
                new String(
                        reports.export(req, "2026-11-01", "2026-11-30", "", "", "").getBody(),
                        StandardCharsets.UTF_8);
        assertEquals(5002, csv.lines().count());
    }

    @Test
    void rejectsUnauthorizedInvalidAndExcessiveRanges() {
        var warehouse = request("WAREHOUSE", "", "warehouse-r");
        assertEquals(
                403,
                assertThrows(ResponseStatusException.class, () -> result(warehouse, "", "", "", 1))
                        .getStatusCode()
                        .value());
        assertEquals(
                401,
                assertThrows(
                                ResponseStatusException.class,
                                () -> result(new MockHttpServletRequest(), "", "", "", 1))
                        .getStatusCode()
                        .value());
        var req = request("ADMIN", "", "admin-r");
        assertThrows(ResponseStatusException.class, () -> result(req, "BOGUS", "", "", 1));
        assertThrows(ResponseStatusException.class, () -> result(req, "", "", "", 0));
        assertThrows(
                ResponseStatusException.class,
                () -> reports.report(req, "2024-01-01", "2026-11-01", "", "", "", 1));
        assertThrows(
                IllegalArgumentException.class,
                () -> reports.report(req, "bad", "2026-11-01", "", "", "", 1));
    }
}
