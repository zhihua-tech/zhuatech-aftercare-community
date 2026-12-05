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

/** 工单交接 HTTP 事务、并发及隔离测试。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:handover_http;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Handover-Http-284!"
        })
class HandoverHttpTest {
    @Autowired Store s;
    @Autowired WorkflowView workflow;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    record Identity(User user, String token) {}

    record Fixture(Identity admin, Identity from, Identity to, Item order, Item part) {}

    Identity identity(String role, String tenant, String supplier) {
        String id = UUID.randomUUID().toString(), token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO ac_user"
                    + " (id,tenant,username,name,password_hash,role,supplier,status,profile) VALUES"
                    + " (?,?,?,?,?,?,?,?,?)",
                id,
                tenant,
                id,
                "交接测试",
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
        return new Identity(new User(id, tenant, id, "交接测试", role, supplier), token);
    }

    Fixture fixture() {
        String tenant = UUID.randomUUID().toString();
        Identity a = identity("ADMIN", tenant, ""),
                f = identity("ENGINEER", tenant, "SUP"),
                t = identity("ENGINEER", tenant, "SUP");
        Item order =
                s.insert(
                        a.user(),
                        "orders",
                        "HTTP交接",
                        "IN_PROGRESS",
                        f.user().id(),
                        "SUP",
                        Map.of("problem", "故障"));
        Item part =
                s.insert(
                        a.user(),
                        "parts",
                        "待交接备件",
                        "SHIPPED",
                        f.user().id(),
                        "SUP",
                        Map.of(
                                "orderId",
                                order.id(),
                                "sku",
                                "P1",
                                "requested",
                                2,
                                "shipped",
                                2,
                                "used",
                                0,
                                "returned",
                                0));
        return new Fixture(a, f, t, order, part);
    }

    HttpResponse<String> call(
            Identity who, String method, String path, Map<String, Object> body, String key)
            throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path));
        if (who != null) b.header("Authorization", "Bearer " + who.token());
        if (key != null) b.header("Idempotency-Key", key);
        if (method.equals("GET")) b.GET();
        else
            b.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(s.json(body)));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    Map<String, Object> request(Fixture f) {
        return Map.of(
                "orderId",
                f.order().id(),
                "version",
                f.order().version(),
                "engineerId",
                f.to().user().id(),
                "progress",
                "已登记备件清单",
                "reason",
                "调度交接");
    }

    Item parse(HttpResponse<String> r) {
        assertEquals(200, r.statusCode(), r.body());
        return s.mapper.readValue(r.body(), Item.class);
    }

    Item create(Fixture f) throws Exception {
        return parse(
                call(f.admin(), "POST", "/handovers", request(f), UUID.randomUUID().toString()));
    }

    HttpResponse<String> act(Identity who, Item item, String action, String key) throws Exception {
        return call(
                who,
                "POST",
                "/handovers/" + item.id() + "/" + action,
                Map.of("version", item.version(), "reason", "逐项清点确认", "acknowledged", true),
                key);
    }

    Item release(Fixture f, Item h) throws Exception {
        return parse(act(f.from(), h, "RELEASE", UUID.randomUUID().toString()));
    }

    @Test
    void authenticationAndIsolationApplyToDetailListsAndMutation() throws Exception {
        var f = fixture();
        var h = create(f);
        assertEquals(401, call(null, "GET", "/handovers", null, null).statusCode());
        assertEquals(
                403,
                call(
                                identity("FINANCE", f.admin().user().tenant(), ""),
                                "GET",
                                "/handovers",
                                null,
                                null)
                        .statusCode());
        Identity stranger = identity("ENGINEER", f.admin().user().tenant(), "SUP");
        assertEquals(404, call(stranger, "GET", "/handovers/" + h.id(), null, null).statusCode());
        assertEquals(
                0,
                ((Number)
                                s.map(call(stranger, "GET", "/handovers", null, null).body())
                                        .get("total"))
                        .intValue());
        assertEquals(
                404,
                call(
                                identity("ADMIN", UUID.randomUUID().toString(), ""),
                                "GET",
                                "/handovers/" + h.id(),
                                null,
                                null)
                        .statusCode());
        assertEquals(400, call(f.admin(), "GET", "/handovers?page=0", null, null).statusCode());
        assertEquals(
                400, call(f.admin(), "GET", "/handovers?status=INVALID", null, null).statusCode());
        assertEquals(403, act(f.to(), h, "RELEASE", UUID.randomUUID().toString()).statusCode());
        assertEquals("REQUESTED", s.find(f.admin().user(), h.id()).status());
    }

    @Test
    void completeViaHttpTransfersBothRecordsAndWorkbenchPermissions() throws Exception {
        var f = fixture();
        var h = create(f);
        assertEquals(
                true,
                workflow.describe(f.from().user(), s.find(f.from().user(), f.part().id()))
                        .get("handoverPending"));
        Item released = release(f, h);
        var response = act(f.to(), released, "ACCEPT", UUID.randomUUID().toString());
        assertEquals("COMPLETE", parse(response).status());
        assertEquals(f.to().user().id(), s.find(f.admin().user(), f.order().id()).owner());
        assertEquals(f.to().user().id(), s.find(f.admin().user(), f.part().id()).owner());
        assertEquals(
                404,
                call(f.from(), "GET", "/entities/orders/" + f.order().id(), null, null)
                        .statusCode());
        assertEquals(
                200,
                call(f.to(), "GET", "/entities/orders/" + f.order().id(), null, null).statusCode());
        assertEquals(
                false,
                workflow.describe(f.to().user(), s.find(f.to().user(), f.part().id()))
                        .get("handoverPending"));
        assertTrue(
                call(f.to(), "GET", "/handovers/" + h.id(), null, null)
                        .body()
                        .contains("HANDOVER_ACCEPT"));
    }

    @Test
    void parallelRequestsCreateOnlyOneHandover() throws Exception {
        var f = fixture();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var go = new CountDownLatch(1);
            Callable<Integer> task =
                    () -> {
                        go.await();
                        return call(
                                        f.admin(),
                                        "POST",
                                        "/handovers",
                                        request(f),
                                        UUID.randomUUID().toString())
                                .statusCode();
                    };
            var a = pool.submit(task);
            var b = pool.submit(task);
            go.countDown();
            var statuses = new ArrayList<>(List.of(a.get(), b.get()));
            Collections.sort(statuses);
            assertEquals(200, statuses.getFirst());
            assertTrue(Set.of(400, 409).contains(statuses.getLast()), statuses.toString());
        }
        assertEquals(
                1L,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record WHERE tenant=? AND kind='handovers'",
                        Long.class,
                        f.admin().user().tenant()));
    }

    @Test
    void parallelAcceptanceReplayReturnsSameResultWithoutDuplicateTransfer() throws Exception {
        var f = fixture();
        var h = release(f, create(f));
        String key = UUID.randomUUID().toString();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var go = new CountDownLatch(1);
            Callable<Integer> task =
                    () -> {
                        go.await();
                        return act(f.to(), h, "ACCEPT", key).statusCode();
                    };
            var a = pool.submit(task);
            var b = pool.submit(task);
            go.countDown();
            assertEquals(200, a.get());
            assertEquals(200, b.get());
        }
        assertEquals(f.part().version() + 1, s.find(f.admin().user(), f.part().id()).version());
        assertEquals(
                1L,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE target_id=? AND"
                            + " action='HANDOVER_ACCEPT'",
                        Long.class,
                        h.id()));
    }

    @Test
    void competingAcceptAndDisputeCannotBothCommit() throws Exception {
        var f = fixture();
        var h = release(f, create(f));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var go = new CountDownLatch(1);
            var a =
                    pool.submit(
                            () -> {
                                go.await();
                                return act(f.to(), h, "ACCEPT", UUID.randomUUID().toString())
                                        .statusCode();
                            });
            var b =
                    pool.submit(
                            () -> {
                                go.await();
                                return act(f.to(), h, "DISPUTE", UUID.randomUUID().toString())
                                        .statusCode();
                            });
            go.countDown();
            var codes = new ArrayList<>(List.of(a.get(), b.get()));
            Collections.sort(codes);
            assertEquals(List.of(200, 409), codes);
        }
        var finalH = s.find(f.admin().user(), h.id());
        var order = s.find(f.admin().user(), f.order().id());
        var part = s.find(f.admin().user(), f.part().id());
        assertEquals(
                finalH.status().equals("COMPLETE") ? f.to().user().id() : f.from().user().id(),
                order.owner());
        assertEquals(order.owner(), part.owner());
        assertEquals(
                finalH.status().equals("COMPLETE"),
                text(order.data(), "pendingHandoverId").isBlank());
    }

    @Test
    void repeatedAcceptanceIsIdempotentAndStaleRequestCannotDuplicateAudit() throws Exception {
        var f = fixture();
        var h = release(f, create(f));
        String key = UUID.randomUUID().toString();
        assertEquals(200, act(f.to(), h, "ACCEPT", key).statusCode());
        long version = s.find(f.admin().user(), f.part().id()).version();
        assertEquals(200, act(f.to(), h, "ACCEPT", key).statusCode());
        assertEquals(version, s.find(f.admin().user(), f.part().id()).version());
        assertEquals(409, act(f.to(), h, "ACCEPT", UUID.randomUUID().toString()).statusCode());
        assertEquals(
                1L,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE target_id=? AND"
                                + " action='HANDOVER_ACCEPT'",
                        Long.class,
                        h.id()));
    }

    @Test
    void newScheduleConflictAfterReleaseCannotPartiallyTransfer() throws Exception {
        var f = fixture();
        var d = new LinkedHashMap<>(f.order().data());
        d.put("appointmentStart", "2030-01-15T09:00");
        d.put("appointmentEnd", "2030-01-15T10:00");
        Item scheduled =
                s.save(
                        f.admin().user(),
                        f.order(),
                        f.order().status(),
                        f.order().owner(),
                        d,
                        "TEST_ONLY");
        f = new Fixture(f.admin(), f.from(), f.to(), scheduled, f.part());
        var h = release(f, create(f));
        s.insert(f.admin().user(), "orders", "另一预约工单", "ACCEPTED", f.to().user().id(), "SUP", d);
        assertEquals(400, act(f.to(), h, "ACCEPT", UUID.randomUUID().toString()).statusCode());
        assertEquals("WAIT_RECEIPT", s.find(f.admin().user(), h.id()).status());
        assertEquals(f.from().user().id(), s.find(f.admin().user(), f.order().id()).owner());
        assertEquals(f.from().user().id(), s.find(f.admin().user(), f.part().id()).owner());
        assertEquals(
                h.id(), text(s.find(f.admin().user(), f.order().id()).data(), "pendingHandoverId"));
    }
}
