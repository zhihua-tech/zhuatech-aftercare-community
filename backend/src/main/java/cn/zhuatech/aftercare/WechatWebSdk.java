package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;

/** 微信网页签名仅限已配置站点；票据留在服务端。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@Component
public class WechatWebSdk {
    final Environment env;
    final Store s;
    final HttpClient http =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
    private String accessToken = "", ticket = "";
    private long accessExpires, ticketExpires, nextAttempt;

    public WechatWebSdk(Environment env, Store s) {
        this.env = env;
        this.s = s;
    }

    String config(String name) {
        return env.getProperty(name, "").strip();
    }

    boolean enabled() {
        return "true".equals(config("WECHAT_WEB_ENABLED"));
    }

    String validateUrl(String url) {
        check(enabled(), "微信网页收款确认尚未启用");
        check(url.length() <= 2048, "网页地址过长");
        URI supplied = URI.create(url), base = URI.create(config("WECHAT_WEB_URL"));
        check(
                "https".equals(base.getScheme())
                        && base.getHost() != null
                        && base.getUserInfo() == null
                        && base.getFragment() == null
                        && base.getQuery() == null,
                "WECHAT_WEB_URL 须配置为本站 HTTPS 页面地址，不含查询参数或片段");
        check(
                "https".equals(supplied.getScheme())
                        && Objects.equals(base.getHost(), supplied.getHost())
                        && base.getPort() == supplied.getPort()
                        && Objects.equals(base.getRawPath(), supplied.getRawPath())
                        && supplied.getFragment() == null
                        && supplied.getUserInfo() == null,
                "只允许为已配置的本站页面生成微信签名");
        return url;
    }

    public Map<String, Object> configuration(String url) {
        validateUrl(url);
        String app = config("WECHAT_APP_ID"), secret = config("WECHAT_APP_SECRET");
        check(app.matches("[a-zA-Z0-9_-]{6,64}") && !secret.isBlank(), "缺少微信 AppID/AppSecret 配置");
        String nonce = UUID.randomUUID().toString().replace("-", "");
        long timestamp = System.currentTimeMillis() / 1000;
        return Map.of(
                "appId",
                app,
                "timestamp",
                timestamp,
                "nonceStr",
                nonce,
                "signature",
                signature(ticket(), nonce, timestamp, url));
    }

    static String signature(String ticket, String nonce, long timestamp, String url) {
        try {
            String raw =
                    "jsapi_ticket="
                            + ticket
                            + "&noncestr="
                            + nonce
                            + "&timestamp="
                            + timestamp
                            + "&url="
                            + url;
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-1")
                                    .digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("网页签名算法不可用");
        }
    }

    synchronized String ticket() {
        long now = System.currentTimeMillis();
        if (!ticket.isEmpty() && ticketExpires > now) return ticket;
        if (now < nextAttempt)
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "微信网页签名暂不可用，请一分钟后重试");
        nextAttempt = now + 60000;
        try {
            if (accessToken.isEmpty() || accessExpires <= now) {
                var token =
                        get(
                                "https://api.weixin.qq.com/cgi-bin/token?grant_type=client_credential&appid="
                                        + encode(config("WECHAT_APP_ID"))
                                        + "&secret="
                                        + encode(config("WECHAT_APP_SECRET")));
                accessToken = required(token, "access_token", 2048);
                accessExpires =
                        now + (Business.integer(token, "expires_in", 120, 7200) - 60) * 1000;
            }
            var result =
                    get(
                            "https://api.weixin.qq.com/cgi-bin/ticket/getticket?type=jsapi&access_token="
                                    + encode(accessToken));
            ticket = required(result, "ticket", 2048);
            ticketExpires = now + (Business.integer(result, "expires_in", 120, 7200) - 60) * 1000;
            nextAttempt = 0;
            return ticket;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            accessToken = "";
            ticket = "";
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "微信网页签名获取失败，请管理员检查公众号权限、IP 白名单和配置");
        }
    }

    static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    Map<String, Object> get(String url) throws Exception {
        var response =
                http.send(
                        HttpRequest.newBuilder(URI.create(url))
                                .timeout(Duration.ofSeconds(5))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        check(response.statusCode() == 200 && response.body().length() < 16384, "微信接口响应无效");
        var data = s.map(response.body());
        check(
                !data.containsKey("errcode") || "0".equals(Objects.toString(data.get("errcode"))),
                "微信接口拒绝请求");
        return data;
    }
}
