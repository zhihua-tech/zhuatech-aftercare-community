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
 * 模板审批、版本隔离及应用回滚。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:checklist_templates;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Template-Test-402-Password!"
        })
class ChecklistTemplatesTest {
    @Autowired Store s;
    @Autowired Workbench workbench;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    record Actor(User user, String token) {}

    record Fixture(Actor maker, Actor approver, Actor dispatcher, Actor engineer, Item order) {}

    Actor actor(String tenant, String role) {
        String id = UUID.randomUUID().toString(), token = UUID.randomUUID().toString();
        var user = new User(id, tenant, id, "模板验收" + role, role, "TEST-TEMPLATE-SUP");
        s.db.update(
                "INSERT INTO"
                    + " ac_user(id,tenant,username,name,password_hash,role,supplier,status,profile)"
                    + " VALUES(?,?,?,?,?,?,?,?,?)",
                id,
                tenant,
                id,
                user.name(),
                "unused",
                role,
                user.supplier(),
                "ACTIVE",
                "{}");
        s.db.update(
                "INSERT INTO ac_session VALUES(?,?,?)",
                hash(token),
                id,
                System.currentTimeMillis() + 600000);
        return new Actor(user, token);
    }

    Fixture fixture() {
        String tenant = UUID.randomUUID().toString();
        var maker = actor(tenant, "ADMIN");
        var approver = actor(tenant, "ADMIN");
        var dispatcher = actor(tenant, "DISPATCHER");
        var engineer = actor(tenant, "ENGINEER");
        var order =
                s.insert(
                        maker.user(),
                        "orders",
                        "模板应用验收",
                        "NEW",
                        engineer.user().id(),
                        engineer.user().supplier(),
                        Map.of());
        return new Fixture(maker, approver, dispatcher, engineer, order);
    }

