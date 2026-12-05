package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** 网页签名离线验收，不访问微信。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
class WechatWebSdkTest {
    MockEnvironment env() {
        return new MockEnvironment()
                .withProperty("WECHAT_WEB_ENABLED", "true")
                .withProperty("WECHAT_WEB_URL", "https://service.example.test/")
                .withProperty("WECHAT_APP_ID", "wx-test-app")
                .withProperty("WECHAT_APP_SECRET", "test-only-secret");
    }

    @Test
    void onlyExactConfiguredHttpsPageCanBeSigned() {
        var env = env();
        var sdk = new WechatWebSdk(env, null);
        assertEquals(
                "https://service.example.test/?from=wechat",
                sdk.validateUrl("https://service.example.test/?from=wechat"));
        for (String url :
                List.of(
                        "http://service.example.test/",
                        "https://other.example.test/",
                        "https://service.example.test:443/",
                        "https://service.example.test/elsewhere",
                        "https://service.example.test/#withdrawals",
                        "https://user@service.example.test/",
                        "https://service.example.test.evil/",
                        "https://service.example.test/%2f",
                        "https://service.example.test/../"))
            assertThrows(ResponseStatusException.class, () -> sdk.validateUrl(url), url);
        env.withProperty("WECHAT_WEB_ENABLED", "false");
        assertThrows(
                ResponseStatusException.class,
                () -> sdk.validateUrl("https://service.example.test/"));
    }

    @Test
    void independentlyCalculatedSignatureAndCachedTicketsNeverExposeCredentials() {
        // 固定输入由 OpenSSL SHA-1 独立计算；URL 查询串须保持原始顺序和字符。
        assertEquals(
                "704955b8f6314f30bc38a8f13256177eb3a9c692",
                WechatWebSdk.signature(
                        "test-ticket",
                        "test-nonce",
                        1700000000L,
                        "https://service.example.test/?a=1&b=2"));
        List<String> calls = new ArrayList<>();
        var sdk =
                new WechatWebSdk(env(), null) {
                    @Override
                    Map<String, Object> get(String url) {
                        calls.add(url);
                        return url.contains("/token?")
                                ? Map.of("access_token", "server-only-token", "expires_in", 7200)
                                : Map.of("ticket", "server-only-ticket", "expires_in", 7200);
                    }
                };
        var first = sdk.configuration("https://service.example.test/");
        var second = sdk.configuration("https://service.example.test/?from=wechat");
        assertEquals(2, calls.size());
        assertTrue(calls.stream().allMatch(u -> u.startsWith("https://api.weixin.qq.com/")));
        assertEquals(Set.of("appId", "timestamp", "nonceStr", "signature"), first.keySet());
        assertFalse(first.toString().contains("server-only"));
        assertFalse(first.toString().contains("secret"));
        assertNotEquals(first.get("nonceStr"), second.get("nonceStr"));
        assertEquals(40, first.get("signature").toString().length());
    }

    @Test
    void failedTicketRequestIsSanitizedAndRateLimited() {
        List<String> calls = new ArrayList<>();
        var sdk =
                new WechatWebSdk(env(), null) {
                    @Override
                    Map<String, Object> get(String url) throws Exception {
                        calls.add(url);
                        throw new java.io.IOException(url);
                    }
                };
        var failure =
                assertThrows(
                        ResponseStatusException.class,
                        () -> sdk.configuration("https://service.example.test/"));
        assertEquals(503, failure.getStatusCode().value());
        assertFalse(failure.getMessage().contains("test-only-secret"));
        assertThrows(
                ResponseStatusException.class,
                () -> sdk.configuration("https://service.example.test/"));
        assertEquals(1, calls.size());
    }
}
