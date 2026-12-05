package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** HTTP实际分块传输与已知长度均在JSON解析前被限制。知华科技 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:body_limit;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Body-Limit-Test-402!"
        })
class ApiBodyLimitHttpTest {
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    HttpResponse<String> send(String type, HttpRequest.BodyPublisher publisher) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/login"))
                        .timeout(Duration.ofSeconds(15))
                        .header("Content-Type", type)
                        .POST(publisher)
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    void rejected(HttpResponse<String> r) {
        assertEquals(413, r.statusCode(), r.body());
        assertTrue(r.body().contains("1 MiB"));
        assertEquals("no-store", r.headers().firstValue("Cache-Control").orElse(""));
        assertEquals("nosniff", r.headers().firstValue("X-Content-Type-Options").orElse(""));
    }

    @Test
    void contentLengthAndUnicodeAreLimitedInBytes() throws Exception {
        String body = "{\"padding\":\"" + "中".repeat(350000) + "\"}";
        assertTrue(body.length() < ApiBodyLimit.MAX_BYTES);
        assertTrue(body.getBytes(StandardCharsets.UTF_8).length > ApiBodyLimit.MAX_BYTES);
        rejected(send("application/json", HttpRequest.BodyPublishers.ofString(body)));
    }

    @Test
    void chunkedAndFakeMultipartRequestsCannotBypassLimit() throws Exception {
        byte[] body =
                ("{\"padding\":\"" + "x".repeat(ApiBodyLimit.MAX_BYTES) + "\"}")
                        .getBytes(StandardCharsets.UTF_8);
        rejected(
                send(
                        "application/json",
                        HttpRequest.BodyPublishers.ofInputStream(
                                () -> new ByteArrayInputStream(body))));
        rejected(
                send(
                        "multipart/form-data; boundary=not-upload",
                        HttpRequest.BodyPublishers.ofInputStream(
                                () -> new ByteArrayInputStream(body))));
    }

    @Test
    void normalLoginAndMalformedJsonRetainExistingBehavior() throws Exception {
        var normal =
                send(
                        "application/json",
                        HttpRequest.BodyPublishers.ofString(
                                "{\"username\":\"admin\",\"password\":\"Body-Limit-Test-402!\"}"));
        assertEquals(200, normal.statusCode());
        assertTrue(normal.body().contains("token"));
        var malformed = send("application/json", HttpRequest.BodyPublishers.ofString("{无效"));
        assertEquals(400, malformed.statusCode());
        assertFalse(malformed.body().contains("jackson"));
    }
}
