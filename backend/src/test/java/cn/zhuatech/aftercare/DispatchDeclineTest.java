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

/** 工程师退回派单不释放服务权益，也不遗留备件或本人权限。知华科技 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:dispatch_decline;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Dispatch-Decline-Test-402!"
        })
class DispatchDeclineTest {
    @Autowired Store s;
    @Autowired Business b;
    @Autowired Workbench workbench;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    record Identity(User user, String token) {}

    record Fixture(Identity dispatcher, Identity engineer, Item order) {}

    Identity identity(String tenant, String role) {
        String id = UUID.randomUUID().toString(), token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO"
                    + " ac_user(id,tenant,username,name,password_hash,role,supplier,status,profile)"
                    + " VALUES(?,?,?,?,?,?,?,?,?)",
                id,
                tenant,
                id,
                "退回派单验收",
                "unused",
                role,
                "SUP-D",
                "ACTIVE",
                "{}");
        s.db.update(
                "INSERT INTO ac_session VALUES(?,?,?)",
                hash(token),
                id,
                System.currentTimeMillis() + 600000);
        return new Identity(new User(id, tenant, id, "退回派单验收", role, "SUP-D"), token);
    }

    Fixture fixture() {
        String tenant = UUID.randomUUID().toString();
        var dispatcher = identity(tenant, "DISPATCHER");
        var engineer = identity(tenant, "ENGINEER");
        var order =
                s.insert(
                        dispatcher.user(),
                        "orders",
                        "退回派单测试",
                        "ASSIGNED",
                        engineer.user().id(),
                        "SUP-D",
                        Map.of(
                                "appointmentStart",
                                "2030-02-03T09:00",
                                "appointmentEnd",
                                "2030-02-03T10:00",
                                "contractId",
                                "TEST-CONTRACT"));
        return new Fixture(dispatcher, engineer, order);
    }

    HttpResponse<String> request(Identity actor, String path, Object body, String key)
            throws Exception {
        var r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path));
        if (actor != null) r.header("Authorization", "Bearer " + actor.token());
        if (body != null)
            r.header("Content-Type", "application/json")
                    .header("Idempotency-Key", key)
                    .POST(HttpRequest.BodyPublishers.ofString(s.json(body)));
        return http.send(r.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> action(
            Identity actor, Item order, String action, String reason, String key) throws Exception {
        return request(
                actor,
                "/entities/orders/" + order.id() + "/actions/" + action,
                Map.of("version", order.version(), "reason", reason),
                key);
    }

    void status(int expected, HttpResponse<String> response) {
        assertEquals(expected, response.statusCode(), response.body());
    }

    @Test
    void declineReturnsToDispatchFreesAppointmentAndRemovesOldOwnerScope() throws Exception {
        var f = fixture();
        String key = UUID.randomUUID().toString();
        var response = action(f.engineer(), f.order(), "DECLINE", "本人排期无法到场", key);
        status(200, response);
        Item declined = s.find(f.dispatcher().user(), f.order().id());
        assertEquals("NEW", declined.status());
        assertEquals("", declined.owner());
        assertEquals("本人排期无法到场", declined.data().get("lastDeclineReason"));
        assertEquals(f.engineer().user().id(), declined.data().get("lastDeclinedBy"));
        assertEquals(1, ((Number) declined.data().get("declineCount")).intValue());
        assertEquals(
                1,
                s.referenceCount(
                        f.dispatcher().user(),
                        "orders",
                        "contractId",
                        "TEST-CONTRACT",
                        "CANCELLED"));
        status(404, request(f.engineer(), "/entities/orders/" + declined.id(), null, "unused"));
        assertEquals(
                1,
                ((Number) workbench.tasks(f.dispatcher().user(), "dispatch", 1).get("total"))
                        .intValue());
        assertEquals(
                0,
                ((Number) workbench.tasks(f.engineer().user(), "accept", 1).get("total"))
                        .intValue());
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_schedule WHERE tenant=? AND engineer_id=?",
                        Long.class,
                        f.engineer().user().tenant(),
                        f.engineer().user().id()));
        var next = identity(f.engineer().user().tenant(), "ENGINEER");
        Item reassigned =
                (Item)
                        b.mutate(
                                f.dispatcher().user(),
                                UUID.randomUUID().toString(),
                                "orders",
                                declined.id(),
                                "ASSIGN",
                                Map.of(
                                        "version",
                                        declined.version(),
                                        "reason",
                                        "调度复核重新安排",
                                        "engineerId",
                                        next.user().id()));
        status(200, action(next, reassigned, "ACCEPT", "已核对排期", UUID.randomUUID().toString()));
        var replay = action(f.engineer(), f.order(), "DECLINE", "本人排期无法到场", key);
        status(200, replay);
        assertEquals(
                Set.of("id", "action", "applied", "accessEnded"), s.map(replay.body()).keySet());
        assertEquals(true, s.map(replay.body()).get("accessEnded"));
        assertFalse(replay.body().contains("appointment"));
        assertEquals("ACCEPTED", s.find(f.dispatcher().user(), declined.id()).status());
        assertEquals(next.user().id(), s.find(f.dispatcher().user(), declined.id()).owner());
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE target_id=? AND"
                                + " action='DECLINE_orders'",
                        Long.class,
                        declined.id()));
    }

    @Test
    void roleTenantAndOwnerAreEnforced() throws Exception {
        var f = fixture();
        for (String role :
                List.of("ADMIN", "DISPATCHER", "REVIEWER", "WAREHOUSE", "FINANCE", "SUPPLIER"))
            status(
                    403,
                    action(
                            identity(f.engineer().user().tenant(), role),
                            f.order(),
                            "DECLINE",
                            "越权退回",
                            UUID.randomUUID().toString()));
        status(
                404,
                action(
                        identity(f.engineer().user().tenant(), "ENGINEER"),
                        f.order(),
                        "DECLINE",
                        "非本人",
                        UUID.randomUUID().toString()));
        status(
                404,
                action(
                        identity(UUID.randomUUID().toString(), "ENGINEER"),
                        f.order(),
                        "DECLINE",
                        "跨租户",
                        UUID.randomUUID().toString()));
        status(401, action(null, f.order(), "DECLINE", "未登录", UUID.randomUUID().toString()));
        assertEquals("ASSIGNED", s.find(f.dispatcher().user(), f.order().id()).status());
    }

    @Test
    void acceptedAndPendingPartsCannotBeAbandoned() throws Exception {
        var f = fixture();
        status(200, action(f.engineer(), f.order(), "ACCEPT", "接单", UUID.randomUUID().toString()));
        var accepted = s.find(f.dispatcher().user(), f.order().id());
        status(
                400,
                action(
                        f.engineer(),
                        accepted,
                        "DECLINE",
                        "已接单后试图退回",
                        UUID.randomUUID().toString()));
        assertEquals("ACCEPTED", s.find(f.dispatcher().user(), accepted.id()).status());
        var g = fixture();
        s.insert(
                g.dispatcher().user(),
                "parts",
                "历史备件申请",
                "REQUESTED",
                g.engineer().user().id(),
                "SUP-D",
                Map.of("orderId", g.order().id()));
        status(
                400,
                action(
                        g.engineer(),
                        g.order(),
                        "DECLINE",
                        "已有责任不能丢弃",
                        UUID.randomUUID().toString()));
        assertEquals("ASSIGNED", s.find(g.dispatcher().user(), g.order().id()).status());
    }

    @Test
    void requiredReasonVersionAndHandoverFreezeAreEnforced() throws Exception {
        var f = fixture();
        status(400, action(f.engineer(), f.order(), "DECLINE", " ", UUID.randomUUID().toString()));
        status(
                409,
                request(
                        f.engineer(),
                        "/entities/orders/" + f.order().id() + "/actions/DECLINE",
                        Map.of("version", 99, "reason", "旧版本"),
                        UUID.randomUUID().toString()));
        var d = new LinkedHashMap<>(f.order().data());
        d.put("pendingHandoverId", UUID.randomUUID().toString());
        var frozen =
                s.save(
                        f.dispatcher().user(),
                        f.order(),
                        "ASSIGNED",
                        f.engineer().user().id(),
                        d,
                        "TEST_FREEZE");
        status(
                400,
                action(f.engineer(), frozen, "DECLINE", "交接期间禁止退回", UUID.randomUUID().toString()));
    }

    @Test
    void concurrentAcceptAndDeclineHaveOneWinner() throws Exception {
        var f = fixture();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var gate = new CountDownLatch(1);
            var accept =
                    pool.submit(
                            () -> {
                                gate.await();
                                return action(
                                        f.engineer(),
                                        f.order(),
                                        "ACCEPT",
                                        "并发接单",
                                        UUID.randomUUID().toString());
                            });
            var decline =
                    pool.submit(
                            () -> {
                                gate.await();
                                return action(
                                        f.engineer(),
                                        f.order(),
                                        "DECLINE",
                                        "并发退回",
                                        UUID.randomUUID().toString());
                            });
            gate.countDown();
            var codes =
                    new ArrayList<>(
                            List.of(
                                    accept.get(20, TimeUnit.SECONDS).statusCode(),
                                    decline.get(20, TimeUnit.SECONDS).statusCode()));
            Collections.sort(codes);
            assertTrue(
                    codes.equals(List.of(200, 409)) || codes.equals(List.of(200, 404)),
                    codes.toString());
        }
        assertEquals(
                f.order().version() + 1, s.find(f.dispatcher().user(), f.order().id()).version());
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE target_id=? AND action IN"
                                + " ('ACCEPT_orders','DECLINE_orders')",
                        Long.class,
                        f.order().id()));
    }
}
