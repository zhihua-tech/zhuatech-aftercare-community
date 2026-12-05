package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.net.*;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;

/** 授权网关隔离模拟；不连接微信、不发起付款。知华科技 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:wechat_binding;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Binding-Test-Password-382!",
            "WECHAT_OAUTH_ENABLED=true",
            "WECHAT_APP_ID=wx-test-binding"
        })
class WechatBindingTest {
    @Autowired Store s;
    @Autowired Accounts accounts;
    @Autowired WechatBinding bindings;
    @Autowired WechatIdentities identities;
    @Autowired Business business;
    @Autowired PlatformTransactionManager tm;
    @MockitoBean WechatOAuth oauth;
    @MockitoBean WechatTransfer transfer;
    @Autowired Payments payments;
    @LocalServerPort int port;
    static final String PASSWORD = "Binding-Engineer-Test-382!";

    record Actor(User user, String token) {
        String session() {
            return hash(token);
        }
    }

    Actor actor() {
        String
                id =
                        accounts.add(
                                "bind." + UUID.randomUUID(),
                                "绑定测试",
                                PASSWORD,
                                "ENGINEER",
                                "SUP-BIND",
                                "ACTIVE"),
                token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO ac_session VALUES (?,?,?)",
                hash(token),
                id,
                System.currentTimeMillis() + 600000);
        return new Actor(new User(id, "default", id, "绑定测试", "ENGINEER", "SUP-BIND"), token);
    }

    @BeforeEach
    void configure() throws Exception {
        when(oauth.base()).thenReturn("https://test.example/");
        when(oauth.app()).thenReturn("wx-test-binding");
        when(oauth.authorize(anyString()))
                .thenAnswer(
                        i ->
                                "https://open.weixin.qq.com/connect/oauth2/authorize?state="
                                        + i.getArgument(0));
        when(oauth.exchange(anyString())).thenAnswer(i -> "openid-" + i.getArgument(0));
    }

    String state(Actor actor) {
        var result =
                s.map(
                        s.json(
                                bindings.start(
                                        actor.user(),
                                        actor.session(),
                                        Map.of("password", PASSWORD))));
        return URI.create(text(result, "authorizationUrl")).getQuery().substring("state=".length());
    }

    Object finish(Actor actor, String state, String code) {
        return bindings.finish(actor.user(), actor.session(), Map.of("state", state, "code", code));
    }

    @Test
    void bindsCurrentSessionOnlyAndNeverReturnsOpenidOrGatewayToken() throws Exception {
        Actor a = actor();
        String state = state(a), code = UUID.randomUUID().toString();
        assertThrows(
                ResponseStatusException.class,
                () ->
                        bindings.finish(
                                a.user(),
                                hash("other-session"),
                                Map.of("state", state, "code", code)));
        verify(oauth, never()).exchange(anyString());
        var result = s.map(s.json(finish(a, state, code)));
        assertEquals(true, result.get("bound"));
        assertFalse(s.json(result).contains("openid-" + code));
        assertThrows(ResponseStatusException.class, () -> finish(a, state, code));
        verify(oauth, times(1)).exchange(code);
        String audit =
                s.json(
                        s.db.queryForList(
                                "SELECT before_json,after_json FROM ac_audit WHERE target_id=?",
                                a.user().id()));
        assertFalse(audit.contains(PASSWORD));
        assertFalse(audit.contains(state));
        assertFalse(audit.contains("openid-" + code));
    }

    @Test
    void passwordFailuresAreCommittedAndRateLimited() {
        Actor a = actor();
        for (int i = 0; i < 5; i++)
            assertThrows(
                    ResponseStatusException.class,
                    () ->
                            bindings.start(
                                    a.user(), a.session(), Map.of("password", "wrong-password")));
        assertEquals(
                5,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_wechat_oauth WHERE user_id=? AND"
                            + " status='REJECTED'",
                        Integer.class,
                        a.user().id()));
        assertTrue(
                assertThrows(ResponseStatusException.class, () -> state(a))
                        .getReason()
                        .contains("频繁"));
    }

    @Test
    void expiredOrFailedExchangeCannotBeReplayedOrBindSomeoneElse() throws Exception {
        Actor a = actor();
        String expired = state(a);
        s.db.update("UPDATE ac_wechat_oauth SET expires_at=0 WHERE state_hash=?", hash(expired));
        assertThrows(ResponseStatusException.class, () -> finish(a, expired, "test-code"));
        verify(oauth, never()).exchange(anyString());
        String fresh = state(a);
        when(oauth.exchange("timeout-code"))
                .thenThrow(new java.io.IOException("secret-url-must-not-leak"));
        var error =
                assertThrows(ResponseStatusException.class, () -> finish(a, fresh, "timeout-code"));
        assertEquals(503, error.getStatusCode().value());
        assertFalse(error.toString().contains("secret-url"));
        assertThrows(ResponseStatusException.class, () -> finish(a, fresh, "timeout-code"));
        assertTrue(identities.binding("default", a.user().id()).isEmpty());
        assertEquals(
                "FAILED",
                s.db.queryForObject(
                        "SELECT status FROM ac_wechat_oauth WHERE state_hash=?",
                        String.class,
                        hash(fresh)));
    }

    @Test
    void sameWechatCannotBindTwoEngineersAndCurrentBindingCannotBeOverwritten() {
        Actor a = actor(), b = actor();
        String shared = "same-person-" + UUID.randomUUID();
        finish(a, state(a), shared);
        assertThrows(ResponseStatusException.class, () -> finish(b, state(b), shared));
        assertTrue(identities.binding("default", b.user().id()).isEmpty());
        assertThrows(ResponseStatusException.class, () -> state(a));
    }

    @Test
    void simultaneousFinishConsumesStateOnceAndRevokedSessionCannotBind() throws Exception {
        Actor a = actor();
        String state = state(a);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(oauth.exchange("race-code"))
                .thenAnswer(
                        i -> {
                            entered.countDown();
                            if (!release.await(10, TimeUnit.SECONDS))
                                throw new IllegalStateException("test timeout");
                            return "race-openid-" + a.user().id();
                        });
        try (var pool = Executors.newSingleThreadExecutor()) {
            var first = pool.submit(() -> finish(a, state, "race-code"));
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            assertThrows(ResponseStatusException.class, () -> finish(a, state, "race-code"));
            s.db.update("DELETE FROM ac_session WHERE token_hash=?", a.session());
            release.countDown();
            assertThrows(ExecutionException.class, () -> first.get(10, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
        assertTrue(identities.binding("default", a.user().id()).isEmpty());
        verify(oauth, times(1)).exchange("race-code");
    }

    @Test
    void newWithdrawalUsesBoundIdentityAndRejectsClientSubstitution() {
        Actor a = actor();
        String code = UUID.randomUUID().toString();
        finish(a, state(a), code);
        Item fee =
                new TransactionTemplate(tm)
                        .execute(
                                t -> {
                                    s.lock();
                                    var admin = s.internal(a.user());
                                    Item order =
                                            s.insert(
                                                    admin,
                                                    "orders",
                                                    "已关闭工单",
                                                    "CLOSED",
                                                    a.user().id(),
                                                    "",
                                                    Map.of());
                                    return s.insert(
                                            admin,
                                            "fees",
                                            "可提现费用",
                                            "CONFIRMED",
                                            a.user().id(),
                                            "",
                                            Map.of(
                                                    "orderId",
                                                    order.id(),
                                                    "payeeType",
                                                    "PERSON",
                                                    "amount",
                                                    "12.00",
                                                    "hours",
                                                    "1.00",
                                                    "distance",
                                                    "0.00",
                                                    "extra",
                                                    "0.00"));
                                });
        var input =
                new LinkedHashMap<String, Object>(
                        Map.of(
                                "title",
                                "绑定收款测试",
                                "feeIds",
                                fee.id(),
                                "payeeReference",
                                "someone-else"));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        business.mutate(
                                a.user(),
                                UUID.randomUUID().toString(),
                                "withdrawals",
                                null,
                                "CREATE",
                                input));
        input.put("payeeReference", "WECHAT_BOUND");
        Item withdrawal =
                s.mapper.convertValue(
                        business.mutate(
                                a.user(),
                                UUID.randomUUID().toString(),
                                "withdrawals",
                                null,
                                "CREATE",
                                input),
                        Item.class);
        assertEquals("openid-" + code, text(withdrawal.data(), "payeeReference"));
        assertEquals("wx-test-binding", text(withdrawal.data(), "payeeAppId"));
        identities.requirePayment(s.internal(a.user()), withdrawal, "wx-test-binding");
        assertThrows(
                ResponseStatusException.class,
                () -> identities.requirePayment(s.internal(a.user()), withdrawal, "another-app"));
    }

    @Test
    void httpRequiresLoginAndEngineerRoleAndNoCredentialInStatus() throws Exception {
        var http = HttpClient.newHttpClient();
        String path = "http://127.0.0.1:" + port + "/api/profile/wechat";
        assertEquals(
                401,
                http.send(
                                HttpRequest.newBuilder(URI.create(path)).build(),
                                HttpResponse.BodyHandlers.ofString())
                        .statusCode());
        Actor a = actor();
        var response =
                http.send(
                        HttpRequest.newBuilder(URI.create(path))
                                .header("Authorization", "Bearer " + a.token())
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertEquals(false, s.map(response.body()).get("bound"));
        s.db.update("UPDATE ac_user SET role='SUPPLIER' WHERE id=?", a.user().id());
        assertEquals(
                403,
                http.send(
                                HttpRequest.newBuilder(URI.create(path))
                                        .header("Authorization", "Bearer " + a.token())
                                        .build(),
                                HttpResponse.BodyHandlers.ofString())
                        .statusCode());
    }

    @Test
    void paymentCannotReachGatewayWithoutTrustedBindingButBoundRecipientCan() throws Exception {
        Actor a = actor();
        User finance = new User("binding-finance", "default", "finance", "测试财务", "FINANCE", "");
        when(transfer.enabled()).thenReturn(true);
        when(transfer.config("WECHAT_APP_ID")).thenReturn("wx-test-binding");
        when(transfer.config("WECHAT_MCH_ID")).thenReturn("1900000001");
        Item unbound =
                new TransactionTemplate(tm)
                        .execute(
                                t -> {
                                    s.lock();
                                    return s.insert(
                                            s.internal(a.user()),
                                            "withdrawals",
                                            "未绑定提现",
                                            "APPROVED_NOT_CONFIGURED",
                                            a.user().id(),
                                            "",
                                            Map.of(
                                                    "amount",
                                                    "12.00",
                                                    "payeeReference",
                                                    "manual-openid"));
                                });
        assertThrows(
                ResponseStatusException.class,
                () ->
                        payments.process(
                                finance,
                                unbound.id(),
                                "PAY",
                                Map.of(
                                        "version",
                                        unbound.version(),
                                        "reason",
                                        "测试付款审核",
                                        "recipientVerified",
                                        true)));
        verify(transfer, never()).request(anyMap(), anyBoolean());
        assertEquals(unbound.version(), s.find(finance, unbound.id()).version());
        String code = UUID.randomUUID().toString();
        finish(a, state(a), code);
        Item bound =
                new TransactionTemplate(tm)
                        .execute(
                                t -> {
                                    s.lock();
                                    var order=s.insert(finance,"orders","绑定收款工单","CLOSED",a.user().id(),"",Map.of());
                                    var fee=s.insert(finance,"fees","个人费用","CONFIRMED",a.user().id(),"",Map.of(
                                            "orderId",order.id(),"payeeType","PERSON","amount","12.00","hours",1,"distance",0,"extra",0));
                                    var application=s.mapper.convertValue(business.mutate(a.user(),UUID.randomUUID().toString(),
                                            "withdrawals",null,"CREATE",Map.of("title","可信绑定提现","feeIds",fee.id(),"payeeReference","WECHAT_BOUND")),Item.class);
                                    return s.mapper.convertValue(business.mutate(finance,UUID.randomUUID().toString(),"withdrawals",application.id(),
                                            "APPROVE",Map.of("version",application.version(),"reason","核对工单")),Item.class);
                                });
        when(transfer.payload(any()))
                .thenAnswer(
                        i -> {
                            Item x = i.getArgument(0);
                            return Map.of(
                                    "openid",
                                    text(x.data(), "payeeReference"),
                                    "appid",
                                    "wx-test-binding",
                                    "transfer_amount",1200,
                                    "out_bill_no",
                                    x.id().replace("-", ""));
                        });
        when(transfer.request(anyMap(), eq(false)))
                .thenReturn(
                        Map.of(
                                "state",
                                "WAIT_USER_CONFIRM",
                                "package_info",
                                "isolated-test-package",
                                "transfer_bill_no",
                                "test-transfer"));
        String feeId=((List<?>)bound.data().get("feeIds")).getFirst().toString();
        Item source=s.find(finance,feeId);
        var drift=new LinkedHashMap<>(source.data()); drift.put("hours",2);
        Item changed=s.save(finance,source,source.status(),source.owner(),drift,"TEST_DRIFT");
        assertThrows(ResponseStatusException.class,()->payments.process(finance,bound.id(),"PAY",
                Map.of("version",bound.version(),"reason","核对","recipientVerified",true)));
        verify(transfer,never()).request(anyMap(),anyBoolean());
        assertEquals(bound.version(),s.find(finance,bound.id()).version());
        s.save(finance,changed,changed.status(),changed.owner(),source.data(),"TEST_RESTORE");
        Item result =
                s.mapper.convertValue(
                        payments.process(
                                finance,
                                bound.id(),
                                "PAY",
                                Map.of(
                                        "version",
                                        bound.version(),
                                        "reason",
                                        "测试付款审核",
                                        "recipientVerified",
                                        true)),
                        Item.class);
        assertEquals("WAIT_USER_CONFIRM", result.status());
        assertNotEquals("PAID", result.status());
        assertEquals("isolated-test-package", text(result.data(), "packageInfo"));
        verify(transfer)
                .request(argThat(m -> ("openid-" + code).equals(m.get("openid"))), eq(false));
    }

    @Test
    void legacyInFlightPaymentCanStillBeQueriedWithoutNewIdentityBinding() throws Exception {
        Actor a = actor();
        User finance = new User("query-finance", "default", "finance", "测试财务", "FINANCE", "");
        when(transfer.enabled()).thenReturn(true);
        when(transfer.config("WECHAT_MCH_ID")).thenReturn("1900000001");
        Item existing =
                new TransactionTemplate(tm)
                        .execute(
                                t -> {
                                    s.lock();
                                    var item=s.insert(
                                            s.internal(a.user()),
                                            "withdrawals",
                                            "历史处理中提现",
                                            "PAYMENT_UNKNOWN",
                                            a.user().id(),
                                            "",
                                            Map.of(
                                                    "amount",
                                                    "12.00",
                                                    "paymentMerchant",
                                                    "1900000001",
                                                    "paymentPayload",
                                                    Map.of(
                                                            "openid",
                                                            "historical-openid",
                                                            "out_bill_no",
                                                            "old-id"),
                                                    "packageInfo",
                                                    "original-package"));
                                    var stored=new LinkedHashMap<>(item.data());
                                    stored.put("payeeReference","historical-openid");
                                    stored.put("paymentPayload",Map.of("appid","app-test","out_bill_no",item.id().replace("-",""),
                                            "openid","historical-openid","transfer_amount",1200));
                                    return s.save(finance,item,item.status(),item.owner(),stored,"TEST_HISTORICAL_ORIGINAL");
                                });
        when(transfer.request(anyMap(), eq(true)))
                .thenReturn(
                        Map.of(
                                "state",
                                "WAIT_USER_CONFIRM",
                                "transfer_bill_no",
                                "historical-transfer"));
        Item result =
                s.mapper.convertValue(
                        payments.process(
                                finance,
                                existing.id(),
                                "QUERY",
                                Map.of("version", existing.version(), "reason", "核对历史付款")),
                        Item.class);
        assertEquals("WAIT_USER_CONFIRM", result.status());
        assertEquals("original-package", text(result.data(), "packageInfo"));
        verify(transfer).request(anyMap(), eq(true));
        verify(transfer, never()).payload(any());
    }
}
