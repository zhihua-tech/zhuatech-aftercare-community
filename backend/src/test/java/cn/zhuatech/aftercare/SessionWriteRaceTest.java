package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 会话在写锁等待期间撤销后的实HTTP竞态回归。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:session_write_race;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Session-Race-Test-402!"
        })
class SessionWriteRaceTest {
    @MockitoSpyBean Store s;
    @MockitoBean WechatTransfer gateway;
    @MockitoBean WechatOAuth oauth;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    record Identity(User user, String token) {}

    Identity identity(String role) {
        String id = UUID.randomUUID().toString(),
                token = UUID.randomUUID().toString(),
                tenant = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO"
                    + " ac_user(id,tenant,username,name,password_hash,role,supplier,status,profile)"
                    + " VALUES(?,?,?,?,?,?,?,?,?)",
                id,
                tenant,
                id,
                "会话竞态测试",
                "unused",
                role,
                "RACE-SUP",
                "ACTIVE",
                "{}");
        s.db.update(
                "INSERT INTO ac_session VALUES(?,?,?)",
                hash(token),
                id,
                System.currentTimeMillis() + 600000);
        return new Identity(new User(id, tenant, id, "会话竞态测试", role, "RACE-SUP"), token);
    }

    @AfterEach
    void clear() {
        reset(s);
    }

    HttpResponse<String> send(Identity user, String path, Map<String, Object> body)
            throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path))
                        .header("Authorization", "Bearer " + user.token())
                        .header("Content-Type", "application/json")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .POST(HttpRequest.BodyPublishers.ofString(s.json(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> revokeDuringWait(Identity user, String path, Map<String, Object> body)
            throws Exception {
        return changeDuringWait(
                user,
                path,
                body,
                () -> {
                    s.db.update("DELETE FROM ac_session WHERE user_id=?", user.user().id());
                    s.db.update(
                            "UPDATE ac_user SET status='DISABLED' WHERE id=?", user.user().id());
                });
    }

    HttpResponse<String> changeDuringWait(
            Identity user, String path, Map<String, Object> body, Runnable change)
            throws Exception {
        return waitForCall(() -> send(user, path, body), change);
    }

    HttpResponse<String> waitForCall(Callable<HttpResponse<String>> request, Runnable change)
            throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var once = new AtomicBoolean();
        doAnswer(
                        call -> {
                            if (Thread.currentThread().getName().contains("exec")
                                    && once.compareAndSet(false, true)) {
                                entered.countDown();
                                if (!release.await(10, TimeUnit.SECONDS))
                                    throw new IllegalStateException("测试释放超时");
                            }
                            return call.callRealMethod();
                        })
                .when(s)
                .lock();
        try (var pool = Executors.newSingleThreadExecutor()) {
            var response = pool.submit(request);
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS), "请求未到写锁边界");
                change.run();
            } finally {
                release.countDown();
            }
            return response.get(20, TimeUnit.SECONDS);
        }
    }

    @Test
    void revokedSessionCannotStartWechatBinding() throws Exception {
        var actor = identity("ENGINEER");
        when(oauth.base()).thenReturn("https://test.example/");
        var response =
                revokeDuringWait(
                        actor,
                        "/profile/wechat/start",
                        Map.of("password", "Local-Test-Password-402!"));
        assertEquals(401, response.statusCode(), response.body());
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_wechat_oauth WHERE user_id=?",
                        Integer.class,
                        actor.user().id()));
    }

    @Test
    void revokedSessionCannotConsumeWechatAuthorizationCode() throws Exception {
        var actor = identity("ENGINEER");
        when(oauth.base()).thenReturn("https://test.example/");
        String state = "acw_" + UUID.randomUUID().toString().replace("-", "");
        var response =
                revokeDuringWait(
                        actor,
                        "/profile/wechat/finish",
                        Map.of("state", state, "code", "test-code"));
        assertEquals(401, response.statusCode(), response.body());
        verify(oauth, never()).exchange(anyString());
    }

    @Test
    void revokedAccountCannotUploadAttachment() throws Exception {
        var actor = identity("ADMIN");
        var project = s.insert(actor.user(), "projects", "附件竞态", "ACTIVE", "", "", Map.of());
        String boundary = "RaceUploadBoundary";
        String payload =
                "--"
                        + boundary
                        + "\r\n"
                        + "Content-Disposition: form-data; name=\"file\";"
                        + " filename=\"proof.pdf\"\r\n"
                        + "Content-Type: application/pdf\r\n\r\n"
                        + "%PDF-1.4\n"
                        + "%%EOF\r\n"
                        + "--"
                        + boundary
                        + "--\r\n";
        var response =
                waitForCall(
                        () ->
                                http.send(
                                        HttpRequest.newBuilder(
                                                        URI.create(
                                                                "http://127.0.0.1:"
                                                                        + port
                                                                        + "/api/attachments/"
                                                                        + project.id()))
                                                .header("Authorization", "Bearer " + actor.token())
                                                .header(
                                                        "Content-Type",
                                                        "multipart/form-data; boundary=" + boundary)
                                                .POST(HttpRequest.BodyPublishers.ofString(payload))
                                                .build(),
                                        HttpResponse.BodyHandlers.ofString()),
                        () ->
                                s.db.update(
                                        "DELETE FROM ac_session WHERE user_id=?",
                                        actor.user().id()));
        assertEquals(401, response.statusCode(), response.body());
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_attachment WHERE record_id=?",
                        Integer.class,
                        project.id()));
    }

    @Test
    void revokedAdministratorCannotDisableAnotherAccount() throws Exception {
        var actor = identity("ADMIN");
        var target = identity("ENGINEER");
        s.db.update(
                "UPDATE ac_user SET tenant=? WHERE id=?",
                actor.user().tenant(),
                target.user().id());
        var response =
                revokeDuringWait(
                        actor,
                        "/users/" + target.user().id(),
                        Map.of("version", 0, "status", "DISABLED", "reason", "不应办理"));
        assertEquals(401, response.statusCode(), response.body());
        assertEquals(
                "ACTIVE",
                s.db.queryForObject(
                        "SELECT status FROM ac_user WHERE id=?", String.class, target.user().id()));
    }

    @Test
    void revokedAdminCannotCreateBusinessRecordAfterWaiting() throws Exception {
        var admin = identity("ADMIN");
        var response =
                revokeDuringWait(
                        admin,
                        "/entities/projects",
                        Map.of("title", "不应写入的项目", "customer", "测试", "contact", "测试"));
        assertEquals(401, response.statusCode(), response.body());
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record WHERE tenant=?",
                        Integer.class,
                        admin.user().tenant()));
    }

    @Test
    void expiredSessionCannotWriteWithoutAccountDisable() throws Exception {
        var admin = identity("ADMIN");
        var response =
                changeDuringWait(
                        admin,
                        "/entities/projects",
                        Map.of("title", "不应写入", "customer", "测试", "contact", "测试"),
                        () ->
                                s.db.update(
                                        "UPDATE ac_session SET expires_at=0 WHERE user_id=?",
                                        admin.user().id()));
        assertEquals(401, response.statusCode(), response.body());
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record WHERE tenant=?",
                        Integer.class,
                        admin.user().tenant()));
    }

    @Test
    void roleIsRefreshedAfterWaitingEvenIfSessionStillExists() throws Exception {
        var admin = identity("ADMIN");
        var response =
                changeDuringWait(
                        admin,
                        "/entities/projects",
                        Map.of("title", "不应写入", "customer", "测试", "contact", "测试"),
                        () ->
                                s.db.update(
                                        "UPDATE ac_user SET role='ENGINEER' WHERE id=?",
                                        admin.user().id()));
        assertEquals(403, response.statusCode(), response.body());
    }

    @Test
    void revokedAdministratorCannotCreateAccount() throws Exception {
        var admin = identity("ADMIN");
        String username = "race." + UUID.randomUUID().toString().substring(0, 8);
        var response =
                revokeDuringWait(
                        admin,
                        "/users",
                        Map.of(
                                "username",
                                username,
                                "password",
                                "Race-Only-402-Password!",
                                "name",
                                "不应创建",
                                "role",
                                "ADMIN",
                                "supplier",
                                ""));
        assertEquals(401, response.statusCode(), response.body());
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_user WHERE username=?", Integer.class, username));
    }

    @Test
    void revokedAccountCannotChangeProfileOrPassword() throws Exception {
        var actor = identity("ENGINEER");
        assertEquals(
                401, revokeDuringWait(actor, "/profile", Map.of("phone", "不应写入")).statusCode());
        assertEquals(
                "{}",
                s.db.queryForObject(
                        "SELECT profile FROM ac_user WHERE id=?", String.class, actor.user().id()));
        reset(s);
        actor = identity("ENGINEER");
        assertEquals(
                401,
                revokeDuringWait(
                                actor,
                                "/password",
                                Map.of(
                                        "oldPassword",
                                        "old-password-402",
                                        "password",
                                        "new-password-402"))
                        .statusCode());
        assertEquals(
                "unused",
                s.db.queryForObject(
                        "SELECT password_hash FROM ac_user WHERE id=?",
                        String.class,
                        actor.user().id()));
    }

    @Test
    void revokedEngineerCannotProgressAnOrder() throws Exception {
        var actor = identity("ENGINEER");
        var order =
                s.insert(
                        actor.user(),
                        "orders",
                        "不可推进",
                        "ACCEPTED",
                        actor.user().id(),
                        actor.user().supplier(),
                        Map.of());
        var response =
                revokeDuringWait(
                        actor,
                        "/entities/orders/" + order.id() + "/actions/START",
                        Map.of("version", 0, "reason", "测试开工"));
        assertEquals(401, response.statusCode(), response.body());
        assertEquals("ACCEPTED", s.find(actor.user(), order.id()).status());
    }

    @Test
    void revokedDispatcherCannotRunBatchAssignment() throws Exception {
        var actor = identity("DISPATCHER");
        var order =
                s.insert(
                        actor.user(),
                        "orders",
                        "不可派单",
                        "NEW",
                        "",
                        actor.user().supplier(),
                        Map.of());
        var response =
                revokeDuringWait(
                        actor,
                        "/orders/batch-assign",
                        Map.of(
                                "reason",
                                "测试派单",
                                "assignments",
                                List.of(
                                        Map.of(
                                                "orderId",
                                                order.id(),
                                                "version",
                                                0,
                                                "engineerId",
                                                UUID.randomUUID().toString()))));
        assertEquals(401, response.statusCode(), response.body());
        assertEquals("NEW", s.find(actor.user(), order.id()).status());
    }

    @Test
    void revokedAdministratorCannotCreatePolicy() throws Exception {
        var actor = identity("ADMIN");
        var response =
                revokeDuringWait(
                        actor,
                        "/config/policies",
                        Map.of(
                                "title",
                                "不应创建配置",
                                "reason",
                                "测试",
                                "values",
                                BusinessPolicy.defaults()));
        assertEquals(401, response.statusCode(), response.body());
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record WHERE tenant=? AND kind='policies'",
                        Integer.class,
                        actor.user().tenant()));
    }

    @Test
    void revokedDispatcherCannotStartHandover() throws Exception {
        var actor = identity("DISPATCHER");
        var order =
                s.insert(
                        actor.user(),
                        "orders",
                        "不可冻结",
                        "IN_PROGRESS",
                        "test-owner",
                        actor.user().supplier(),
                        Map.of());
        var response =
                revokeDuringWait(
                        actor,
                        "/handovers",
                        Map.of(
                                "orderId",
                                order.id(),
                                "version",
                                0,
                                "engineerId",
                                UUID.randomUUID().toString(),
                                "progress",
                                "测试",
                                "reason",
                                "测试"));
        assertEquals(401, response.statusCode(), response.body());
        assertFalse(s.find(actor.user(), order.id()).data().containsKey("pendingHandoverId"));
    }

    @Test
    void revokedWarehouseCannotCorrectShipment() throws Exception {
        var actor = identity("WAREHOUSE");
        var part =
                s.insert(
                        actor.user(),
                        "parts",
                        "测试备件",
                        "SHIPPED",
                        "test-owner",
                        "RACE-SUP",
                        Map.of());
        var shipment =
                s.insert(
                        actor.user(),
                        "shipments",
                        "测试发货",
                        "SHIPPED",
                        "test-owner",
                        "RACE-SUP",
                        Map.of("partId", part.id(), "tracking", "原运单", "carrier", "测试"));
        var response =
                revokeDuringWait(
                        actor,
                        "/parts/" + part.id() + "/shipments/" + shipment.id() + "/correct",
                        Map.of("version", 0, "carrier", "测试", "tracking", "不应写入", "reason", "测试"));
        assertEquals(401, response.statusCode(), response.body());
        assertEquals("原运单", s.find(actor.user(), shipment.id()).data().get("tracking"));
    }

    @Test
    void revokedFinanceNeverCallsPaymentGateway() throws Exception {
        var actor = identity("FINANCE");
        when(gateway.enabled()).thenReturn(true);
        var withdrawal =
                s.insert(
                        actor.user(),
                        "withdrawals",
                        "不可发起付款",
                        "APPROVED_NOT_CONFIGURED",
                        "other-owner",
                        "RACE-SUP",
                        Map.of("amount", "10.00"));
        var response =
                revokeDuringWait(
                        actor,
                        "/withdrawals/" + withdrawal.id() + "/payment/PAY",
                        Map.of("version", 0, "reason", "测试付款准备", "recipientVerified", true));
        assertEquals(401, response.statusCode(), response.body());
        assertEquals("APPROVED_NOT_CONFIGURED", s.find(actor.user(), withdrawal.id()).status());
        verify(gateway, never()).request(anyMap(), anyBoolean());
        verify(gateway, never()).payload(any());
    }

    String job(Identity actor) {
        String id = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO"
                    + " ac_integration_job(id,tenant,source,request_key,payload_hash,payload,status,created_at,updated_at,error_text,result_json)"
                    + " VALUES(?,?,?,?,?,?,'FAILED',?,?,?,?)",
                id,
                actor.user().tenant(),
                "test",
                UUID.randomUUID().toString(),
                "digest",
                "{}",
                System.currentTimeMillis(),
                System.currentTimeMillis(),
                "仅测试",
                "{}");
        return id;
    }

    @Test
    void revokedAdministratorCannotRetryIntegration() throws Exception {
        var actor = identity("ADMIN");
        String id = job(actor);
        var response =
                revokeDuringWait(
                        actor,
                        "/integrations/jobs/" + id + "/retry",
                        Map.of("version", 0, "reason", "重试测试"));
        assertEquals(401, response.statusCode(), response.body());
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT attempts FROM ac_integration_job WHERE id=?", Integer.class, id));
    }

    @Test
    void revokedAdministratorCannotCancelIntegration() throws Exception {
        var actor = identity("ADMIN");
        String id = job(actor);
        var response =
                revokeDuringWait(
                        actor,
                        "/integrations/jobs/" + id + "/cancel",
                        Map.of("version", 0, "reason", "取消测试"));
        assertEquals(401, response.statusCode(), response.body());
        assertEquals(
                "FAILED",
                s.db.queryForObject(
                        "SELECT status FROM ac_integration_job WHERE id=?", String.class, id));
    }
}
