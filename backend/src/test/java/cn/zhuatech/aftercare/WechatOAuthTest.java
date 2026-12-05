package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;

import java.net.*;
import java.util.*;

/** OAuth 固定地址和最少字段，离线验证。知华科技 https://www.zhuatech.cn/ */
class WechatOAuthTest {
    MockEnvironment env() {
        return new MockEnvironment()
                .withProperty("WECHAT_OAUTH_ENABLED", "true")
                .withProperty("WECHAT_WEB_URL", "https://service.example.test/")
                .withProperty("WECHAT_APP_ID", "wx-test-binding")
                .withProperty("WECHAT_APP_SECRET", "server-only-secret");
    }

    @Test
    void exactFixedAuthorizeEndpointAndServerOnlyCodeExchange() throws Exception {
        var env = env();
        var calls = new ArrayList<String>();
        var sdk =
                new WechatWebSdk(env, null) {
                    @Override
                    Map<String, Object> get(String url) {
                        calls.add(url);
                        return Map.of(
                                "openid",
                                "verified-openid-test",
                                "access_token",
                                "must-not-return-token");
                    }
                };
        var oauth = new WechatOAuth(env, sdk);
        String url = oauth.authorize("acw_test");
        assertEquals("open.weixin.qq.com", URI.create(url).getHost());
        assertTrue(url.contains("scope=snsapi_base"));
        assertFalse(url.contains("server-only-secret"));
        assertTrue(url.contains("wechat_binding%3D1"));
        assertEquals("verified-openid-test", oauth.exchange("code-123"));
        assertEquals(1, calls.size());
        assertTrue(
                calls.getFirst().startsWith("https://api.weixin.qq.com/sns/oauth2/access_token?"));
        assertThrows(ResponseStatusException.class, () -> oauth.exchange("code&injection=1"));
    }

    @Test
    void disabledInvalidHttpAndRedirectInjectionAreRejected() {
        var env = env();
        var oauth = new WechatOAuth(env, null);
        for (String url :
                List.of(
                        "http://service.example.test/",
                        "https://user@service.example.test/",
                        "https://service.example.test/?next=evil",
                        "https://service.example.test/#profile")) {
            env.withProperty("WECHAT_WEB_URL", url);
            assertThrows(ResponseStatusException.class, () -> oauth.authorize("acw_test"));
        }
        env.withProperty("WECHAT_WEB_URL", "https://service.example.test/")
                .withProperty("WECHAT_OAUTH_ENABLED", "false");
        assertThrows(ResponseStatusException.class, () -> oauth.authorize("acw_test"));
    }
}
