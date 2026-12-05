package cn.zhuatech.aftercare;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * 公开账号入口的进程内有界频率控制，不信任请求自行携带的代理地址头。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
@Component
public final class PublicAuthThrottle {
    private static final Pattern MATRIX_PARAMETER = Pattern.compile(";[^/]*");
    private static final Pattern REPEATED_SLASH = Pattern.compile("/+");
    private final int loginLimit;
    private final int registerLimit;
    private final int capacity;
    private final LongSupplier clock;
    private final Map<String, Window> windows = new HashMap<>();

    private record Window(long expires, int used) {}

    @org.springframework.beans.factory.annotation.Autowired
    public PublicAuthThrottle(
            @Value("${AUTH_LOGIN_LIMIT:60}") int loginLimit,
            @Value("${AUTH_REGISTER_LIMIT:10}") int registerLimit) {
        this(loginLimit, registerLimit, 10000, () -> System.nanoTime() / 1_000_000_000L);
    }

    PublicAuthThrottle(int loginLimit, int registerLimit, int capacity, LongSupplier clock) {
        if (loginLimit < 1
                || loginLimit > 1000
                || registerLimit < 1
                || registerLimit > 1000
                || capacity < 1) throw new IllegalArgumentException("账号入口频率限制须为1—1000，容量须为正数");
        this.loginLimit = loginLimit;
        this.registerLimit = registerLimit;
        this.capacity = capacity;
        this.clock = clock;
    }

    /** 返回0表示放行；超过限制返回再次尝试所需秒数，不触发口令计算或业务写锁。 */
    synchronized long retryAfter(String address, boolean registration) {
        long now = clock.getAsLong();
        String key = (registration ? "register/" : "login/") + Store.hash(address);
        Window previous = windows.get(key);
        if (previous != null && previous.expires() <= now) {
            windows.remove(key);
            previous = null;
        }
        if (previous == null) {
            if (windows.size() >= capacity)
                windows.values().removeIf(value -> value.expires() <= now);
            if (windows.size() >= capacity) return 60;
            windows.put(key, new Window(now + (registration ? 600 : 60), 1));
            return 0;
        }
        int limit = registration ? registerLimit : loginLimit;
        if (previous.used() >= limit) return Math.max(1, previous.expires() - now);
        windows.put(key, new Window(previous.expires(), previous.used() + 1));
        return 0;
    }

    boolean allow(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!request.getMethod().equals("POST")) return true;
        // Servlet路径由容器解码，移除矩阵参数；不使用可伪造的X-Forwarded-For。
        String path =
                REPEATED_SLASH
                        .matcher(MATRIX_PARAMETER.matcher(request.getServletPath()).replaceAll(""))
                        .replaceAll("/");
        if (!path.equals("/api/login") && !path.equals("/api/register")) return true;
        long retry = retryAfter(request.getRemoteAddr(), path.equals("/api/register"));
        if (retry == 0) return true;
        response.setStatus(429);
        response.setHeader("Retry-After", String.valueOf(retry));
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"error\":\"账号操作过于频繁，请稍后重试\"}");
        return false;
    }
}
