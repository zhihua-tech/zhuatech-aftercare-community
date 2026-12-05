package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** 收款确认只能本人打开，页面行为不能结算。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:wechat_confirm;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Confirm-Test-Password-382!"
        })
@Transactional
class WechatConfirmationTest {
    @Autowired Store s;
    @Autowired WechatConfirmation controller;
    @MockitoBean WechatWebSdk sdk;
    final User admin = new User("confirm-admin", "default", "admin", "测试管理员", "ADMIN", "");

    MockHttpServletRequest request(String role, String id) {
        s.db.update(
                "INSERT INTO ac_user"
                    + " (id,tenant,username,name,password_hash,role,supplier,status,profile) VALUES"
                    + " (?,?,?,?,?,?,?,?,?)",
                id,
                "default",
                id,
                "测试",
                "unused",
                role,
                "",
                "ACTIVE",
                "{}");
        String token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO ac_session VALUES (?,?,?)",
                hash(token),
                id,
                System.currentTimeMillis() + 60000);
        var req = new MockHttpServletRequest();
        req.addHeader("Authorization", "Bearer " + token);
        return req;
    }

    Item withdrawal(String owner, String status) {
        return s.insert(
                admin,
                "withdrawals",
                "测试收款",
                status,
                owner,
                "",
                Map.of(
                        "amount",
                        "12.00",
                        "packageInfo",
                        "test-package",
                        "paymentMerchant",
                        "1900000001",
                        "paymentPayload",
                        Map.of("appid", "wx-test-app")));
    }

    @BeforeEach
    void setup() {
        when(sdk.config("WECHAT_APP_ID")).thenReturn("wx-test-app");
        when(sdk.config("WECHAT_MCH_ID")).thenReturn("1900000001");
        when(sdk.configuration("https://service.example.test/"))
                .thenReturn(Map.of("appId", "wx-test-app", "signature", "offline-test"));
    }

    @Test
    void ownConfirmationReturnsFrozenPackageButNeverMarksPaid() {
        var req = request("ENGINEER", "engineer-confirm");
        var item = withdrawal("engineer-confirm", "WAIT_USER_CONFIRM");
        String result =
                s.json(controller.confirmation(req, item.id(), "https://service.example.test/"));
        assertTrue(result.contains("test-package"));
        assertTrue(result.contains("1900000001"));
        Item after = s.find(admin, item.id());
        assertEquals("WAIT_USER_CONFIRM", after.status());
        assertEquals(item.version(), after.version());
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE action='PAYMENT_CONFIRMATION_OPEN'",
                        Integer.class));
    }

    @Test
    void otherEngineerFinanceAndWrongStateAreBlockedBeforeSdk() {
        var engineer = request("ENGINEER", "other-engineer");
        var finance = request("FINANCE", "finance-confirm");
        var item = withdrawal("engineer-owner", "WAIT_USER_CONFIRM");
        assertThrows(
                ResponseStatusException.class,
                () ->
                        controller.confirmation(
                                engineer, item.id(), "https://service.example.test/"));
        assertThrows(
                ResponseStatusException.class,
                () -> controller.confirmation(finance, item.id(), "https://service.example.test/"));
        var paid = withdrawal("other-engineer", "PAID");
        assertThrows(
                ResponseStatusException.class,
                () ->
                        controller.confirmation(
                                engineer, paid.id(), "https://service.example.test/"));
        verify(sdk, never()).configuration(anyString());
    }

    @Test
    void changedMerchantOrMissingPackageCannotOpenConfirmation() {
        var req = request("ENGINEER", "engineer-merchant");
        var item = withdrawal("engineer-merchant", "WAIT_USER_CONFIRM");
        when(sdk.config("WECHAT_MCH_ID")).thenReturn("1900000002");
        assertThrows(
                ResponseStatusException.class,
                () -> controller.confirmation(req, item.id(), "https://service.example.test/"));
        when(sdk.config("WECHAT_MCH_ID")).thenReturn("1900000001");
        var data = new LinkedHashMap<>(item.data());
        data.remove("packageInfo");
        s.save(admin, item, item.status(), item.owner(), data, "TEST_REMOVE_PACKAGE");
        assertThrows(
                ResponseStatusException.class,
                () -> controller.confirmation(req, item.id(), "https://service.example.test/"));
        verify(sdk, never()).configuration(anyString());
    }
}
