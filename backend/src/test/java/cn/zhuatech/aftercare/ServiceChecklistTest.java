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
 * 履约检查与真实工单流程联动，含数据范围、证据、独立审批及并发。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:service_checklist;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Service-Checklist-Test-402!"
        })
class ServiceChecklistTest {
    @Autowired Store s;
    @Autowired Business business;
    @Autowired WorkflowView workflow;
    @Autowired Workbench workbench;
    @Autowired BusinessDocument documents;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    record Identity(User user, String token) {}

    record Fixture(
            Identity admin, Identity engineer, Identity reviewer, Identity other, Item order) {}

    Identity identity(String tenant, String role, String supplier) {
        String id = UUID.randomUUID().toString(), token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO"
                    + " ac_user(id,tenant,username,name,password_hash,role,supplier,status,profile)"
                    + " VALUES(?,?,?,?,?,?,?,?,?)",
                id,
                tenant,
                id,
                "履约验收" + role,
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
        return new Identity(new User(id, tenant, id, "履约验收" + role, role, supplier), token);
    }

    Fixture fixture() {
        String tenant = UUID.randomUUID().toString();
        var admin = identity(tenant, "ADMIN", "");
        var engineer = identity(tenant, "ENGINEER", "CHECK-SUP");
        var reviewer = identity(tenant, "REVIEWER", "");
        var other = identity(tenant, "ENGINEER", "CHECK-SUP");
        var order =
                s.insert(
                        admin.user(),
                        "orders",
                        "履约验收工单",
                        "IN_PROGRESS",
                        engineer.user().id(),
                        "CHECK-SUP",
                        Map.of("problem", "检查与服务报告关联"));
        return new Fixture(admin, engineer, reviewer, other, order);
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

    Map<String, Object> ok(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body());
        return s.map(response.body());
    }

    String base(Fixture f) {
        return "/orders/" + f.order().id() + "/checklist";
    }

    Item order(Fixture f) {
        return s.find(f.admin().user(), f.order().id());
    }

    Item latest(Fixture f, Item t) {
        return s.find(f.admin().user(), t.id());
    }

    Map<String, Object> createBody(Fixture f, boolean required, boolean evidence) {
        return new LinkedHashMap<>(
                Map.of(
                        "orderVersion",
                        order(f).version(),
                        "title",
                        "断电后检查端口",
                        "instruction",
                        "核对接口并记录测试结果，不得带电拆卸。",
                        "required",
                        required,
                        "evidenceRequired",
                        evidence,
                        "reason",
                        "按维修要求登记检查内容"));
    }

    Item create(Fixture f, boolean required, boolean evidence) throws Exception {
        var response =
                ok(
                        request(
                                f.admin(),
                                base(f),
                                createBody(f, required, evidence),
                                UUID.randomUUID().toString()));
        String id = ((Map<?, ?>) response.get("item")).get("id").toString();
        return s.find(f.admin().user(), id);
    }

    Map<String, Object> actionBody(Fixture f, Item task, String action) {
        var body = new LinkedHashMap<String, Object>();
        body.put("orderVersion", order(f).version());
        body.put("version", latest(f, task).version());
        body.put("reason", "履约检查本地验收说明");
        if (action.equals("COMPLETE")) {
            body.put("result", "断电检测通过，无端口松动。");
            body.put("attachments", List.of());
        }
        return body;
    }

    HttpResponse<String> act(Fixture f, Identity user, Item task, String action) throws Exception {
        return request(
                user,
                base(f) + "/" + task.id() + "/" + action,
                actionBody(f, task, action),
                UUID.randomUUID().toString());
    }

