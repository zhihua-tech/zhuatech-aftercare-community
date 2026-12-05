package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.*;
import java.time.Duration;
import java.util.*;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** 微信商家转账 HTTP 适配：仅固定官方域名、RSA 签名和验签。知华科技 https://www.zhuatech.cn/ */
@Component
public class WechatTransfer {
    private final Environment env;
    private final Store s;
    private final HttpClient http =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();

    public WechatTransfer(Environment env, Store s) {
        this.env = env;
        this.s = s;
    }

    String config(String name) {
        return env.getProperty(name, "").strip();
    }

    boolean enabled() {
        return "true".equals(config("WECHAT_TRANSFER_ENABLED"));
    }

    void validateConfig() {
        check(enabled(), "真实转账未启用：需完成商户接入及验收，当前未发起付款");
        for (String key :
                List.of(
                        "WECHAT_MCH_ID",
                        "WECHAT_APP_ID",
                        "WECHAT_CERT_SERIAL",
                        "WECHAT_PRIVATE_KEY_FILE",
                        "WECHAT_PUBLIC_KEY_ID",
                        "WECHAT_PUBLIC_KEY_FILE",
                        "WECHAT_SCENE_ID",
                        "WECHAT_SCENE_REPORT_JSON")) {
            check(!config(key).isBlank(), "支付配置缺少 " + key);
        }
        check(
                config("WECHAT_MCH_ID").matches("[0-9]{6,20}")
                        && config("WECHAT_CERT_SERIAL").matches("[A-Fa-f0-9]{10,80}"),
                "商户/证书标识格式不正确");
        check(config("WECHAT_PUBLIC_KEY_ID").matches("[A-Za-z0-9_]{10,100}"), "微信支付公钥标识无效");
        try {
            var factory = KeyFactory.getInstance("RSA");
            factory.generatePrivate(
                    new PKCS8EncodedKeySpec(
                            pem(Path.of(config("WECHAT_PRIVATE_KEY_FILE")), "PRIVATE KEY")));
            factory.generatePublic(
                    new X509EncodedKeySpec(
                            pem(Path.of(config("WECHAT_PUBLIC_KEY_FILE")), "PUBLIC KEY")));
        } catch (Exception ex) {
            throw new IllegalArgumentException("支付密钥文件不可读取或格式无效；尚未发送请求");
        }
    }

    Map<String, Object> payload(Item withdrawal) {
        long cents =
                Business.amount(withdrawal.data(), "amount").movePointRight(2).longValueExact();
        // 大额姓名加密及实名认证未联调前禁止，不以缺失姓名绕过服务端校验。
        check(cents > 0 && cents < 200000, "当前接入版仅允许单笔低于 2000 元；大额转账实名加密尚待联调");
        String recipient = text(withdrawal.data(), "payeeReference");
        check(recipient.matches("[A-Za-z0-9_-]{10,64}"), "收款人须为当前 AppID 下核验过的 OpenID");
        Object reports = s.mapper.readValue(config("WECHAT_SCENE_REPORT_JSON"), Object.class);
        check(reports instanceof List<?> && !((List<?>) reports).isEmpty(), "场景报备信息需非空数组");
        Map<String, Object> payload =
                new LinkedHashMap<>(
                        Map.of(
                                "appid",
                                config("WECHAT_APP_ID"),
                                "out_bill_no",
                                withdrawal.id().replace("-", ""),
                                "transfer_scene_id",
                                config("WECHAT_SCENE_ID"),
                                "openid",
                                recipient,
                                "transfer_amount",
                                cents,
                                "transfer_remark",
                                "售后服务结费",
                                "transfer_scene_report_infos",
                                reports));
        String notify = config("WECHAT_NOTIFY_URL");
        if (!notify.isBlank()) {
            URI uri = URI.create(notify);
            check(
                    "https".equals(uri.getScheme())
                            && uri.getHost() != null
                            && uri.getUserInfo() == null
                            && uri.getFragment() == null,
                    "付款通知地址须为合法 HTTPS 地址");
            check(
                    config("WECHAT_API_V3_KEY").getBytes(StandardCharsets.UTF_8).length == 32,
                    "设置通知地址需配置32字节 APIv3 密钥");
            payload.put("notify_url", notify);
        }
        return payload;
    }

