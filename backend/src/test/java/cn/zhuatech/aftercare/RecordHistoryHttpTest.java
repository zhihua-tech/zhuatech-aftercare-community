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

/** 完整操作记录的HTTP权限与分页回归。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:record_history;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Record-History-HTTP-382!"
        })
class RecordHistoryHttpTest {
    @Autowired Store s;
    @Autowired Business business;
    @LocalServerPort int port;
    final HttpClient client = HttpClient.newHttpClient();

    @Test
    void relatedRecordsBeyondHundredArePagedWithoutCrossTenantRows() throws Exception {
        Identity admin = identity("ADMIN", "default", "");
        Item project = s.insert(admin.user(), "projects", "关联分页项目", "ACTIVE", "", "", Map.of());
        for (int i = 0; i < 107; i++)
            s.insert(
                    admin.user(),
                    "contracts",
                    "合同" + i,
                    "ACTIVE",
                    "",
                    "",
                    Map.of("projectId", project.id()));
        Identity other = identity("ADMIN", "other-related", "");
        s.insert(
                other.user(),
                "contracts",
                "不可见跨企业合同",
                "ACTIVE",
                "",
                "",
                Map.of("projectId", project.id()));
        Set<String> ids = new HashSet<>();
        for (int page = 1; page <= 6; page++) {
            var response =
                    get(
                            admin.token(),
                            "/entities/projects/" + project.id() + "/related?page=" + page);
            assertEquals(200, response.statusCode(), response.body());
            var data = s.map(response.body());
            assertEquals(107, ((Number) data.get("total")).intValue());
            var items = (List<?>) data.get("items");
            assertEquals(page == 6 ? 7 : 20, items.size());
            for (Object row : items) assertTrue(ids.add(((Map<?, ?>) row).get("id").toString()));
            assertFalse(response.body().contains("不可见跨企业合同"));
        }
        var preview = business.related(admin.user(), project.id(), "projects");
        var limited = RelatedRecords.page(s, business, admin.user(), preview, 1, 100);
        assertEquals(100, ((List<?>) limited.get("items")).size());
        assertEquals(107L, limited.get("total"));
    }

    @Test
    void relatedFeeAllocationRespectsOwnerAndSupplierScope() throws Exception {
        Identity engineer = identity("ENGINEER", "default", "RELATED-SUP1"),
                otherEngineer = identity("ENGINEER", "default", "RELATED-SUP2");
        Item order = order(engineer);
        Item visibleBill =
                s.insert(
                        engineer.user(),
                        "bills",
                        "可见账单",
                        "PENDING",
                        engineer.user().id(),
                        "RELATED-SUP1",
                        Map.of());
        Item hiddenBill =
                s.insert(
                        otherEngineer.user(),
                        "bills",
                        "不可见账单",
                        "PENDING",
                        otherEngineer.user().id(),
                        "RELATED-SUP2",
                        Map.of());
        Item vendorFee=s.insert(
                s.internal(engineer.user()),
                "fees",
                "服务商工单费用",
                "CONFIRMED",
                engineer.user().id(),
                "RELATED-SUP1",
                Map.of("orderId", order.id(), "allocationId", visibleBill.id(), "payeeType", "SUPPLIER"));
        s.insert(
                s.internal(otherEngineer.user()),
                "fees",
                "他人费用",
                "CONFIRMED",
                otherEngineer.user().id(),
                "RELATED-SUP2",
                Map.of("orderId", order.id(), "allocationId", hiddenBill.id(), "payeeType", "SUPPLIER"));
        var personal = s.insert(engineer.user(), "fees", "历史个人费用", "CONFIRMED",
                engineer.user().id(), "RELATED-SUP1",
                Map.of("orderId", order.id(), "payeeType", "PERSON"));
        var own = get(engineer.token(), "/entities/orders/" + order.id() + "/related");
        assertEquals(200, own.statusCode());
        assertFalse(own.body().contains(vendorFee.id()));
        assertEquals(404,get(engineer.token(),"/entities/fees/"+vendorFee.id()).statusCode());
        assertFalse(get(engineer.token(),"/entities/fees").body().contains(vendorFee.id()));
        assertTrue(own.body().contains(personal.id()));
        assertFalse(own.body().contains("他人费用"));
        assertFalse(own.body().contains("账单"));
        Identity supplier = identity("SUPPLIER", "default", "RELATED-SUP1");
        var scoped = get(supplier.token(), "/entities/orders/" + order.id() + "/related");
        assertEquals(200, scoped.statusCode());
        assertTrue(scoped.body().contains("可见账单"));
        assertFalse(scoped.body().contains("不可见账单"));
        assertFalse(scoped.body().contains(personal.id()));
        assertEquals(2, ((Number) s.map(scoped.body()).get("total")).intValue());
    }

    @Test
    void typedReferencesExcludeCodeCollisionsAndExposeFormulaBeforeBilling() throws Exception {
        var admin = identity("ADMIN","scope-link-types","");
        Item formula=s.insert(admin.user(),"formulas","工单原定价","ACTIVE","","",Map.of());
        Item order=s.insert(admin.user(),"orders","尚未结费的工单","NEW","","",Map.of("formulaId",formula.id()));
        Item channel=s.insert(admin.user(),"channels","与工单编号同码","ACTIVE","","",Map.of("code",order.id()));
        var relations=get(admin.token(),"/entities/formulas/"+formula.id()+"/related");
        assertEquals(200,relations.statusCode());
        assertTrue(relations.body().contains(order.id()));
        var result=get(admin.token(),"/entities/channels/"+channel.id()+"/related");
        assertEquals(200,result.statusCode());
        assertEquals(0,((Number)s.map(result.body()).get("total")).intValue());
    }

    @Test
    void historicalAndCurrentBillsAreDistinctAndInvisibleFeesCannotBridgeThem() throws Exception {
        var admin=identity("ADMIN","scope-link-history","");
        var supplier=identity("SUPPLIER","scope-link-history","S1");
        Item order=s.insert(admin.user(),"orders","同服务商工单","CLOSED","","S1",Map.of());
        Item fee=s.insert(admin.user(),"fees","维修费","CONFIRMED","","S1",Map.of("orderId",order.id(),"payeeType","SUPPLIER"));
        Item hidden=s.insert(admin.user(),"fees","个人服务费","CONFIRMED","","S1",Map.of("orderId",order.id(),"payeeType","PERSON"));
        Item old=s.insert(admin.user(),"bills","原账单","CORRECTED","","S1",Map.of("feeIds",List.of(fee.id())));
        Item live=s.insert(admin.user(),"bills","重开账单","PENDING","","S1",Map.of("feeIds",List.of(fee.id())));
        Item unrelated=s.insert(admin.user(),"bills","历史异常归集","VOID","","S1",Map.of("feeIds",List.of(hidden.id())));
        var linked = new HashMap<>(fee.data());
        linked.put("allocationId",live.id());
        s.save(admin.user(),fee,fee.status(),fee.owner(),linked,"TEST_ALLOCATION");
        var result=get(supplier.token(),"/entities/orders/"+order.id()+"/related");
        assertEquals(200,result.statusCode());
        assertTrue(result.body().contains(old.id()) && result.body().contains(live.id()));
        assertFalse(result.body().contains(unrelated.id()));
        assertEquals(3,((Number)s.map(result.body()).get("total")).intValue());
        var reverse=get(supplier.token(),"/entities/bills/"+unrelated.id()+"/related");
        assertEquals(200,reverse.statusCode());
        assertEquals(0,((Number)s.map(reverse.body()).get("total")).intValue());
    }

    @Test
    void relatedEndpointValidatesSourceAndPagination() throws Exception {
        Identity engineer = identity("ENGINEER", "default", "RELATED-PRIVATE"),
                other = identity("ENGINEER", "default", "RELATED-PRIVATE");
        Item order = order(engineer);
        String path = "/entities/orders/" + order.id() + "/related";
        assertEquals(401, get(null, path).statusCode());
        assertEquals(404, get(other.token(), path).statusCode());
        assertEquals(400, get(engineer.token(), path + "?page=0").statusCode());
        assertEquals(
                403,
                get(engineer.token(), "/entities/projects/" + order.id() + "/related")
                        .statusCode());
    }

    @Test
    void correctedBillDirectAndReverseReferencesAreDeduplicated() throws Exception {
        Identity supplier = identity("SUPPLIER", "default", "RELATED-CORRECTED");
        Item fee =
                s.insert(
                        supplier.user(),
                        "fees",
                        "更正后费用",
                        "CONFIRMED",
                        supplier.user().id(),
                        supplier.user().supplier(),
                        Map.of("payeeType", "SUPPLIER"));
        Item bill =
                s.insert(
                        supplier.user(),
                        "bills",
                        "历史更正账单",
                        "CORRECTED",
                        supplier.user().id(),
                        supplier.user().supplier(),
                        Map.of("feeIds", List.of(fee.id())));
        s.save(
                supplier.user(),
                fee,
                fee.status(),
                fee.owner(),
                Map.of("lastCorrectedBillId", bill.id(), "payeeType", "SUPPLIER"),
                "TEST_ONLY");
        var response = get(supplier.token(), "/entities/fees/" + fee.id() + "/related");
        assertEquals(200, response.statusCode());
        assertEquals(1, ((Number) s.map(response.body()).get("total")).intValue());
    }

    String historyId(Item item, String action) {
        return s.db.queryForObject(
                "SELECT id FROM ac_audit WHERE target_id=? AND action=?",
                String.class,
                item.id(),
                action);
    }

    @Test
    void billHistoryReadsTheClaimedLineAtTheTimeOfTheDecision() throws Exception {
        Identity supplier = identity("SUPPLIER","default","HIST-BILL");
        var u = supplier.user();
        Item bill = s.insert(u,"bills","申诉历史核对","PENDING","",u.supplier(),Map.of());
        bill = s.save(u,bill,"DISPUTED","",Map.of("lastReason","首笔费用待核对","claimLine","第 1 笔"),"DISPUTE_bills");
        String audit = historyId(bill,"DISPUTE_bills");
        bill = s.save(u,bill,"PENDING","",Map.of("claimLine","第 1 笔"),"RESOLVE_bills");
        bill = s.save(u,bill,"DISPUTED","",Map.of("claimLine","整张账单","lastReason","第二次说明"),"DISPUTE_bills");
        String url = "/entities/bills/"+bill.id()+"/history/"+audit;
        var response = get(supplier.token(),url);
        assertEquals(200,response.statusCode(),response.body());
        assertEquals("第 1 笔",s.map(response.body()).get("claimLine"));
        assertEquals("首笔费用待核对",s.map(response.body()).get("reason"));
        assertFalse(response.body().contains("第二次说明"));
        var denied=get(identity("SUPPLIER","default","HIST-OTHER").token(),url);
        assertTrue(Set.of(403,404).contains(denied.statusCode()));
    }

    @Test
    void detailShowsStatusVersionAndReasonWithoutPrivateSnapshots() throws Exception {
        Identity engineer = identity("ENGINEER", "default", "DETAIL-SUP");
        Item order = order(engineer);
        s.save(
                engineer.user(),
                order,
                "PENDING_REVIEW",
                order.owner(),
                Map.of(
                        "lastReason", "现场维修完成，提交复核\n等待复核员确认",
                        "payeeReference", "private-openid-detail",
                        "paymentPayload", Map.of("token", "private-token-detail"),
                        "report", "完整服务报告不通过操作摘要重复返回"),
                "SUBMIT_orders");
        var response = get(engineer.token(), path(order) + "/" + historyId(order, "SUBMIT_orders"));
        assertEquals(200, response.statusCode(), response.body());
        var data = s.map(response.body());
        assertEquals("IN_PROGRESS", data.get("statusBefore"));
        assertEquals("PENDING_REVIEW", data.get("statusAfter"));
        assertEquals(0, ((Number) data.get("versionBefore")).intValue());
        assertEquals(1, ((Number) data.get("versionAfter")).intValue());
        assertTrue(data.get("reason").toString().contains("现场维修完成"));
        assertEquals(
                Set.of(
                        "id",
                        "action",
                        "actor",
                        "time",
                        "statusBefore",
                        "statusAfter",
                        "versionBefore",
                        "versionAfter",
                        "reason"),
                data.keySet());
        for (String hidden :
                List.of(
                        "private-openid-detail",
                        "private-token-detail",
                        "paymentPayload",
                        "完整服务报告",
                        "before_json")) assertFalse(response.body().contains(hidden));
    }

    @Test
    void internalEventsDoNotReattributeOldHumanReason() throws Exception {
        Identity engineer = identity("ENGINEER", "default", "DETAIL-INTERNAL");
        Item order = order(engineer);
        s.save(
                engineer.user(),
                order,
                order.status(),
                order.owner(),
                Map.of("lastReason", "旧人工备注不应出现在自动动作上"),
                "TEST_INTERNAL_EVENT");
        var response =
                get(engineer.token(), path(order) + "/" + historyId(order, "TEST_INTERNAL_EVENT"));
        assertEquals(200, response.statusCode());
        assertEquals("", s.map(response.body()).get("reason"));
        assertFalse(response.body().contains("旧人工备注"));
    }

    @Test
    void detailRejectsCrossRecordAndCrossOwnerEvenWithKnownAuditId() throws Exception {
        Identity engineer = identity("ENGINEER", "default", "DETAIL-BOUNDARY");
        Item order = order(engineer), otherOrder = order(engineer);
        String auditId = historyId(order, "CREATE_orders"), endpoint = path(order) + "/" + auditId;
        assertEquals(401, get(null, endpoint).statusCode());
        assertEquals(404, get(engineer.token(), path(otherOrder) + "/" + auditId).statusCode());
        assertEquals(
                404, get(engineer.token(), path(order) + "/" + UUID.randomUUID()).statusCode());
        assertEquals(400, get(engineer.token(), path(order) + "/" + "x".repeat(37)).statusCode());
        for (Identity outsider :
                List.of(
                        identity("ENGINEER", "default", "DETAIL-BOUNDARY"),
                        identity("SUPPLIER", "default", "OTHER"),
                        identity("ADMIN", "other-detail-tenant", "")))
            assertEquals(404, get(outsider.token(), endpoint).statusCode());
        assertEquals(
                200,
                get(identity("SUPPLIER", "default", "DETAIL-BOUNDARY").token(), endpoint)
                        .statusCode());
    }

    @Test
    void creationSummaryHasNoInventedPreviousStateAndBoundsLegacyNotes() throws Exception {
        Identity engineer = identity("ENGINEER", "default", "DETAIL-CREATE");
        Item order =
                s.insert(
                        engineer.user(),
                        "orders",
                        "旧说明边界",
                        "NEW",
                        engineer.user().id(),
                        engineer.user().supplier(),
                        Map.of("reason", "长".repeat(1100)));
        var response = get(engineer.token(), path(order) + "/" + historyId(order, "CREATE_orders"));
        assertEquals(200, response.statusCode());
        var data = s.map(response.body());
        assertEquals("", data.get("statusBefore"));
        assertEquals("NEW", data.get("statusAfter"));
        assertEquals(-1, ((Number) data.get("versionBefore")).intValue());
        assertEquals(1000, data.get("reason").toString().length());
    }

    record Identity(User user, String token) {}

    Identity identity(String role, String tenant, String supplier) {
        String id = UUID.randomUUID().toString(), token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO ac_user"
                    + " (id,tenant,username,name,password_hash,role,supplier,status,profile) VALUES"
                    + " (?,?,?,?,?,?,?,?,?)",
                id,
                tenant,
                id,
                "测试账号",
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
        return new Identity(new User(id, tenant, id, "测试账号", role, supplier), token);
    }

    HttpRequest.Builder request(String token, String path) {
        var builder =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return builder;
    }

    HttpResponse<String> get(String token, String path) throws Exception {
        return client.send(request(token, path).build(), HttpResponse.BodyHandlers.ofString());
    }

    Item order(Identity owner) {
        return s.insert(
                owner.user(),
                "orders",
                "历史分页测试单",
                "IN_PROGRESS",
                owner.user().id(),
                owner.user().supplier(),
                Map.of());
    }

    String path(Item item) {
        return "/entities/orders/" + item.id() + "/history";
    }

    @Test
    void completeHistoryBeyondHundredHasStablePagesAndNoPrivatePayload() throws Exception {
        Identity engineer = identity("ENGINEER", "default", "HISTORY-SUP");
        Item order = order(engineer);
        for (int i = 0; i < 105; i++)
            s.audit(
                    engineer.user(),
                    "TEST_EVENT",
                    order.id(),
                    Map.of("payeeReference", "private-recipient"),
                    Map.of("password", "not-for-business-history"));
        Set<String> ids = new HashSet<>();
        for (int page = 1; page <= 6; page++) {
            var response = get(engineer.token(), path(order) + "?page=" + page);
            assertEquals(200, response.statusCode());
            Map<String, Object> data = s.map(response.body());
            assertEquals(106, ((Number) data.get("total")).intValue());
            List<?> rows = (List<?>) data.get("items");
            assertEquals(page == 6 ? 6 : 20, rows.size());
            for (Object value : rows) assertTrue(ids.add(((Map<?, ?>) value).get("id").toString()));
            assertFalse(response.body().contains("private-recipient"));
            assertFalse(response.body().contains("not-for-business-history"));
            assertFalse(response.body().contains("before_json"));
        }
        assertEquals(106, ids.size());
    }

    @Test
    void historyRejectsUnauthenticatedOtherOwnerSupplierAndTenant() throws Exception {
        Identity engineer = identity("ENGINEER", "default", "HISTORY-SUP");
        Item order = order(engineer);
        assertEquals(401, get(null, path(order)).statusCode());
        for (Identity other :
                List.of(
                        identity("ENGINEER", "default", "HISTORY-SUP"),
                        identity("SUPPLIER", "default", "OTHER-SUP"),
                        identity("ADMIN", "other-tenant", ""))) {
            int status = get(other.token(), path(order)).statusCode();
            assertTrue(status == 403 || status == 404);
        }
        Identity supplier = identity("SUPPLIER", "default", "HISTORY-SUP");
        assertEquals(200, get(supplier.token(), path(order)).statusCode());
    }

    @Test
    void pageAndModuleValidationCannotBypassBusinessReadScope() throws Exception {
        Identity engineer = identity("ENGINEER", "default", "HISTORY-SUP");
        Item order = order(engineer);
        assertEquals(400, get(engineer.token(), path(order) + "?page=0").statusCode());
        assertEquals(400, get(engineer.token(), path(order) + "?page=100001").statusCode());
        assertEquals(
                403,
                get(engineer.token(), "/entities/projects/" + order.id() + "/history")
                        .statusCode());
        Identity admin = identity("ADMIN", "default", "");
        assertEquals(
                400, get(admin.token(), "/entities/fees/" + order.id() + "/history").statusCode());
    }

    @Test
    void completedCorrectedAndPaidRecordsCannotReceiveNewAttachments() throws Exception {
        Identity admin = identity("ADMIN", "default", "");
        String boundary = "BoundaryHistory";
        String payload =
                "--"
                        + boundary
                        + "\r\n"
                        + "Content-Disposition: form-data; name=\"file\";"
                        + " filename=\"proof.pdf\"\r\n"
                        + "Content-Type: application/pdf\r\n\r\n"
                        + "%PDF-test\r\n"
                        + "--"
                        + boundary
                        + "--\r\n";
        for (String status : List.of("CORRECTED", "PAID", "COMPLETE")) {
            Item record =
                    s.insert(
                            admin.user(),
                            status.equals("CORRECTED")
                                    ? "bills"
                                    : status.equals("PAID") ? "withdrawals" : "parts",
                            "终态附件保护",
                            status,
                            "",
                            "",
                            Map.of());
            var response =
                    client.send(
                            request(admin.token(), "/attachments/" + record.id())
                                    .header(
                                            "Content-Type",
                                            "multipart/form-data; boundary=" + boundary)
                                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(400, response.statusCode(), response.body());
            assertEquals(
                    0,
                    s.db.queryForObject(
                            "SELECT COUNT(*) FROM ac_attachment WHERE record_id=?",
                            Integer.class,
                            record.id()));
        }
    }
}
