package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.*;
import java.util.*;

/** 注册、登录、修改密码使用一致字节规则，并保留错误次数及会话撤销。知华科技 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:password_http;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Password-Http-Test-402!"
        })
class PasswordHttpTest {
    @Autowired Store s;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    record Identity(String id, String name, String password, String token) {}

    HttpResponse<String> request(String token, String path, Map<String, Object> data)
            throws Exception {
        var builder =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (data != null)
            builder.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(s.json(data)));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    Map<String, Object> ok(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body());
        return s.map(response.body());
    }

    Identity identity() throws Exception {
        String admin =
                ok(request(
                                null,
                                "/login",
                                Map.of("username", "admin", "password", "Password-Http-Test-402!")))
                        .get("token")
                        .toString();
        String name = "password." + UUID.randomUUID(), password = "Local-Only-Password-402!";
        String id =
                ok(request(
                                admin,
                                "/users",
                                Map.of(
                                        "username",
                                        name,
                                        "password",
                                        password,
                                        "name",
                                        "口令测试工程师",
                                        "role",
                                        "ENGINEER",
                                        "supplier",
                                        "TEST")))
                        .get("id")
                        .toString();
        String token =
                ok(request(null, "/login", Map.of("username", name, "password", password)))
                        .get("token")
                        .toString();
        return new Identity(id, name, password, token);
    }

    @Test
    void invalidRegistrationIsAtomicAndShowsSafeChineseMessage() throws Exception {
        String name = "register." + UUID.randomUUID(), password = "密".repeat(25);
        var response =
                request(
                        null,
                        "/register",
                        Map.of("username", name, "name", "测试", "password", password));
        assertEquals(400, response.statusCode(), response.body());
        assertTrue(response.body().contains("72字节"));
        assertFalse(response.body().contains(password));
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_user WHERE username=?", Integer.class, name));
    }

    @Test
    void rejectedPasswordChangePreservesAccountAndValidUnicodeChangeRevokesSessions()
            throws Exception {
        var user = identity();
        String old =
                s.db.queryForObject(
                        "SELECT password_hash FROM ac_user WHERE id=?", String.class, user.id());
        var invalid =
                request(
                        user.token(),
                        "/password",
                        Map.of("oldPassword", user.password(), "password", "密".repeat(25)));
        assertEquals(400, invalid.statusCode());
        assertTrue(invalid.body().contains("72字节"));
        assertEquals(
                old,
                s.db.queryForObject(
                        "SELECT password_hash FROM ac_user WHERE id=?", String.class, user.id()));
        ok(request(user.token(), "/me", null));
        String next = "密".repeat(24);
        ok(
                request(
                        user.token(),
                        "/password",
                        Map.of("oldPassword", user.password(), "password", next)));
        assertEquals(401, request(user.token(), "/me", null).statusCode());
        assertEquals(
                401,
                request(
                                null,
                                "/login",
                                Map.of("username", user.name(), "password", user.password()))
                        .statusCode());
        ok(request(null, "/login", Map.of("username", user.name(), "password", next)));
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE target_id=? AND"
                                + " action='PASSWORD_CHANGED'",
                        Integer.class,
                        user.id()));
    }

    @Test
    void oversizedUnicodeLoginFailsNormallyAndCountsTowardLockout() throws Exception {
        var user = identity();
        String invalid = "码".repeat(25);
        var response =
                request(null, "/login", Map.of("username", user.name(), "password", invalid));
        assertEquals(401, response.statusCode(), response.body());
        assertFalse(response.body().contains(invalid));
        assertEquals(
                401,
                request(
                                null,
                                "/login",
                                Map.of(
                                        "username",
                                        "absent." + UUID.randomUUID(),
                                        "password",
                                        invalid))
                        .statusCode());
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT failures FROM ac_user WHERE id=?", Integer.class, user.id()));
        ok(request(null, "/login", Map.of("username", user.name(), "password", user.password())));
    }
}
