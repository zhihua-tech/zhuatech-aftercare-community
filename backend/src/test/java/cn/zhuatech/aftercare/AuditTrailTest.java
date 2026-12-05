package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.*;

/** 审计不是绕过业务权限的后门。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:audit_trail;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Audit-Test-Password-382!"
        })
@Transactional
class AuditTrailTest {
    @Autowired Store s;
    @Autowired AuditTrail audit;
    final User admin = new User("audit-admin", "default", "test", "测试管理员", "ADMIN", "");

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

    String auditId(String target, String action) {
        return s.db.queryForObject(
                "SELECT id FROM ac_audit WHERE target_id=? AND action=?",
                String.class,
                target,
                action);
    }

    @Test
    void reviewerCannotReadPaymentOrAccountLogsEvenById() {
        var reviewer = request("REVIEWER", "audit-reviewer");
        var req = request("ADMIN", "audit-reader");
        var order = s.insert(admin, "orders", "业务工单", "NEW", "", "", Map.of());
        var withdrawal =
                s.insert(
                        admin,
                        "withdrawals",
                        "个人款项",
                        "PENDING",
                        "",
                        "",
                        Map.of("payeeReference", "private-openid"));
        s.audit(
                admin,
                "ACCOUNT_CREATE",
                "private-user",
                Map.of(),
                Map.of("phone", "private-phone"));
        var result = s.map(s.json(audit.list(reviewer, 1, "", "", "", "", "")));
        assertEquals(1, result.get("total"));
        assertTrue(s.json(result).contains(order.id()));
        assertFalse(s.json(result).contains(withdrawal.id()));
        assertThrows(
                ResponseStatusException.class,
                () -> audit.detail(reviewer, auditId(withdrawal.id(), "CREATE_withdrawals")));
        assertThrows(
                ResponseStatusException.class,
                () -> audit.detail(reviewer, auditId("private-user", "ACCOUNT_CREATE")));
        assertTrue(
                s.json(audit.detail(req, auditId(withdrawal.id(), "CREATE_withdrawals")))
                        .contains("private-openid"));
        var engineer = request("ENGINEER", "audit-engineer");
        assertThrows(
                ResponseStatusException.class, () -> audit.list(engineer, 1, "", "", "", "", ""));
    }

    @Test
    void detailRedactsCredentialsAndListDoesNotTransferFullPayloads() {
        var req = request("ADMIN", "audit-sensitive");
        s.audit(
                admin,
                "TEST_SECRET",
                "test-target",
                Map.of(),
                Map.of(
                        "payload",
                        Map.of(
                                "apiToken",
                                "no-token-leak",
                                "nested",
                                List.of(Map.of("appSecret", "no-secret-leak")),
                                "paymentPayload",
                                Map.of("openid", "hidden-frozen-payload")),
                        "amount",
                        "100.00"));
        String detail = s.json(audit.detail(req, auditId("test-target", "TEST_SECRET")));
        assertFalse(detail.contains("no-token-leak"));
        assertFalse(detail.contains("no-secret-leak"));
        assertFalse(detail.contains("hidden-frozen-payload"));
        assertTrue(detail.contains("100.00"));
        String list = s.json(audit.list(req, 1, "TEST_SECRET", "test-target", "", "", ""));
        assertFalse(list.contains("payload"));
        assertFalse(list.contains("before_json"));
    }

    @Test
    void dateActorAndTargetFiltersAreInclusiveAndPaged() {
        var req = request("ADMIN", "audit-filter");
        long start =
                LocalDate.of(2026, 11, 1)
                        .atStartOfDay(SettlementReports.ZONE)
                        .toInstant()
                        .toEpochMilli();
        for (int i = 0; i < 31; i++)
            s.audit(admin, "TEST_PAGE", "target-page", Map.of(), Map.of("row", i));
        s.db.update("UPDATE ac_audit SET created_at=? WHERE action='TEST_PAGE'", start);
        var result =
                s.map(
                        s.json(
                                audit.list(
                                        req,
                                        2,
                                        "TEST_PAGE",
                                        "target-page",
                                        "audit-admin",
                                        "2026-11-01",
                                        "2026-11-01")));
        assertEquals(31, result.get("total"));
        assertEquals(1, ((List<?>) result.get("items")).size());
        result =
                s.map(
                        s.json(
                                audit.list(
                                        req,
                                        1,
                                        "TEST_PAGE",
                                        "target-page",
                                        "audit-admin",
                                        "2026-11-02",
                                        "2026-11-02")));
        assertEquals(0, result.get("total"));
        assertThrows(
                ResponseStatusException.class,
                () -> audit.list(req, 1, "", "", "", "2026-11-01", ""));
    }
}
