package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.util.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 按接入来源分离密钥、读写授权与签名用途；密钥只从部署侧文件读取。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
@Component
public class IntegrationAccess {
    final Store s;
    final Environment env;
    final Map<String, Window> windows = new HashMap<>();

    record Window(long start, int count) {}

    public IntegrationAccess(Store s, Environment env) {
        this.s = s;
        this.env = env;
    }

    boolean configured() {
        return !env.getProperty("INTEGRATION_CLIENTS_FILE", "").isBlank();
    }

    record Client(String source, String secret, boolean enabled, Set<String> permissions) {}

    List<Client> clients() {
        try {
            Path file = Path.of(env.getProperty("INTEGRATION_CLIENTS_FILE", ""));
            if (!Files.isRegularFile(file) || Files.size(file) > 65536)
                throw new IllegalArgumentException();
            if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
                Set<PosixFilePermission> modes = Files.getPosixFilePermissions(file);
                if (modes.stream()
                        .anyMatch(
                                p ->
                                        p.name().startsWith("GROUP_")
                                                || p.name().startsWith("OTHERS_")))
                    throw new IllegalArgumentException();
            }
            byte[] content;
            try (var input = Files.newInputStream(file)) {
                content = input.readNBytes(65537);
            }
            if (content.length > 65536) throw new IllegalArgumentException();
            var root = s.map(new String(content, StandardCharsets.UTF_8));
            if (!root.keySet().equals(Set.of("clients"))
                    || !(root.get("clients") instanceof List<?> entries)
                    || entries.size() > 100) throw new IllegalArgumentException();
            var names = new HashSet<String>();
            var result = new ArrayList<Client>();
            for (Object entry : entries) {
                if (!(entry instanceof Map<?, ?>)) throw new IllegalArgumentException();
                var x = s.map(s.json(entry));
                if (!x.keySet().equals(Set.of("source", "secret", "enabled", "permissions")))
                    throw new IllegalArgumentException();
                String source = text(x, "source"), secret = text(x, "secret");
                if (!source.matches("[A-Za-z0-9][A-Za-z0-9_.:-]{0,79}")
                        || !names.add(source.toLowerCase(Locale.ROOT))
                        || secret.length() < 32
                        || secret.length() > 256
                        || !(x.get("enabled") instanceof Boolean)
                        || !(x.get("permissions") instanceof List<?> rights)
                        || rights.isEmpty()
                        || !rights.stream().allMatch(r -> Set.of("read", "write").contains(r)))
                    throw new IllegalArgumentException();
                var permissions = new HashSet<String>();
                for (Object r : rights) permissions.add(r.toString());
                result.add(new Client(source, secret, (Boolean) x.get("enabled"), permissions));
            }
            return result;
        } catch (Exception e) {
            // 不把密钥、文件内容、路径或底层解析错误带进响应/日志。
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "来源授权配置不可用，请由管理员检查部署配置");
        }
    }

    String verify(String path, String permission, String timestamp, String signature, String raw)
            throws Exception {
        allow(configured());
        check(raw.length() <= 200000, "批次过大");
        Map<String, Object> body;
        try {
            body = InboundPayload.read(raw);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求内容须为 JSON 对象");
        }
        check(body != null, "请求内容须为 JSON 对象");
        String source = required(body, "source", 80);
        Client client =
                clients().stream().filter(c -> c.source().equals(source)).findFirst().orElse(null);
        allow(client != null && client.enabled() && client.permissions().contains(permission));
        check(timestamp.matches("[0-9]{10,12}"), "签名时间无效");
        long ts = Long.parseLong(timestamp), now = System.currentTimeMillis() / 1000;
        check(ts >= now - 300 && ts <= now + 300, "签名时间已过期");
        allow(signature.matches("[0-9a-f]{64}"));
        String content = "v1\nPOST\n" + path + "\n" + source + "\n" + timestamp + "\n" + hash(raw);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(client.secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String expected =
                HexFormat.of().formatHex(mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
        allow(
                MessageDigest.isEqual(
                        expected.getBytes(StandardCharsets.US_ASCII),
                        signature.getBytes(StandardCharsets.US_ASCII)));
        take(source, permission, System.currentTimeMillis());
        return source;
    }

    synchronized void take(String source, String permission, long now) {
        windows.entrySet()
                .removeIf(
                        entry ->
                                now - entry.getValue().start() >= 60000
                                        || now < entry.getValue().start());
        String key = source + ":" + permission;
        Window old = windows.getOrDefault(key, new Window(now, 0));
        int limit = permission.equals("read") ? 120 : 60;
        if (old.count() >= limit)
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "该来源请求过于频繁，请一分钟后重试");
        if (!windows.containsKey(key) && windows.size() >= 200)
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "接入请求过于频繁，请稍后重试");
        windows.put(key, new Window(old.start(), old.count() + 1));
    }
}
