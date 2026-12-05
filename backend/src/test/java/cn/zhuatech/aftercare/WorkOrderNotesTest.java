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

/**
 * 工单过程记录的实 HTTP、数据隔离、证据、更正及并发回归。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:work_notes;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Work-Notes-Test-402!"
        })
class WorkOrderNotesTest {
    @Autowired Store s;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    record Identity(User user, String token) {}

    record Fixture(
            Identity admin, Identity engineer, Identity other, Identity supplier, Item order) {}

    Identity identity(String tenant, String role, String supplier) {
        String id = UUID.randomUUID().toString(), token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO"
                    + " ac_user(id,tenant,username,name,password_hash,role,supplier,status,profile)"
                    + " VALUES(?,?,?,?,?,?,?,?,?)",
                id,
                tenant,
                id,
                "过程记录验收",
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
        return new Identity(new User(id, tenant, id, "过程记录验收", role, supplier), token);
    }

    Fixture fixture() {
        String tenant = UUID.randomUUID().toString();
        var admin = identity(tenant, "ADMIN", "");
        var engineer = identity(tenant, "ENGINEER", "NOTE-SUP");
        var other = identity(tenant, "ENGINEER", "NOTE-SUP");
        var supplier = identity(tenant, "SUPPLIER", "NOTE-SUP");
        Item order =
                s.insert(
                        admin.user(),
                        "orders",
                        "记录验收工单",
                        "IN_PROGRESS",
                        engineer.user().id(),
                        "NOTE-SUP",
                        Map.of("problem", "设备故障", "hours", 2));
        return new Fixture(admin, engineer, other, supplier, order);
    }

    String path(Fixture f) {
        return "/orders/" + f.order().id() + "/notes";
    }

    HttpResponse<String> request(Identity actor, String path, Object body, String key)
            throws Exception {
        var builder =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path));
        if (actor != null) builder.header("Authorization", "Bearer " + actor.token());
        if (body != null)
            builder.header("Content-Type", "application/json")
                    .header("Idempotency-Key", key)
                    .POST(HttpRequest.BodyPublishers.ofString(s.json(body)));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    Map<String, Object> payload(long version) {
        return new LinkedHashMap<>(
                Map.of(
                        "orderVersion",
                        version,
                        "category",
                        "DIAGNOSIS",
                        "note",
                        "检查接口后定位为接触不良，等待更换备件。",
                        "attachments",
                        List.of()));
    }

    HttpResponse<String> append(Fixture f, Identity actor, Map<String, Object> body)
            throws Exception {
        return request(actor, path(f), body, UUID.randomUUID().toString());
    }

    Map<String, Object> ok(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body());
        return s.map(response.body());
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> item(Map<String, Object> response) {
        return (Map<String, Object>) response.get("item");
    }

    long count(Fixture f) {
        return s.db.queryForObject(
                "SELECT COUNT(*) FROM ac_record WHERE tenant=? AND kind='worklogs'",
                Long.class,
                f.admin().user().tenant());
    }

    Item latest(Fixture f) {
        return s.find(f.admin().user(), f.order().id());
    }

    void status(Fixture f, String status, Map<String, Object> extra) {
        var o = latest(f);
        var data = new LinkedHashMap<>(o.data());
        data.putAll(extra);
        s.save(f.admin().user(), o, status, o.owner(), data, "TEST_STATE");
    }

    String attachment(Fixture f, Item parent) {
        String id = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO"
                    + " ac_attachment(id,record_id,tenant,name,mime,size_bytes,content,uploaded_by,created_at)"
                    + " VALUES(?,?,?,?,?,?,?,?,?)",
                id,
                parent.id(),
                f.admin().user().tenant(),
                "现场.txt",
                "text/plain",
                3,
                new byte[] {1, 2, 3},
                f.engineer().user().id(),
                System.currentTimeMillis());
        return id;
    }

    @Test
    void appendPreservesBusinessStateAndDoesNotCreateMoney() throws Exception {
        var f = fixture();
        var body = ok(append(f, f.engineer(), payload(0)));
        var note = item(body);
        assertEquals("RECORDED", note.get("status"));
        assertEquals(f.engineer().user().id(), note.get("owner"));
        var order = latest(f);
        assertEquals(1, order.version());
        assertEquals("IN_PROGRESS", order.status());
        assertEquals(2, ((Number) order.data().get("hours")).intValue());
        assertEquals(f.engineer().user().id(), order.data().get("lastProgressBy"));
        assertTrue(order.data().containsKey("lastProgressAt"));
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record WHERE tenant=? AND kind IN"
                            + " ('fees','bills','withdrawals')",
                        Integer.class,
                        f.admin().user().tenant()));
        var listing = ok(request(f.engineer(), path(f), null, null));
        assertEquals(1, ((Number) listing.get("total")).intValue());
        assertEquals(true, listing.get("canWrite"));
    }

    @Test
    void permissionsUseParentNotHistoricalNoteOwnership() throws Exception {
        var f = fixture();
        ok(append(f, f.engineer(), payload(0)));
        assertEquals(401, request(null, path(f), null, null).statusCode());
        assertEquals(404, request(f.other(), path(f), null, null).statusCode());
        assertEquals(404, append(f, f.other(), payload(1)).statusCode());
        assertEquals(false, ok(request(f.supplier(), path(f), null, null)).get("canWrite"));
        assertEquals(403, append(f, f.supplier(), payload(1)).statusCode());
        assertEquals(
                404,
                request(identity(UUID.randomUUID().toString(), "ADMIN", ""), path(f), null, null)
                        .statusCode());
        assertEquals(
                404,
                request(
                                identity(f.admin().user().tenant(), "SUPPLIER", "OTHER"),
                                path(f),
                                null,
                                null)
                        .statusCode());
    }

    @Test
    void nonOperatorsReadButCannotWrite() throws Exception {
        var f = fixture();
        for (String role : List.of("FINANCE", "WAREHOUSE", "REVIEWER")) {
            var user = identity(f.admin().user().tenant(), role, "");
            assertEquals(false, ok(request(user, path(f), null, null)).get("canWrite"));
            assertEquals(403, append(f, user, payload(0)).statusCode());
        }
    }

    @Test
    void assignedEngineerMustAcceptBeforeRecording() throws Exception {
        var f = fixture();
        status(f, "ASSIGNED", Map.of());
        assertEquals(403, append(f, f.engineer(), payload(1)).statusCode());
        var dispatcher = identity(f.admin().user().tenant(), "DISPATCHER", "");
        ok(append(f, dispatcher, payload(1)));
        assertEquals(1, count(f));
    }

    @Test
    void frozenStatesAndHandoverRejectAllWrites() throws Exception {
        for (String status : List.of("CLOSED", "CANCELLED", "PENDING_REVIEW")) {
            var f = fixture();
            status(f, status, Map.of());
            assertEquals(403, append(f, f.admin(), payload(1)).statusCode());
            assertEquals(0, count(f));
        }
        var f = fixture();
        status(f, "IN_PROGRESS", Map.of("pendingHandoverId", "handover"));
        assertEquals(403, append(f, f.admin(), payload(1)).statusCode());
        assertEquals(0, count(f));
    }

    @Test
    void idempotencyReturnsOriginalResultWithoutDuplicateRecords() throws Exception {
        var f = fixture();
        String key = UUID.randomUUID().toString();
        var body = payload(0);
        var first = ok(request(f.engineer(), path(f), body, key));
        var again = ok(request(f.engineer(), path(f), body, key));
        assertEquals(first, again);
        assertEquals(1, count(f));
        assertEquals(1, latest(f).version());
        body.put("note", "其他内容");
        assertEquals(400, request(f.engineer(), path(f), body, key).statusCode());
        assertEquals(1, count(f));
    }

    @Test
    void staleVersionRollsBackNoteAndReceipt() throws Exception {
        var f = fixture();
        status(f, "IN_PROGRESS", Map.of("problem", "已修改"));
        String key = UUID.randomUUID().toString();
        assertEquals(409, request(f.engineer(), path(f), payload(0), key).statusCode());
        assertEquals(0, count(f));
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_receipt WHERE actor_id=? AND request_key=?",
                        Integer.class,
                        f.engineer().user().id(),
                        key));
        assertEquals("已修改", latest(f).data().get("problem"));
    }

    @Test
    void correctionsPreserveOriginalAndRequireReasonAndOwnership() throws Exception {
        var f = fixture();
        String id = item(ok(append(f, f.engineer(), payload(0)))).get("id").toString();
        var body = payload(1);
        body.put("correctsId", id);
        body.put("correctionVersion", 0);
        body.put("correctionReason", "现场复测后修正故障描述");
        body.put("note", "故障实际为线缆断路。");
        assertEquals(403, append(f, f.admin(), body).statusCode());
        assertEquals(1, count(f));
        String corrected = item(ok(append(f, f.engineer(), body))).get("id").toString();
        var old = s.find(f.admin().user(), id);
        assertEquals("SUPERSEDED", old.status());
        assertEquals(payload(0).get("note"), old.data().get("note"));
        assertEquals(corrected, old.data().get("supersededBy"));
        body.put("orderVersion", 2);
        assertEquals(400, append(f, f.engineer(), body).statusCode());
        assertEquals(2, count(f));
    }

    @Test
    void badCorrectionHasNoPartialWrites() throws Exception {
        var f = fixture();
        String id = item(ok(append(f, f.engineer(), payload(0)))).get("id").toString();
        var body = payload(1);
        body.put("correctsId", id);
        body.put("correctionVersion", 0);
        body.put("correctionReason", " ");
        assertEquals(400, append(f, f.engineer(), body).statusCode());
        body.put("correctionReason", "修正");
        body.put("correctionVersion", 10);
        assertEquals(409, append(f, f.engineer(), body).statusCode());
        assertEquals("RECORDED", s.find(f.admin().user(), id).status());
        assertEquals(1, count(f));
        assertEquals(1, latest(f).version());
    }

    @Test
    void evidenceIsRestrictedToCurrentOrderAndSnapshotHasNoFileContent() throws Exception {
        var f = fixture();
        String file = attachment(f, f.order());
        var body = payload(0);
        body.put("attachments", List.of(file));
        var saved = ok(append(f, f.engineer(), body));
        String json = s.json(saved);
        assertTrue(json.contains("现场.txt"));
        assertFalse(json.contains("uploaded_by"));
        assertFalse(json.contains("content"));
        var foreign =
                s.insert(
                        f.admin().user(),
                        "orders",
                        "其他工单",
                        "IN_PROGRESS",
                        f.engineer().user().id(),
                        "NOTE-SUP",
                        Map.of());
        String other = attachment(f, foreign);
        body.put("orderVersion", 1);
        body.put("attachments", List.of(other));
        assertEquals(400, append(f, f.engineer(), body).statusCode());
        body.put("attachments", List.of(file, file));
        assertEquals(400, append(f, f.engineer(), body).statusCode());
        body.put("attachments", List.of("1", "2", "3", "4", "5", "6"));
        assertEquals(400, append(f, f.engineer(), body).statusCode());
        assertEquals(1, count(f));
    }

    @Test
    void forgedAndMalformedFieldsAreRejected() throws Exception {
        var f = fixture();
        var body = payload(0);
        body.put("authorName", "冒充管理员");
        assertEquals(400, append(f, f.engineer(), body).statusCode());
        body = payload(0);
        body.put("category", "MONEY");
        assertEquals(400, append(f, f.engineer(), body).statusCode());
        body = payload(0);
        body.put("note", "x".repeat(3001));
        assertEquals(400, append(f, f.engineer(), body).statusCode());
        body = payload(0);
        body.put("attachments", "file");
        assertEquals(400, append(f, f.engineer(), body).statusCode());
        body = payload(0);
        body.put("correctionReason", "没有原记录");
        assertEquals(400, append(f, f.engineer(), body).statusCode());
        assertEquals(0, count(f));
    }

    @Test
    void paginationIsBoundedAndDeterministic() throws Exception {
        var f = fixture();
        for (int i = 0; i < 21; i++) ok(append(f, f.engineer(), payload(i)));
        var first = ok(request(f.engineer(), path(f), null, null));
        var second = ok(request(f.engineer(), path(f) + "?page=2", null, null));
        assertEquals(21, ((Number) first.get("total")).intValue());
        assertEquals(20, ((List<?>) first.get("items")).size());
        assertEquals(1, ((List<?>) second.get("items")).size());
        assertEquals(400, request(f.engineer(), path(f) + "?page=0", null, null).statusCode());
        assertEquals(400, request(f.engineer(), path(f) + "?page=100001", null, null).statusCode());
    }

    @Test
    void concurrentSameVersionHasExactlyOneWinner() throws Exception {
        var f = fixture();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var gate = new CountDownLatch(1);
            Callable<Integer> task =
                    () -> {
                        gate.await();
                        return append(f, f.engineer(), payload(0)).statusCode();
                    };
            var one = pool.submit(task);
            var two = pool.submit(task);
            gate.countDown();
            assertEquals(
                    Set.of(200, 409),
                    Set.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS)));
            assertEquals(1, count(f));
            assertEquals(1, latest(f).version());
        }
    }

    @Test
    void handoverRemovesOldAccessEvenForIdempotentReplay() throws Exception {
        var f = fixture();
        String key = UUID.randomUUID().toString();
        var first = ok(request(f.engineer(), path(f), payload(0), key));
        String noteId = item(first).get("id").toString();
        var order = latest(f);
        s.save(
                f.admin().user(),
                order,
                order.status(),
                f.other().user().id(),
                order.data(),
                "TEST_HANDOVER");
        assertEquals(404, request(f.engineer(), path(f), null, null).statusCode());
        assertEquals(404, request(f.engineer(), path(f), payload(0), key).statusCode());
        assertEquals(
                1, ((Number) ok(request(f.other(), path(f), null, null)).get("total")).intValue());
        var correction = payload(2);
        correction.put("correctsId", noteId);
        correction.put("correctionVersion", 0);
        correction.put("correctionReason", "试图修改前任记录");
        assertEquals(403, append(f, f.other(), correction).statusCode());
        ok(append(f, f.other(), payload(2)));
    }
}
