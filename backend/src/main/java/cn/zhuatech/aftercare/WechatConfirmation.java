package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.web.bind.annotation.*;

import java.util.*;

/** 本人工程师确认收款参数；浏览器成功不改支付终态。知华科技 https://www.zhuatech.cn/ */
@RestController
public class WechatConfirmation {
    final Store s;
    final Accounts accounts;
    final WechatWebSdk sdk;

    public WechatConfirmation(Store s, Accounts accounts, WechatWebSdk sdk) {
        this.s = s;
        this.accounts = accounts;
        this.sdk = sdk;
    }

    @GetMapping("/api/withdrawals/{id}/confirmation")
    public Object confirmation(
            HttpServletRequest req, @PathVariable String id, @RequestParam String url) {
        User u = accounts.auth(req);
        allow(u.is("ENGINEER"));
        Item item = s.find(u, id);
        check(item.kind().equals("withdrawals"), "不是提现单据");
        Business.state(item, "WAIT_USER_CONFIRM");
        check(item.data().get("paymentPayload") instanceof Map<?, ?>, "没有有效付款请求");
        var payload = s.map(s.json(item.data().get("paymentPayload")));
        String pack = required(item.data(), "packageInfo", 1024),
                app = required(payload, "appid", 64),
                merchant = required(item.data(), "paymentMerchant", 32);
        check(
                app.equals(sdk.config("WECHAT_APP_ID"))
                        && merchant.equals(sdk.config("WECHAT_MCH_ID")),
                "当前应用与原付款商户不一致");
        var config = sdk.configuration(url);
        s.audit(u, "PAYMENT_CONFIRMATION_OPEN", id, Map.of(), Map.of("status", item.status()));
        return Map.of(
                "sdk",
                config,
                "transfer",
                Map.of("mchId", merchant, "appId", app, "package", pack),
                "amount",
                item.data().get("amount"));
    }
}
