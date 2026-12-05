package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;

import javax.crypto.Cipher;
import javax.crypto.spec.*;

/** 仅本地生成测试密钥与加密通知，不连接真实商户。知华科技 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:payment_callbacks;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Payment-Test-Password-382!"
        })
class PaymentCallbacksTest {
    static final String API_KEY = "0123456789abcdef0123456789abcdef";
    static final String MERCHANT = "1900000001", PUBLIC_ID = "PUB_KEY_ID_3000000001";
    static KeyPair keys;
    static Path directory, publicFile;

    static {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            keys = generator.generateKeyPair();
            directory = Files.createTempDirectory("aftercare-payment-test-");
            publicFile = directory.resolve("public.pem");
            Files.writeString(
                    publicFile,
                    "-----BEGIN PUBLIC KEY-----\n"
                            + Base64.getEncoder().encodeToString(keys.getPublic().getEncoded())
                            + "\n-----END PUBLIC KEY-----\n");
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("WECHAT_MCH_ID", () -> MERCHANT);
        registry.add("WECHAT_PUBLIC_KEY_ID", () -> PUBLIC_ID);
        registry.add("WECHAT_PUBLIC_KEY_FILE", () -> publicFile.toString());
        registry.add("WECHAT_API_V3_KEY", () -> API_KEY);
    }

    @AfterAll
    static void cleanup() throws Exception {
        Files.deleteIfExists(publicFile);
        Files.deleteIfExists(directory);
    }

    @LocalServerPort int port;
    @Autowired Store s;
    @Autowired PaymentSettlement settlement;
    @Autowired PlatformTransactionManager tm;
    @Autowired Business business;
    final User admin = new User("callback-test", "default", "test", "测试", "ADMIN", "");
    final HttpClient client = HttpClient.newHttpClient();

    Item prepare() {
        return new TransactionTemplate(tm)
                .execute(
                        t -> {
                            s.lock();
                            String owner = UUID.randomUUID().toString();
                            Item fee =
                                    s.insert(
                                            admin,
                                            "fees",
                                            "测试费用",
                                            "CONFIRMED",
                                            owner,
                                            "",
                                            Map.of("amount", "1.23", "payeeType", "PERSON"));
                            var data =
                                    new LinkedHashMap<String, Object>(
                                            Map.of(
                                                    "amount",
                                                    "1.23",
                                                    "feeIds",
                                                    List.of(fee.id()),
                                                    "payeeReference",
                                                    "openid-test-123456",
                                                    "paymentMerchant",
                                                    MERCHANT));
                            Item withdrawal =
                                    s.insert(
                                            admin,
                                            "withdrawals",
                                            "测试提现",
                                            "PAYMENT_PENDING",
                                            owner,
                                            "",
                                            data);
                            data.put(
                                    "paymentPayload",
                                    Map.of(
                                            "out_bill_no",
                                            withdrawal.id().replace("-", ""),
                                            "openid",
                                            "openid-test-123456",
                                            "appid",
                                            "app-test",
                                            "transfer_amount",
                                            123));
                            data.put("paymentStatus", "REQUESTING");
                            withdrawal =
                                    s.save(
                                            admin,
                                            withdrawal,
                                            withdrawal.status(),
                                            owner,
                                            data,
                                            "TEST_PREPARE");
                            var feeData = new LinkedHashMap<>(fee.data());
                            feeData.put("allocationId", withdrawal.id());
                            s.save(admin, fee, fee.status(), owner, feeData, "TEST_ALLOCATE");
                            return withdrawal;
                        });
    }

    Map<String, Object> resource(Item item, String state) {
        return new LinkedHashMap<>(
                Map.of(
                        "out_bill_no",
                        item.id().replace("-", ""),
                        "transfer_bill_no",
                        "wx" + item.id().replace("-", ""),
                        "state",
                        state,
                        "mch_id",
                        MERCHANT,
                        "transfer_amount",
                        123,
                        "openid",
                        "openid-test-123456",
                        "update_time",
                        "2026-11-28T09:00:00+08:00"));
    }

    String envelope(String event, Map<String, Object> result) throws Exception {
        String nonce = "123456789012", aad = "mch_payment";
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(
                Cipher.ENCRYPT_MODE,
                new SecretKeySpec(API_KEY.getBytes(StandardCharsets.UTF_8), "AES"),
                new GCMParameterSpec(128, nonce.getBytes(StandardCharsets.UTF_8)));
        cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        String ciphertext =
                Base64.getEncoder()
                        .encodeToString(
                                cipher.doFinal(s.json(result).getBytes(StandardCharsets.UTF_8)));
        return s.json(
                Map.of(
                        "id",
                        event,
                        "create_time",
                        "2026-11-28T09:00:00+08:00",
                        "resource_type",
                        "encrypt-resource",
                        "event_type",
                        "MCHTRANSFER.BILL.FINISHED",
                        "resource",
                        Map.of(
                                "algorithm",
                                "AEAD_AES_256_GCM",
                                "original_type",
                                "mch_payment",
                                "nonce",
                                nonce,
                                "associated_data",
                                aad,
                                "ciphertext",
                                ciphertext)));
    }

    HttpResponse<String> notify(String raw, String ts, String serial, boolean tamper)
            throws Exception {
        String nonce = "header-nonce-test",
                signature =
                        WechatTransfer.sign(
                                keys.getPrivate(), ts + "\n" + nonce + "\n" + raw + "\n");
        if (tamper) raw = raw + " ";
        return client.send(
                HttpRequest.newBuilder(
                                URI.create(
                                        "http://127.0.0.1:" + port + "/api/payments/wechat/notify"))
                        .header("Content-Type", "application/json")
                        .header("Wechatpay-Timestamp", ts)
                        .header("Wechatpay-Nonce", nonce)
                        .header("Wechatpay-Serial", serial)
                        .header("Wechatpay-Signature", signature)
                        .POST(HttpRequest.BodyPublishers.ofString(raw))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> notify(String event, Map<String, Object> resource) throws Exception {
        return notify(
                envelope(event, resource),
                Long.toString(System.currentTimeMillis() / 1000),
                PUBLIC_ID,
                false);
    }

    void status(Item item, String expected) {
        assertEquals(expected, s.find(admin, item.id()).status());
    }

    @Test
    void signedEncryptedSuccessIsAtomicAndDuplicateSafe() throws Exception {
        Item x = prepare();
        var response = resource(x, "SUCCESS");
        String event = "event-" + UUID.randomUUID();
        assertEquals(204, notify(event, response).statusCode());
        status(x, "PAID");
        String feeId = ((List<?>) x.data().get("feeIds")).getFirst().toString();
        assertEquals("PAID", s.find(admin, feeId).status());
        long version = s.find(admin, x.id()).version();
        assertEquals(204, notify(event, response).statusCode());
        assertEquals(204, notify("repeat-" + UUID.randomUUID(), response).statusCode());
        assertEquals(version, s.find(admin, x.id()).version());
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE target_id=? AND action='FEE_PAID'",
                        Integer.class,
                        feeId));
    }

    @Test
    void rejectsTamperOldHeadersWrongKeyAndWrongMoneyOrRecipient() throws Exception {
        Item x = prepare();
        var data = resource(x, "SUCCESS");
        String raw = envelope("event-" + UUID.randomUUID(), data),
                now = Long.toString(System.currentTimeMillis() / 1000);
        assertEquals(403, notify(raw, now, PUBLIC_ID, true).statusCode());
        assertEquals(400, notify(raw, "1700000000", PUBLIC_ID, false).statusCode());
        assertEquals(400, notify(raw, now, "wrong-key", false).statusCode());
        data.put("transfer_amount", 124);
        assertEquals(400, notify("wrong-money-" + UUID.randomUUID(), data).statusCode());
        data.put("transfer_amount", 123);
        data.put("openid", "wrong-recipient");
        assertEquals(400, notify("wrong-person-" + UUID.randomUUID(), data).statusCode());
        data.put("openid", "openid-test-123456");
        data.put("mch_id", "wrong-merchant");
        assertEquals(400, notify("wrong-merchant-" + UUID.randomUUID(), data).statusCode());
        status(x, "PAYMENT_PENDING");
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_payment_callback WHERE withdrawal_id=?",
                        Integer.class,
                        x.id()));
    }

    @Test
    void callbackAndQueryRaceOnlySettleOnce() throws Exception {
        Item x = prepare();
        var callback = resource(x, "SUCCESS");
        var query = new LinkedHashMap<>(callback);
        query.put("appid", "app-test");
        var a =
                CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                return notify("race-" + UUID.randomUUID(), callback).statusCode();
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        });
        var b =
                CompletableFuture.supplyAsync(
                        () ->
                                new TransactionTemplate(tm)
                                        .execute(
                                                t -> {
                                                    s.lock();
                                                    return settlement.terminal(
                                                            admin,
                                                            s.find(admin, x.id()),
                                                            query,
                                                            MERCHANT,
                                                            false);
                                                }));
        assertEquals(204, a.join());
        assertEquals("PAID", b.join().status());
        status(x, "PAID");
        String fee = ((List<?>) x.data().get("feeIds")).getFirst().toString();
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE target_id=? AND action='FEE_PAID'",
                        Integer.class,
                        fee));
    }

    @Test
    void finalFailureNeedsReviewToReleaseAndCannotTurnIntoSuccess() throws Exception {
        Item x = prepare();
        var failure = resource(x, "FAIL");
        String event = "failed-" + UUID.randomUUID();
        assertEquals(204, notify(event, failure).statusCode());
        status(x, "PAYMENT_FAILED");
        String fee = ((List<?>) x.data().get("feeIds")).getFirst().toString();
        assertEquals(x.id(), text(s.find(admin, fee).data(), "allocationId"));
        Item current = s.find(admin, x.id());
        business.mutate(
                admin,
                UUID.randomUUID().toString(),
                "withdrawals",
                x.id(),
                "REJECT",
                Map.of("version", current.version(), "reason", "核对明确失败后释放"));
        assertEquals("", text(s.find(admin, fee).data(), "allocationId"));
        assertEquals(204, notify(event, failure).statusCode());
        assertEquals(
                409, notify("conflict-" + UUID.randomUUID(), resource(x, "SUCCESS")).statusCode());
        status(x, "REJECTED");
    }

    @Test
    void changedEventAndBrokenFeeAllocationDoNotPartiallySettle() throws Exception {
        Item first = prepare();
        String event = "collision-" + UUID.randomUUID();
        assertEquals(204, notify(event, resource(first, "SUCCESS")).statusCode());
        Item second = prepare();
        assertEquals(400, notify(event, resource(second, "SUCCESS")).statusCode());
        status(second, "PAYMENT_PENDING");
        String fee = ((List<?>) second.data().get("feeIds")).getFirst().toString();
        new TransactionTemplate(tm)
                .execute(
                        t -> {
                            Item f = s.find(admin, fee);
                            var data = new LinkedHashMap<>(f.data());
                            data.put("allocationId", "another-withdrawal");
                            s.save(admin, f, f.status(), f.owner(), data, "TEST_CORRUPTION");
                            return null;
                        });
        assertEquals(
                400,
                notify("broken-" + UUID.randomUUID(), resource(second, "SUCCESS")).statusCode());
        status(second, "PAYMENT_PENDING");
        assertEquals("CONFIRMED", s.find(admin, fee).status());
    }
}
