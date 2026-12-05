package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.util.*;

/** 收款身份固定为本人公众号授权结果；不接受客户端替换。知华科技 https://www.zhuatech.cn/ */
@Service
public class WechatIdentities {
    final Store s;
    final Environment env;

    public WechatIdentities(Store s, Environment env) {
        this.s = s;
        this.env = env;
    }

    boolean enabled() {
        return env.getProperty("WECHAT_OAUTH_ENABLED", Boolean.class, false);
    }

    Map<String, Object> binding(String tenant, String owner) {
        var rows =
                s.db.queryForList(
                        "SELECT * FROM ac_wechat_identity WHERE tenant=? AND user_id=?",
                        tenant,
                        owner);
        return rows.isEmpty() ? Map.of() : rows.getFirst();
    }

    Map<String, Object> status(User user) {
        allow(user.is("ENGINEER"));
        var identity = binding(user.tenant(), user.id());
        return identity.isEmpty()
                ? Map.of("enabled", enabled(), "bound", false)
                : Map.of(
                        "enabled",
                        enabled(),
                        "bound",
                        true,
                        "appId",
                        identity.get("app_id"),
                        "maskedOpenid",
                        masked(text(identity, "openid")),
                        "boundAt",
                        identity.get("bound_at"));
    }

    static String masked(String value) {
        return value.length() < 8
                ? "***"
                : value.substring(0, 4) + "…" + value.substring(value.length() - 4);
    }

    void populate(User user, Map<String, Object> input, Map<String, Object> data) {
        if (!enabled()) return;
        var identity = binding(user.tenant(), user.id());
        check(!identity.isEmpty(), "请先在个人信息中绑定本人微信收款账号");
        String app = env.getProperty("WECHAT_APP_ID", "").strip();
        check(app.equals(text(identity, "app_id")), "绑定公众号与当前付款 AppID 不一致，请联系管理员");
        String supplied = text(input, "payeeReference");
        check(
                supplied.isBlank()
                        || supplied.equals("WECHAT_BOUND")
                        || supplied.equals(text(identity, "openid")),
                "不得改用其他微信收款人");
        data.put("payeeReference", identity.get("openid"));
        data.put("payeeAppId", app);
        data.put("payeeBindingAt", identity.get("bound_at"));
    }

    void requirePayment(User operator, Item withdrawal, String app) {
        var identity = binding(operator.tenant(), withdrawal.owner());
        check(
                !identity.isEmpty()
                        && app.equals(text(identity, "app_id"))
                        && app.equals(text(withdrawal.data(), "payeeAppId"))
                        && text(identity, "openid")
                                .equals(text(withdrawal.data(), "payeeReference")),
                "付款前须完成本人微信绑定；旧的手填提现请驳回释放后重新申请");
    }
}