    HttpResponse<String> request(Actor actor, String path, Object body, String key)
            throws Exception {
        var r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path));
        if (actor != null) r.header("Authorization", "Bearer " + actor.token());
        if (body != null)
            r.header("Content-Type", "application/json")
                    .header("Idempotency-Key", key)
                    .POST(HttpRequest.BodyPublishers.ofString(s.json(body)));
        else r.GET();
        return http.send(r.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> request(Actor actor, String path, Object body) throws Exception {
        return request(actor, path, body, UUID.randomUUID().toString());
    }

    Map<String, Object> ok(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body());
        return s.map(response.body());
    }

    Item item(HttpResponse<String> response) {
        var result = ok(response);
        var row = s.map(s.json(result.get("item")));
        return s.find(
                s.internal(new User("test", tenantOf(text(row, "id")), "", "", "ADMIN", "")),
                text(row, "id"));
    }

    String tenantOf(String id) {
        return s.db.queryForObject("SELECT tenant FROM ac_record WHERE id=?", String.class, id);
    }

    Map<String, Object> row(String title) {
        return Map.of(
                "title",
                title,
                "instruction",
                "断电后检查接口并记录结果",
                "required",
                true,
                "evidenceRequired",
                false);
    }

    Map<String, Object> createInput(String code, List<Map<String, Object>> rows, Item source) {
        return Map.of(
                "code",
                code,
                "title",
                "终端现场服务标准",
                "description",
                "适用于现场接口检修",
                "rows",
                rows,
                "sourceId",
                source == null ? "" : source.id(),
                "sourceVersion",
                source == null ? 0 : source.version(),
                "reason",
                "本地模板验收");
    }

    Item create(Fixture f) throws Exception {
        return item(
                request(
                        f.maker(),
                        "/checklist-templates",
                        createInput("QA-TEMPLATE", List.of(row("安全断电"), row("接口复测")), null)));
    }

    Item act(Actor actor, Item x, String action) throws Exception {
        return item(
                request(
                        actor,
                        "/checklist-templates/" + x.id() + "/" + action,
                        Map.of("version", x.version(), "reason", "本地验收操作")));
    }

    Item active(Fixture f) throws Exception {
        return act(f.approver(), act(f.maker(), create(f), "SUBMIT"), "APPROVE");
    }

    @Test
    void templateHistoryShowsCreationAndApprovalReasonsOnlyToTenantAdmins() throws Exception {
        var f = fixture();
        Item template = active(f);
        String base = "/entities/checklistTemplates/" + template.id() + "/history";
        var result = ok(request(f.maker(), base, null));
        assertEquals(3, ((Number) result.get("total")).intValue());
        for (Object raw : (List<?>) result.get("items")) {
            var row = (Map<?, ?>) raw;
            var detail = ok(request(f.approver(), base + "/" + row.get("id"), null));
            assertEquals(
                    row.get("action").equals("CREATE_checklistTemplates") ? "本地模板验收" : "本地验收操作",
                    detail.get("reason"));
            assertFalse(detail.containsKey("before"));
            assertFalse(detail.containsKey("after"));
        }
        assertEquals(403, request(f.dispatcher(), base, null).statusCode());
        assertEquals(403, request(f.engineer(), base, null).statusCode());
        assertEquals(
                404,
                request(actor(UUID.randomUUID().toString(), "ADMIN"), base, null).statusCode());
        assertEquals(401, request(null, base, null).statusCode());
    }

    @Test
    void replacedTemplateHistoryUsesNewApprovalReasonNotOldCreationReason() throws Exception {
        var f = fixture();
        Item previous = active(f);
        Item next =
                item(
                        request(
                                f.maker(),
                                "/checklist-templates",
                                createInput("QA-TEMPLATE", List.of(row("修订检查")), previous)));
        next = act(f.maker(), next, "SUBMIT");
        item(
                request(
                        f.approver(),
                        "/checklist-templates/" + next.id() + "/APPROVE",
                        Map.of("version", next.version(), "reason", "复核修订要求后批准新版")));
        String id =
                s.db.queryForObject(
                        "SELECT id FROM ac_audit WHERE target_id=? AND"
                            + " action='CHECKLIST_TEMPLATE_SUPERSEDED'",
                        String.class,
                        previous.id());
        var detail =
                ok(
                        request(
                                f.maker(),
                                "/entities/checklistTemplates/" + previous.id() + "/history/" + id,
                                null));
        assertEquals("复核修订要求后批准新版", detail.get("reason"));
        assertEquals("ACTIVE", detail.get("statusBefore"));
        assertEquals("SUPERSEDED", detail.get("statusAfter"));
    }

    Map<String, Object> applyInput(Item template, Item order) {
        return Map.of(
                "version",
                template.version(),
                "orderVersion",
                order.version(),
                "reason",
                "按现场服务标准应用");
    }

    String applyPath(Item template, Item order) {
        return "/checklist-templates/" + template.id() + "/apply-to-order/" + order.id();
    }

    List<Item> tasks(Fixture f) {
        return ServiceChecklist.tasks(
                s, f.maker().user(), s.find(f.maker().user(), f.order().id()));
    }

    @Test
    void templateSearchUsesCaseInsensitiveLiteralCharacters() throws Exception {
        var f = fixture();
        create(f);
        assertEquals(
                1,
                ((Number)
                                ok(request(f.maker(), "/checklist-templates?q=qa-template", null))
                                        .get("total"))
                        .intValue());
        assertEquals(
                0,
                ((Number) ok(request(f.maker(), "/checklist-templates?q=%25", null)).get("total"))
                        .intValue());
        assertEquals(
                0,
                ((Number) ok(request(f.maker(), "/checklist-templates?q=_", null)).get("total"))
                        .intValue());
        assertEquals(
                0,
                ((Number) ok(request(f.maker(), "/checklist-templates?q=!", null)).get("total"))
                        .intValue());
    }

    @Test
    void templatePaginationDoesNotLoseOlderRows() throws Exception {
        var f = fixture();
        for (int i = 0; i < 21; i++)
            ok(
                    request(
                            f.maker(),
                            "/checklist-templates",
                            createInput("PAGE-" + i, List.of(row("检查")), null)));
        var first = ok(request(f.maker(), "/checklist-templates?page=1", null));
        var second = ok(request(f.maker(), "/checklist-templates?page=2", null));
        assertEquals(21, ((Number) first.get("total")).intValue());
        assertEquals(20, ((List<?>) first.get("items")).size());
        assertEquals(1, ((List<?>) second.get("items")).size());
        assertEquals(400, request(f.maker(), "/checklist-templates?page=0", null).statusCode());
    }

    @Test
    void independentTemplateApprovalAppearsInWorkbench() throws Exception {
        var f = fixture();
        var pending = act(f.maker(), create(f), "SUBMIT");
        assertEquals(
                0,
                ((Number)
                                workbench
                                        .tasks(f.maker().user(), "checklistTemplateApprove", 1)
                                        .get("total"))
                        .intValue());
        assertEquals(
                1,
                ((Number)
                                workbench
                                        .tasks(f.approver().user(), "checklistTemplateApprove", 1)
                                        .get("total"))
                        .intValue());
        act(f.approver(), pending, "APPROVE");
        assertEquals(
                0,
                ((Number)
                                workbench
                                        .tasks(f.approver().user(), "checklistTemplateApprove", 1)
                                        .get("total"))
                        .intValue());
    }

    @Test
    void approvedTemplateCreatesBlockingTasksWithImmutableSource() throws Exception {
        var f = fixture();
        var template = active(f);
        var result =
                ok(
                        request(
                                f.dispatcher(),
                                applyPath(template, f.order()),
                                applyInput(template, f.order())));
        assertEquals(2, ((Number) result.get("appliedCount")).intValue());
        assertEquals(1, ((Number) result.get("orderVersion")).intValue());
        var tasks = tasks(f);
        assertEquals(2, tasks.size());
        assertEquals(2, ServiceChecklist.pending(tasks));
        for (var task : tasks) {
            assertEquals(template.id(), text(task.data(), "templateId"));
            assertEquals(1, Business.integer(task.data(), "templateRevision", 1, 10));
        }
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE target_id=? AND"
                                + " action='CHECKLIST_TEMPLATE_APPLIED'",
                        Integer.class,
                        f.order().id()));
    }

    @Test
    void makerCannotApproveOwnTemplate() throws Exception {
        var f = fixture();
        var pending = act(f.maker(), create(f), "SUBMIT");
        assertEquals(
                403,
                request(
                                f.maker(),
                                "/checklist-templates/" + pending.id() + "/APPROVE",
                                Map.of("version", pending.version(), "reason", "不允许自审"))
                        .statusCode());
        assertEquals("PENDING", s.find(f.maker().user(), pending.id()).status());
    }

    @Test
    void dispatcherSeesOnlyActiveTemplatesAndCannotManage() throws Exception {
        var f = fixture();
        var draft = create(f);
        assertEquals(
                0,
                ((Number)
                                ok(request(
                                                f.dispatcher(),
                                                "/checklist-templates?status=DRAFT",
                                                null))
                                        .get("total"))
                        .intValue());
        assertEquals(
                403,
                request(f.dispatcher(), "/checklist-templates/" + draft.id(), null).statusCode());
        assertEquals(
                403,
                request(
                                f.dispatcher(),
                                "/checklist-templates",
                                createInput("OTHER-CODE", List.of(row("检查")), null))
                        .statusCode());
        var approved = act(f.approver(), act(f.maker(), draft, "SUBMIT"), "APPROVE");
        assertEquals(
                1,
                ((Number) ok(request(f.dispatcher(), "/checklist-templates", null)).get("total"))
                        .intValue());
        assertEquals(
                200,
                request(f.dispatcher(), "/checklist-templates/" + approved.id(), null)
                        .statusCode());
    }

    @Test
    void noAnonymousEngineerOrCrossTenantAccess() throws Exception {
        var f = fixture();
        var template = active(f);
        var outsider = actor(UUID.randomUUID().toString(), "ADMIN");
        assertEquals(401, request(null, "/checklist-templates", null).statusCode());
        assertEquals(403, request(f.engineer(), "/checklist-templates", null).statusCode());
        assertEquals(
                404, request(outsider, "/checklist-templates/" + template.id(), null).statusCode());
        assertEquals(
                403,
                request(
                                f.engineer(),
                                applyPath(template, f.order()),
                                applyInput(template, f.order()))
                        .statusCode());
        assertEquals(
                404,
                request(outsider, applyPath(template, f.order()), applyInput(template, f.order()))
                        .statusCode());
    }

    @Test
    void draftAndDisabledTemplatesCannotApply() throws Exception {
        var f = fixture();
        var draft = create(f);
        assertEquals(
                400,
                request(f.maker(), applyPath(draft, f.order()), applyInput(draft, f.order()))
                        .statusCode());
        var disabled =
                act(
                        f.approver(),
                        act(f.approver(), act(f.maker(), draft, "SUBMIT"), "APPROVE"),
                        "DISABLE");
        assertEquals(
                400,
                request(f.maker(), applyPath(disabled, f.order()), applyInput(disabled, f.order()))
                        .statusCode());
        assertTrue(tasks(f).isEmpty());
    }

    @Test
    void replayAndNewKeyCannotDuplicateTasks() throws Exception {
        var f = fixture();
        var template = active(f);
        String key = UUID.randomUUID().toString();
        var input = applyInput(template, f.order());
        var first = request(f.maker(), applyPath(template, f.order()), input, key);
        assertEquals(200, first.statusCode());
        var replay = request(f.maker(), applyPath(template, f.order()), input, key);
        assertEquals(s.map(first.body()), s.map(replay.body()));
        assertEquals(409, request(f.maker(), applyPath(template, f.order()), input).statusCode());
        var latest = s.find(f.maker().user(), f.order().id());
        assertEquals(
                400,
                request(f.maker(), applyPath(template, latest), applyInput(template, latest))
                        .statusCode());
        assertEquals(2, tasks(f).size());
    }

    @Test
    void existingNameConflictRollsBackWholeTemplate() throws Exception {
        var f = fixture();
        var template = active(f);
        s.insert(
                f.maker().user(),
                "servicetasks",
                "接口复测",
                "TODO",
                f.maker().user().id(),
                "",
                Map.of(
                        "orderId",
                        f.order().id(),
                        "titleKey",
                        ChecklistTemplates.titleKey("接口复测"),
                        "required",
                        true));
        assertEquals(
                400,
                request(f.maker(), applyPath(template, f.order()), applyInput(template, f.order()))
                        .statusCode());
        assertEquals(1, tasks(f).size());
        assertEquals(0, s.find(f.maker().user(), f.order().id()).version());
    }

    @Test
    void capacityConflictDoesNotPartiallyAppend() throws Exception {
        var f = fixture();
        var template = active(f);
        for (int i = 0; i < 49; i++)
            s.insert(
                    f.maker().user(),
                    "servicetasks",
                    "历史" + i,
                    "CANCELLED",
                    f.maker().user().id(),
                    "",
                    Map.of("orderId", f.order().id()));
        assertEquals(
                400,
                request(f.maker(), applyPath(template, f.order()), applyInput(template, f.order()))
                        .statusCode());
        assertEquals(49, tasks(f).size());
    }

    @Test
    void startedOrHandoverFrozenOrderCannotApply() throws Exception {
        var f = fixture();
        var template = active(f);
        for (String status :
                List.of("IN_PROGRESS", "WAITING_PARTS", "PENDING_REVIEW", "CLOSED", "CANCELLED")) {
            s.db.update("UPDATE ac_record SET status=? WHERE id=?", status, f.order().id());
            assertEquals(
                    400,
                    request(
                                    f.maker(),
                                    applyPath(template, f.order()),
                                    applyInput(template, f.order()))
                            .statusCode());
        }
        s.db.update(
                "UPDATE ac_record SET status='ACCEPTED',body=? WHERE id=?",
                s.json(Map.of("pendingHandoverId", "frozen")),
                f.order().id());
        assertEquals(
                400,
                request(f.maker(), applyPath(template, f.order()), applyInput(template, f.order()))
                        .statusCode());
        assertTrue(tasks(f).isEmpty());
    }

    @Test
    void revisionReplacesOnlyTemplateNotExistingOrder() throws Exception {
        var f = fixture();
        var original = active(f);
        ok(request(f.maker(), applyPath(original, f.order()), applyInput(original, f.order())));
        var revision =
                item(
                        request(
                                f.maker(),
                                "/checklist-templates",
                                createInput("QA-TEMPLATE", List.of(row("修订后的要求")), original)));
        var latest = act(f.approver(), act(f.maker(), revision, "SUBMIT"), "APPROVE");
        assertEquals("SUPERSEDED", s.find(f.maker().user(), original.id()).status());
        assertEquals("ACTIVE", latest.status());
        assertEquals(2, tasks(f).size());
        assertTrue(
                tasks(f).stream()
                        .allMatch(t -> text(t.data(), "templateId").equals(original.id())));
        var order = s.find(f.maker().user(), f.order().id());
        assertEquals(
                400,
                request(f.maker(), applyPath(latest, order), applyInput(latest, order))
                        .statusCode());
    }

    @Test
    void concurrentApplicationHasOneWinner() throws Exception {
        var f = fixture();
        var template = active(f);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<Integer> call =
                    () ->
                            request(
                                            f.maker(),
                                            applyPath(template, f.order()),
                                            applyInput(template, f.order()))
                                    .statusCode();
            var a = executor.submit(call);
            var b = executor.submit(call);
            var results = new ArrayList<>(List.of(a.get(), b.get()));
            Collections.sort(results);
            assertEquals(List.of(200, 409), results);
        }
        assertEquals(2, tasks(f).size());
    }

    @Test
    void rejectsForgedFieldsInvalidBooleansDuplicateNamesAndEmptyRows() throws Exception {
        var f = fixture();
        var valid = createInput("BAD-TEMPLATE", List.of(row("检查")), null);
        var forged = new LinkedHashMap<>(valid);
        forged.put("status", "ACTIVE");
        assertEquals(400, request(f.maker(), "/checklist-templates", forged).statusCode());
        var wrong = new LinkedHashMap<>(row("检查"));
        wrong.put("required", "true");
        assertEquals(
                400,
                request(
                                f.maker(),
                                "/checklist-templates",
                                createInput("BAD-TEMPLATE", List.of(wrong), null))
                        .statusCode());
        assertEquals(
                400,
                request(
                                f.maker(),
                                "/checklist-templates",
                                createInput("BAD-TEMPLATE", List.of(row("ＡＢＣ"), row("abc")), null))
                        .statusCode());
        assertEquals(
                400,
                request(
                                f.maker(),
                                "/checklist-templates",
                                createInput("BAD-TEMPLATE", List.of(), null))
                        .statusCode());
    }

    @Test
    void duplicateCodeAndConcurrentRevisionAreRejected() throws Exception {
        var f = fixture();
        var template = active(f);
        assertEquals(
                400,
                request(
                                f.maker(),
                                "/checklist-templates",
                                createInput("qa-template", List.of(row("其他")), null))
                        .statusCode());
        ok(
                request(
                        f.maker(),
                        "/checklist-templates",
                        createInput("QA-TEMPLATE", List.of(row("改版")), template)));
        assertEquals(
                400,
                request(
                                f.approver(),
                                "/checklist-templates",
                                createInput("QA-TEMPLATE", List.of(row("另一个改版")), template))
                        .statusCode());
    }

    @Test
    void sourceVersionChangeBlocksApprovalAndLeavesBothUnchanged() throws Exception {
        var f = fixture();
        var template = active(f);
        var revision =
                item(
                        request(
                                f.maker(),
                                "/checklist-templates",
                                createInput("QA-TEMPLATE", List.of(row("改版")), template)));
        var pending = act(f.maker(), revision, "SUBMIT");
        act(f.approver(), template, "DISABLE");
        assertEquals(
                409,
                request(
                                f.approver(),
                                "/checklist-templates/" + pending.id() + "/APPROVE",
                                Map.of("version", pending.version(), "reason", "旧版本已变更"))
                        .statusCode());
        assertEquals("PENDING", s.find(f.maker().user(), pending.id()).status());
        assertEquals("DISABLED", s.find(f.maker().user(), template.id()).status());
    }

    @Test
    void rejectionCanBeEditedAndResubmittedButActiveCannotEdit() throws Exception {
        var f = fixture();
        var rejected = act(f.approver(), act(f.maker(), create(f), "SUBMIT"), "REJECT");
        var edit =
                Map.of(
                        "version",
                        rejected.version(),
                        "title",
                        "修正说明",
                        "description",
                        "按审核意见更新",
                        "rows",
                        List.of(row("已修改检查")),
                        "reason",
                        "补正");
        var draft =
                item(request(f.maker(), "/checklist-templates/" + rejected.id() + "/EDIT", edit));
        assertEquals("DRAFT", draft.status());
        var approved = act(f.approver(), act(f.maker(), draft, "SUBMIT"), "APPROVE");
        var modified = new LinkedHashMap<String, Object>(edit);
        modified.put("version", approved.version());
        assertEquals(
                403,
                request(f.maker(), "/checklist-templates/" + approved.id() + "/EDIT", modified)
                        .statusCode());
    }

    @Test
    void idempotencyKeyCannotBeReusedForDifferentTemplate() throws Exception {
        var f = fixture();
        String key = UUID.randomUUID().toString();
        var body = createInput("QA-KEY", List.of(row("检查")), null);
        var first = request(f.maker(), "/checklist-templates", body, key);
        assertEquals(200, first.statusCode());
        assertEquals(
                s.map(first.body()), ok(request(f.maker(), "/checklist-templates", body, key)));
        var changed = new LinkedHashMap<>(body);
        changed.put("title", "另一个模板");
        assertEquals(400, request(f.maker(), "/checklist-templates", changed, key).statusCode());
    }

    @Test
    void checklistSnapshotIncludesTemplateVersion() throws Exception {
        var f = fixture();
        var template = active(f);
        ok(request(f.maker(), applyPath(template, f.order()), applyInput(template, f.order())));
        for (Item task : tasks(f))
            s.db.update("UPDATE ac_record SET status='DONE' WHERE id=?", task.id());
        var snapshot =
                ServiceChecklist.readySnapshot(
                        s, f.maker().user(), s.find(f.maker().user(), f.order().id()));
        assertEquals("QA-TEMPLATE", snapshot.getFirst().get("templateCode"));
        assertEquals(1, ((Number) snapshot.getFirst().get("templateRevision")).intValue());
    }
}
