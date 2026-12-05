package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.*;

/** HTTP节流在认证业务之前执行，编码路径也不能绕过。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:auth_throttle;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Throttle-Http-Test-402!",
            "AUTH_LOGIN_LIMIT=1",
            "AUTH_REGISTER_LIMIT=1"
        })
class PublicAuthThrottleHttpTest {
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    HttpResponse<String> post(String path, String body) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .header("Content-Type", "application/json")
                        .header("X-Forwarded-For", java.util.UUID.randomUUID().toString())
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void loginAndRegistrationHaveSeparateQuotaAndEncodedPathsAreProtected() throws Exception {
        assertEquals(
                401,
                post(
                                "/api/login",
                                "{\"username\":\"absent-account\",\"password\":\"wrong-password\"}")
                        .statusCode());
        var encoded = post("/api/%6cogin", "{}");
        assertEquals(429, encoded.statusCode(), encoded.body());
        assertEquals("no-store", encoded.headers().firstValue("Cache-Control").orElse(""));
        assertTrue(Integer.parseInt(encoded.headers().firstValue("Retry-After").orElseThrow()) > 0);
        assertEquals(429, post("/api/login;attempt=2", "{}").statusCode());
        var encodedRoot = post("/%61pi/login", "{}");
        assertEquals(429, encodedRoot.statusCode(), encodedRoot.body());
        assertEquals("no-store", encodedRoot.headers().firstValue("Cache-Control").orElse(""));
        assertEquals(400, post("/api/register", "{}").statusCode());
        assertEquals(429, post("/api/register", "{}").statusCode());
        assertEquals(
                200,
                http.send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        "http://127.0.0.1:" + port + "/api/health"))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString())
                        .statusCode());
    }
}
