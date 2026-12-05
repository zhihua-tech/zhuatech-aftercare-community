package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** 注册资料和审核状态/会话边界。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:account_review;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Account-Test-Password-382!"
        })
@Transactional
class AccountReviewTest {
    @Autowired Store s;
    @Autowired Accounts accounts;
    @Autowired AccountDirectory directory;
    final User admin = new User("review-admin", "default", "admin", "审核管理员", "ADMIN", "");

    @Test
    void lastActiveAdministratorCannotBeDisabledAndFailurePreservesVersion() {
        String other =
                accounts.add(
                        "lastadmin.test", "备用管理员", "Last-Admin-Test-402!", "ADMIN", "", "ACTIVE");
        accounts.change(
                admin, other, Map.of("version", 0, "status", "DISABLED", "reason", "保留初始化管理员"));
        var last = s.db.queryForMap("SELECT id,version FROM ac_user WHERE username='admin'");
        var failure =
                assertThrows(
                        ResponseStatusException.class,
                        () ->
                                accounts.change(
                                        admin,
                                        last.get("id").toString(),
                                        Map.of(
                                                "version",
                                                last.get("version"),
                                                "status",
                                                "DISABLED",
                                                "reason",
                                                "不能失去全部管理账号")));
        assertEquals(400, failure.getStatusCode().value());
        assertTrue(failure.getReason().contains("最后一名管理员"));
        var current =
                s.db.queryForMap("SELECT status,version FROM ac_user WHERE id=?", last.get("id"));
        assertEquals("ACTIVE", current.get("status"));
        assertEquals(last.get("version"), current.get("version"));
    }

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

    String register() {
        return accounts.create(
                        null,
                        Map.of(
                                "username",
                                "applicant",
                                "name",
                                "测试工程师",
                                "password",
                                "Test-Registration-Only-382!",
                                "role",
                                "ADMIN",
                                "supplier",
                                "wrong-supplier",
                                "phone",
                                "13800000000",
                                "skills",
                                "设备维修",
                                "serviceArea",
                                "上海"),
                        true)
                .get("id")
                .toString();
    }

    @Test
    void registrationReviewIncludesProfileButCannotEscalateRole() {
        var req = request("ADMIN", "review-directory");
        String id = register();
        var detail = s.map(s.json(directory.detail(req, id)));
        String content = s.json(detail);
        assertTrue(content.contains("设备维修"));
        assertTrue(content.contains("13800000000"));
        assertFalse(content.contains("password_hash"));
        assertFalse(content.contains("Test-Registration"));
        var row = s.db.queryForMap("SELECT role,status FROM ac_user WHERE id=?", id);
        assertEquals("ENGINEER", row.get("role"));
        assertEquals("PENDING", row.get("status"));
        assertTrue(
                accounts.login(
                                Map.of(
                                        "username",
                                        "applicant",
                                        "password",
                                        "Test-Registration-Only-382!"))
                        .containsKey("error"));
        accounts.change(
                admin,
                id,
                Map.of(
                        "version",
                        0,
                        "status",
                        "ACTIVE",
                        "supplier",
                        "supplier-corrected",
                        "reason",
                        "已核对联系资料与服务商归属"));
        assertEquals(
                "supplier-corrected",
                s.db.queryForObject("SELECT supplier FROM ac_user WHERE id=?", String.class, id));
        String audit =
                s.db.queryForObject(
                        "SELECT before_json FROM ac_audit WHERE target_id=? AND"
                                + " action='ACCOUNT_ACTIVE'",
                        String.class,
                        id);
        assertTrue(audit.contains("wrong-supplier"));
        assertFalse(
                accounts.login(
                                Map.of(
                                        "username",
                                        "applicant",
                                        "password",
                                        "Test-Registration-Only-382!"))
                        .containsKey("error"));
    }

