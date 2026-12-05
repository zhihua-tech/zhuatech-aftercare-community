package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;

/** 批量派单事务、权限、预约与并发回归。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:batch_dispatch;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Batch-Dispatch-Test-402!"
        })
class BatchDispatchTest {
    @Autowired Store s;
    @Autowired Business business;
    @Autowired Workbench workbench;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    record Identity(User user, String token) {}

    record Fixture(Identity dispatcher, Identity engineer, Item first, Item second) {}

    Identity identity(String tenant, String role, String supplier) {
        String id = UUID.randomUUID().toString(), token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO"
                    + " ac_user(id,tenant,username,name,password_hash,role,supplier,status,profile)"
                    + " VALUES(?,?,?,?,?,?,?,?,?)",
                id,
                tenant,
                id,
                "批量派单验收",
                "unused",
                role,
                supplier,
                "ACTIVE",
                "{}");
        s.db.update(
                "INSERT INTO ac_session VALUES(?,?,?)",
                hash(token),
                id,
                System.currentTimeMillis() + 600000);
        return new Identity(new User(id, tenant, id, "批量派单验收", role, supplier), token);
    }

    Fixture fixture() {
        String tenant = UUID.randomUUID().toString();
        var dispatcher = identity(tenant, "DISPATCHER", "");
        var engineer = identity(tenant, "ENGINEER", "SUP-A");
        return new Fixture(
                dispatcher,
                engineer,
                order(dispatcher, "SUP-A", Map.of()),
                order(dispatcher, "SUP-A", Map.of()));
    }

    Item order(Identity user, String supplier, Map<String, Object> data) {
        return s.insert(user.user(), "orders", "批量派单测试", "NEW", "", supplier, data);
    }

    Map<String, Object> row(Item order, Identity engineer) {
        return Map.of(
                "orderId",
                order.id(),
                "version",
                order.version(),
                "engineerId",
                engineer.user().id());
    }

    Map<String, Object> body(Fixture f) {
        return Map.of(
                "reason",
                "按服务商统一分配",
                "assignments",
                List.of(row(f.first(), f.engineer()), row(f.second(), f.engineer())));
    }

    HttpResponse<String> send(Identity user, Object body, String key) throws Exception {
        var r =
                HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + port + "/api/orders/batch-assign"))
                        .header("Content-Type", "application/json");
        if (user != null) r.header("Authorization", "Bearer " + user.token());
        if (key != null) r.header("Idempotency-Key", key);
        return http.send(
                r.POST(HttpRequest.BodyPublishers.ofString(s.json(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    void status(int expected, HttpResponse<String> response) {
        assertEquals(expected, response.statusCode(), response.body());
    }

    long auditCount(Item order) {
        return s.db.queryForObject(
                "SELECT COUNT(*) FROM ac_audit WHERE target_id=? AND action='ASSIGN_orders'",
                Long.class,
                order.id());
    }

    void unchanged(Fixture f) {
        for (Item order : List.of(f.first(), f.second())) {
            Item current = s.find(f.dispatcher().user(), order.id());
            assertEquals("NEW", current.status());
            assertEquals(order.version(), current.version());
            assertEquals("", current.owner());
            assertEquals(0, auditCount(order));
        }
    }

    @Test
    void differentSuppliersWithIndividuallyEligibleEngineersCannotShareBatch() throws Exception {
        var f=fixture();var other=order(f.dispatcher(),"SUP-B",Map.of());
        var engineerB=identity(f.dispatcher().user().tenant(),"ENGINEER","SUP-B");
        String key=UUID.randomUUID().toString();
        var response=send(f.dispatcher(),Map.of("reason","跨服务商验证","assignments",
                List.of(row(f.first(),f.engineer()),row(other,engineerB))),key);
        status(400,response); assertTrue(response.body().contains("服务商"));
        unchanged(f);assertEquals("NEW",s.find(f.dispatcher().user(),other.id()).status());
        assertEquals(0,auditCount(other));
        assertEquals(0,s.db.queryForObject("SELECT COUNT(*) FROM ac_receipt WHERE request_key=?",Integer.class,key));
    }

    HttpResponse<String> queue(Identity actor,String params) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/orders/dispatch-queue?"+params));
        if(actor!=null)request.header("Authorization","Bearer "+actor.token());
        return http.send(request.build(),HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void returnedQueueTracksOriginalOrderThroughReassignmentAndAcceptance() throws Exception {
        var f=fixture();var u=f.dispatcher().user();
        var device=s.insert(u,"assets","测试设备","ACTIVE","","",Map.of("serial","SN_%_247"));
        var original=order(f.dispatcher(),"SUP-A",Map.of("assetId",device.id(),"address","private-address","contact","private-contact"));
        status(200,send(f.dispatcher(),Map.of("reason","首次派单","assignments",List.of(row(original,f.engineer()))),UUID.randomUUID().toString()));
        Item assigned=s.find(u,original.id());
        business.mutate(f.engineer().user(),UUID.randomUUID().toString(),"orders",assigned.id(),"DECLINE",
                Map.of("version",assigned.version(),"reason","需安排具备此设备检修经验的人员"));
        var response=queue(f.dispatcher(),"view=RETURNED&q=sn_%25_247");status(200,response);
        var page=s.map(response.body());assertEquals(1,page.get("total"));
        var result=(Map<?,?>)((List<?>)page.get("items")).getFirst();
        assertEquals(original.id(),result.get("id"));assertTrue(result.toString().contains("检修经验"));
        assertFalse(result.toString().contains("private-"));assertFalse(result.toString().contains("assetId"));
        status(401,queue(null,""));status(403,queue(f.engineer(),""));
        assertEquals(0,s.map(queue(fixture().dispatcher(),"view=RETURNED").body()).get("total"));
        var returned=s.find(u,original.id());var next=identity(u.tenant(),"ENGINEER","SUP-A");
        s.db.update("UPDATE ac_user SET status='PENDING' WHERE id=?",next.user().id());
        var selection=Map.of("reason","更换人员重新分派","assignments",List.of(row(returned,next)));
        status(400,send(f.dispatcher(),selection,UUID.randomUUID().toString()));
        assertEquals("NEW",s.find(u,original.id()).status());
        s.db.update("UPDATE ac_user SET status='ACTIVE' WHERE id=?",next.user().id());
        status(200,send(f.dispatcher(),selection,UUID.randomUUID().toString()));
        assertEquals(0,s.map(queue(f.dispatcher(),"view=RETURNED").body()).get("total"));
        assertEquals(0L,workbench.tasks(f.engineer().user(),"accept",1).get("total"));
        assertEquals(1L,workbench.tasks(next.user(),"accept",1).get("total"));
        var reassigned=s.find(u,original.id());
        business.mutate(next.user(),UUID.randomUUID().toString(),"orders",original.id(),"ACCEPT",Map.of("version",reassigned.version(),"reason","接单"));
        assertEquals("ACCEPTED",s.find(u,original.id()).status());
        assertEquals(0L,workbench.tasks(next.user(),"accept",1).get("total"));
    }

    @Test
    void dispatchQueuePagesAndEscapesSerialSearchLiterally() throws Exception {
        var f=fixture();
        for(int i=0;i<21;i++)order(f.dispatcher(),"SUP-A",Map.of());
        var page=queue(f.dispatcher(),"view=ALL&page=2");status(200,page);
        assertEquals(23,s.map(page.body()).get("total"));
        assertEquals(3,((List<?>)s.map(page.body()).get("items")).size());
        assertEquals(0,s.map(queue(f.dispatcher(),"q=%25").body()).get("total"));
        status(400,queue(f.dispatcher(),"view=invalid"));status(400,queue(f.dispatcher(),"page=0"));
    }

    @Test
    void assignsAndReplaysWithoutDuplicateAudit() throws Exception {
        Fixture f = fixture();
        String key = UUID.randomUUID().toString();
        var one = send(f.dispatcher(), body(f), key);
        status(200, one);
        var two = send(f.dispatcher(), body(f), key);
        status(200, two);
        assertEquals(s.map(one.body()), s.map(two.body()));
        assertEquals(2, ((Number) s.map(one.body()).get("count")).intValue());
        for (Item order : List.of(f.first(), f.second())) {
            Item current = s.find(f.dispatcher().user(), order.id());
            assertEquals("ASSIGNED", current.status());
            assertEquals(f.engineer().user().id(), current.owner());
            assertEquals(1, auditCount(order));
        }
        status(
                400,
                send(
                        f.dispatcher(),
                        Map.of(
                                "reason",
                                "已修改请求",
                                "assignments",
                                List.of(row(f.first(), f.engineer()))),
                        key));
    }

    @Test
    void staleSecondVersionRollsBackFirstAndReceipt() throws Exception {
        Fixture f = fixture();
        var stale = new LinkedHashMap<>(row(f.second(), f.engineer()));
        stale.put("version", 99);
        String key = UUID.randomUUID().toString();
        status(
                409,
                send(
                        f.dispatcher(),
                        Map.of(
                                "reason",
                                "回滚测试",
                                "assignments",
                                List.of(row(f.first(), f.engineer()), stale)),
                        key));
        unchanged(f);
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_receipt WHERE request_key=?", Long.class, key));
        status(200, send(f.dispatcher(), body(f), key));
    }

    @Test
    void foreignSupplierDisabledAndWrongRoleEngineersAreRejectedAtomically() throws Exception {
        Fixture f = fixture();
        var wrongSupplier = identity(f.dispatcher().user().tenant(), "ENGINEER", "SUP-B");
        var wrongRole = identity(f.dispatcher().user().tenant(), "SUPPLIER", "SUP-A");
        var inactive = identity(f.dispatcher().user().tenant(), "ENGINEER", "SUP-A");
        s.db.update("UPDATE ac_user SET status='DISABLED' WHERE id=?", inactive.user().id());
        for (Identity engineer : List.of(wrongSupplier, wrongRole, inactive)) {
            status(
                    400,
                    send(
                            f.dispatcher(),
                            Map.of(
                                    "reason",
                                    "工程师校验",
                                    "assignments",
                                    List.of(
                                            row(f.first(), f.engineer()),
                                            row(f.second(), engineer))),
                            UUID.randomUUID().toString()));
            unchanged(f);
        }
    }

    @Test
    void tenantIsolationAndCallerRolesApplyOnEveryEntry() throws Exception {
        Fixture f = fixture();
        Fixture other = fixture();
        status(
                404,
                send(
                        f.dispatcher(),
                        Map.of(
                                "reason",
                                "跨租户测试",
                                "assignments",
                                List.of(
                                        row(f.first(), f.engineer()),
                                        row(other.first(), other.engineer()))),
                        UUID.randomUUID().toString()));
        unchanged(f);
        unchanged(other);
        for (String role : List.of("ENGINEER", "SUPPLIER", "WAREHOUSE", "FINANCE", "REVIEWER")) {
            var actor = identity(f.dispatcher().user().tenant(), role, "SUP-A");
            status(403, send(actor, body(f), UUID.randomUUID().toString()));
        }
        status(401, send(null, body(f), UUID.randomUUID().toString()));
        unchanged(f);
    }

    @Test
    void conflictingAppointmentsInsideSameBatchRollbackSchedules() throws Exception {
        Fixture f = fixture();
        Item a =
                order(
                        f.dispatcher(),
                        "SUP-A",
                        Map.of(
                                "appointmentStart",
                                "2030-01-02T09:00",
                                "appointmentEnd",
                                "2030-01-02T10:00"));
        Item b =
                order(
                        f.dispatcher(),
                        "SUP-A",
                        Map.of(
                                "appointmentStart",
                                "2030-01-02T09:30",
                                "appointmentEnd",
                                "2030-01-02T11:00"));
        var response =
                send(
                        f.dispatcher(),
                        Map.of(
                                "reason",
                                "预约冲突测试",
                                "assignments",
                                List.of(row(a, f.engineer()), row(b, f.engineer()))),
                        UUID.randomUUID().toString());
        status(400, response);
        assertTrue(response.body().contains("第2条"));
        assertEquals("NEW", s.find(f.dispatcher().user(), a.id()).status());
        assertEquals("NEW", s.find(f.dispatcher().user(), b.id()).status());
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_schedule WHERE tenant=? AND engineer_id=?",
                        Long.class,
                        f.dispatcher().user().tenant(),
                        f.engineer().user().id()));
        assertEquals(0, auditCount(a));
    }

    @Test
    void adjacentAppointmentsAreAllowedAndExistingBookingIsChecked() throws Exception {
        Fixture f = fixture();
        Item a =
                order(
                        f.dispatcher(),
                        "SUP-A",
                        Map.of(
                                "appointmentStart",
                                "2030-01-02T09:00",
                                "appointmentEnd",
                                "2030-01-02T10:00"));
        Item b =
                order(
                        f.dispatcher(),
                        "SUP-A",
                        Map.of(
                                "appointmentStart",
                                "2030-01-02T10:00",
                                "appointmentEnd",
                                "2030-01-02T11:00"));
        status(
                200,
                send(
                        f.dispatcher(),
                        Map.of(
                                "reason",
                                "相邻预约测试",
                                "assignments",
                                List.of(row(a, f.engineer()), row(b, f.engineer()))),
                        UUID.randomUUID().toString()));
        Item c =
                order(
                        f.dispatcher(),
                        "SUP-A",
                        Map.of(
                                "appointmentStart",
                                "2030-01-02T10:30",
                                "appointmentEnd",
                                "2030-01-02T12:00"));
        status(
                400,
                send(
                        f.dispatcher(),
                        Map.of("reason", "已有预约测试", "assignments", List.of(row(c, f.engineer()))),
                        UUID.randomUUID().toString()));
        assertEquals("NEW", s.find(f.dispatcher().user(), c.id()).status());
    }

    @Test
    void rejectsDuplicatesLimitsMalformedFieldsAndMissingIdempotency() throws Exception {
        Fixture f = fixture();
        for (Object rows :
                List.of(
                        List.of(),
                        Collections.nCopies(51, row(f.first(), f.engineer())),
                        List.of(row(f.first(), f.engineer()), row(f.first(), f.engineer())),
                        List.of("not-an-object"),
                        List.of(Map.of("orderId", f.first().id())),
                        List.of(
                                Map.of(
                                        "orderId",
                                        f.first().id(),
                                        "engineerId",
                                        f.engineer().user().id(),
                                        "version",
                                        "1.2")))) {
            status(
                    400,
                    send(
                            f.dispatcher(),
                            Map.of("reason", "格式验证", "assignments", rows),
                            UUID.randomUUID().toString()));
        }
        status(400, send(f.dispatcher(), body(f), null));
        status(
                400,
                send(
                        f.dispatcher(),
                        Map.of("reason", "", "assignments", List.of(row(f.first(), f.engineer()))),
                        UUID.randomUUID().toString()));
        unchanged(f);
    }

    @Test
    void concurrentOverlappingBatchesOnlyOneCommitsAndExactReplayIsSafe() throws Exception {
        Fixture f = fixture();
        try (var pool = Executors.newFixedThreadPool(2)) {
            CountDownLatch start = new CountDownLatch(1);
            var tasks =
                    List.of(
                            pool.submit(
                                    () -> {
                                        start.await();
                                        return send(
                                                f.dispatcher(),
                                                body(f),
                                                UUID.randomUUID().toString());
                                    }),
                            pool.submit(
                                    () -> {
                                        start.await();
                                        return send(
                                                f.dispatcher(),
                                                body(f),
                                                UUID.randomUUID().toString());
                                    }));
            start.countDown();
            var codes = new ArrayList<Integer>();
            for (var task : tasks) codes.add(task.get(20, TimeUnit.SECONDS).statusCode());
            Collections.sort(codes);
            assertEquals(List.of(200, 409), codes);
        }
        assertEquals(1, auditCount(f.first()));
        assertEquals(1, auditCount(f.second()));
        Fixture same = fixture();
        String key = UUID.randomUUID().toString();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> send(same.dispatcher(), body(same), key));
            var b = pool.submit(() -> send(same.dispatcher(), body(same), key));
            status(200, a.get(20, TimeUnit.SECONDS));
            status(200, b.get(20, TimeUnit.SECONDS));
        }
        assertEquals(1, auditCount(same.first()));
    }

    @Test
    void wrongStateAndPendingHandoverCannotBeOverwritten() throws Exception {
        Fixture f = fixture();
        Item handover =
                s.insert(
                        f.dispatcher().user(),
                        "orders",
                        "交接中工单",
                        "NEW",
                        "",
                        "SUP-A",
                        Map.of("pendingHandoverId", UUID.randomUUID().toString()));
        status(
                400,
                send(
                        f.dispatcher(),
                        Map.of(
                                "reason",
                                "不能覆盖交接",
                                "assignments",
                                List.of(row(f.first(), f.engineer()), row(handover, f.engineer()))),
                        UUID.randomUUID().toString()));
        unchanged(f);
        Item assigned =
                s.insert(
                        f.dispatcher().user(),
                        "orders",
                        "已分配工单",
                        "ASSIGNED",
                        f.engineer().user().id(),
                        "SUP-A",
                        Map.of());
        status(
                400,
                send(
                        f.dispatcher(),
                        Map.of(
                                "reason",
                                "不能重复分配",
                                "assignments",
                                List.of(row(f.first(), f.engineer()), row(assigned, f.engineer()))),
                        UUID.randomUUID().toString()));
        unchanged(f);
    }
}
