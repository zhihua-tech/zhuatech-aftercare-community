package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.net.URI;

/** 公众号 OAuth 只获取 OpenID，不获取昵称等无关资料。知华科技 https://www.zhuatech.cn/ */
@Component
public class WechatOAuth {
    final Environment env;
    final WechatWebSdk http;

    public WechatOAuth(Environment env, WechatWebSdk http) {
        this.env = env;
        this.http = http;
    }

    boolean enabled() {
        return env.getProperty("WECHAT_OAUTH_ENABLED", Boolean.class, false);
    }

    String app() {
        return env.getProperty("WECHAT_APP_ID", "").strip();
    }

    String base() {
        check(enabled(), "微信收款账号绑定尚未启用");
        var uri = URI.create(env.getProperty("WECHAT_WEB_URL", ""));
        check(
                "https".equals(uri.getScheme())
                        && uri.getHost() != null
                        && uri.getUserInfo() == null
                        && uri.getFragment() == null
                        && uri.getQuery() == null,
                "微信授权需配置本站 HTTPS 地址，不含查询参数和片段");
        check(
                app().matches("[a-zA-Z0-9_-]{6,64}")
                        && !env.getProperty("WECHAT_APP_SECRET", "").isBlank(),
                "缺少微信 AppID/AppSecret");
        return uri.toString();
    }

    String authorize(String state) {
        String redirect = base() + "?wechat_binding=1";
        return "https://open.weixin.qq.com/connect/oauth2/authorize?appid="
                + WechatWebSdk.encode(app())
                + "&redirect_uri="
                + WechatWebSdk.encode(redirect)
                + "&response_type=code&scope=snsapi_base&state="
                + WechatWebSdk.encode(state)
                + "#wechat_redirect";
    }

    String exchange(String code) throws Exception {
        base();
        check(code.matches("[a-zA-Z0-9_-]{1,256}"), "微信授权码无效");
        var response =
                http.get(
                        "https://api.weixin.qq.com/sns/oauth2/access_token?appid="
                                + WechatWebSdk.encode(app())
                                + "&secret="
                                + WechatWebSdk.encode(env.getProperty("WECHAT_APP_SECRET", ""))
                                + "&code="
                                + WechatWebSdk.encode(code)
                                + "&grant_type=authorization_code");
        String openid = required(response, "openid", 150);
        check(openid.matches("[a-zA-Z0-9_-]{8,150}"), "微信返回的用户标识无效");
        return openid;
    }
}
