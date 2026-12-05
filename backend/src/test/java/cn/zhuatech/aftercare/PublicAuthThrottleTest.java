package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/** 公开账号入口窗口、容量、并发及代理头边界。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
class PublicAuthThrottleTest {
    @Test
    void limitsResetAtWindowBoundary() {
        var now = new AtomicLong(100);
        var throttle = new PublicAuthThrottle(2, 1, 20, now::get);
        assertEquals(0, throttle.retryAfter("ip", false));
        assertEquals(0, throttle.retryAfter("ip", false));
        assertEquals(60, throttle.retryAfter("ip", false));
        now.set(159);
        assertEquals(1, throttle.retryAfter("ip", false));
        now.set(160);
        assertEquals(0, throttle.retryAfter("ip", false));
    }

    @Test
    void loginRegistrationAndAddressesAreIndependent() {
        var throttle = new PublicAuthThrottle(1, 1, 20, () -> 100L);
        assertEquals(0, throttle.retryAfter("a", false));
        assertEquals(0, throttle.retryAfter("a", true));
        assertEquals(600, throttle.retryAfter("a", true));
        assertEquals(0, throttle.retryAfter("b", false));
    }

    @Test
    void capacityIsBoundedAndExpiredEntriesAreReclaimed() {
        var now = new AtomicLong(100);
        var throttle = new PublicAuthThrottle(2, 1, 2, now::get);
        assertEquals(0, throttle.retryAfter("a", false));
        assertEquals(0, throttle.retryAfter("b", false));
        assertEquals(60, throttle.retryAfter("c", false));
        assertEquals(0, throttle.retryAfter("a", false));
        now.set(161);
        assertEquals(0, throttle.retryAfter("c", false));
    }

    @Test
    void concurrentCallsCannotExceedQuota() throws Exception {
        var throttle = new PublicAuthThrottle(5, 1, 20, () -> 100L);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var calls = new java.util.ArrayList<Future<Long>>();
            for (int i = 0; i < 30; i++)
                calls.add(pool.submit(() -> throttle.retryAfter("same", false)));
            int allowed = 0;
            for (var call : calls) if (call.get() == 0) allowed++;
            assertEquals(5, allowed);
        }
    }

    @Test
    void responseHasRetryAfterAndDoesNotTrustForwardedAddress() throws Exception {
        var throttle = new PublicAuthThrottle(1, 1, 20, () -> 100L);
        var request = new MockHttpServletRequest("POST", "/api/login");
        request.setServletPath("/api/login");
        request.setRemoteAddr("127.0.0.1");
        assertTrue(throttle.allow(request, new MockHttpServletResponse()));
        request.addHeader("X-Forwarded-For", "8.8.8.8");
        var response = new MockHttpServletResponse();
        assertFalse(throttle.allow(request, response));
        assertEquals(429, response.getStatus());
        assertEquals("60", response.getHeader("Retry-After"));
        assertTrue(response.getContentAsString().contains("过于频繁"));
    }

    @Test
    void otherMethodsAndBusinessRoutesDoNotConsumeQuota() throws Exception {
        var throttle = new PublicAuthThrottle(1, 1, 20, () -> 100L);
        for (String path : new String[] {"/api/health", "/api/entities/orders"}) {
            var r = new MockHttpServletRequest("POST", path);
            r.setServletPath(path);
            assertTrue(throttle.allow(r, new MockHttpServletResponse()));
        }
        var r = new MockHttpServletRequest("GET", "/api/login");
        r.setServletPath("/api/login");
        assertTrue(throttle.allow(r, new MockHttpServletResponse()));
        assertEquals(0, throttle.retryAfter("127.0.0.1", false));
    }

    @Test
    void matrixPathCannotBypassKnownEndpoint() throws Exception {
        var throttle = new PublicAuthThrottle(1, 1, 20, () -> 100L);
        for (String path : new String[] {"/api/login", "/api/login;attempt=2"}) {
            var r = new MockHttpServletRequest("POST", path);
            r.setServletPath(path);
            r.setRemoteAddr("same");
            boolean result = throttle.allow(r, new MockHttpServletResponse());
            assertEquals(path.equals("/api/login"), result);
        }
    }

    @Test
    void invalidLimitsFailClosed() {
        assertThrows(IllegalArgumentException.class, () -> new PublicAuthThrottle(0, 1));
        assertThrows(IllegalArgumentException.class, () -> new PublicAuthThrottle(1, 1001));
    }
}