    Map<String, Object> decodeNotification(
            String timestamp, String nonce, String serial, String signature, String raw)
            throws Exception {
        byte[] key = config("WECHAT_API_V3_KEY").getBytes(StandardCharsets.UTF_8);
        if (key.length != 32
                || config("WECHAT_MCH_ID").isBlank()
                || config("WECHAT_PUBLIC_KEY_FILE").isBlank())
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "付款通知尚未配置");
        check(raw.length() <= 65536, "通知内容过大");
        check(serial.equals(config("WECHAT_PUBLIC_KEY_ID")), "通知验签公钥不匹配");
        check(
                timestamp.matches("[0-9]{10,12}")
                        && !nonce.isEmpty()
                        && nonce.length() <= 128
                        && signature.length() <= 1024,
                "通知签名字段无效");
        long ts = Long.parseLong(timestamp), now = System.currentTimeMillis() / 1000;
        check(ts >= now - 300 && ts <= now + 300, "通知签名时间已过期");
        PublicKey publicKey =
                KeyFactory.getInstance("RSA")
                        .generatePublic(
                                new X509EncodedKeySpec(
                                        pem(
                                                Path.of(config("WECHAT_PUBLIC_KEY_FILE")),
                                                "PUBLIC KEY")));
        allow(verify(publicKey, timestamp + "\n" + nonce + "\n" + raw + "\n", signature));
        var body = s.map(raw);
        check(
                "MCHTRANSFER.BILL.FINISHED".equals(text(body, "event_type"))
                        && "encrypt-resource".equals(text(body, "resource_type")),
                "通知类型不匹配");
        check(body.get("resource") instanceof Map<?, ?>, "缺少加密通知资源");
        var resource = s.map(s.json(body.get("resource")));
        check(
                "AEAD_AES_256_GCM".equals(text(resource, "algorithm"))
                        && "mch_payment".equals(text(resource, "original_type")),
                "通知加密类型不匹配");
        String ciphertext = required(resource, "ciphertext", 60000),
                iv = required(resource, "nonce", 16);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(
                Cipher.DECRYPT_MODE,
                new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, iv.getBytes(StandardCharsets.UTF_8)));
        cipher.updateAAD(text(resource, "associated_data").getBytes(StandardCharsets.UTF_8));
        byte[] plaintext = cipher.doFinal(Base64.getDecoder().decode(ciphertext));
        return Map.of(
                "eventId",
                required(body, "id", 80),
                "resource",
                s.map(new String(plaintext, StandardCharsets.UTF_8)));
    }

    static byte[] pem(Path path, String type) throws Exception {
        String contents =
                Files.readString(path, StandardCharsets.US_ASCII)
                        .replace("-----BEGIN " + type + "-----", "")
                        .replace("-----END " + type + "-----", "")
                        .replaceAll("\\s", "");
        return Base64.getDecoder().decode(contents);
    }

    static String sign(PrivateKey key, String message) throws Exception {
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(key);
        s.update(message.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(s.sign());
    }

    static boolean verify(PublicKey key, String message, String signature) throws Exception {
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initVerify(key);
        s.update(message.getBytes(StandardCharsets.UTF_8));
        return s.verify(Base64.getDecoder().decode(signature));
    }

    Map<String, Object> request(Map<String, Object> payload, boolean query) throws Exception {
        validateConfig();
        String number = text(payload, "out_bill_no");
        check(number.matches("[a-zA-Z0-9]{32}"), "商户单号格式不正确");
        String path =
                "/v3/fund-app/mch-transfer/transfer-bills"
                        + (query ? "/out-bill-no/" + number : "");
        String method = query ? "GET" : "POST",
                body = query ? "" : s.json(payload),
                timestamp = Long.toString(System.currentTimeMillis() / 1000),
                nonce = UUID.randomUUID().toString().replace("-", "");
        var factory = KeyFactory.getInstance("RSA");
        PrivateKey privateKey =
                factory.generatePrivate(
                        new PKCS8EncodedKeySpec(
                                pem(Path.of(config("WECHAT_PRIVATE_KEY_FILE")), "PRIVATE KEY")));
        String signature =
                sign(
                        privateKey,
                        method + "\n" + path + "\n" + timestamp + "\n" + nonce + "\n" + body
                                + "\n");
        String authorization =
                "WECHATPAY2-SHA256-RSA2048 mchid=\""
                        + config("WECHAT_MCH_ID")
                        + "\",nonce_str=\""
                        + nonce
                        + "\",timestamp=\""
                        + timestamp
                        + "\",serial_no=\""
                        + config("WECHAT_CERT_SERIAL")
                        + "\",signature=\""
                        + signature
                        + "\"";
        var builder =
                HttpRequest.newBuilder(URI.create("https://api.mch.weixin.qq.com" + path))
                        .timeout(Duration.ofSeconds(15))
                        .header("Accept", "application/json")
                        .header("Content-Type", "application/json")
                        .header("Authorization", authorization)
                        .header("Wechatpay-Serial", config("WECHAT_PUBLIC_KEY_ID"));
        if (!query) {
            builder.POST(HttpRequest.BodyPublishers.ofString(body));
        }
        var response =
                http.send(
                        builder.build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        check(response.statusCode() == 200, "支付响应未确认，请保留原单号查单；HTTP " + response.statusCode());
        var headers = response.headers();
        String serial = headers.firstValue("Wechatpay-Serial").orElse(""),
                ts = headers.firstValue("Wechatpay-Timestamp").orElse(""),
                n = headers.firstValue("Wechatpay-Nonce").orElse(""),
                sig = headers.firstValue("Wechatpay-Signature").orElse("");
        check(serial.equals(config("WECHAT_PUBLIC_KEY_ID")), "支付公钥标识不匹配");
        long responseTime = Long.parseLong(ts);
        check(
                responseTime >= System.currentTimeMillis() / 1000 - 300
                        && responseTime <= System.currentTimeMillis() / 1000 + 300,
                "响应签名已过期");
        PublicKey publicKey =
                factory.generatePublic(
                        new X509EncodedKeySpec(
                                pem(Path.of(config("WECHAT_PUBLIC_KEY_FILE")), "PUBLIC KEY")));
        check(verify(publicKey, ts + "\n" + n + "\n" + response.body() + "\n", sig), "支付响应验签失败");
        Map<String, Object> result = s.map(response.body());
        check(number.equals(text(result, "out_bill_no")), "支付返回单号不一致");
        if (query) {
            check(
                    Objects.toString(result.get("transfer_amount"), "")
                            .equals(Objects.toString(payload.get("transfer_amount"))),
                    "查询金额不一致");
            check(
                    text(result, "openid").equals(text(payload, "openid"))
                            && text(result, "appid").equals(text(payload, "appid")),
                    "查询收款主体不一致");
        }
        return result;
    }
}