    @Test
    void disableRevokesSessionsAndStaleOrInappropriateReviewIsRejected() {
        String id = register();
        accounts.change(admin, id, Map.of("version", 0, "status", "ACTIVE", "reason", "审核通过"));
        String token =
                accounts.login(
                                Map.of(
                                        "username",
                                        "applicant",
                                        "password",
                                        "Test-Registration-Only-382!"))
                        .get("token")
                        .toString();
        var req = new MockHttpServletRequest();
        req.addHeader("Authorization", "Bearer " + token);
        assertEquals(id, accounts.auth(req).id());
        assertThrows(
                ResponseStatusException.class,
                () ->
                        accounts.change(
                                admin,
                                id,
                                Map.of("version", 1, "status", "REJECTED", "reason", "不能驳回已开通账号")));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        accounts.change(
                                admin,
                                id,
                                Map.of(
                                        "version",
                                        1,
                                        "status",
                                        "DISABLED",
                                        "supplier",
                                        "changed",
                                        "reason",
                                        "不能改历史归属")));
        accounts.change(admin, id, Map.of("version", 1, "status", "DISABLED", "reason", "暂停账号"));
        assertThrows(ResponseStatusException.class, () -> accounts.auth(req));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        accounts.change(
                                admin,
                                id,
                                Map.of("version", 1, "status", "ACTIVE", "reason", "过期审核")));
    }

    @Test
    void accountSearchTreatsSqlWildcardsAndEscapeCharacterAsLiteralText() {
        var req = request("ADMIN", "literal-search-admin");
        String first =
                accounts.add(
                        "qa_under",
                        "覆盖率100%",
                        "Account-Test-Only-403!",
                        "ENGINEER",
                        "CHANNEL!A",
                        "ACTIVE");
        accounts.add(
                "qaunder", "覆盖率100", "Account-Test-Only-403!", "ENGINEER", "CHANNELXA", "ACTIVE");
        for (String query : List.of("QA_UNDER", "100%", "CHANNEL!A", "_", "%", "!")) {
            var result = s.map(s.json(directory.list(req, query, "ENGINEER", "ACTIVE", 1)));
            assertEquals(1, result.get("total"), query);
            var rows = (List<?>) result.get("items");
            assertEquals(first, ((Map<?, ?>) rows.getFirst()).get("id"), query);
        }
        assertEquals(0, s.map(s.json(directory.list(req, "!%_", "", "", 1))).get("total"));
    }

    @Test
    void accountSearchIsPagedTenantScopedAndAdminOnly() {
        var req = request("ADMIN", "directory-admin");
        for (int i = 0; i < 1001; i++)
            s.db.update(
                    "INSERT INTO ac_user"
                        + " (id,tenant,username,name,password_hash,role,supplier,status,profile)"
                        + " VALUES (?,?,?,?,?,?,?,?,?)",
                    "u-" + i,
                    "default",
                    "candidate-" + i,
                    "申请人 " + i,
                    "unused",
                    "ENGINEER",
                    "supplier-x",
                    "PENDING",
                    "{}");
        var result = s.map(s.json(directory.list(req, "candidate-", "ENGINEER", "PENDING", 21)));
        assertEquals(1001, result.get("total"));
        assertEquals(1, ((List<?>) result.get("items")).size());
        assertFalse(s.json(result).contains("password_hash"));
        var engineer = request("ENGINEER", "directory-engineer");
        assertThrows(ResponseStatusException.class, () -> directory.list(engineer, "", "", "", 1));
        assertThrows(ResponseStatusException.class, () -> directory.detail(engineer, "u-0"));
        s.db.update(
                "INSERT INTO ac_user"
                    + " (id,tenant,username,name,password_hash,role,supplier,status,profile) VALUES"
                    + " (?,?,?,?,?,?,?,?,?)",
                "foreign-account",
                "other",
                "foreign-candidate",
                "外部用户",
                "unused",
                "ENGINEER",
                "supplier-x",
                "PENDING",
                "{}");
        assertThrows(ResponseStatusException.class, () -> directory.detail(req, "foreign-account"));
    }
}
