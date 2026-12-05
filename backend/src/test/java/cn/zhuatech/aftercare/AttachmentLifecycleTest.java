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

/** 附件与工单冻结状态一致。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:attachment_lifecycle;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Attachment-Lifecycle-Test-402!"
        })
class AttachmentLifecycleTest {
    @Autowired Store s;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    record Fixture(User user, String token, Item order) {}

    Fixture fixture(String status, boolean handover) {
        String id = UUID.randomUUID().toString(), token = UUID.randomUUID().toString();
        var user = new User(id, id, id, "附件流程测试", "ADMIN", "");
        s.db.update(
                "INSERT INTO"
                    + " ac_user(id,tenant,username,name,password_hash,role,supplier,status,profile)"
                    + " VALUES(?,?,?,?,?,?,?,?,?)",
                id,
                id,
                id,
                user.name(),
                "unused",
                "ADMIN",
                "",
                "ACTIVE",
                "{}");
        s.db.update(
                "INSERT INTO ac_session VALUES(?,?,?)",
                hash(token),
                id,
                System.currentTimeMillis() + 600000);
        var data = new LinkedHashMap<String, Object>();
        if (handover) data.put("pendingHandoverId", UUID.randomUUID().toString());
        return new Fixture(user, token, s.insert(user, "orders", "附件流程测试", status, "", "", data));
    }

    HttpResponse<String> upload(Fixture f, String id) throws Exception {
        return upload(f, id, null, "proof.pdf", "%PDF-1.4\n%%EOF");
    }

    HttpResponse<String> upload(Fixture f, String id, String key, String filename, String contents)
            throws Exception {
        String boundary = "AttachmentLifecycleBoundary";
        String payload =
                "--"
                        + boundary
                        + "\r\n"
                        + "Content-Disposition: form-data; name=\"file\";"
                        + " filename=\""
                        + filename
                        + "\"\r\n"
                        + "Content-Type: application/pdf\r\n\r\n"
                        + contents
                        + "\r\n"
                        + "--"
                        + boundary
                        + "--\r\n";
        var builder =
                HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + port + "/api/attachments/" + id))
                        .header("Authorization", "Bearer " + f.token())
                        .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                        .POST(HttpRequest.BodyPublishers.ofString(payload));
        if (key != null) builder.header("Idempotency-Key", key);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void sameUploadReplayDoesNotDuplicateFileOrAudit() throws Exception {
        var f = fixture("IN_PROGRESS", false);
        String key = UUID.randomUUID().toString();
        var a = upload(f, f.order().id(), key, "proof.pdf", "%PDF-1.4\noriginal");
        var b = upload(f, f.order().id(), key, "proof.pdf", "%PDF-1.4\noriginal");
        assertEquals(200, a.statusCode(), a.body());
        assertEquals(200, b.statusCode(), b.body());
        assertEquals(s.map(a.body()), s.map(b.body()));
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_attachment WHERE record_id=?",
                        Integer.class,
                        f.order().id()));
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE target_id=? AND"
                            + " action='ATTACHMENT_UPLOAD'",
                        Integer.class,
                        f.order().id()));
    }

    @Test
    void uploadKeyCannotRepresentDifferentContentsNameOrParent() throws Exception {
        var f = fixture("IN_PROGRESS", false);
        String key = UUID.randomUUID().toString();
        assertEquals(
                200,
                upload(f, f.order().id(), key, "proof.pdf", "%PDF-1.4\noriginal").statusCode());
        assertEquals(
                400, upload(f, f.order().id(), key, "proof.pdf", "%PDF-1.4\nchanged").statusCode());
        assertEquals(
                400,
                upload(f, f.order().id(), key, "other.pdf", "%PDF-1.4\noriginal").statusCode());
        var project = s.insert(f.user(), "projects", "另一个父记录", "ACTIVE", "", "", Map.of());
        assertEquals(
                400, upload(f, project.id(), key, "proof.pdf", "%PDF-1.4\noriginal").statusCode());
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_attachment WHERE record_id=?",
                        Integer.class,
                        project.id()));
    }

    @Test
    void confirmedReplaySurvivesClosedStateWithoutAddingFile() throws Exception {
        var f = fixture("IN_PROGRESS", false);
        String key = UUID.randomUUID().toString();
        var first = upload(f, f.order().id(), key, "proof.pdf", "%PDF-1.4");
        assertEquals(200, first.statusCode());
        s.db.update("UPDATE ac_record SET status='CLOSED' WHERE id=?", f.order().id());
        var replay = upload(f, f.order().id(), key, "proof.pdf", "%PDF-1.4");
        assertEquals(200, replay.statusCode());
        assertEquals(s.map(first.body()), s.map(replay.body()));
        assertEquals(
                400,
                upload(f, f.order().id(), UUID.randomUUID().toString(), "proof.pdf", "%PDF-1.4")
                        .statusCode());
    }

    @Test
    void twentiethFileCanBeReplayedWithoutHittingCapacityLimit() throws Exception {
        var f = fixture("IN_PROGRESS", false);
        String key = UUID.randomUUID().toString();
        for (int i = 0; i < 19; i++)
            assertEquals(
                    200,
                    upload(
                                    f,
                                    f.order().id(),
                                    UUID.randomUUID().toString(),
                                    "proof.pdf",
                                    "%PDF-1.4 " + i)
                            .statusCode());
        var first = upload(f, f.order().id(), key, "last.pdf", "%PDF-1.4 last");
        assertEquals(200, first.statusCode());
        assertEquals(200, upload(f, f.order().id(), key, "last.pdf", "%PDF-1.4 last").statusCode());
        assertEquals(
                400,
                upload(f, f.order().id(), UUID.randomUUID().toString(), "new.pdf", "%PDF-1.4 new")
                        .statusCode());
        assertEquals(
                20,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_attachment WHERE record_id=?",
                        Integer.class,
                        f.order().id()));
    }

    @Test
    void concurrentSameUploadWritesExactlyOnce() throws Exception {
        var f = fixture("IN_PROGRESS", false);
        String key = UUID.randomUUID().toString();
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<HttpResponse<String>> call =
                    () -> upload(f, f.order().id(), key, "proof.pdf", "%PDF-1.4");
            var a = executor.submit(call);
            var b = executor.submit(call);
            var first = a.get();
            var second = b.get();
            assertEquals(200, first.statusCode());
            assertEquals(200, second.statusCode());
            assertEquals(s.map(first.body()), s.map(second.body()));
        }
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_attachment WHERE record_id=?",
                        Integer.class,
                        f.order().id()));
    }

    @Test
    void lostOrderOwnershipBlocksReceiptReplay() throws Exception {
        var f = fixture("IN_PROGRESS", false);
        String key = UUID.randomUUID().toString();
        s.db.update("UPDATE ac_user SET role='ENGINEER' WHERE id=?", f.user().id());
        s.db.update("UPDATE ac_record SET owner_id=? WHERE id=?", f.user().id(), f.order().id());
        assertEquals(200, upload(f, f.order().id(), key, "proof.pdf", "%PDF-1.4").statusCode());
        s.db.update(
                "UPDATE ac_record SET owner_id=? WHERE id=?",
                UUID.randomUUID().toString(),
                f.order().id());
        assertEquals(404, upload(f, f.order().id(), key, "proof.pdf", "%PDF-1.4").statusCode());
    }

    @Test
    void malformedUploadKeyIsRejectedWithoutWriting() throws Exception {
        var f = fixture("IN_PROGRESS", false);
        assertEquals(400, upload(f, f.order().id(), "bad", "proof.pdf", "%PDF-1.4").statusCode());
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_attachment WHERE record_id=?",
                        Integer.class,
                        f.order().id()));
    }

    Map<String, Object> detail(Fixture f, Item item) throws Exception {
        var response =
                http.send(
                        HttpRequest.newBuilder(
                                        URI.create(
                                                "http://127.0.0.1:"
                                                        + port
                                                        + "/api/entities/"
                                                        + item.kind()
                                                        + "/"
                                                        + item.id()))
                                .header("Authorization", "Bearer " + f.token())
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return s.map(response.body());
    }

    @Test
    void reportUnderReviewCannotGainNewEvidence() throws Exception {
        var f = fixture("PENDING_REVIEW", false);
        assertEquals(false, detail(f, f.order()).get("canUploadAttachment"));
        assertEquals(400, upload(f, f.order().id()).statusCode());
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_attachment WHERE record_id=?",
                        Integer.class,
                        f.order().id()));
    }

    @Test
    void handoverFreezesBothOrderAndPartAttachments() throws Exception {
        var f = fixture("IN_PROGRESS", true);
        var part =
                s.insert(
                        f.user(),
                        "parts",
                        "交接中的备件",
                        "SHIPPED",
                        "",
                        "",
                        Map.of("orderId", f.order().id(), "used", 0));
        assertEquals(false, detail(f, f.order()).get("canUploadAttachment"));
        assertEquals(false, detail(f, part).get("canUploadAttachment"));
        assertEquals(400, upload(f, f.order().id()).statusCode());
        assertEquals(400, upload(f, part.id()).statusCode());
    }

    @Test
    void activeOrderAndItsPartCanReceiveEvidence() throws Exception {
        var f = fixture("IN_PROGRESS", false);
        var part =
                s.insert(
                        f.user(),
                        "parts",
                        "处理中备件",
                        "SHIPPED",
                        "",
                        "",
                        Map.of("orderId", f.order().id(), "used", 0));
        assertEquals(true, detail(f, f.order()).get("canUploadAttachment"));
        assertEquals(true, detail(f, part).get("canUploadAttachment"));
        assertEquals(200, upload(f, f.order().id()).statusCode());
        assertEquals(200, upload(f, part.id()).statusCode());
    }

    @Test
    void terminalOrderAlsoFreezesItsNonterminalPart() throws Exception {
        for (String status : List.of("CLOSED", "CANCELLED")) {
            var f = fixture(status, false);
            var part =
                    s.insert(
                            f.user(),
                            "parts",
                            "历史备件",
                            "SHIPPED",
                            "",
                            "",
                            Map.of("orderId", f.order().id(), "used", 0));
            assertEquals(false, detail(f, part).get("canUploadAttachment"));
            assertEquals(400, upload(f, part.id()).statusCode());
        }
    }

    @Test
    void projectAttachmentsAreUnaffectedByOrderRule() throws Exception {
        var f = fixture("CLOSED", false);
        var project = s.insert(f.user(), "projects", "独立项目", "ACTIVE", "", "", Map.of());
        assertEquals(true, detail(f, project).get("canUploadAttachment"));
        assertEquals(200, upload(f, project.id()).statusCode());
    }

    @Test
    void supplierCannotUploadEvenWhenOrderIsActive() throws Exception {
        var f = fixture("IN_PROGRESS", false);
        s.db.update(
                "UPDATE ac_user SET role='SUPPLIER',supplier='TEST-SUP' WHERE id=?", f.user().id());
        s.db.update("UPDATE ac_record SET supplier='TEST-SUP' WHERE id=?", f.order().id());
        assertEquals(false, detail(f, f.order()).get("canUploadAttachment"));
        assertEquals(403, upload(f, f.order().id()).statusCode());
    }
}
