package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.*;

/** 配置不是展示开关：验证审批、快照与真实业务拦截。知华科技 https://www.zhuatech.cn/ */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:business_policy;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Policy-Test-Password-382!"
        })
@Transactional
class BusinessPolicyTest {
    @Autowired Store s;
    @Autowired Business business;
    @Autowired Accounts accounts;
    @Autowired PolicyVersions policies;
    @Autowired Workbench workbench;
    @Autowired WorkflowView workflow;
    final User author = new User("policy-author", "default", "author", "配置管理员", "ADMIN", "");
    final User approver = new User("policy-reviewer", "default", "approver", "审批管理员", "ADMIN", "");
    final User engineer =
            new User("policy-engineer", "default", "engineer", "测试工程师", "ENGINEER", "SUP-1");

    Item item(Object value) {
        return s.mapper.convertValue(value, Item.class);
    }

    @Test
    void policyApprovalsAreScopedWorkItemsAndRemainAddressableBeyondFirstPage() {
        Item pending = action(author, draft(Map.of()), "SUBMIT");
        for (int i = 0; i < 21; i++) draft(Map.of());
        assertEquals(1L, workbench.tasks(approver, "policyApprove", 1).get("total"));
        assertEquals(0L, workbench.tasks(author, "policyApprove", 1).get("total"));
        assertThrows(
                ResponseStatusException.class, () -> workbench.tasks(engineer, "policyApprove", 1));
        assertEquals(1L, policies.list(approver, 1, "PENDING").get("total"));
        assertEquals(pending.id(), policies.detail(approver, pending.id()).id());
        assertThrows(ResponseStatusException.class, () -> policies.detail(engineer, pending.id()));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        policies.detail(
                                new User(
                                        "foreign",
                                        "foreign-tenant",
                                        "foreign",
                                        "其他组织",
                                        "ADMIN",
                                        ""),
                                pending.id()));
        action(approver, pending, "APPROVE");
        assertEquals(0L, workbench.tasks(approver, "policyApprove", 1).get("total"));
    }

    Item draft(Map<String, Object> changes) {
        var data = new LinkedHashMap<>(BusinessPolicy.defaults());
        data.putAll(changes);
        data.put("title", "业务规则测试版本");
        data.put("reason", "验收配置变更");
        return item(policies.change(author, UUID.randomUUID().toString(), null, "CREATE", data));
    }

    Item action(User u, Item x, String action) {
        return item(
                policies.change(
                        u,
                        UUID.randomUUID().toString(),
                        x.id(),
                        action,
                        Map.of("version", x.version(), "reason", "验收配置审批")));
    }

    Item activate(Map<String, Object> changes) {
        return action(approver, action(author, draft(changes), "SUBMIT"), "APPROVE");
    }

    Item create(String kind, Map<String, Object> data) {
        return item(
                business.mutate(author, UUID.randomUUID().toString(), kind, null, "CREATE", data));
    }

    Item order() {
        Item p = create("projects", Map.of("title", "测试项目", "customer", "测试客户", "contact", "联系人"));
        Item c =
                create(
                        "contracts",
                        Map.of(
                                "title",
                                "测试合同",
                                "projectId",
                                p.id(),
                                "startDate",
                                LocalDate.now(SettlementReports.ZONE).minusDays(1).toString(),
                                "endDate",
                                LocalDate.now(SettlementReports.ZONE).plusDays(30).toString(),
                                "maxServices",
                                10,
                                "serviceScope",
                                "维修"));
        Item a =
                create(
                        "assets",
                        Map.of(
                                "title",
                                "设备",
                                "contractId",
                                c.id(),
                                "serial",
                                UUID.randomUUID().toString(),
                                "category",
                                "PRODUCT",
                                "selfSold",
                                true,
                                "manufacturer",
                                "测试"));
        return create(
                "orders",
                Map.of(
                        "title",
                        "故障维修",
                        "assetId",
                        a.id(),
                        "problem",
                        "无法开机",
                        "address",
                        "测试地址",
                        "contact",
                        "联系人",
                        "priority",
                        "NORMAL",
                        "supplier",
                        "SUP-1"));
    }

    Item actOrder(User u, Item x, String action, Map<String, Object> values) {
        var data = new LinkedHashMap<>(values);
        data.put("version", x.version());
        data.put("reason", "测试工单流程");
        return item(
                business.mutate(u, UUID.randomUUID().toString(), "orders", x.id(), action, data));
    }

    @Test
    void independentApprovalSupersedesAndAuditsWithoutMutatingHistoricalVersions() {
        Item first = activate(Map.of("registrationEnabled", false));
        assertEquals(false, BusinessPolicy.current(s, "default").get("registrationEnabled"));
        Item pending = action(author, draft(Map.of()), "SUBMIT");
        assertThrows(ResponseStatusException.class, () -> action(author, pending, "APPROVE"));
        Item second = action(approver, pending, "APPROVE");
        assertEquals("SUPERSEDED", s.find(author, first.id()).status());
        assertEquals(second.id(), BusinessPolicy.current(s, "default").get("policyId"));
        assertEquals(1, BusinessPolicy.active(s, "default").size());
        assertTrue(
                s.db.queryForObject(
                                "SELECT COUNT(*) FROM ac_audit WHERE target_id=? AND"
                                        + " action='APPROVE_policy'",
                                Integer.class,
                                second.id())
                        > 0);
    }

    @Test
    void staleBaseUnknownKeysWrongTypesAndUnauthorizedRolesAreRejected() {
        Item stale = action(author, draft(Map.of()), "SUBMIT");
        activate(Map.of("appointmentRequired", true));
        assertThrows(ResponseStatusException.class, () -> action(approver, stale, "APPROVE"));
        assertThrows(ResponseStatusException.class, () -> policies.list(engineer, 1));
        assertThrows(
                ResponseStatusException.class, () -> draft(Map.of("registrationEnabled", "false")));
        assertThrows(
                ResponseStatusException.class, () -> draft(Map.of("apiSecret", "not-allowed")));
        assertThrows(
                ResponseStatusException.class,
                () -> draft(Map.of("withdrawalMinimum", "50", "withdrawalMaximum", "10")));
    }

    @Test
    void idempotentCreateDoesNotDuplicateAndVersionCannotReplayDifferentAction() {
        var data = new LinkedHashMap<>(BusinessPolicy.defaults());
        data.put("title", "幂等配置");
        data.put("reason", "测试");
        String key = UUID.randomUUID().toString();
        Item x = item(policies.change(author, key, null, "CREATE", data));
        assertEquals(x.id(), item(policies.change(author, key, null, "CREATE", data)).id());
        action(author, x, "SUBMIT");
        assertThrows(ResponseStatusException.class, () -> action(author, x, "CANCEL"));
        assertEquals(1L, policies.list(author, 1).get("total"));
    }

    @Test
    void disabledSelfRegistrationStillAllowsAdminProvisioning() {
        activate(Map.of("registrationEnabled", false));
        var input =
                Map.<String, Object>of(
                        "username",
                        "policy.new",
                        "password",
                        "Policy-Only-Test-382!",
                        "name",
                        "测试人员",
                        "role",
                        "ENGINEER",
                        "supplier",
                        "SUP-1");
        assertThrows(ResponseStatusException.class, () -> accounts.create(null, input, true));
        assertEquals("ACTIVE", accounts.create(author, input, false).get("status"));
    }

    @Test
    void newOrderRequiresAppointmentAndAttachmentButExistingOrderRetainsSnapshot() {
        Item legacy = order();
        activate(Map.of("appointmentRequired", true, "reportAttachmentRequired", true));
        Item newOrder = order();
        assertEquals(false, BusinessPolicy.orderPolicy(legacy).get("appointmentRequired"));
        assertEquals(true, BusinessPolicy.orderPolicy(newOrder).get("appointmentRequired"));
        Item accepted =
                s.save(author, newOrder, "ACCEPTED", engineer.id(), newOrder.data(), "TEST_ACCEPT");
        assertTrue(((List<?>) workflow.describe(engineer, accepted).get("blockedActions")).contains("START"));
        assertThrows(
                ResponseStatusException.class,
                () -> actOrder(engineer, accepted, "START", Map.of()));
        String tomorrow = LocalDate.now(SettlementReports.ZONE).plusDays(1).toString();
        Item scheduled =
                actOrder(
                        author,
                        accepted,
                        "SCHEDULE",
                        Map.of(
                                "appointmentStart",
                                tomorrow + "T09:00",
                                "appointmentEnd",
                                tomorrow + "T10:00",
                                "appointmentContact",
                                "测试联系人"));
        Item started = actOrder(engineer, scheduled, "START", Map.of());
        assertEquals(List.of("SUBMIT"), workflow.describe(engineer, started).get("blockedActions"));
        var report = Map.<String, Object>of("report", "已修复故障", "hours", "1.00", "distance", "0.00");
        assertThrows(
                ResponseStatusException.class, () -> actOrder(engineer, started, "SUBMIT", report));
        s.db.update(
                "INSERT INTO ac_attachment VALUES (?,?,?,?,?,?,?,?,?)",
                UUID.randomUUID().toString(),
                started.id(),
                "default",
                "报告.txt",
                "text/plain",
                4,
                new byte[] {1, 2, 3, 4},
                engineer.id(),
                System.currentTimeMillis());
        Item submitted = actOrder(engineer, started, "SUBMIT", report);
        assertEquals("PENDING_REVIEW", submitted.status());
        assertFalse(((List<?>) workflow.describe(approver, submitted).get("blockedActions")).contains("CLOSE"));
        Item oldAccepted =
                s.save(author, legacy, "ACCEPTED", engineer.id(), legacy.data(), "TEST_ACCEPT");
        assertEquals("IN_PROGRESS", actOrder(engineer, oldAccepted, "START", Map.of()).status());
    }

    @Test
    void withdrawalLimitBlocksAllocationAndAcceptedRequestFreezesPolicy() {
        activate(Map.of("withdrawalMinimum", "50.00", "withdrawalMaximum", "200.00"));
        Item order =
                s.insert(
                        author,
                        "orders",
                        "已关闭工单",
                        "CLOSED",
                        engineer.id(),
                        engineer.supplier(),
                        Map.of("report", "完成"));
        Item fee =
                s.insert(
                        author,
                        "fees",
                        "个人结费",
                        "CONFIRMED",
                        engineer.id(),
                        engineer.supplier(),
                        Map.of(
                                "orderId",
                                order.id(),
                                "payeeType",
                                "PERSON",
                                "amount",
                                "300.00",
                                "hours",
                                "1.00",
                                "distance",
                                "0.00",
                                "extra",
                                "0.00"));
        var input =
                Map.<String, Object>of(
                        "title", "提现申请", "feeIds", fee.id(), "payeeReference", "TEST-OPENID");
        assertThrows(
                ResponseStatusException.class,
                () ->
                        business.mutate(
                                engineer,
                                UUID.randomUUID().toString(),
                                "withdrawals",
                                null,
                                "CREATE",
                                input));
        assertTrue(text(s.find(engineer, fee.id()).data(), "allocationId").isBlank());
        activate(Map.of("withdrawalMaximum", "500.00"));
        Item result =
                item(
                        business.mutate(
                                engineer,
                                UUID.randomUUID().toString(),
                                "withdrawals",
                                null,
                                "CREATE",
                                input));
        assertEquals("PENDING", result.status());
        assertNotNull(result.data().get("businessPolicy"));
        assertEquals(result.id(), text(s.find(engineer, fee.id()).data(), "allocationId"));
    }
}
