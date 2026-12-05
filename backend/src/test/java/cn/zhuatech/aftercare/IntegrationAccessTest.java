package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** 来源密钥与用途绑定、轮换、停用及失败关闭。知华科技 https://www.zhuatech.cn/ */
class IntegrationAccessTest {
    @TempDir Path dir;
    Store s = new Store(null);
    MockEnvironment env = new MockEnvironment();
    IntegrationAccess access = new IntegrationAccess(s, env);
    static final String SECRET = "only-test-source-A-secret-at-least-32-characters";
    static final String PATH = "/api/integrations/query/records";

    Map<String, Object> client(String source, String secret, boolean enabled, List<String> rights) {
        return Map.of(
                "source", source, "secret", secret, "enabled", enabled, "permissions", rights);
    }

    Path config(List<?> values) throws Exception {
        Path path = dir.resolve("clients.json");
        Files.writeString(path, s.json(Map.of("clients", values)));
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        env.setProperty("INTEGRATION_CLIENTS_FILE", path.toString());
        return path;
    }

    static String sign(String secret, String source, String path, String ts, String raw)
            throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of()
                .formatHex(
                        mac.doFinal(
                                ("v1\nPOST\n" + path + "\n" + source + "\n" + ts + "\n" + hash(raw))
                                        .getBytes(StandardCharsets.UTF_8)));
    }

    void rejected(int code, org.junit.jupiter.api.function.Executable operation) {
        assertEquals(
                code,
                assertThrows(ResponseStatusException.class, operation).getStatusCode().value());
    }

    @Test
    void purposeSourceAndBodyCannotBeReused() throws Exception {
        config(
                List.of(
                        client("source-a", SECRET, true, List.of("read", "write")),
                        client("source-b", SECRET + "different", true, List.of("read"))));
        String raw = s.json(Map.of("source", "source-a")),
                ts = Long.toString(System.currentTimeMillis() / 1000);
        String signature = sign(SECRET, "source-a", PATH, ts, raw);
        assertEquals("source-a", access.verify(PATH, "read", ts, signature, raw));
        rejected(
                403, () -> access.verify("/api/integrations/inbound", "write", ts, signature, raw));
        rejected(
                403,
                () ->
                        access.verify(
                                PATH, "read", ts, signature, raw.replace("source-a", "source-b")));
        rejected(403, () -> access.verify(PATH, "read", ts, signature, raw + " "));
        rejected(403, () -> access.verify(PATH, "read", ts, "z".repeat(64), raw));
    }

    @Test
    void rotationDisableAndWritePermissionTakeEffectImmediately() throws Exception {
        config(List.of(client("a", SECRET, true, List.of("read"))));
        String raw = s.json(Map.of("source", "a")),
                ts = Long.toString(System.currentTimeMillis() / 1000),
                signature = sign(SECRET, "a", PATH, ts, raw);
        rejected(403, () -> access.verify(PATH, "write", ts, signature, raw));
        config(List.of(client("a", SECRET + "rotated", true, List.of("read"))));
        rejected(403, () -> access.verify(PATH, "read", ts, signature, raw));
        String next = sign(SECRET + "rotated", "a", PATH, ts, raw);
        assertEquals("a", access.verify(PATH, "read", ts, next, raw));
        config(List.of(client("a", SECRET + "rotated", false, List.of("read"))));
        rejected(403, () -> access.verify(PATH, "read", ts, next, raw));
    }

    @Test
    void missingInvalidAndPublicFilesFailClosedWithoutDisclosure() throws Exception {
        String raw = s.json(Map.of("source", "a")),
                ts = Long.toString(System.currentTimeMillis() / 1000);
        rejected(403, () -> access.verify(PATH, "read", ts, "0".repeat(64), raw));
        Path file = config(List.of(client("a", SECRET, true, List.of("read"))));
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
        var error = assertThrows(ResponseStatusException.class, () -> access.clients());
        assertEquals(503, error.getStatusCode().value());
        assertFalse(error.toString().contains(file.toString()));
        config(
                List.of(
                        client("a", SECRET, true, List.of("read")),
                        client("A", SECRET, true, List.of("write"))));
        rejected(503, () -> access.clients());
        Files.writeString(file, "{\"clients\":\"" + SECRET + "\"}");
        error = assertThrows(ResponseStatusException.class, () -> access.clients());
        assertFalse(error.toString().contains(SECRET));
        Files.writeString(file, "x".repeat(65537));
        rejected(503, () -> access.clients());
        Files.delete(file);
        rejected(503, () -> access.clients());
    }

    @Test
    void malformedPayloadAndTimeAreControlledErrors() throws Exception {
        config(List.of(client("a", SECRET, true, List.of("read"))));
        String raw = s.json(Map.of("source", "a")),
                ts = Long.toString(System.currentTimeMillis() / 1000 - 301);
        rejected(400, () -> access.verify(PATH, "read", ts, sign(SECRET, "a", PATH, ts, raw), raw));
        rejected(400, () -> access.verify(PATH, "read", "not-a-time", "0".repeat(64), raw));
        rejected(400, () -> access.verify(PATH, "read", ts, "0".repeat(64), "[]"));
        rejected(400, () -> access.verify(PATH, "read", ts, "0".repeat(64), "null"));
        rejected(400, () -> access.verify(PATH, "read", ts, "0".repeat(64), "{"));
        rejected(400, () -> access.verify(PATH, "read", ts, "0".repeat(64), "x".repeat(200001)));
    }

    @Test
    void perSourceReadWriteLimitsAreIndependentAndExpire() {
        for (int i = 0; i < 120; i++) access.take("a", "read", 1000);
        rejected(429, () -> access.take("a", "read", 2000));
        access.take("b", "read", 2000);
        for (int i = 0; i < 60; i++) access.take("a", "write", 2000);
        rejected(429, () -> access.take("a", "write", 3000));
        access.take("a", "read", 61000);
        assertEquals(1, access.windows.get("a:read").count());
        access.take("a", "write", 62000);
        assertEquals(1, access.windows.get("a:write").count());
    }
}
