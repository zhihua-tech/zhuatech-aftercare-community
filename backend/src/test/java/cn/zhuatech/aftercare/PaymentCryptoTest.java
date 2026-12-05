package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import java.security.KeyPairGenerator;

/** 离线签名验证，不连接支付平台。知华科技 https://www.zhuatech.cn/ */
class PaymentCryptoTest {
    @Test
    void realGatewayDisabledWithoutExplicitConfiguration() {
        var client =
                new WechatTransfer(
                        new org.springframework.mock.env.MockEnvironment(), new Store(null));
        assertFalse(client.enabled());
        assertThrows(RuntimeException.class, client::validateConfig);
    }

    @Test
    void payloadKeepsStableNumberAndRejectsLargeUnverifiedTransfers() {
        var env =
                new org.springframework.mock.env.MockEnvironment()
                        .withProperty("WECHAT_APP_ID", "test-app")
                        .withProperty("WECHAT_SCENE_ID", "test-scene")
                        .withProperty(
                                "WECHAT_SCENE_REPORT_JSON",
                                "[{\"info_type\":\"测试\",\"info_content\":\"仅离线测试\"}]");
        var client = new WechatTransfer(env, new Store(null));
        String id = java.util.UUID.randomUUID().toString();
        var item =
                new Store.Item(
                        id,
                        "withdrawals",
                        "测试",
                        "APPROVED_NOT_CONFIGURED",
                        "test-user",
                        "",
                        0,
                        0,
                        0,
                        java.util.Map.of(
                                "amount", "1999.99", "payeeReference", "test-openid-123456"));
        var payload = client.payload(item);
        assertEquals(id.replace("-", ""), payload.get("out_bill_no"));
        assertEquals(199999L, payload.get("transfer_amount"));
        var excessive =
                new Store.Item(
                        id,
                        "withdrawals",
                        "测试",
                        "APPROVED_NOT_CONFIGURED",
                        "test-user",
                        "",
                        0,
                        0,
                        0,
                        java.util.Map.of(
                                "amount", "2000.00", "payeeReference", "test-openid-123456"));
        assertThrows(RuntimeException.class, () -> client.payload(excessive));
    }

    @Test
    void validSignatureAndTamperRejected() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var keys = generator.generateKeyPair();
        String message = "POST\n/v3/fund-app/mch-transfer/transfer-bills\n1700000000\nnonce\n{}\n";
        String signature = WechatTransfer.sign(keys.getPrivate(), message);
        assertTrue(WechatTransfer.verify(keys.getPublic(), message, signature));
        assertFalse(WechatTransfer.verify(keys.getPublic(), message + "changed", signature));
        var other = generator.generateKeyPair();
        assertFalse(WechatTransfer.verify(other.getPublic(), message, signature));
    }
}
