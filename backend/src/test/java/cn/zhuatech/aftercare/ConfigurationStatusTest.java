package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** 配置状态不泄露值、不冒充联调完成。知华科技 https://www.zhuatech.cn/ */
class ConfigurationStatusTest {
    @Test
    void offlineAdaptersManualReceiptsAndPublicKeysDoNotImplyExternalAcceptance(){
        var env=new MockEnvironment();var status=new ConfigurationStatus(env);
        assertTrue(status.status().get("manufacturerEvidence").contains("未配置"));
        env.setProperty("MANUFACTURER_TRUST_FILE","/private/client-deployment-key-path");
        var view=status.status();
        assertTrue(view.get("manufacturerEvidence").contains("不做在线验真"));
        assertTrue(view.get("softtong").contains("未接入"));assertTrue(view.get("kingdee").contains("需联调"));
        assertFalse(view.toString().contains("private/client"));
    }
    @Test
    void disabledMissingAndFilledAreDistinctAndNeverExposeValues() {
        var env = new MockEnvironment();
        var status = new ConfigurationStatus(env);
        assertTrue(status.status().get("payment").contains("未启用"));
        env.setProperty("WECHAT_TRANSFER_ENABLED", "true");
        env.setProperty("WECHAT_MCH_ID", "secret-merchant-value");
        var pending = status.status();
        assertTrue(pending.get("payment").contains("缺少配置"));
        assertFalse(pending.toString().contains("secret-merchant-value"));
        env.setProperty("app.integration-secret", "private-key-value-longer-than-32-characters");
        assertTrue(status.status().get("thirdParty").contains("已配置"));
        assertFalse(status.status().toString().contains("private-key-value"));
        env.setProperty("WECHAT_OAUTH_ENABLED", "true");
        env.setProperty("WECHAT_APP_ID", "wx-valid-app");
        env.setProperty("WECHAT_APP_SECRET", "super-private-secret");
        env.setProperty("WECHAT_WEB_URL", "https://service.example.test/");
        assertTrue(status.status().get("wechatIdentity").contains("不代表正式联调通过"));
        assertFalse(status.status().toString().contains("super-private-secret"));
    }

    @Test
    void invalidReturnAddressAndDisabledPaymentBlockStatus() {
        var env =
                new MockEnvironment()
                        .withProperty("WECHAT_OAUTH_ENABLED", "true")
                        .withProperty("WECHAT_WEB_ENABLED", "true")
                        .withProperty(
                                "WECHAT_WEB_URL", "https://user:secret@example.test/?token=private")
                        .withProperty("WECHAT_RECONCILE_ENABLED", "true");
        var result = new ConfigurationStatus(env).status();
        assertTrue(result.get("wechatIdentity").contains("不符合要求"));
        assertTrue(result.get("wechatConfirmation").contains("不符合要求"));
        assertTrue(result.get("paymentReconciliation").contains("不会请求网关"));
        assertFalse(result.toString().contains("private"));
        assertFalse(result.toString().contains("user:secret"));
    }
}
