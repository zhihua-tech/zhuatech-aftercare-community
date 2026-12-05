package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;

/** 外部系统回查真实处理结果，按来源隔离并限制敏感数据。知华科技 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:integration_query;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Integration-Query-Test-392!",
            "app.integration-secret=legacy-must-not-bypass-independent-keys"
        })
class IntegrationQueryTest {
    static final Path CONFIG;

    static {
        try {
            CONFIG = Files.createTempFile("aftercare-query-test-", ".json");
            CONFIG.toFile().deleteOnExit();
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("INTEGRATION_CLIENTS_FILE", CONFIG::toString);
    }

    @Autowired Store s;
    @Autowired Business business;
    @Autowired BusinessDocument documents;
    @Autowired WorkflowView workflow;
    @Autowired Accounts accounts;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();
    static final String A = "test-source-a-key-32-characters-for-query";
    static final String B = "test-source-b-key-32-characters-for-query";
    User admin = new User("test", "default", "test", "测试", "ADMIN", "");

    @BeforeEach
    void keys() throws Exception {
        Files.writeString(
                CONFIG,
                s.json(
                        Map.of(
                                "clients",
                                List.of(
                                        Map.of(
                                                "source",
                                                "source-a",
                                                "secret",
                                                A,
                                                "enabled",
                                                true,
                                                "permissions",
                                                List.of("read", "write")),
                                        Map.of(
                                                "source",
                                                "source-b",
                                                "secret",
                                                B,
                                                "enabled",
                                                true,
                                                "permissions",
                                                List.of("read"))))));
        Files.setPosixFilePermissions(CONFIG, PosixFilePermissions.fromString("rw-------"));
    }

    HttpResponse<String> call(String path, Map<String, Object> payload, String secret)
            throws Exception {
        String raw = s.json(payload), ts = Long.toString(System.currentTimeMillis() / 1000);
        String signature =
                IntegrationAccessTest.sign(
                        secret, text(payload, "source"), "/api/integrations" + path, ts, raw);
        return http.send(
                HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + port + "/api/integrations" + path))
                        .header("Content-Type", "application/json")
                        .header("X-Timestamp", ts)
                        .header("X-Signature", signature)
                        .POST(HttpRequest.BodyPublishers.ofString(raw))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    Map<String, Object> ok(HttpResponse<String> result, int code) {
        assertEquals(code, result.statusCode(), result.body());
        return s.map(result.body());
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> first(Map<String, Object> result) {
        return (Map<String, Object>) ((List<?>) result.get("items")).getFirst();
    }

    Map<String, Object> query(String source, String kind, String id) {
        return Map.of("source", source, "kind", kind, "externalIds", List.of(id));
    }

    Item linked(
            String source,
            String external,
            String tenant,
            String kind,
            String status,
            Map<String, Object> data) {
        var user = new User("test", tenant, "test", "测试", "ADMIN", "");
        Item item =
                s.insert(
                        user,
                        kind,
                        "回查数据",
                        status,
                        kind.equals("orders") ? "test-engineer" : "",
                        "",
                        data);
        s.db.update(
                "INSERT INTO ac_external VALUES (?,?,?,?)",
                source,
                external,
                item.id(),
                hash(external));
        return item;
    }

    @Test
    void sourceKeysRemainExactEvenIfAnOldIntegrationUsedDifferentSpelling() throws Exception {
        String external=UUID.randomUUID().toString(), batch=UUID.randomUUID().toString();
        linked("SOURCE-A",external,"default","projects","ACTIVE",Map.of());
        s.db.update("INSERT INTO ac_integration_job VALUES(?,?,?,?,?,?,'SUCCEEDED',1,2,0,0,0,'','{}')",
                UUID.randomUUID().toString(),"default","SOURCE-A",batch,hash("{}"),"{}");
        assertEquals(false,first(ok(call("/query/records",query("source-a","projects",external),A),200)).get("found"));
        assertEquals(false,first(ok(call("/query/jobs",Map.of("source","source-a","batchIds",List.of(batch)),A),200)).get("found"));
        var current=ok(call("/jobs",Map.of("source","source-a","batchId",batch,"events",List.of(
                Map.of("kind","projects","externalId",external,"data",Map.of("title","新来源项目","customer","新企业","contact","联系人")))),A),202);
        assertEquals("SUCCEEDED",current.get("status"));
        assertEquals("新来源项目",first(ok(call("/query/records",query("source-a","projects",external),A),200)).get("title"));
    }

    @Test
    void failedJobReadReturnsOnlyOwnFailedEventPosition() throws Exception {
        String batch=UUID.randomUUID().toString(),external=UUID.randomUUID().toString();
        var valid=Map.of("kind","projects","externalId",external,"data",Map.of("title","待回滚","customer","客户","contact","私密联系人"));
        ok(call("/jobs",Map.of("source","source-a","batchId",batch,"events",List.of(valid,Map.of("kind","other"))),A),202);
        var failure=first(ok(call("/query/jobs",Map.of("source","source-a","batchIds",List.of(batch)),A),200));
        assertEquals("FAILED",failure.get("status"));assertEquals(2,failure.get("failedEventNo"));
        assertFalse(failure.containsKey("error_text"));assertFalse(failure.toString().contains("私密联系人"));
        assertEquals(false,first(ok(call("/query/records",query("source-a","projects",external),A),200)).get("found"));
        assertEquals(false,first(ok(call("/query/jobs",Map.of("source","source-b","batchIds",List.of(batch)),B),200)).get("found"));
    }

    @Test
    void signedBatchThenResultQueryReadsActualDataWithoutPrivateFields() throws Exception {
        String id = UUID.randomUUID().toString(), batch = UUID.randomUUID().toString();
        var event =
                Map.of(
                        "externalId",
                        id,
                        "kind",
                        "projects",
                        "data",
                        Map.of(
                                "title",
                                "外部项目",
                                "customer",
                                "内部客户名称",
                                "contact",
                                "private-contact"));
        var job =
                ok(
                        call(
                                "/jobs",
                                Map.of(
                                        "source",
                                        "source-a",
                                        "batchId",
                                        batch,
                                        "events",
                                        List.of(event)),
                                A),
                        202);
        assertEquals("SUCCEEDED", job.get("status"));
        var record = first(ok(call("/query/records", query("source-a", "projects", id), A), 200));
        assertEquals(true, record.get("found"));
        assertEquals("外部项目", record.get("title"));
        assertFalse(record.toString().contains("private-contact"));
        assertFalse(record.containsKey("owner"));
        var queried =
                first(
                        ok(
                                call(
                                        "/query/jobs",
                                        Map.of("source", "source-a", "batchIds", List.of(batch)),
                                        A),
                                200));
        assertEquals("SUCCEEDED", queried.get("status"));
        assertEquals(1, queried.get("attempts"));
        assertFalse(queried.containsKey("payload"));
        assertFalse(queried.containsKey("result_json"));
        var duplicate =
                ok(
                        call(
                                "/jobs",
                                Map.of(
                                        "source",
                                        "source-a",
                                        "batchId",
                                        batch,
                                        "events",
                                        List.of(event)),
                                A),
                        202);
        assertEquals(job.get("id"), duplicate.get("id"));
        assertEquals(
                false,
                first(
                                ok(
                                        call(
                                                "/query/jobs",
                                                Map.of(
                                                        "source",
                                                        "source-b",
                                                        "batchIds",
                                                        List.of(batch)),
                                                B),
                                        200))
                        .get("found"));
    }

    @Test
    void sourceTenantAndKindCannotBeBypassed() throws Exception {
        String id = UUID.randomUUID().toString(), foreign = UUID.randomUUID().toString();
        linked(
                "source-a",
                id,
                "default",
                "orders",
                "IN_PROGRESS",
                Map.of("report", "unreviewed-secret", "paymentAccount", "private-bank"));
        linked(
                "source-a",
                foreign,
                "other-tenant",
                "orders",
                "CLOSED",
                Map.of("report", "foreign-tenant-report"));
        var own = ok(call("/query/records", query("source-a", "orders", id), A), 200);
        assertEquals(true, first(own).get("found"));
        assertFalse(own.toString().contains("unreviewed-secret"));
        assertFalse(own.toString().contains("private-bank"));
        assertEquals(
                false,
                first(ok(call("/query/records", query("source-b", "orders", id), B), 200))
                        .get("found"));
        assertEquals(
                false,
                first(ok(call("/query/records", query("source-a", "orders", foreign), A), 200))
                        .get("found"));
        assertEquals(
                false,
                first(ok(call("/query/records", query("source-a", "contracts", id), A), 200))
                        .get("found"));
        assertEquals(403, call("/query/records", query("source-b", "orders", id), A).statusCode());
    }

    @Test
    void closedLabelAloneDoesNotReleaseReportOrEnablePrinting() throws Exception {
        String external = UUID.randomUUID().toString();
        var order = linked("source-a", external, "default", "orders", "CLOSED", Map.of("report", "未审核的历史文字"));
        var data = (Map<?,?>)first(ok(call("/query/records", query("source-a","orders",external),A),200)).get("data");
        assertEquals(false,data.get("reportAvailable"));
        assertNull(data.get("closedAt"));
        assertFalse(data.containsKey("report"));
        assertTrue(((List<?>)workflow.describe(admin,order).get("blockedActions")).contains("PRINT_REPORT"));
        assertThrows(IllegalStateException.class,()->documents.generate(admin,"orders",order.id()));
    }

    @Test
    void reportIsPublishedOnlyAfterIndependentClose() throws Exception {
        String id = UUID.randomUUID().toString();
        var order =
                linked(
                        "source-a",
                        id,
                        "default",
                        "orders",
                        "PENDING_REVIEW",
                        Map.of(
                                "report",
                                "现场恢复完成",
                                "hours",
                                2,
                                "distance",
                                10,
                                "submittedBy",
                                "engineer",
                                "lastReason",
                                "内部意见"));
        var before = first(ok(call("/query/records", query("source-a", "orders", id), A), 200));
        assertFalse(before.toString().contains("现场恢复完成"));
        Item closed =
                (Item)
                        business.mutate(
                                admin,
                                UUID.randomUUID().toString(),
                                "orders",
                                order.id(),
                                "CLOSE",
                                Map.of("version", order.version(), "reason", "验收通过"));
        assertEquals("CLOSED", closed.status());
        var after = first(ok(call("/query/records", query("source-a", "orders", id), A), 200));
        assertEquals("CLOSED", after.get("status"));
        assertTrue(after.toString().contains("现场恢复完成"));
        assertTrue(after.toString().contains("closedAt"));
        assertFalse(after.toString().contains("内部意见"));
        assertFalse(after.toString().contains("submittedBy"));
    }

    @Test
    void writeScopesAndLegacySharedSecretCannotBypassClientConfiguration() throws Exception {
        var event =
                Map.of(
                        "externalId",
                        UUID.randomUUID().toString(),
                        "kind",
                        "projects",
                        "data",
                        Map.of("title", "不得创建", "customer", "企业", "contact", "联系人"));
        assertEquals(
                403,
                call("/inbound", Map.of("source", "source-b", "events", List.of(event)), B)
                        .statusCode());
        assertEquals(
                403,
                call(
                                "/inbound",
                                Map.of("source", "source-a", "events", List.of(event)),
                                "legacy-must-not-bypass-independent-keys")
                        .statusCode());
        assertEquals(
                200,
                call("/inbound", Map.of("source", "source-a", "events", List.of(event)), A)
                        .statusCode());
    }

    @Test
    void limitsUnknownFieldsAndInvalidKindsAreExplicitFailures() throws Exception {
        assertEquals(
                400,
                call(
                                "/query/records",
                                Map.of(
                                        "source",
                                        "source-a",
                                        "kind",
                                        "orders",
                                        "externalIds",
                                        Collections.nCopies(51, "x")),
                                A)
                        .statusCode());
        assertEquals(
                400,
                call(
                                "/query/records",
                                Map.of(
                                        "source",
                                        "source-a",
                                        "kind",
                                        "orders",
                                        "externalIds",
                                        List.of("x", "x")),
                                A)
                        .statusCode());
        assertEquals(
                400,
                call(
                                "/query/records",
                                Map.of(
                                        "source",
                                        "source-a",
                                        "kind",
                                        "orders",
                                        "externalIds",
                                        List.of(123)),
                                A)
                        .statusCode());
        assertEquals(
                400,
                call(
                                "/query/records",
                                Map.of(
                                        "source",
                                        "source-a",
                                        "kind",
                                        "orders",
                                        "externalIds",
                                        List.of("x"),
                                        "tenant",
                                        "other"),
                                A)
                        .statusCode());
        assertEquals(
                400, call("/query/records", query("source-a", "withdrawals", "x"), A).statusCode());
        assertEquals(
                400,
                call("/query/jobs", Map.of("source", "source-a", "batchIds", List.of()), A)
                        .statusCode());
    }

    @Test
    void missingIdsAreReturnedInRequestOrderAndContractsAreWhitelisted() throws Exception {
        String id = UUID.randomUUID().toString();
        linked(
                "source-a",
                id,
                "default",
                "contracts",
                "ACTIVE",
                Map.of(
                        "startDate",
                        "2026-01-01",
                        "endDate",
                        "2027-12-31",
                        "maxServices",
                        20,
                        "serviceScope",
                        "维修",
                        "privateAccount",
                        "sensitive"));
        var response =
                ok(
                        call(
                                "/query/records",
                                Map.of(
                                        "source",
                                        "source-a",
                                        "kind",
                                        "contracts",
                                        "externalIds",
                                        List.of("missing", id)),
                                A),
                        200);
        var items = (List<?>) response.get("items");
        assertEquals(2, items.size());
        assertEquals(false, first(response).get("found"));
        assertTrue(items.get(1).toString().contains("2027-12-31"));
        assertFalse(response.toString().contains("sensitive"));
    }

    Item create(String kind, Map<String, Object> data) {
        return (Item)
                business.mutate(admin, UUID.randomUUID().toString(), kind, null, "CREATE", data);
    }

    Item act(User user, Item item, String action, Map<String, Object> values) {
        var body = new LinkedHashMap<>(values);
        body.put("version", item.version());
        body.put("reason", "完整接入链路测试");
        return (Item)
                business.mutate(
                        user, UUID.randomUUID().toString(), item.kind(), item.id(), action, body);
    }

    @Test
    void inboundOrderRunsEntireLocalWorkflowAndReturnsFinalReviewedReport() throws Exception {
        Item project =
                create("projects", Map.of("title", "接入流程项目", "customer", "验收客户", "contact", "联系人"));
        var today = java.time.LocalDate.now(SettlementReports.ZONE);
        Item contract =
                create(
                        "contracts",
                        Map.of(
                                "title",
                                "接入流程合同",
                                "projectId",
                                project.id(),
                                "startDate",
                                today.minusDays(1).toString(),
                                "endDate",
                                today.plusYears(1).toString(),
                                "maxServices",
                                10,
                                "serviceScope",
                                "维修"));
        Item asset =
                create(
                        "assets",
                        Map.of(
                                "title",
                                "接入流程资产",
                                "contractId",
                                contract.id(),
                                "serial",
                                UUID.randomUUID().toString(),
                                "category",
                                "PRODUCT",
                                "selfSold",
                                true,
                                "manufacturer",
                                "测试厂商"));
        String external = UUID.randomUUID().toString();
        var payload =
                Map.of(
                        "title",
                        "第三方发起维修",
                        "assetId",
                        asset.id(),
                        "problem",
                        "故障说明",
                        "address",
                        "现场地址",
                        "contact",
                        "private-customer-contact",
                        "priority",
                        "NORMAL",
                        "supplier",
                        "INTEGRATION-SUP");
        var response =
                ok(
                        call(
                                "/inbound",
                                Map.of(
                                        "source",
                                        "source-a",
                                        "events",
                                        List.of(
                                                Map.of(
                                                        "externalId",
                                                        external,
                                                        "kind",
                                                        "orders",
                                                        "data",
                                                        payload))),
                                A),
                        200);
        String record =
                s.db.queryForObject(
                        "SELECT record_id FROM ac_external WHERE source=? AND external_id=?",
                        String.class,
                        "source-a",
                        external);
        Item order = s.find(admin, record);
        assertEquals(
                "NEW",
                first(ok(call("/query/records", query("source-a", "orders", external), A), 200))
                        .get("status"));
        String engineerId =
                accounts.add(
                        "integration-" + UUID.randomUUID(),
                        "接入验收工程师",
                        "Test-Workflow-Password-672!",
                        "ENGINEER",
                        "INTEGRATION-SUP",
                        "ACTIVE");
        User engineer =
                new User(engineerId, "default", "engineer", "工程师", "ENGINEER", "INTEGRATION-SUP");
        order = act(admin, order, "ASSIGN", Map.of("engineerId", engineerId));
        order = act(engineer, order, "ACCEPT", Map.of());
        order = act(engineer, order, "START", Map.of());
        order =
                act(
                        engineer,
                        order,
                        "SUBMIT",
                        Map.of("report", "已恢复设备运行，经复测正常", "hours", 2, "distance", 12));
        assertFalse(
                first(ok(call("/query/records", query("source-a", "orders", external), A), 200))
                        .toString()
                        .contains("已恢复设备运行"));
        order = act(admin,order,"RETURN",Map.of());
        order = act(engineer,order,"SUBMIT",Map.of("report","复验通过的第二版","hours",3,"distance",13));
        assertFalse(first(ok(call("/query/records",query("source-a","orders",external),A),200))
                .toString().contains("复验通过的第二版"));
        order = act(admin, order, "CLOSE", Map.of());
        // 模拟历史导入造成的当前正文/快照漂移，不能当作已签发内容。
        var changed = new LinkedHashMap<>(order.data());
        changed.put("report","事后备注");
        changed.put("submittedReport",Map.of("revision",9,"report","错误版本","hours",99));
        order = s.save(admin,order,"CLOSED",order.owner(),changed,"TEST_LEGACY_IMPORT");
        var finalResponse = call("/query/records", query("source-a", "orders", external), A);
        var result = first(ok(finalResponse, 200));
        assertEquals("CLOSED", result.get("status"));
        assertEquals(order.version(), ((Number) result.get("version")).longValue());
        var formal = (Map<?,?>)result.get("data");
        assertEquals("复验通过的第二版",formal.get("report"));
        assertEquals(2,((Number)formal.get("reportRevision")).intValue());
        assertEquals(3,((Number)formal.get("hours")).intValue());
        var print = (Map<?,?>)documents.generate(admin,"orders",order.id()).get("fields");
        assertEquals(formal.get("report"),print.get("report"));
        assertEquals(2,((Number)print.get("报告版本")).intValue());
        assertFalse(result.toString().contains("private-customer-contact"));
        assertEquals("no-store", finalResponse.headers().firstValue("Cache-Control").orElse(""));
    }
}
