package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;

/** 服务业务报表的范围、时间、汇总、导出与权限验证。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:service_reports;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Service-Reports-286!"
        })
class ServiceReportsTest {
    @Autowired Store s;
    @Autowired ServiceReports reports;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    record Identity(User user, String token) {}

    record Setup(Identity admin, Identity one, Identity two, Identity supplier, Item channel) {}

    Identity user(String role, String tenant, String supplier) {
        String id = UUID.randomUUID().toString(), token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO ac_user"
                    + " (id,tenant,username,name,password_hash,role,supplier,status,profile) VALUES"
                    + " (?,?,?,?,?,?,?,?,?)",
                id,
                tenant,
                id,
                role + "姓名",
                "unused",
                role,
                supplier,
                "ACTIVE",
                "{}");
        s.db.update(
                "INSERT INTO ac_session VALUES (?,?,?)",
                hash(token),
                id,
                System.currentTimeMillis() + 600000);
        return new Identity(new User(id, tenant, id, role + "姓名", role, supplier), token);
    }

    Setup setup() {
        String tenant = UUID.randomUUID().toString();
        Identity a = user("ADMIN", tenant, ""),
                one = user("ENGINEER", tenant, "REPORT-A"),
                two = user("ENGINEER", tenant, "REPORT-B"),
                supplier = user("SUPPLIER", tenant, "REPORT-A");
        return new Setup(
                a,
                one,
                two,
                supplier,
                s.insert(a.user(), "channels", "电话渠道", "ACTIVE", "", "", Map.of()));
    }

    long epoch(String date) {
        return LocalDate.parse(date).atStartOfDay(ServiceReports.ZONE).toInstant().toEpochMilli();
    }

    Item order(Setup f, Identity engineer, String status, String channel, String date) {
        var data = new LinkedHashMap<String, Object>();
        if (!channel.isBlank()) data.put("channelId", channel);
        Item item =
                s.insert(
                        f.admin().user(),
                        "orders",
                        "测试工单",
                        "NEW",
                        engineer == null ? "" : engineer.user().id(),
                        engineer == null ? "REPORT-A" : engineer.user().supplier(),
                        data);
        s.db.update("UPDATE ac_record SET created_at=? WHERE id=?", epoch(date), item.id());
        return s.save(
                f.admin().user(),
                s.find(f.admin().user(), item.id()),
                status,
                item.owner(),
                data,
                "TEST_ONLY");
    }

    Map<String, String> params() {
        return new LinkedHashMap<>(Map.of("start", "2026-11-01", "end", "2026-11-30"));
    }

    Map<String, Object> report(User user, Map<String, String> params) {
        return reports.report(user, params);
    }

    Map<?, ?> totals(Map<String, Object> result) {
        return (Map<?, ?>) result.get("summary");
    }

    long number(Map<?, ?> result, String key) {
        return ((Number) result.get(key)).longValue();
    }

    void audit(Setup f, Item order, String action, long time) {
        String id = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO ac_audit VALUES (?,?,?,?,?,?,?,?)",
                id,
                f.admin().user().id(),
                f.admin().user().tenant(),
                action,
                order.id(),
                "{}",
                "{}",
                time);
    }

    HttpResponse<String> get(Identity who, String path) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path));
        if (who != null) req.header("Authorization", "Bearer " + who.token());
        return http.send(req.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void dateBasisControlsDetailAndExportOrderAndInvalidAuditIsNotAZeroHourJob() throws Exception {
        var f=setup();
        var early=order(f,f.one(),"CLOSED",f.channel().id(),"2026-11-02");
        var late=order(f,f.one(),"CLOSED",f.channel().id(),"2026-11-05");
        audit(f,early,"CLOSE_orders",epoch("2026-11-08"));
        audit(f,late,"CLOSE_orders",epoch("2026-11-04"));
        var p=params();
        for (String basis:List.of("created","closed")) {
            p.put("basis",basis);
            var result=report(f.admin().user(),p);
            var firstId=basis.equals("closed")?early.id():late.id();
            var secondId=basis.equals("closed")?late.id():early.id();
            assertEquals(firstId,((Map<?,?>)((List<?>)result.get("items")).getFirst()).get("id"));
            assertEquals(1,number(totals(result),"invalidCloseTime"));
            assertEquals(144.0,((Number)totals(result).get("averageHours")).doubleValue());
            var csv=get(f.admin(),"/reports/service/export?start=2026-11-01&end=2026-11-30&basis="+basis);
            assertEquals(200,csv.statusCode());
            assertTrue(csv.body().indexOf(firstId)>=0 && csv.body().indexOf(firstId)<csv.body().indexOf(secondId));
            assertTrue(csv.body().contains("本地创建"));
        }
    }

    @Test
    void totalsAndGroupsUseSameScopeAndFilters() {
        var f = setup();
        order(f, f.one(), "IN_PROGRESS", f.channel().id(), "2026-11-02");
        Item closed = order(f, f.one(), "CLOSED", f.channel().id(), "2026-11-03");
        audit(f, closed, "CLOSE_orders", epoch("2026-11-04"));
        order(f, f.two(), "WAITING_PARTS", "", "2026-11-04");
        order(f, null, "NEW", "", "2026-11-05");
        var p = params();
        var all = report(f.admin().user(), p);
        assertEquals(4, number(all, "total"));
        assertEquals(1, number(totals(all), "closed"));
        assertEquals(1, number(totals(all), "waitingParts"));
        assertEquals(24.0, ((Number) totals(all).get("averageHours")).doubleValue());
        p.put("view", "engineers");
        var grouped = report(f.admin().user(), p);
        assertEquals(3, number(grouped, "total"));
        assertEquals(
                4,
                ((List<?>) grouped.get("items"))
                        .stream().mapToLong(x -> number((Map<?, ?>) x, "total")).sum());
        p.put("view", "channels");
        grouped = report(f.admin().user(), p);
        assertEquals(2, number(grouped, "total"));
        p.put("channel", f.channel().id());
        assertEquals(2, number(totals(report(f.admin().user(), p)), "total"));
        p.put("channel", "__NONE__");
        assertEquals(2, number(totals(report(f.admin().user(), p)), "total"));
    }

    @Test
    void engineersSuppliersAndTenantsCannotBroadenScopeThroughFilters() {
        var f = setup();
        order(f, f.one(), "NEW", "", "2026-11-02");
        order(f, f.two(), "NEW", "", "2026-11-02");
        Identity colleague = user("ENGINEER", f.admin().user().tenant(), "REPORT-A");
        order(f, colleague, "NEW", "", "2026-11-02");
        assertEquals(1, number(report(f.one().user(), params()), "total"));
        assertEquals(2, number(report(f.supplier().user(), params()), "total"));
        var p = params();
        p.put("engineer", f.two().user().id());
        assertEquals(0, number(report(f.one().user(), p), "total"));
        p = params();
        p.put("supplier", "REPORT-B");
        assertEquals(0, number(report(f.supplier().user(), p), "total"));
        assertEquals(
                0,
                number(
                        report(user("ADMIN", UUID.randomUUID().toString(), "").user(), params()),
                        "total"));
        User warehouse = user("WAREHOUSE", f.admin().user().tenant(), "").user();
        assertThrows(ResponseStatusException.class, () -> report(warehouse, params()));
    }

    @Test
    void closedDateUsesAuditNotLastModificationAndReportsMissingCloseTime() {
        var f = setup();
        Item old = order(f, f.one(), "CLOSED", "", "2026-10-01");
        audit(f, old, "CLOSE_orders", epoch("2026-11-10"));
        Item noAudit = order(f, f.one(), "CLOSED", "", "2026-11-11");
        audit(f, noAudit, "ATTACHMENT_UPLOAD", epoch("2026-11-12"));
        var created = report(f.admin().user(), params());
        assertEquals(1, number(created, "total"));
        assertEquals(1, number(totals(created), "missingCloseTime"));
        assertNull(totals(created).get("averageHours"));
        var p = params();
        p.put("basis", "closed");
        var closed = report(f.admin().user(), p);
        assertEquals(1, number(closed, "total"));
        assertEquals(old.id(), ((Map<?, ?>) ((List<?>) closed.get("items")).getFirst()).get("id"));
        p.put("status", "NEW");
        assertEquals(0, number(report(f.admin().user(), p), "total"));
    }

    @Test
    void overdueAndReviewReturnCountersAreNotFabricatedSla() {
        var f = setup();
        Item late = order(f, f.one(), "WAITING_PARTS", "", "2026-11-10"),
                pending = order(f, f.one(), "PENDING_REVIEW", "", "2026-11-10");
        for (Item x : List.of(late, pending))
            s.db.update(
                    "INSERT INTO ac_schedule VALUES (?,?,?,?,?,?)",
                    x.id(),
                    f.admin().user().tenant(),
                    x.owner(),
                    epoch("2026-11-10"),
                    epoch("2026-11-11"),
                    x.status());
        audit(f, late, "RETURN_orders", epoch("2026-11-12"));
        audit(f, late, "RETURN_orders", epoch("2026-11-13"));
        var p = params();
        assertEquals(1, number(totals(report(f.admin().user(), p)), "overdue"));
        assertEquals(2, number(totals(report(f.admin().user(), p)), "returned"));
        p.put("overdue", "true");
        var report = report(f.admin().user(), p);
        assertEquals(1, number(report, "total"));
        assertEquals(late.id(), ((Map<?, ?>) ((List<?>) report.get("items")).getFirst()).get("id"));
    }

    @Test
    void externalSourceMappingDoesNotDuplicateRowsAndDateEndIsInclusive() {
        var f = setup();
        Item inbound = order(f, f.one(), "NEW", "", "2026-11-30");
        order(f, f.one(), "NEW", "", "2026-12-01");
        order(f, f.one(), "NEW", "", "2026-11-29");
        String source = "REPORT-" + UUID.randomUUID();
        s.db.update(
                "INSERT INTO ac_external VALUES (?,?,?,?)",
                source,
                "external1",
                inbound.id(),
                "digest");
        s.db.update(
                "INSERT INTO ac_external VALUES (?,?,?,?)",
                source,
                "external2",
                inbound.id(),
                "digest");
        assertEquals(2, number(report(f.admin().user(), params()), "total"));
        var p = params();
        p.put("source", "EXTERNAL");
        assertEquals(1, number(report(f.admin().user(), p), "total"));
        p.put("source", "LOCAL");
        assertEquals(1, number(report(f.admin().user(), p), "total"));
    }

    @Test
    void pagingHasStableTotalsAndUnassignedGroupDrillsDown() {
        var f = setup();
        for (int i = 0; i < 23; i++) order(f, i == 0 ? null : f.one(), "NEW", "", "2026-11-10");
        var p = params();
        var first = report(f.admin().user(), p);
        assertEquals(23, number(first, "total"));
        assertEquals(20, ((List<?>) first.get("items")).size());
        p.put("page", "2");
        assertEquals(3, ((List<?>) report(f.admin().user(), p).get("items")).size());
        p.put("page", "1");
        p.put("engineer", "__UNASSIGNED__");
        assertEquals(1, number(report(f.admin().user(), p), "total"));
    }

    @Test
    void invalidDatesEnumsAndPaginationAreRejected() {
        var f = setup();
        for (var invalid :
                List.of(
                        Map.entry("basis", "x"),
                        Map.entry("view", "sql"),
                        Map.entry("source", "bad"),
                        Map.entry("overdue", "false"),
                        Map.entry("page", "0"),
                        Map.entry("status", "paid"),
                        Map.entry("engineer", "' OR 1=1"),
                        Map.entry("start", "not-date"),
                        Map.entry("end", "2027-12-31"))) {
            var p = params();
            p.put(invalid.getKey(), invalid.getValue());
            assertThrows(
                    RuntimeException.class, () -> report(f.admin().user(), p), invalid.toString());
        }
    }

    @Test
    void exportChecksAuthScopeAndCsvEscapingAndWritesAudit() throws Exception {
        var f = setup();
        Item mine = order(f, f.one(), "NEW", "", "2026-11-01");
        s.saveNamed(
                f.admin().user(),
                mine,
                "=1+2",
                mine.status(),
                mine.owner(),
                mine.data(),
                "TEST_ONLY");
        Item hidden = order(f, f.two(), "NEW", "", "2026-11-01");
        String path = "/reports/service/export?start=2026-11-01&end=2026-11-30";
        assertEquals(401, get(null, path).statusCode());
        assertEquals(403, get(user("WAREHOUSE", f.admin().user().tenant(), ""), path).statusCode());
        var response = get(f.one(), path);
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.body().contains("'=1+2"));
        assertTrue(response.body().contains(mine.id()));
        assertFalse(response.body().contains(hidden.id()));
        assertEquals(
                1L,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE tenant=? AND"
                            + " action='EXPORT_SERVICE_REPORT'",
                        Long.class,
                        f.admin().user().tenant()));
        var grouped = get(f.admin(), path + "&view=engineers");
        assertEquals(200, grouped.statusCode(), grouped.body());
        assertTrue(grouped.body().contains("平均历时"));
    }
}
