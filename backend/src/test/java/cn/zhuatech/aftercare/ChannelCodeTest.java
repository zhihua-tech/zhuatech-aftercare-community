package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** 渠道编码判重与工单关联选择一致，保留停用历史。知华科技 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:channel_code;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Channel-Code-Test-402!"
        })
class ChannelCodeTest {
    @Autowired Store s;
    @Autowired Business b;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    record Identity(User user, String token) {}

    Identity identity(String tenant, String role) {
        String id = UUID.randomUUID().toString(), token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO"
                    + " ac_user(id,tenant,username,name,password_hash,role,supplier,status,profile)"
                    + " VALUES(?,?,?,?,?,?,?,?,?)",
                id,
                tenant,
                id,
                "渠道验收",
                "unused",
                role,
                "",
                "ACTIVE",
                "{}");
        s.db.update(
                "INSERT INTO ac_session VALUES(?,?,?)",
                hash(token),
                id,
                System.currentTimeMillis() + 600000);
        return new Identity(new User(id, tenant, id, "渠道验收", role, ""), token);
    }

    Identity admin() {
        return identity(UUID.randomUUID().toString(), "ADMIN");
    }

    Map<String, Object> body(String code) {
        return Map.of("title", "同名业务渠道", "code", code, "contact", "测试渠道联系人");
    }

    Item create(Identity actor, String code) {
        return (Item)
                b.mutate(
                        actor.user(),
                        UUID.randomUUID().toString(),
                        "channels",
                        null,
                        "CREATE",
                        body(code));
    }

    HttpResponse<String> request(Identity actor, String path, Object body, String key)
            throws Exception {
        var r =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path))
                        .header("Authorization", "Bearer " + actor.token());
        if (body != null)
            r.header("Content-Type", "application/json")
                    .header("Idempotency-Key", key)
                    .POST(HttpRequest.BodyPublishers.ofString(s.json(body)));
        return http.send(r.build(), HttpResponse.BodyHandlers.ofString());
    }

    void status(int code, HttpResponse<String> r) {
        assertEquals(code, r.statusCode(), r.body());
    }

    @Test
    void duplicatesIncludeCaseFullwidthWhitespaceAndDisabledCode() {
        var actor = admin();
        var channel = create(actor, "East-001");
        for (String code : List.of("East-001", "east-001", "ＥＡＳＴ－００１", " East-001 "))
            assertThrows(RuntimeException.class, () -> create(actor, code));
        b.mutate(
                actor.user(),
                UUID.randomUUID().toString(),
                "channels",
                channel.id(),
                "DISABLE",
                Map.of("version", channel.version(), "reason", "测试停用"));
        assertThrows(RuntimeException.class, () -> create(actor, "EAST-001"));
        assertEquals(
                1, ((Number) b.list(actor.user(), "channels", 1, "", "").get("total")).intValue());
    }

    @Test
    void sameCodeInAnotherTenantAndDifferentCodesRemainIndependent() {
        var a = admin();
        var first = create(a, "COMMON-001");
        var second = create(a, "COMMON-002");
        var other = create(admin(), "COMMON-001");
        assertNotEquals(first.id(), second.id());
        assertNotEquals(first.id(), other.id());
        assertEquals(2, ((Number) b.list(a.user(), "channels", 1, "", "").get("total")).intValue());
    }

    @Test
    void listOptionsAndExportSearchByCodeAndDistinguishEqualNames() throws Exception {
        var a = admin();
        create(a, "SEARCH%_CODE");
        create(a, "SEARCH-other-CODE");
        String query = URLEncoder.encode("%_", StandardCharsets.UTF_8);
        var list = request(a, "/entities/channels?q=" + query, null, "unused");
        status(200, list);
        assertEquals(1, ((Number) s.map(list.body()).get("total")).intValue());
        var options = request(a, "/options/channels?q=" + query, null, "unused");
        status(200, options);
        assertEquals(1, ((Number) s.map(options.body()).get("total")).intValue());
        assertTrue(options.body().contains("同名业务渠道 · SEARCH%_CODE"));
        var csv = request(a, "/export/channels?q=" + query, null, "unused");
        status(200, csv);
        assertTrue(csv.body().contains("SEARCH%_CODE"));
        assertFalse(csv.body().contains("SEARCH-other-CODE"));
    }

    @Test
    void normalizerUsesStableKeysWithoutExposingInternalLookupInRecord() {
        assertEquals(
                RecordReferences.channelCodeKey("East-001"),
                RecordReferences.channelCodeKey("ＥＡＳＴ－００１"));
        assertEquals(64, RecordReferences.channelCodeKey("华东渠道").length());
        var a = admin();
        var channel = create(a, "华东渠道");
        assertFalse(channel.data().containsKey("channelCodeKey"));
        assertEquals(
                1,
                s.referenceCount(
                        a.user(),
                        "channels",
                        "channelCodeKey",
                        RecordReferences.channelCodeKey("华东渠道"),
                        ""));
    }

    @Test
    void concurrentCreateHasSingleWinnerAndReplayDoesNotDuplicate() throws Exception {
        var a = admin();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var gate = new CountDownLatch(1);
            var first =
                    pool.submit(
                            () -> {
                                gate.await();
                                return request(
                                        a,
                                        "/entities/channels",
                                        body("RACE-001"),
                                        UUID.randomUUID().toString());
                            });
            var second =
                    pool.submit(
                            () -> {
                                gate.await();
                                return request(
                                        a,
                                        "/entities/channels",
                                        body("race-001"),
                                        UUID.randomUUID().toString());
                            });
            gate.countDown();
            var codes =
                    new ArrayList<>(
                            List.of(
                                    first.get(20, TimeUnit.SECONDS).statusCode(),
                                    second.get(20, TimeUnit.SECONDS).statusCode()));
            Collections.sort(codes);
            assertEquals(List.of(200, 400), codes);
        }
        String key = UUID.randomUUID().toString();
        var first = request(a, "/entities/channels", body("REPLAY-001"), key);
        status(200, first);
        var second = request(a, "/entities/channels", body("REPLAY-001"), key);
        status(200, second);
        assertEquals(s.map(first.body()), s.map(second.body()));
        assertEquals(2, ((Number) b.list(a.user(), "channels", 1, "", "").get("total")).intValue());
    }

    @Test
    void rolesAndImmutableCodesRemainProtected() throws Exception {
        var a = admin();
        var channel = create(a, "LOCKED-001");
        var dispatcher = identity(a.user().tenant(), "DISPATCHER");
        status(
                403,
                request(
                        dispatcher,
                        "/entities/channels",
                        body("FORBIDDEN"),
                        UUID.randomUUID().toString()));
        status(200, request(dispatcher, "/options/channels?q=LOCKED-001", null, "unused"));
        assertThrows(
                RuntimeException.class,
                () ->
                        b.mutate(
                                a.user(),
                                UUID.randomUUID().toString(),
                                "channels",
                                channel.id(),
                                "UPDATE",
                                Map.of(
                                        "version",
                                        channel.version(),
                                        "reason",
                                        "试图修改编码",
                                        "title",
                                        "同名业务渠道",
                                        "contact",
                                        "新的联系人",
                                        "code",
                                        "NEW-CODE")));
        assertEquals("LOCKED-001", s.find(a.user(), channel.id()).data().get("code"));
    }
}
