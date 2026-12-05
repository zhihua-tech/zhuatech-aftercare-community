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

/** 报告提交、退回及重新提交的隔离与快照回归。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:service_report_history;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Report-History-Test-402!"
        })
class ServiceReportHistoryTest {
    @Autowired Store s;
    @Autowired BusinessDocument documents;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    record Identity(User user, String token) {}

    record Fixture(Identity admin, Identity engineer, Identity reviewer, Item order) {}

    Identity identity(String tenant, String role, String supplier) {
        String id = UUID.randomUUID().toString(), token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO"
                    + " ac_user(id,tenant,username,name,password_hash,role,supplier,status,profile)"
                    + " VALUES(?,?,?,?,?,?,?,?,?)",
                id,
                tenant,
                id,
                "报告验收" + role,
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
        return new Identity(new User(id, tenant, id, "报告验收" + role, role, supplier), token);
    }

    Fixture fixture() {
        String tenant = UUID.randomUUID().toString();
        var admin = identity(tenant, "ADMIN", "");
        var engineer = identity(tenant, "ENGINEER", "REPORT-SUP");
        var reviewer = identity(tenant, "REVIEWER", "");
        var order =
                s.insert(
                        admin.user(),
                        "orders",
                        "报告历史工单",
                        "IN_PROGRESS",
                        engineer.user().id(),
                        "REPORT-SUP",
                        Map.of(
                                "problem",
                                "报告版本留存",
                                "paymentPayload",
                                "hidden-secret",
                                "formulaId",
                                ""));
        return new Fixture(admin, engineer, reviewer, order);
    }

    Item latest(Fixture f) {
        return s.find(f.admin.user(), f.order.id());
    }

    String base(Fixture f) {
        return "/orders/" + f.order.id() + "/reports";
    }

    HttpResponse<String> request(Identity actor, String path, Object body, String key)
            throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path));
        if (actor != null) b.header("Authorization", "Bearer " + actor.token());
        if (body != null)
            b.header("Content-Type", "application/json")
                    .header("Idempotency-Key", key)
                    .POST(HttpRequest.BodyPublishers.ofString(s.json(body)));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    Map<String, Object> ok(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body());
        return s.map(response.body());
    }

    HttpResponse<String> act(
            Fixture f, Identity actor, String action, Map<String, Object> extras, String key)
            throws Exception {
        var input = new LinkedHashMap<String, Object>(extras);
        input.put("version", latest(f).version());
        input.put("reason", action.equals("RETURN") ? "补充接口复测情况" : "报告流程验收");
        return request(
                actor, "/entities/orders/" + f.order.id() + "/actions/" + action, input, key);
    }

    void submit(Fixture f, String report) throws Exception {
        ok(
                act(
                        f,
                        f.engineer,
                        "SUBMIT",
                        Map.of("report", report, "hours", 2, "distance", 3),
                        UUID.randomUUID().toString()));
    }

    String event(Fixture f, String action) {
        return s.db.queryForObject(
                "SELECT id FROM ac_audit WHERE target_id=? AND action=? ORDER BY created_at DESC,id"
                        + " DESC LIMIT 1",
                String.class,
                f.order.id(),
                action + "_orders");
    }

    Map<String, Object> detail(Fixture f, String event) throws Exception {
        return ok(request(f.engineer, base(f) + "/" + event, null, null));
    }

    Map<?, ?> report(Map<String, Object> detail) {
        return (Map<?, ?>) detail.get("report");
    }

    String file(Fixture f, String name) {
        String id = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO ac_attachment VALUES(?,?,?,?,?,?,?,?,?)",
                id,
                f.order.id(),
                f.admin.user().tenant(),
                name,
                "application/pdf",
                4,
                new byte[] {1, 2, 3, 4},
                f.engineer.user().id(),
                System.currentTimeMillis());
        return id;
    }

    @Test
    void resubmissionPreservesOriginalTextFilesAndReviewReason() throws Exception {
        var f = fixture();
        file(f, "first.pdf");
        submit(f, "首次报告");
        String first = event(f, "SUBMIT");
        ok(act(f, f.reviewer, "RETURN", Map.of(), UUID.randomUUID().toString()));
        String returned = event(f, "RETURN");
        file(f, "second.pdf");
        submit(f, "补充复测后的报告");
        var old = detail(f, first);
        var current = detail(f, event(f, "SUBMIT"));
        assertEquals("首次报告", report(old).get("report"));
        assertEquals(1, ((Number) report(old).get("revision")).intValue());
        assertEquals(1, ((List<?>) report(old).get("attachments")).size());
        assertEquals("补充复测后的报告", report(current).get("report"));
        assertEquals(2, ((Number) report(current).get("revision")).intValue());
        assertEquals(2, ((List<?>) report(current).get("attachments")).size());
        assertEquals("补充接口复测情况", detail(f, returned).get("reason"));
        assertEquals("首次报告", report(detail(f, returned)).get("report"));
        ok(act(f, f.reviewer, "CLOSE", Map.of(), UUID.randomUUID().toString()));
        var doc = documents.generate(f.admin.user(), "orders", f.order.id());
        assertEquals(2, ((Number) ((Map<?, ?>) doc.get("fields")).get("报告版本")).intValue());
        assertTrue(((Map<?, ?>) doc.get("fields")).get("提交时附件").toString().contains("second.pdf"));
        assertEquals(
                4, ((Number) ok(request(f.engineer, base(f), null, null)).get("total")).intValue());
    }

    @Test
    void repeatedSubmissionKeyCreatesOnlyOneReport() throws Exception {
        var f = fixture();
        String key = UUID.randomUUID().toString();
        var input =
                Map.of(
                        "version",
                        0,
                        "reason",
                        "报告验收",
                        "report",
                        "实际处理完毕",
                        "hours",
                        1,
                        "distance",
                        0);
        String path = "/entities/orders/" + f.order.id() + "/actions/SUBMIT";
        var first = ok(request(f.engineer, path, input, key));
        var retry = ok(request(f.engineer, path, input, key));
        assertEquals(first, retry);
        assertEquals(1, ((Number) latest(f).data().get("reportRevision")).intValue());
        assertEquals(
                1, ((Number) ok(request(f.engineer, base(f), null, null)).get("total")).intValue());
    }

    @Test
    void otherEngineerAndOtherTenantCannotReadHistoryOrDetail() throws Exception {
        var f = fixture();
        submit(f, "本人报告");
        String id = event(f, "SUBMIT");
        for (var other :
                List.of(
                        identity(f.admin.user().tenant(), "ENGINEER", "REPORT-SUP"),
                        identity(UUID.randomUUID().toString(), "ADMIN", ""),
                        identity(f.admin.user().tenant(), "SUPPLIER", "OTHER"))) {
            assertEquals(404, request(other, base(f), null, null).statusCode());
            assertEquals(404, request(other, base(f) + "/" + id, null, null).statusCode());
        }
        assertEquals(401, request(null, base(f), null, null).statusCode());
    }

    @Test
    void sameSupplierAndReviewerCanReadButNoHiddenFieldsLeak() throws Exception {
        var f = fixture();
        submit(f, "可见的业务报告");
        for (var actor :
                List.of(f.reviewer, identity(f.admin.user().tenant(), "SUPPLIER", "REPORT-SUP"))) {
            var response = request(actor, base(f) + "/" + event(f, "SUBMIT"), null, null);
            ok(response);
            assertFalse(response.body().contains("hidden-secret"));
            assertFalse(response.body().contains("paymentPayload"));
            assertFalse(response.body().contains("password_hash"));
        }
    }

    @Test
    void currentOwnershipIsCheckedEvenForFormerSubmitter() throws Exception {
        var f = fixture();
        submit(f, "交接前提交");
        String id = event(f, "SUBMIT");
        var incoming = identity(f.admin.user().tenant(), "ENGINEER", "REPORT-SUP");
        s.db.update(
                "UPDATE ac_record SET owner_id=? WHERE id=?", incoming.user().id(), f.order.id());
        assertEquals(404, request(f.engineer, base(f) + "/" + id, null, null).statusCode());
        assertEquals(200, request(incoming, base(f) + "/" + id, null, null).statusCode());
    }

    @Test
    void legacyReportsAreExplicitAndDoNotInventHistoricalAttachments() throws Exception {
        var f = fixture();
        file(f, "current-only.pdf");
        var data = new LinkedHashMap<>(f.order.data());
        data.put("report", "旧版报告");
        data.put("hours", 1);
        data.put("distance", 0);
        data.put("lastReason", "旧流程提交");
        data.put("submittedBy", f.engineer.user().id());
        s.save(
                f.engineer.user(),
                f.order,
                "PENDING_REVIEW",
                f.engineer.user().id(),
                data,
                "SUBMIT_orders");
        var detail = detail(f, event(f, "SUBMIT"));
        assertEquals(true, detail.get("legacy"));
        assertEquals("旧版报告", report(detail).get("report"));
        assertEquals(List.of(), report(detail).get("attachments"));
        assertFalse(report(detail).containsKey("revision"));
    }

    @Test
    void nonReportAuditAndOtherOrdersAreNotAcceptedAsReportIds() throws Exception {
        var f = fixture();
        String create = event(f, "CREATE");
        assertEquals(404, request(f.engineer, base(f) + "/" + create, null, null).statusCode());
        var other = fixture();
        submit(other, "另一单报告");
        assertEquals(
                404,
                request(f.engineer, base(f) + "/" + event(other, "SUBMIT"), null, null)
                        .statusCode());
        assertEquals(400, request(f.engineer, base(f) + "?page=0", null, null).statusCode());
        assertEquals(400, request(f.engineer, base(f) + "?page=100001", null, null).statusCode());
    }

    @Test
    void failedAndStaleSubmitDoNotLeaveSnapshotOrHistory() throws Exception {
        var f = fixture();
        var invalid =
                act(
                        f,
                        f.engineer,
                        "SUBMIT",
                        Map.of("report", "", "hours", 1, "distance", 0),
                        UUID.randomUUID().toString());
        assertEquals(400, invalid.statusCode());
        assertFalse(latest(f).data().containsKey("submittedReport"));
        var stale =
                request(
                        f.engineer,
                        "/entities/orders/" + f.order.id() + "/actions/SUBMIT",
                        Map.of(
                                "version",
                                5,
                                "reason",
                                "旧版本提交",
                                "report",
                                "报告",
                                "hours",
                                1,
                                "distance",
                                0),
                        UUID.randomUUID().toString());
        assertEquals(409, stale.statusCode());
        assertEquals(
                0, ((Number) ok(request(f.engineer, base(f), null, null)).get("total")).intValue());
    }

    @Test
    void oldSubmitReceiptCannotBypassChangedOwnership() throws Exception {
        var f = fixture();
        String key = UUID.randomUUID().toString();
        var input =
                Map.of(
                        "version",
                        0,
                        "reason",
                        "报告验收",
                        "report",
                        "已提交报告",
                        "hours",
                        1,
                        "distance",
                        0);
        String path = "/entities/orders/" + f.order.id() + "/actions/SUBMIT";
        ok(request(f.engineer, path, input, key));
        var next = identity(f.admin.user().tenant(), "ENGINEER", "REPORT-SUP");
        s.db.update("UPDATE ac_record SET owner_id=? WHERE id=?", next.user().id(), f.order.id());
        assertEquals(
                404,
                request(f.engineer, path, input, key).statusCode(),
                "旧回执也必须核对当前工单归属，不能从POST读取已移交单据");
        assertEquals(1, ((Number) latest(f).data().get("reportRevision")).intValue());
    }

    @Test
    void checklistSnapshotIsNotReplacedWhenReworkChangesTask() throws Exception {
        var f = fixture();
        var task =
                s.insert(
                        f.admin.user(),
                        "servicetasks",
                        "接口复测",
                        "DONE",
                        f.admin.user().id(),
                        "REPORT-SUP",
                        Map.of(
                                "orderId",
                                f.order.id(),
                                "required",
                                true,
                                "evidenceRequired",
                                false,
                                "result",
                                "首次结果",
                                "instruction",
                                "核对接口"));
        submit(f, "第一次报告");
        String first = event(f, "SUBMIT");
        ok(act(f, f.reviewer, "RETURN", Map.of(), UUID.randomUUID().toString()));
        var changed = new LinkedHashMap<>(task.data());
        changed.put("result", "二次复测结果");
        s.save(f.admin.user(), task, "DONE", task.owner(), changed, "CHECKLIST_COMPLETE");
        submit(f, "第二次报告");
        assertEquals(
                "首次结果",
                ((Map<?, ?>) ((List<?>) report(detail(f, first)).get("checklist")).getFirst())
                        .get("result"));
        assertEquals(
                "二次复测结果",
                ((Map<?, ?>)
                                ((List<?>) report(detail(f, event(f, "SUBMIT"))).get("checklist"))
                                        .getFirst())
                        .get("result"));
    }

    @Test
    void historyPaginationHasNoDuplicateEvents() throws Exception {
        var f = fixture();
        for (int i = 0; i < 11; i++) {
            submit(f, "第" + i + "轮提交");
            ok(act(f, f.reviewer, "RETURN", Map.of(), UUID.randomUUID().toString()));
        }
        var first = ok(request(f.engineer, base(f) + "?page=1", null, null));
        var second = ok(request(f.engineer, base(f) + "?page=2", null, null));
        assertEquals(22, ((Number) first.get("total")).intValue());
        assertEquals(20, ((List<?>) first.get("items")).size());
        assertEquals(2, ((List<?>) second.get("items")).size());
        Set<String> ids = new HashSet<>();
        for (var page : List.of(first, second))
            for (Object row : (List<?>) page.get("items"))
                assertTrue(ids.add(((Map<?, ?>) row).get("id").toString()));
    }
}
