package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** 边界、接入回滚及安全回归。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:boundaries;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Boundary-Test-Password-384!",
            "app.integration-secret=boundary-test-integration-secret-123456"
        })
class BoundaryTest {
    @LocalServerPort int port;
    final HttpClient client = HttpClient.newHttpClient();
    final ObjectMapper json = new ObjectMapper();

    HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path));
    }

    HttpResponse<String> send(HttpRequest r) throws Exception {
        return client.send(r, HttpResponse.BodyHandlers.ofString());
    }

    String token() throws Exception {
        return json.readTree(
                        send(request("/login")
                                        .header("Content-Type", "application/json")
                                        .POST(
                                                HttpRequest.BodyPublishers.ofString(
                                                        "{\"username\":\"admin\",\"password\":\"Boundary-Test-Password-384!\"}"))
                                        .build())
                                .body())
                .get("token")
                .asText();
    }

    String signed(String timestamp, String raw) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(
                new SecretKeySpec(
                        "boundary-test-integration-secret-123456".getBytes(StandardCharsets.UTF_8),
                        "HmacSHA256"));
        return HexFormat.of()
                .formatHex(mac.doFinal((timestamp + "." + raw).getBytes(StandardCharsets.UTF_8)));
    }

    HttpResponse<String> inbound(String raw, String signature, String timestamp) throws Exception {
        return send(
                request("/integrations/inbound")
                        .header("Content-Type", "application/json")
                        .header("X-Timestamp", timestamp)
                        .header("X-Signature", signature)
                        .POST(HttpRequest.BodyPublishers.ofString(raw))
                        .build());
    }

    @Test
    void signedImportIsIdempotentAndAtomic() throws Exception {
        String id = UUID.randomUUID().toString(),
                ts = Long.toString(System.currentTimeMillis() / 1000);
        Map<String, Object> event =
                Map.of(
                        "externalId",
                        id,
                        "kind",
                        "projects",
                        "data",
                        Map.of("title", "接入项目", "customer", "接入客户", "contact", "接入联系人"));
        String raw = json.writeValueAsString(Map.of("source", "TEST", "events", List.of(event)));
        assertEquals(403, inbound(raw, "bad", ts).statusCode());
        var first = inbound(raw, signed(ts, raw), ts);
        assertEquals(200, first.statusCode(), first.body());
        var second = inbound(raw, signed(ts, raw), ts);
        assertTrue(json.readTree(second.body()).get("results").get(0).get("duplicate").asBoolean());
        String changed =
                json.writeValueAsString(
                        Map.of(
                                "source",
                                "TEST",
                                "events",
                                List.of(
                                        Map.of(
                                                "externalId",
                                                id,
                                                "kind",
                                                "projects",
                                                "data",
                                                Map.of(
                                                        "title",
                                                        "内容变化",
                                                        "customer",
                                                        "客户",
                                                        "contact",
                                                        "联系人")))));
        assertEquals(400, inbound(changed, signed(ts, changed), ts).statusCode());
        String rollbackId = UUID.randomUUID().toString();
        String failed =
                json.writeValueAsString(
                        Map.of(
                                "source",
                                "TEST",
                                "events",
                                List.of(
                                        Map.of(
                                                "externalId",
                                                rollbackId,
                                                "kind",
                                                "projects",
                                                "data",
                                                Map.of(
                                                        "title",
                                                        "整批应回滚",
                                                        "customer",
                                                        "客户",
                                                        "contact",
                                                        "联系人")),
                                        Map.of(
                                                "externalId",
                                                "invalid",
                                                "kind",
                                                "stock",
                                                "data",
                                                Map.of()))));
        assertEquals(400, inbound(failed, signed(ts, failed), ts).statusCode());
        String admin = token();
        var result =
                send(
                        request(
                                        "/entities/projects?q="
                                                + java.net.URLEncoder.encode(
                                                        "整批应回滚", StandardCharsets.UTF_8))
                                .header("Authorization", "Bearer " + admin)
                                .build());
        assertEquals(0, json.readTree(result.body()).get("total").asInt());
        assertEquals(400, inbound(raw, signed("1", raw), "1").statusCode());
    }

    @Test
    void concurrentReplayAndCsvSafety() throws Exception {
        String admin = token(), key = UUID.randomUUID().toString();
        String body =
                json.writeValueAsString(
                        Map.of("title", "=1+1", "customer", "安全测试", "contact", "测试"));
        HttpRequest r =
                request("/entities/projects")
                        .header("Authorization", "Bearer " + admin)
                        .header("Content-Type", "application/json")
                        .header("Idempotency-Key", key)
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build();
        var a = client.sendAsync(r, HttpResponse.BodyHandlers.ofString());
        var b = client.sendAsync(r, HttpResponse.BodyHandlers.ofString());
        CompletableFuture.allOf(a, b).join();
        assertEquals(200, a.get().statusCode());
        assertEquals(200, b.get().statusCode());
        assertEquals(
                json.readTree(a.get().body()).get("id").asText(),
                json.readTree(b.get().body()).get("id").asText());
        var export =
                send(
                        request("/export/projects")
                                .header("Authorization", "Bearer " + admin)
                                .build());
        assertEquals(200, export.statusCode());
        assertTrue(export.body().contains("'="));
        String badDate =
                json.writeValueAsString(
                        Map.of(
                                "title",
                                "日期格式测试",
                                "projectId",
                                json.readTree(a.get().body()).get("id").asText(),
                                "startDate",
                                "wrong",
                                "endDate",
                                "2027-01-01",
                                "maxServices",
                                1,
                                "serviceScope",
                                "测试"));
        var bad =
                send(
                        request("/entities/contracts")
                                .header("Authorization", "Bearer " + admin)
                                .header("Content-Type", "application/json")
                                .header("Idempotency-Key", UUID.randomUUID().toString())
                                .POST(HttpRequest.BodyPublishers.ofString(badDate))
                                .build());
        assertEquals(400, bad.statusCode());
    }

    @Test
    void attachmentSniffAndPermission() throws Exception {
        String admin = token();
        String body =
                json.writeValueAsString(
                        Map.of("title", "附件项目", "customer", "附件客户", "contact", "测试"));
        var project =
                send(
                        request("/entities/projects")
                                .header("Authorization", "Bearer " + admin)
                                .header("Content-Type", "application/json")
                                .header("Idempotency-Key", UUID.randomUUID().toString())
                                .POST(HttpRequest.BodyPublishers.ofString(body))
                                .build());
        String id = json.readTree(project.body()).get("id").asText(), boundary = "TestBoundary_123";
        String payload =
                "--"
                        + boundary
                        + "\r\n"
                        + "Content-Disposition: form-data; name=\"file\"; filename=\"evil.pdf\"\r\n"
                        + "Content-Type: application/pdf\r\n\r\n"
                        + "<script>bad</script>\r\n"
                        + "--"
                        + boundary
                        + "--\r\n";
        var rejected =
                send(
                        request("/attachments/" + id)
                                .header("Authorization", "Bearer " + admin)
                                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                                .POST(HttpRequest.BodyPublishers.ofString(payload))
                                .build());
        assertEquals(400, rejected.statusCode(), rejected.body());
        payload =
                payload.replace("evil.pdf", "proof.pdf")
                        .replace("<script>bad</script>", "%PDF-1.4\n%%EOF");
        var accepted =
                send(
                        request("/attachments/" + id)
                                .header("Authorization", "Bearer " + admin)
                                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                                .POST(HttpRequest.BodyPublishers.ofString(payload))
                                .build());
        assertEquals(200, accepted.statusCode(), accepted.body());
        var disguised =
                send(
                        request("/attachments/" + id)
                                .header("Authorization", "Bearer " + admin)
                                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                                .POST(
                                        HttpRequest.BodyPublishers.ofString(
                                                payload.replace("proof.pdf", "proof.exe")))
                                .build());
        assertEquals(400, disguised.statusCode());
        assertTrue(disguised.body().contains("扩展名"));
        String fileId = json.readTree(accepted.body()).get("id").asText();
        assertEquals(401, send(request("/attachments/" + fileId).build()).statusCode());
        var download =
                send(
                        request("/attachments/" + fileId)
                                .header("Authorization", "Bearer " + admin)
                                .build());
        assertEquals(200, download.statusCode());
        assertTrue(
                download.headers()
                        .firstValue("Content-Disposition")
                        .orElse("")
                        .startsWith("attachment"));
    }

    @Test
    void fullFourMegabyteFileFitsMultipartEnvelopeButLargerFileReturnsClearError()
            throws Exception {
        String admin = token();
        var created =
                send(
                        request("/entities/projects")
                                .header("Authorization", "Bearer " + admin)
                                .header("Content-Type", "application/json")
                                .header("Idempotency-Key", UUID.randomUUID().toString())
                                .POST(
                                        HttpRequest.BodyPublishers.ofString(
                                                json.writeValueAsString(
                                                        Map.of(
                                                                "title",
                                                                "附件上限测试",
                                                                "customer",
                                                                "测试客户",
                                                                "contact",
                                                                "测试"))))
                                .build());
        assertEquals(200, created.statusCode());
        String id = json.readTree(created.body()).get("id").asText(), boundary = "SizeBoundary_123";
        byte[] content = new byte[4 * 1024 * 1024];
        Arrays.fill(content, (byte) ' ');
        System.arraycopy("%PDF-1.4\n".getBytes(StandardCharsets.US_ASCII), 0, content, 0, 9);
        byte[]
                prefix =
                        ("--"
                                        + boundary
                                        + "\r\n"
                                        + "Content-Disposition: form-data; name=\"file\";"
                                        + " filename=\"limit.pdf\"\r\n"
                                        + "Content-Type: application/pdf\r\n\r\n")
                                .getBytes(StandardCharsets.US_ASCII),
                suffix = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII);
        var accepted =
                send(
                        request("/attachments/" + id)
                                .header("Authorization", "Bearer " + admin)
                                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                                .POST(
                                        HttpRequest.BodyPublishers.concat(
                                                HttpRequest.BodyPublishers.ofByteArray(prefix),
                                                HttpRequest.BodyPublishers.ofByteArray(content),
                                                HttpRequest.BodyPublishers.ofByteArray(suffix)))
                                .build());
        assertEquals(200, accepted.statusCode(), accepted.body());
        String fileId = json.readTree(accepted.body()).get("id").asText();
        var downloaded =
                client.send(
                        request("/attachments/" + fileId)
                                .header("Authorization", "Bearer " + admin)
                                .build(),
                        HttpResponse.BodyHandlers.ofByteArray());
        assertArrayEquals(content, downloaded.body());
        var tooLarge =
                send(
                        request("/attachments/" + id)
                                .header("Authorization", "Bearer " + admin)
                                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                                .POST(
                                        HttpRequest.BodyPublishers.concat(
                                                HttpRequest.BodyPublishers.ofByteArray(prefix),
                                                HttpRequest.BodyPublishers.ofByteArray(content),
                                                HttpRequest.BodyPublishers.ofString("x"),
                                                HttpRequest.BodyPublishers.ofByteArray(suffix)))
                                .build());
        assertEquals(413, tooLarge.statusCode(), tooLarge.body());
        assertTrue(tooLarge.body().contains("4 MB"));
    }
}
