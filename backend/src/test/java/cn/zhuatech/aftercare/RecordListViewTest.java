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

/** 列表摘要与原接口权限、分页及完整详情兼容。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:list_summary;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=List-Summary-Test-402!"
        })
class RecordListViewTest {
    @Autowired Store s;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    record Identity(User user, String token) {}

    Identity identity(String tenant, String role, String supplier) {
        String id = UUID.randomUUID().toString(), token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO"
                    + " ac_user(id,tenant,username,name,password_hash,role,supplier,status,profile)"
                    + " VALUES(?,?,?,?,?,?,?,?,?)",
                id,
                tenant,
                id,
                "列表验收",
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
        return new Identity(new User(id, tenant, id, "列表验收", role, supplier), token);
    }

    Identity admin() {
        return identity(UUID.randomUUID().toString(), "ADMIN", "");
    }

    HttpResponse<String> get(Identity actor, String path) throws Exception {
        var request =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path));
        if (actor != null) request.header("Authorization", "Bearer " + actor.token());
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    Map<String, Object> ok(HttpResponse<String> result) {
        assertEquals(200, result.statusCode(), result.body());
        return s.map(result.body());
    }

    List<?> rows(Map<String, Object> result) {
        return (List<?>) result.get("items");
    }

    Map<String, Object> first(Map<String, Object> result) {
        return s.map(s.json(rows(result).getFirst()));
    }

    Map<String, Object> data(Map<String, Object> record) {
        return s.map(s.json(record.get("data")));
    }

    @Test
    void contractListIncludesTermDatesButNotFullContractText() throws Exception {
        var actor=admin();
        s.insert(actor.user(),"contracts","合同期限","ACTIVE","","",Map.of("startDate","2026-01-01",
                "endDate","2026-12-31","serviceScope","仅在详情查看"));
        var summary=data(first(ok(get(actor,"/entities/contracts?summary=true"))));
        assertEquals(Map.of("startDate","2026-01-01","endDate","2026-12-31"),summary);
    }

    @Test
    void summaryOmitsNestedHistoryWithoutChangingLegacyOrStoredData() throws Exception {
        var actor = admin();
        var item =
                s.insert(
                        actor.user(),
                        "orders",
                        "摘要业务单",
                        "IN_PROGRESS",
                        "",
                        "",
                        Map.of(
                                "problem",
                                "接口维修",
                                "submittedReport",
                                Map.of(
                                        "report",
                                        "报告正文".repeat(3000),
                                        "attachments",
                                        List.of(Map.of("name", "证据.png"))),
                                "serviceChecklist",
                                List.of(Map.of("result", "检查内容".repeat(1000)))));
        var compactResponse = get(actor, "/entities/orders?summary=true");
        var compact = ok(compactResponse);
        assertEquals(Set.of("problem"), data(first(compact)).keySet());
        assertEquals(true, compact.get("summary"));
        var originalResponse = get(actor, "/entities/orders");
        var original = ok(originalResponse);
        assertTrue(data(first(original)).containsKey("submittedReport"));
        assertTrue(compactResponse.body().length() * 20 < originalResponse.body().length());
        assertEquals(item.data(), s.find(actor.user(), item.id()).data());
        assertTrue(
                data(s.map(s.json(ok(get(actor, "/entities/orders/" + item.id())).get("item"))))
                        .containsKey("submittedReport"));
    }

    @Test
    void engineerSupplierAndTenantScopesRemainIdentical() throws Exception {
        var actor = admin();
        var engineer = identity(actor.user().tenant(), "ENGINEER", "S1");
        var supplier = identity(actor.user().tenant(), "SUPPLIER", "S1");
        s.insert(
                actor.user(), "orders", "本人单", "IN_PROGRESS", engineer.user().id(), "S1", Map.of());
        s.insert(actor.user(), "orders", "同服务商其他人", "IN_PROGRESS", "someone", "S1", Map.of());
        s.insert(actor.user(), "orders", "其他服务商", "IN_PROGRESS", "another", "S2", Map.of());
        var other = admin();
        s.insert(
                other.user(),
                "orders",
                "其他企业",
                "IN_PROGRESS",
                engineer.user().id(),
                "S1",
                Map.of());
        for (var user : List.of(engineer, supplier)) {
            var full = ok(get(user, "/entities/orders"));
            var compact = ok(get(user, "/entities/orders?summary=true"));
            assertEquals(full.get("total"), compact.get("total"));
            assertEquals(user == engineer ? 1 : 2, rows(compact).size());
            assertFalse(s.json(compact).contains("其他企业"));
            assertFalse(s.json(compact).contains("其他服务商"));
        }
    }

    @Test
    void paginationAndLiteralSearchUnchanged() throws Exception {
        var actor = admin();
        for (int i = 0; i < 21; i++)
            s.insert(actor.user(), "orders", "检索_%_" + i, "NEW", "", "", Map.of("problem", "问题"));
        s.insert(actor.user(), "orders", "不匹配单", "NEW", "", "", Map.of());
        var page1 = ok(get(actor, "/entities/orders?summary=true&q=%25&page=1"));
        var page2 = ok(get(actor, "/entities/orders?summary=true&q=%25&page=2"));
        assertEquals(21, ((Number) page1.get("total")).intValue());
        assertEquals(20, rows(page1).size());
        assertEquals(1, rows(page2).size());
        assertEquals(400, get(actor, "/entities/orders?summary=true&page=0").statusCode());
    }

    @Test
    void stockListAndSourceShareBalanceWithoutInventingZeroForMalformedHistory() throws Exception {
        var actor=admin();
        for(String type:List.of("legacy","corrupt","disabled","excess")){
            var values=new LinkedHashMap<String,Object>();
            values.put("available",8);
            if(type.equals("corrupt"))values.put("reserved",null);
            if(type.equals("excess"))values.put("reserved",9);
            var stock=s.insert(actor.user(),"stock",type,type.equals("disabled")?"DISABLED":"ACTIVE","","",values);
            var item=data(first(ok(get(actor,"/entities/stock?summary=true&q="+type))));
            Object expected=type.equals("legacy")?Integer.valueOf(8):type.equals("disabled")?Integer.valueOf(0):null;
            assertTrue(item.containsKey("allocatable"));assertEquals(expected,item.get("allocatable"));
            var detail=ok(get(actor,"/entities/stock/"+stock.id()));
            var summary=(Map<?,?>)((Map<?,?>)detail.get("workflow")).get("summary");
            assertEquals(expected==null?"待核对":expected,summary.get("账面可分配数量"));
        }
    }

    @Test
    void summaryKeepsExactAmountsAndZeroStock() throws Exception {
        var actor = admin();
        s.insert(
                actor.user(),
                "stock",
                "零库存",
                "ACTIVE",
                "",
                "",
                Map.of("available", 0, "reserved", 5));
        s.insert(
                actor.user(),
                "fees",
                "测试费用",
                "DRAFT",
                "",
                "S1",
                Map.of("amount", "99999999.99", "payeeIdentity", "not-for-list"));
        assertEquals(
                0,
                ((Number)
                                data(first(ok(get(actor, "/entities/stock?summary=true"))))
                                        .get("available"))
                        .intValue());
        var fee = data(first(ok(get(actor, "/entities/fees?summary=true"))));
        assertEquals("99999999.99", fee.get("amount"));
        assertFalse(fee.containsKey("payeeIdentity"));
    }

    @Test
    void textPreviewDoesNotSplitUnicodeAndNeverMutatesInput() {
        var original =
                new Item(
                        "id",
                        "orders",
                        "标题",
                        "NEW",
                        "",
                        "",
                        0,
                        1,
                        1,
                        Map.of("problem", "😀".repeat(250), "description", "原说明", "reason", "原因"));
        var summary = RecordListView.summary(original);
        String text = summary.data().get("problem").toString();
        assertEquals("😀".repeat(240) + "…", text);
        assertEquals(250, original.data().get("problem").toString().codePointCount(0, 500));
        assertEquals("原说明", summary.data().get("description"));
    }

    @Test
    void authenticationAndModulePermissionsStillApply() throws Exception {
        var actor = admin();
        var engineer = identity(actor.user().tenant(), "ENGINEER", "S1");
        assertEquals(401, get(null, "/entities/orders?summary=true").statusCode());
        assertEquals(403, get(engineer, "/entities/formulas?summary=true").statusCode());
        assertEquals(400, get(actor, "/entities/orders?summary=invalid").statusCode());
    }
}
