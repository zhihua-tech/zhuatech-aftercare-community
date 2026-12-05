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

/** HTTP 入口事务与真实权限边界。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:policy_http;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Policy-HTTP-Test-382!"
        })
class PolicyHttpTest {
    @Autowired Store s;
    @LocalServerPort int port;

    String token(String role) {
        String id = UUID.randomUUID().toString(), token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO ac_user"
                    + " (id,tenant,username,name,password_hash,role,supplier,status,profile) VALUES"
                    + " (?,?,?,?,?,?,?,?,?)",
                id,
                "default",
                id,
                "测试",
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
        return token;
    }

    HttpResponse<String> send(String path, String token, Map<String, Object> body, String key)
            throws Exception {
        var r =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path))
                        .header("Content-Type", "application/json");
        if (token != null) r.header("Authorization", "Bearer " + token);
        if (key != null) r.header("Idempotency-Key", key);
        if (body != null) r.POST(HttpRequest.BodyPublishers.ofString(s.json(body)));
        return HttpClient.newHttpClient().send(r.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void createSubmitApproveCommitsThroughHttpAndForbidsOrdinaryAccounts() throws Exception {
        assertEquals(401, send("/config/policies", null, null, null).statusCode());
        assertEquals(403, send("/config/policies", token("ENGINEER"), null, null).statusCode());
        String author = token("ADMIN"),
                approver = token("ADMIN"),
                key = UUID.randomUUID().toString();
        var input = new LinkedHashMap<>(BusinessPolicy.defaults());
        input.put("title", "HTTP审核配置");
        input.put("reason", "HTTP事务验证");
        var response = send("/config/policies", author, input, key);
        assertEquals(200, response.statusCode(), response.body());
        var item = s.map(response.body());
        String id = text(item, "id");
        assertEquals(id, text(s.map(send("/config/policies", author, input, key).body()), "id"));
        response =
                send(
                        "/config/policies/" + id + "/SUBMIT",
                        author,
                        Map.of("version", 0, "reason", "提交审核"),
                        UUID.randomUUID().toString());
        assertEquals(200, response.statusCode(), response.body());
        response =
                send(
                        "/config/policies/" + id + "/APPROVE",
                        author,
                        Map.of("version", 1, "reason", "禁止自己审"),
                        UUID.randomUUID().toString());
        assertEquals(400, response.statusCode());
        response =
                send(
                        "/config/policies/" + id + "/APPROVE",
                        approver,
                        Map.of("version", 1, "reason", "复核通过"),
                        UUID.randomUUID().toString());
        assertEquals(200, response.statusCode(), response.body());
        assertEquals("ACTIVE", s.map(response.body()).get("status"));
        assertEquals(id, BusinessPolicy.current(s, "default").get("policyId"));
    }
}