    HttpResponse<String> orderAct(Fixture f, Identity user, String action) throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("version", order(f).version());
        body.put("reason", "服务流程验证");
        if (action.equals("SUBMIT")) {
            body.put("report", "完成检查，设备运行正常。");
            body.put("hours", 2);
            body.put("distance", 0);
        }
        return request(
                user,
                "/entities/orders/" + f.order().id() + "/actions/" + action,
                body,
                UUID.randomUUID().toString());
    }

    void state(Fixture f, String state, Map<String, Object> extra) {
        Item o = order(f);
        var data = new LinkedHashMap<>(o.data());
        data.putAll(extra);
        s.save(f.admin().user(), o, state, o.owner(), data, "TEST_STATE");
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
                "现场.png",
                "image/png",
                3,
                new byte[] {1, 2, 3},
                f.engineer().user().id(),
                System.currentTimeMillis());
        return id;
    }

    @Test
    void requiredItemBlocksSubmissionThenCompletedResultClosesAndPrints() throws Exception {
        var f = fixture();
        var task = create(f, true, false);
        assertEquals(400, orderAct(f, f.engineer(), "SUBMIT").statusCode());
        assertEquals("IN_PROGRESS", order(f).status());
        assertFalse(order(f).data().containsKey("report"));
        assertTrue(
                ((List<?>) workflow.describe(f.engineer().user(), order(f)).get("blockers"))
                        .stream().anyMatch(x -> x.toString().contains("履约检查")));
        ok(act(f, f.engineer(), task, "COMPLETE"));
        ok(orderAct(f, f.engineer(), "SUBMIT"));
        assertEquals(1, ((List<?>) order(f).data().get("serviceChecklist")).size());
        ok(orderAct(f, f.reviewer(), "CLOSE"));
        assertEquals("CLOSED", order(f).status());
        var doc = documents.generate(f.reviewer().user(), "orders", order(f).id());
        assertTrue(s.json(doc).contains("断电检测通过"));
        assertTrue(s.json(doc).contains("已完成"));
    }

    @Test
    void optionalTaskDoesNotPretendToBeCompleted() throws Exception {
        var f = fixture();
        create(f, false, false);
        ok(orderAct(f, f.engineer(), "SUBMIT"));
        var row = (Map<?, ?>) ((List<?>) order(f).data().get("serviceChecklist")).getFirst();
        assertEquals("TODO", row.get("status"));
        ok(orderAct(f, f.reviewer(), "CLOSE"));
        assertTrue(
                s.json(documents.generate(f.admin().user(), "orders", f.order().id()))
                        .contains("选做项未完成"));
    }

    @Test
    void waiverRequiresIndependentReviewAndExitsWorkbenchQueue() throws Exception {
        var f = fixture();
        var task = create(f, true, false);
        ok(act(f, f.engineer(), task, "REQUEST_WAIVER"));
        assertEquals(403, act(f, f.engineer(), task, "APPROVE_WAIVER").statusCode());
        assertEquals(400, orderAct(f, f.engineer(), "SUBMIT").statusCode());
        assertEquals(
                1L,
                ((Number) workbench.tasks(f.reviewer().user(), "checklistWaiver", 1).get("total"))
                        .longValue());
        ok(act(f, f.reviewer(), task, "APPROVE_WAIVER"));
        assertEquals("WAIVED", latest(f, task).status());
        assertEquals(
                0L,
                ((Number) workbench.tasks(f.reviewer().user(), "checklistWaiver", 1).get("total"))
                        .longValue());
        ok(orderAct(f, f.engineer(), "SUBMIT"));
        ok(orderAct(f, f.reviewer(), "CLOSE"));
        assertTrue(
                s.json(documents.generate(f.admin().user(), "orders", f.order().id()))
                        .contains("已批准豁免"));
    }

    @Test
    void rejectedWaiverMustBePerformedOrRequestedAgain() throws Exception {
        var f = fixture();
        var task = create(f, true, false);
        ok(act(f, f.engineer(), task, "REQUEST_WAIVER"));
        ok(act(f, f.reviewer(), task, "REJECT_WAIVER"));
        assertEquals("TODO", latest(f, task).status());
        assertEquals(400, orderAct(f, f.engineer(), "SUBMIT").statusCode());
        ok(act(f, f.engineer(), task, "COMPLETE"));
        ok(orderAct(f, f.engineer(), "SUBMIT"));
    }

    @Test
    void reviewerCannotApproveTheirOwnWaiverAfterRoleChange() throws Exception {
        var f = fixture();
        var task = create(f, true, false);
        ok(act(f, f.engineer(), task, "REQUEST_WAIVER"));
        s.db.update("UPDATE ac_user SET role='REVIEWER' WHERE id=?", f.engineer().user().id());
        assertEquals(403, act(f, f.engineer(), task, "APPROVE_WAIVER").statusCode());
        assertEquals("WAIVER_PENDING", latest(f, task).status());
        User actor = f.engineer().user();
        User changed =
                new User(
                        actor.id(),
                        actor.tenant(),
                        actor.username(),
                        actor.name(),
                        "REVIEWER",
                        actor.supplier());
        assertEquals(
                0L,
                ((Number) workbench.tasks(changed, "checklistWaiver", 1).get("total")).longValue());
    }

    @Test
    void cancelledTaskIsAllowedOnlyBeforeStartAndRetained() throws Exception {
        var f = fixture();
        var task = create(f, true, false);
        assertEquals(403, act(f, f.admin(), task, "CANCEL").statusCode());
        state(f, "ACCEPTED", Map.of());
        ok(act(f, f.admin(), task, "CANCEL"));
        assertEquals("CANCELLED", latest(f, task).status());
        assertEquals(
                1, ((Number) ok(request(f.admin(), base(f), null, null)).get("total")).intValue());
    }

    @Test
    void reopenRestoresBlockingAndHistoryRetainsOldResult() throws Exception {
        var f = fixture();
        var task = create(f, true, false);
        ok(act(f, f.engineer(), task, "COMPLETE"));
        ok(act(f, f.reviewer(), task, "REOPEN"));
        assertEquals("TODO", latest(f, task).status());
        assertFalse(latest(f, task).data().containsKey("result"));
        assertEquals(400, orderAct(f, f.engineer(), "SUBMIT").statusCode());
        var history = ok(request(f.engineer(), base(f) + "/" + task.id() + "/history", null, null));
        assertEquals(3, ((Number) history.get("total")).intValue());
        assertTrue(s.json(history).contains("断电检测通过"));
    }

    @Test
    void requirementEvidenceIsCheckedBeforeAnyWrite() throws Exception {
        var f = fixture();
        var task = create(f, true, true);
        assertEquals(400, act(f, f.engineer(), task, "COMPLETE").statusCode());
        assertEquals("TODO", latest(f, task).status());
        var body = actionBody(f, task, "COMPLETE");
        body.put("attachments", List.of(attachment(f, f.order())));
        ok(
                request(
                        f.engineer(),
                        base(f) + "/" + task.id() + "/COMPLETE",
                        body,
                        UUID.randomUUID().toString()));
        assertTrue(s.json(latest(f, task).data()).contains("现场.png"));
    }

    @Test
    void foreignEvidenceCannotSatisfyRequirement() throws Exception {
        var f = fixture();
        var task = create(f, true, true);
        var other =
                s.insert(
                        f.admin().user(),
                        "orders",
                        "别的工单",
                        "IN_PROGRESS",
                        f.engineer().user().id(),
                        "CHECK-SUP",
                        Map.of());
        var body = actionBody(f, task, "COMPLETE");
        body.put("attachments", List.of(attachment(f, other)));
        assertEquals(
                400,
                request(
                                f.engineer(),
                                base(f) + "/" + task.id() + "/COMPLETE",
                                body,
                                UUID.randomUUID().toString())
                        .statusCode());
        assertEquals(0, latest(f, task).version());
        assertEquals(1, order(f).version());
    }

    @Test
    void tenantSupplierAndEngineerIsolationAppliesToHistoryToo() throws Exception {
        var f = fixture();
        var task = create(f, true, false);
        for (var denied :
                List.of(
                        f.other(),
                        identity(UUID.randomUUID().toString(), "ADMIN", ""),
                        identity(f.admin().user().tenant(), "SUPPLIER", "ELSE"))) {
            assertEquals(404, request(denied, base(f), null, null).statusCode());
            assertEquals(
                    404,
                    request(denied, base(f) + "/" + task.id() + "/history", null, null)
                            .statusCode());
        }
        var supplier = identity(f.admin().user().tenant(), "SUPPLIER", "CHECK-SUP");
        ok(request(supplier, base(f), null, null));
        assertEquals(403, act(f, supplier, task, "COMPLETE").statusCode());
        assertEquals(401, request(null, base(f), null, null).statusCode());
    }

    @Test
    void engineerCannotChangeRequirementsOrForgeCreator() throws Exception {
        var f = fixture();
        var body = createBody(f, true, false);
        assertEquals(
                403,
                request(f.engineer(), base(f), body, UUID.randomUUID().toString()).statusCode());
        body.put("createdByName", "冒充");
        assertEquals(
                400, request(f.admin(), base(f), body, UUID.randomUUID().toString()).statusCode());
        assertEquals(0, ServiceChecklist.tasks(s, f.admin().user(), order(f)).size());
    }

    @Test
    void parentAndTaskVersionsAreBothRequired() throws Exception {
        var f = fixture();
        var task = create(f, true, false);
        var body = actionBody(f, task, "COMPLETE");
        body.put("orderVersion", 0);
        assertEquals(
                409,
                request(
                                f.engineer(),
                                base(f) + "/" + task.id() + "/COMPLETE",
                                body,
                                UUID.randomUUID().toString())
                        .statusCode());
        body.put("orderVersion", 1);
        body.put("version", 9);
        assertEquals(
                409,
                request(
                                f.engineer(),
                                base(f) + "/" + task.id() + "/COMPLETE",
                                body,
                                UUID.randomUUID().toString())
                        .statusCode());
        assertEquals("TODO", latest(f, task).status());
    }

    @Test
    void idempotentCompleteReturnsSameResultWithoutDuplicateAudit() throws Exception {
        var f = fixture();
        var task = create(f, true, false);
        var body = actionBody(f, task, "COMPLETE");
        String key = UUID.randomUUID().toString(), path = base(f) + "/" + task.id() + "/COMPLETE";
        var first = ok(request(f.engineer(), path, body, key));
        assertEquals(first, ok(request(f.engineer(), path, body, key)));
        assertEquals(1, latest(f, task).version());
        assertEquals(2, order(f).version());
        body.put("result", "不同结果");
        assertEquals(400, request(f.engineer(), path, body, key).statusCode());
    }

    @Test
    void handoverFreezeAndClosedStatesPreventChanges() throws Exception {
        for (String state : List.of("PENDING_REVIEW", "CLOSED", "CANCELLED")) {
            var f = fixture();
            var task = create(f, true, false);
            state(f, state, Map.of("submittedBy", f.engineer().user().id()));
            assertEquals(403, act(f, f.engineer(), task, "COMPLETE").statusCode());
            assertEquals(
                    403,
                    request(
                                    f.admin(),
                                    base(f),
                                    createBody(f, true, false),
                                    UUID.randomUUID().toString())
                            .statusCode());
        }
        var f = fixture();
        var task = create(f, true, false);
        state(f, "IN_PROGRESS", Map.of("pendingHandoverId", "test"));
        assertEquals(403, act(f, f.engineer(), task, "COMPLETE").statusCode());
    }

    @Test
    void handoverNewOwnerCanContinueButOldOwnerLosesReadAndReplay() throws Exception {
        var f = fixture();
        var task = create(f, true, false);
        var o = order(f);
        s.save(f.admin().user(), o, o.status(), f.other().user().id(), o.data(), "TEST_HANDOVER");
        assertEquals(404, request(f.engineer(), base(f), null, null).statusCode());
        assertEquals(404, act(f, f.engineer(), task, "COMPLETE").statusCode());
        ok(act(f, f.other(), task, "COMPLETE"));
        assertEquals(f.other().user().id(), latest(f, task).data().get("completedBy"));
    }

    @Test
    void closeRechecksRequirementsEvenForLegacyPendingReviewOrder() throws Exception {
        var f = fixture();
        create(f, true, false);
        state(
                f,
                "PENDING_REVIEW",
                Map.of("report", "旧版报告", "submittedBy", f.engineer().user().id()));
        assertEquals(400, orderAct(f, f.reviewer(), "CLOSE").statusCode());
        assertEquals("PENDING_REVIEW", order(f).status());
    }

    @Test
    void normalizedDuplicateAndOverLimitDoNotWrite() throws Exception {
        var f = fixture();
        var body = createBody(f, true, false);
        body.put("title", "ＡＢＣ 接口");
        ok(request(f.admin(), base(f), body, UUID.randomUUID().toString()));
        body.put("orderVersion", 1);
        body.put("title", "abc   接口");
        assertEquals(
                400, request(f.admin(), base(f), body, UUID.randomUUID().toString()).statusCode());
        for (int i = 1; i < 50; i++)
            s.insert(
                    f.admin().user(),
                    "servicetasks",
                    "历史项" + i,
                    "CANCELLED",
                    f.admin().user().id(),
                    "CHECK-SUP",
                    Map.of("orderId", f.order().id(), "required", false));
        body.put("title", "第51项");
        assertEquals(
                400, request(f.admin(), base(f), body, UUID.randomUUID().toString()).statusCode());
        assertEquals(50, ServiceChecklist.tasks(s, f.admin().user(), order(f)).size());
    }

    @Test
    void concurrentActionsHaveOneWinnerWithoutPartialUpdate() throws Exception {
        var f = fixture();
        var task = create(f, true, false);
        var body = actionBody(f, task, "COMPLETE");
        try (var pool = Executors.newFixedThreadPool(2)) {
            var gate = new CountDownLatch(1);
            Callable<Integer> call =
                    () -> {
                        gate.await();
                        return request(
                                        f.engineer(),
                                        base(f) + "/" + task.id() + "/COMPLETE",
                                        body,
                                        UUID.randomUUID().toString())
                                .statusCode();
                    };
            var a = pool.submit(call);
            var b = pool.submit(call);
            gate.countDown();
            var codes =
                    new ArrayList<>(
                            List.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS)));
            Collections.sort(codes);
            assertEquals(List.of(200, 403), codes);
            assertEquals(1, latest(f, task).version());
            assertEquals(2, order(f).version());
        }
    }

    @Test
    void crossOrderTaskAndInvalidHistoryPageAreRejected() throws Exception {
        var f = fixture();
        var task = create(f, true, false);
        var other =
                s.insert(
                        f.admin().user(),
                        "orders",
                        "另一工单",
                        "IN_PROGRESS",
                        f.engineer().user().id(),
                        "CHECK-SUP",
                        Map.of());
        assertEquals(
                400,
                request(
                                f.admin(),
                                "/orders/" + other.id() + "/checklist/" + task.id() + "/history",
                                null,
                                null)
                        .statusCode());
        assertEquals(
                400,
                request(f.admin(), base(f) + "/" + task.id() + "/history?page=0", null, null)
                        .statusCode());
    }

    @Test
    void optionalPendingWaiverStillNeedsReview() throws Exception {
        var f = fixture();
        var task = create(f, false, false);
        ok(act(f, f.engineer(), task, "REQUEST_WAIVER"));
        assertEquals(400, orderAct(f, f.engineer(), "SUBMIT").statusCode());
        ok(act(f, f.reviewer(), task, "REJECT_WAIVER"));
        ok(orderAct(f, f.engineer(), "SUBMIT"));
    }
}
