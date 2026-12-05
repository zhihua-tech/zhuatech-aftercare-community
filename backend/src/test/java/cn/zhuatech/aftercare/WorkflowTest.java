package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.*;
import java.time.LocalDate;
import java.util.*;

/** HTTP 级集成回归，独立内存数据库；上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:workflow;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Test-Only-Long-Password-372!",
            "app.authenticity-secret=test-authenticity-secret-only-123456",
            "app.integration-secret=test-integration-secret-only-123456"
        })
class WorkflowTest {
    @LocalServerPort int port;
    final HttpClient client = HttpClient.newHttpClient();
    final ObjectMapper json = new ObjectMapper();
    String admin, engineer, other, finance, supplier;

    @SuppressWarnings("unchecked")
    Map<String, Object> req(String token, String path, Object body, int expected, String key)
            throws Exception {
        var builder =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path))
                        .header("Authorization", "Bearer " + Objects.toString(token, ""));
        if (body != null) {
            builder.header("Content-Type", "application/json")
                    .header("Idempotency-Key", key)
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        }
        var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), path + " " + response.body());
        return json.readValue(response.body(), Map.class);
    }

    Map<String, Object> req(String token, String path, Object body, int expected) throws Exception {
        return req(token, path, body, expected, UUID.randomUUID().toString());
    }

    String login(String name) throws Exception {
        return req(
                        null,
                        "/login",
                        Map.of("username", name, "password", "Test-Only-Long-Password-372!"),
                        200)
                .get("token")
                .toString();
    }

    Map<String, Object> create(String token, String kind, Map<String, Object> b) throws Exception {
        return req(token, "/entities/" + kind, b, 200);
    }

    Map<String, Object> act(
            String token,
            Map<String, Object> item,
            String action,
            Map<String, Object> fields,
            int expected)
            throws Exception {
        var b = new LinkedHashMap<>(fields);
        b.put("version", item.get("version"));
        b.put("reason", "集成测试操作说明");
        return req(
                token,
                "/entities/" + item.get("kind") + "/" + item.get("id") + "/actions/" + action,
                b,
                expected);
    }

    Map<String, Object> act(String token, Map<String, Object> item, String action)
            throws Exception {
        return act(token, item, action, Map.of(), 200);
    }

    Map<String, Object> actWithReason(String token, Map<String, Object> item, String action, String reason)
            throws Exception {
        return req(token, "/entities/" + item.get("kind") + "/" + item.get("id") + "/actions/" + action,
                Map.of("version", item.get("version"), "reason", reason), 200);
    }

    Map<?, ?> workflow(String token, Map<String, Object> item) throws Exception {
        return (Map<?, ?>) req(token, "/entities/" + item.get("kind") + "/" + item.get("id"), null, 200)
                .get("workflow");
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> data(Map<String, Object> item) {
        return (Map<String, Object>) item.get("data");
    }

    @Test
    void completeBusinessAndIsolation() throws Exception {
        req(null, "/entities/orders", null, 401);
        req(null, "/login", Map.of("username", "admin", "password", "wrong"), 401);
        admin = login("admin");
        String engineerId =
                req(
                                admin,
                                "/users",
                                Map.of(
                                        "username",
                                        "engineer1",
                                        "name",
                                        "测试工程师",
                                        "password",
                                        "Test-Only-Long-Password-372!",
                                        "role",
                                        "ENGINEER",
                                        "supplier",
                                        "SUP-1"),
                                200)
                        .get("id")
                        .toString();
        req(
                admin,
                "/users",
                Map.of(
                        "username",
                        "engineer2",
                        "name",
                        "另一工程师",
                        "password",
                        "Test-Only-Long-Password-372!",
                        "role",
                        "ENGINEER",
                        "supplier",
                        "SUP-2"),
                200);
        req(
                admin,
                "/users",
                Map.of(
                        "username",
                        "finance",
                        "name",
                        "独立财务",
                        "password",
                        "Test-Only-Long-Password-372!",
                        "role",
                        "FINANCE"),
                200);
        req(
                admin,
                "/users",
                Map.of(
                        "username",
                        "supplier1",
                        "name",
                        "服务商",
                        "password",
                        "Test-Only-Long-Password-372!",
                        "role",
                        "SUPPLIER",
                        "supplier",
                        "SUP-1"),
                200);
        engineer = login("engineer1");
        other = login("engineer2");
        finance = login("finance");
        supplier = login("supplier1");
        req(admin, "/options", null, 200);
        req(engineer, "/options", null, 200);
        req(supplier, "/options", null, 200);
        req(admin, "/config", null, 200);
        req(engineer, "/config", null, 403);
        req(
                engineer,
                "/profile",
                Map.of("phone", "测试联系方式", "skills", "硬件维修", "serviceArea", "测试园区"),
                200);
        req(engineer, "/users", null, 403);
        req(engineer, "/entities/projects", null, 403);
        req(finance, "/entities/assets", null, 403);
        var pending =
                req(
                        null,
                        "/register",
                        Map.of(
                                "username",
                                "pending1",
                                "name",
                                "待审工程师",
                                "password",
                                "Test-Only-Long-Password-372!",
                                "supplier",
                                "SUP-1"),
                        200);
        req(
                null,
                "/login",
                Map.of("username", "pending1", "password", "Test-Only-Long-Password-372!"),
                401);
        req(
                admin,
                "/users/" + pending.get("id"),
                Map.of("status", "ACTIVE", "version", 0, "reason", "人工审核"),
                200);
        assertFalse(login("pending1").isBlank());
        var project =
                create(
                        admin,
                        "projects",
                        Map.of("title", "项目A", "customer", "测试客户", "contact", "测试联系人"));
        var contract =
                create(
                        admin,
                        "contracts",
                        Map.of(
                                "title",
                                "维保合同A",
                                "projectId",
                                project.get("id"),
                                "startDate",
                                LocalDate.now().minusDays(1).toString(),
                                "endDate",
                                LocalDate.now().plusDays(10).toString(),
                                "maxServices",
                                2,
                                "serviceScope",
                                "硬件维护"));
        var asset =
                create(
                        admin,
                        "assets",
                        Map.of(
                                "title",
                                "设备A",
                                "contractId",
                                contract.get("id"),
                                "serial",
                                "SN-001",
                                "manufacturer",
                                "测试厂商",
                                "category",
                                "PRODUCT",
                                "selfSold",
                                true));
        var verified =
                req(
                        admin,
                        "/verify",
                        Map.of(
                                "assetId",
                                asset.get("id"),
                                "code",
                                data(asset).get("verificationCode")),
                        200);
        assertEquals("VERIFIED_INTERNAL", verified.get("authenticity"));
        assertEquals(true, verified.get("covered"));
        assertEquals(true, verified.get("newServiceAllowed"));
        assertEquals(List.of(), verified.get("serviceBlocks"));
        req(admin, "/verify", Map.of("assetId", asset.get("id"), "code", "x".repeat(129)), 400);
        req(engineer, "/verify", Map.of("assetId", asset.get("id")), 403);
        var mismatch=req(admin, "/verify", Map.of("assetId", asset.get("id"), "code", "bad"), 200);
        assertEquals("INVALID", mismatch.get("authenticity"));
        assertEquals(true,mismatch.get("covered"));
        assertEquals(false,mismatch.get("newServiceAllowed"));
        var stock =
                create(
                        admin,
                        "stock",
                        Map.of("title", "测试配件", "sku", "SKU-A", "warehouse", "主仓库", "quantity", 5));
        var orderBody =
                Map.<String, Object>of(
                        "title",
                        "维修工单1",
                        "assetId",
                        asset.get("id"),
                        "problem",
                        "无法开机",
                        "address",
                        "测试地点",
                        "contact",
                        "测试联系人",
                        "priority",
                        "NORMAL",
                        "supplier",
                        "SUP-1",
                        "serviceCode", data(asset).get("verificationCode"));
        String key = UUID.randomUUID().toString();
        var invalidBody=new LinkedHashMap<>(orderBody);
        invalidBody.put("serviceCode","bad");
        req(admin,"/entities/orders",invalidBody,400);
        invalidBody.put("serviceCode","x".repeat(129));
        req(admin,"/entities/orders",invalidBody,400);
        assertEquals(verified.get("remainingServices"),req(admin,"/verify",Map.of("assetId",asset.get("id")),200).get("remainingServices"));
        var order = req(admin, "/entities/orders", orderBody, 200, key);
        assertEquals("VERIFIED_INTERNAL",((Map<?,?>)data(order).get("entitlement")).get("authenticity"));
        assertFalse(order.toString().contains(data(asset).get("verificationCode").toString()));
        assertEquals(
                order.get("id"), req(admin, "/entities/orders", orderBody, 200, key).get("id"));
        req(other, "/entities/orders/" + order.get("id"), null, 404);
        assertEquals(
                0, ((Number) req(other, "/entities/orders", null, 200).get("total")).intValue());
        var stale = order;
        order = act(admin, order, "ASSIGN", Map.of("engineerId", engineerId), 200);
        act(admin, stale, "ASSIGN", Map.of("engineerId", engineerId), 409);
        act(admin, order, "CLOSE", Map.of(), 400);
        order = act(engineer, order, "ACCEPT");
        order = act(engineer, order, "START");
        var part =
                create(
                        engineer,
                        "parts",
                        Map.of(
                                "title",
                                "申请配件",
                                "orderId",
                                order.get("id"),
                                "stockId",
                                stock.get("id"),
                                "quantity",
                                3,
                                "reason",
                                "更换损坏部件"));
        act(engineer, part, "APPROVE", Map.of(), 403);
        stock = act(admin, stock, "DISABLE");
        act(admin, part, "APPROVE", Map.of(), 400);
        var blocked = (Map<?, ?>) req(admin, "/entities/parts/" + part.get("id"), null, 200)
                .get("workflow");
        assertEquals(List.of("APPROVE"), blocked.get("blockedActions"));
        stock = act(admin, stock, "ENABLE");
        part = act(admin, part, "APPROVE");
        act(admin, part, "SHIP", Map.of("quantity", 4, "tracking", "物流001"), 400);
        var excess =
                create(
                        engineer,
                        "parts",
                        Map.of(
                                "title",
                                "预占超量测试",
                                "orderId",
                                order.get("id"),
                                "stockId",
                                stock.get("id"),
                                "quantity",
                                3,
                                "reason",
                                "超量测试"));
        act(admin, excess, "APPROVE", Map.of(), 400);
        act(admin, excess, "REJECT");
        stock = latestStock(stock);
        stock = act(admin, stock, "DISABLE");
        part = act(admin, part, "SHIP", Map.of("quantity", 3, "tracking", "物流001"), 200);
        act(engineer, order, "SUBMIT", Map.of("report", "处理报告", "hours", 2, "distance", 10), 400);
        part = act(engineer, part, "USE", Map.of("quantity", 2), 200);
        part = act(engineer, part, "RETURN", Map.of("quantity", 1), 200);
        act(admin, part, "INSPECT", Map.of("accepted", 2, "rejected", 0), 400);
        part = act(admin, part, "INSPECT", Map.of("accepted", 1, "rejected", 0), 200);
        assertEquals("COMPLETE", part.get("status"));
        var movement = req(engineer, "/entities/parts/" + part.get("id") + "/movements", null, 200);
        assertTrue(json.writeValueAsString(movement).contains("物流001"));
        assertTrue(json.writeValueAsString(movement).contains("INSPECT_parts"));
        req(other, "/entities/parts/" + part.get("id") + "/movements", null, 404);
        req(engineer, "/entities/stock/" + stock.get("id") + "/movements", null, 403);
        var stockMovements =
                req(admin, "/entities/stock/" + stock.get("id") + "/movements", null, 200);
        assertTrue(json.writeValueAsString(stockMovements).contains(order.get("id").toString()));
        req(engineer, "/workbench?queue=feeApprove", null, 400);
        req(null, "/workbench", null, 401);
        var inventory =
                (Map<String, Object>)
                        req(admin, "/entities/stock/" + stock.get("id"), null, 200).get("item");
        assertEquals(3, ((Number) data(inventory).get("available")).intValue());
        assertEquals(0, ((Number) data(inventory).get("reserved")).intValue());
        assertEquals("DISABLED", inventory.get("status"));
        inventory = act(admin, inventory, "ENABLE");
        act(admin, inventory, "RECEIVE", Map.of("quantity", 2), 200);
        var refreshedMovements = req(admin,
                "/entities/stock/" + stock.get("id") + "/movements", null, 200);
        var receipts = (List<Map<String, Object>>) refreshedMovements.get("items");
        var received = receipts.stream().filter(m -> m.get("action").equals("RECEIVE_stock"))
                .findFirst().orElseThrow();
        assertEquals("", received.get("orderId"));
        assertEquals(Map.of("available", 2), received.get("changes"));
        assertEquals(Map.of("available", Map.of("before", 3, "after", 5)),
                received.get("quantities"));
        var partial =
                create(
                        engineer,
                        "parts",
                        Map.of(
                                "title",
                                "部分发货取消余量",
                                "orderId",
                                order.get("id"),
                                "stockId",
                                stock.get("id"),
                                "quantity",
                                2,
                                "reason",
                                "取消未发部分测试"));
        partial = act(admin, partial, "APPROVE");
        partial = act(admin, partial, "SHIP", Map.of("quantity", 1, "tracking", "物流002"), 200);
        partial = act(admin, partial, "CANCEL_REMAINDER");
        partial = act(engineer, partial, "USE", Map.of("quantity", 1), 200);
        assertEquals("COMPLETE", partial.get("status"));
        act(admin, partial, "CANCEL_REMAINDER", Map.of(), 400);
        order =
                act(
                        engineer,
                        order,
                        "SUBMIT",
                        Map.of("report", "更换配件并测试正常", "hours", 2, "distance", 10),
                        200);
        act(engineer, order, "CLOSE", Map.of(), 403);
        order = act(admin, order, "CLOSE");
        assertEquals("CLOSED", order.get("status"));
        var formula =
                create(
                        admin,
                        "formulas",
                        Map.of(
                                "title",
                                "维修规则v1",
                                "base",
                                100,
                                "hourRate",
                                50,
                                "kmRate",
                                2,
                                "description",
                                "标准上门维修"));
        act(admin, formula, "ACTIVATE", Map.of(), 403);
        assertEquals(List.of("ACTIVATE"), workflow(admin, formula).get("blockedActions"));
        assertEquals(List.of(), workflow(finance, formula).get("blockedActions"));
        formula = act(finance, formula, "ACTIVATE");
        var fee =
                create(
                        admin,
                        "fees",
                        Map.of(
                                "title",
                                "工单1个人结费",
                                "orderId",
                                order.get("id"),
                                "formulaId",
                                formula.get("id"),
                                "extra",
                                20,
                                "extraReason",
                                "夜间服务",
                                "payeeType",
                                "PERSON"));
        assertEquals(
                "240.0",
                new java.math.BigDecimal(data(fee).get("amount").toString())
                        .setScale(1)
                        .toString());
        act(admin, fee, "APPROVE", Map.of(), 403);
        assertEquals(List.of("APPROVE", "REJECT"), workflow(admin, fee).get("blockedActions"));
        assertEquals(List.of(), workflow(finance, fee).get("blockedActions"));
        fee = act(finance, fee, "APPROVE");
        fee = actWithReason(engineer, fee, "DISPUTE", "原费用未计入里程");
        fee = act(finance, fee, "RESOLVE", Map.of("amount", 250), 200);
        fee = act(admin, fee, "APPROVE");
        fee = actWithReason(engineer, fee, "CONFIRM", "已核对调整后的费用");
        assertEquals("原费用未计入里程", data(fee).get("claim"));
        assertEquals("已核对调整后的费用", data(fee).get("confirmationReason"));
        var withdraw =
                create(
                        engineer,
                        "withdrawals",
                        Map.of(
                                "title",
                                "本次提现",
                                "feeIds",
                                fee.get("id"),
                                "payeeReference",
                                "test-recipient"));
        assertEquals(List.of("REOPEN"), workflow(finance, fee).get("blockedActions"));
        req(
                engineer,
                "/entities/withdrawals",
                Map.of(
                        "title",
                        "重复提现",
                        "feeIds",
                        fee.get("id"),
                        "payeeReference",
                        "test-recipient"),
                400);
        withdraw = act(finance, withdraw, "APPROVE");
        assertEquals("APPROVED_NOT_CONFIGURED", withdraw.get("status"));
        act(finance, withdraw, "PAY", Map.of(), 409);
        req(
                finance,
                "/withdrawals/" + withdraw.get("id") + "/payment/PAY",
                Map.of(
                        "version",
                        withdraw.get("version"),
                        "recipientVerified",
                        true,
                        "reason",
                        "付款测试"),
                409);
        req(
                engineer,
                "/withdrawals/" + withdraw.get("id") + "/payment/PAY",
                Map.of("version", withdraw.get("version")),
                403);
        withdraw = act(finance, withdraw, "REJECT");
        assertEquals("REJECTED", withdraw.get("status"));
        assertRelation(engineer, order, withdraw);
        assertRelation(engineer, withdraw, order);
        var order2 = create(admin, "orders", orderBody);
        req(admin, "/entities/orders", orderBody, 400);
        order2 = act(admin, order2, "ASSIGN", Map.of("engineerId", engineerId), 200);
        order2 = act(engineer, order2, "ACCEPT");
        order2 = act(engineer, order2, "START");
        order2 =
                act(
                        engineer,
                        order2,
                        "SUBMIT",
                        Map.of("report", "无备件维修完成", "hours", 1, "distance", 0),
                        200);
        order2 = act(admin, order2, "CLOSE");
        var fee2 =
                create(
                        admin,
                        "fees",
                        Map.of(
                                "title",
                                "服务商费用",
                                "orderId",
                                order2.get("id"),
                                "formulaId",
                                formula.get("id"),
                                "extra",
                                0,
                                "payeeType",
                                "SUPPLIER"));
        fee2 = act(finance, fee2, "APPROVE");
        fee2 = act(supplier, fee2, "CONFIRM");
        assertFalse(data(fee2).containsKey("claim"));
        var bill = create(admin, "bills", Map.of("title", "服务商月度账单", "feeIds", fee2.get("id")));
        bill = actWithReason(supplier, bill, "DISPUTE", "请求核对原账单");
        bill = actWithReason(finance, bill, "RESOLVE", "金额无误并提供审核说明");
        bill = actWithReason(supplier, bill, "CONFIRM", "已核对并确认账单");
        assertEquals("CONFIRMED", bill.get("status"));
        assertRelation(supplier, order2, bill);
        assertRelation(supplier, bill, order2);
        assertEquals("请求核对原账单", data(bill).get("claim"));
        assertEquals("金额无误并提供审核说明", data(bill).get("resolution"));
        assertEquals("已核对并确认账单", data(bill).get("confirmationReason"));
        assertFalse(((List<?>) workflow(finance, bill).get("notices")).isEmpty());
        act(finance, bill, "SUBMIT_EXTERNAL", Map.of(), 409);
        req(engineer, "/audit", null, 403);
        assertEquals(2, ((Number) req(admin, "/reports", null, 200).get("closed")).intValue());
        req(
                other,
                "/password",
                Map.of("oldPassword", "wrong", "password", "Changed-Test-Password-384!"),
                400);
        req(
                other,
                "/password",
                Map.of(
                        "oldPassword",
                        "Test-Only-Long-Password-372!",
                        "password",
                        "Changed-Test-Password-384!"),
                200);
        req(other, "/me", null, 401);
        req(
                null,
                "/login",
                Map.of("username", "engineer2", "password", "Changed-Test-Password-384!"),
                200);
        req(engineer, "/logout", Map.of(), 200);
        req(engineer, "/me", null, 401);
    }

    private void assertRelation(String token, Map<String,Object> from, Map<String,Object> to) throws Exception {
        var rows = (List<?>) req(token,"/entities/"+from.get("kind")+"/"+from.get("id")+"/related",null,200).get("items");
        assertTrue(rows.stream().map(row -> (Map<?,?>)row).anyMatch(row ->
                to.get("id").equals(row.get("id")) && to.get("status").equals(row.get("status"))));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> latestStock(Map<String, Object> stock) throws Exception {
        return (Map<String, Object>) req(admin, "/entities/stock/" + stock.get("id"), null, 200)
                .get("item");
    }

    @Test
    void stoppedProjectBlocksNewLinksWhileExistingContractRemainsReadable() throws Exception {
        String operator = login("admin");
        var p = create(operator, "projects", Map.of("title", "合同链测试项目", "customer", "甲", "contact", "乙"));
        var today = LocalDate.now(SettlementReports.ZONE);
        var c = create(operator, "contracts", Map.of("title", "合同链测试合同", "projectId", p.get("id"),
                "startDate", today.toString(), "endDate", today.plusDays(10).toString(),
                "maxServices", 4, "serviceScope", "维保"));
        var body = new LinkedHashMap<String, Object>(Map.of("title", "合同链测试档案",
                "contractId", c.get("id"), "serial", UUID.randomUUID().toString(), "category", "PRODUCT",
                "selfSold", "typo", "manufacturer", "测试厂商"));
        req(operator, "/entities/assets", body, 400);
        body.put("selfSold", true);
        var asset = create(operator, "assets", body);
        String contracts = "/options/contracts?purpose=assets&selected=" + c.get("id") + "&q=" + c.get("id");
        String assets = "/options/assets?purpose=orders&selected=" + asset.get("id") + "&q=" + asset.get("id");
        assertEquals(1, ((Number) req(operator, contracts, null, 200).get("total")).intValue());
        assertEquals(1, ((Number) req(operator, assets, null, 200).get("total")).intValue());
        assertFalse(((List<?>) workflow(operator, c).get("next")).isEmpty());

        var stopped = act(operator, p, "DISABLE");
        var view = workflow(operator, c);
        assertTrue(((List<?>) view.get("next")).isEmpty());
        assertTrue(((List<?>) view.get("blockedActions")).contains("UPDATE"));
        assertTrue(view.get("blockers").toString().contains("所属项目已停用"));
        for (String opts : List.of(contracts, assets)) {
            var result = req(operator, opts, null, 200);
            assertEquals(0, ((Number) result.get("total")).intValue());
            assertEquals(List.of(), result.get("selected"));
        }
        body.put("serial", UUID.randomUUID().toString());
        var rejected = req(operator, "/entities/assets", body, 400);
        assertTrue(rejected.get("error").toString().contains("所属项目已停用"));
        req(operator, "/entities/assets/" + asset.get("id"), null, 200);
        act(operator, stopped, "ENABLE");
        assertEquals(1, ((Number) req(operator, assets, null, 200).get("total")).intValue());
        assertFalse(((List<?>) workflow(operator, c).get("next")).isEmpty());
    }
}
