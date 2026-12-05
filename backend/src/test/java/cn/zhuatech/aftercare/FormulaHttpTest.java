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

/** 结费公式试算、版本分页与并发发布 HTTP 测试。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:formula_http;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Formula-HTTP-289!"
        })
class FormulaHttpTest {
    @Autowired Store s;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    record Identity(User user, String token) {}

    Identity identity(String role, String tenant) {
        String id = UUID.randomUUID().toString(), token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO ac_user"
                    + " (id,tenant,username,name,password_hash,role,supplier,status,profile) VALUES"
                    + " (?,?,?,?,?,?,?,?,?)",
                id,
                tenant,
                id,
                "公式测试",
                "unused",
                role,
                "",
                "ACTIVE",
                "{}");
        s.db.update(
                "INSERT INTO ac_session VALUES (?,?,?)",
                hash(token),
                id,
                System.currentTimeMillis() + 600000);
        return new Identity(new User(id, tenant, id, "公式测试", role, ""), token);
    }

    HttpResponse<String> call(
            Identity who, String method, String path, Map<String, Object> body, String key)
            throws Exception {
        var r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path));
        if (who != null) r.header("Authorization", "Bearer " + who.token());
        if (key != null) r.header("Idempotency-Key", key);
        if (method.equals("GET")) r.GET();
        else
            r.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(s.json(body)));
        return http.send(r.build(), HttpResponse.BodyHandlers.ofString());
    }

    Item parse(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body());
        return s.mapper.readValue(response.body(), Item.class);
    }

    Map<String, Object> rates() {
        return Map.of("base", 100, "hourRate", 25, "kmRate", 2, "description", "HTTP规则测试");
    }

    Item create(Identity who) throws Exception {
        var body = new LinkedHashMap<>(rates());
        body.put("title", "HTTP规则");
        return parse(call(who, "POST", "/entities/formulas", body, UUID.randomUUID().toString()));
    }

    HttpResponse<String> action(
            Identity who, Item x, String action, Map<String, Object> values, String key)
            throws Exception {
        var body = new LinkedHashMap<>(values);
        body.put("version", x.version());
        body.put("reason", "HTTP公式测试");
        return call(who, "POST", "/entities/formulas/" + x.id() + "/actions/" + action, body, key);
    }

    @Test
    void previewHasAuthScopeValidationAndNoBusinessWrites() throws Exception {
        var finance = identity("FINANCE", UUID.randomUUID().toString());
        Item draft = create(finance);
        String path = "/formulas/" + draft.id() + "/preview";
        var input =
                Map.<String, Object>of(
                        "version", draft.version(), "hours", 2, "distance", 10, "extra", 5);
        assertEquals(401, call(null, "POST", path, input, null).statusCode());
        assertEquals(
                403,
                call(identity("ENGINEER", finance.user().tenant()), "POST", path, input, null)
                        .statusCode());
        assertEquals(
                404,
                call(identity("ADMIN", UUID.randomUUID().toString()), "POST", path, input, null)
                        .statusCode());
        long before =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record WHERE tenant=?",
                        Long.class,
                        finance.user().tenant());
        var preview = call(finance, "POST", path, input, null);
        assertEquals(200, preview.statusCode(), preview.body());
        assertEquals(
                175.0,
                ((Number) ((Map<?, ?>) s.map(preview.body()).get("calculation")).get("amount"))
                        .doubleValue());
        assertEquals(
                before,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record WHERE tenant=?",
                        Long.class,
                        finance.user().tenant()));
        var invalid = new LinkedHashMap<>(input);
        invalid.put("hours", "-1");
        assertEquals(400, call(finance, "POST", path, invalid, null).statusCode());
        invalid.put("hours", 2);
        invalid.put("version", draft.version() + 1);
        assertEquals(409, call(finance, "POST", path, invalid, null).statusCode());
    }

    @Test
    void versionListPaginatesAndNeverIncludesAnotherTenant() throws Exception {
        var admin = identity("ADMIN", UUID.randomUUID().toString());
        Item root = create(admin);
        String family = FormulaVersions.family(root);
        for (int i = 2; i <= 25; i++) {
            var data = new LinkedHashMap<>(rates());
            data.put("formulaFamilyId", family);
            data.put("ruleVersion", i);
            s.insert(admin.user(), "formulas", "版本" + i, "CANCELLED", "", "", data);
        }
        var outsider = identity("ADMIN", UUID.randomUUID().toString());
        var data = new LinkedHashMap<>(rates());
        data.put("formulaFamilyId", family);
        data.put("ruleVersion", 999);
        s.insert(outsider.user(), "formulas", "不能泄露的规则", "ACTIVE", "", "", data);
        var one = call(admin, "GET", "/formulas/" + root.id() + "/versions", null, null);
        assertEquals(200, one.statusCode());
        assertFalse(one.body().contains("不能泄露"));
        assertEquals(25, ((Number) s.map(one.body()).get("total")).intValue());
        assertEquals(20, ((List<?>) s.map(one.body()).get("items")).size());
        var two = call(admin, "GET", "/formulas/" + root.id() + "/versions?page=2", null, null);
        assertEquals(5, ((List<?>) s.map(two.body()).get("items")).size());
        assertEquals(
                400,
                call(admin, "GET", "/formulas/" + root.id() + "/versions?page=0", null, null)
                        .statusCode());
    }

    @Test
    void concurrentActivationProducesOnePublicationAndIdempotentReplay() throws Exception {
        Identity creator = identity("ADMIN", UUID.randomUUID().toString()),
                reviewer = identity("FINANCE", creator.user().tenant());
        Item original =
                parse(
                        action(
                                reviewer,
                                create(creator),
                                "ACTIVATE",
                                Map.of(),
                                UUID.randomUUID().toString()));
        Item draft =
                parse(action(creator, original, "REVISE", rates(), UUID.randomUUID().toString()));
        String key = UUID.randomUUID().toString();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var gate = new CountDownLatch(1);
            Callable<Integer> task =
                    () -> {
                        gate.await();
                        return action(reviewer, draft, "ACTIVATE", Map.of(), key).statusCode();
                    };
            var a = pool.submit(task);
            var b = pool.submit(task);
            gate.countDown();
            assertEquals(200, a.get());
            assertEquals(200, b.get());
        }
        assertEquals("SUPERSEDED", s.find(creator.user(), original.id()).status());
        assertEquals("ACTIVE", s.find(creator.user(), draft.id()).status());
        assertEquals(
                1L,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE target_id=? AND"
                            + " action='ACTIVATE_formulas'",
                        Long.class,
                        draft.id()));
        assertEquals(
                1L,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE target_id=? AND"
                            + " action='SUPERSEDE_formulas'",
                        Long.class,
                        original.id()));
    }
}
