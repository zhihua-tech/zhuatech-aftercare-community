package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.*;

/** 跨单据事务及隔离回归。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:linked;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Test-Only-Long-Password-372!",
            "app.authenticity-secret=test-only-secret-123456789"
        })
class LinkedWorkflowTest {
    @Autowired Business b;
    @Autowired Store s;
    @Autowired WorkflowView view;
    @Autowired Workbench workbench;
    @Autowired BusinessDocument documents;

    User activeEngineer() {
        String id = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO"
                    + " ac_user(id,tenant,username,name,password_hash,role,supplier,status,profile)"
                    + " VALUES(?,?,?,?,?,'ENGINEER','SUP-A','ACTIVE','{}')",
                id,
                "default",
                id,
                "测试工程师",
                "test-not-login-hash");
        return new User(id, "default", id, "测试工程师", "ENGINEER", "SUP-A");
    }

    Map<String, Object> slot(int start, int end) {
        String day = LocalDate.now().plusDays(5).toString();
        return Map.of(
                "appointmentStart",
                day + "T" + start + ":00",
                "appointmentEnd",
                day + "T" + end + ":00",
                "appointmentContact",
                "测试联系人");
    }

    Item partFor(Item order) {
        Item stock =
                create(
                        "stock",
                        Map.of(
                                "title",
                                "调度备件",
                                "sku",
                                UUID.randomUUID().toString(),
                                "warehouse",
                                "测试仓",
                                "quantity",
                                5));
        return create(
                "parts",
                Map.of(
                        "title",
                        "调度申请",
                        "orderId",
                        order.id(),
                        "stockId",
                        stock.id(),
                        "quantity",
                        2,
                        "reason",
                        "维修"));
    }

    @Test
    void appointmentsPreventOverlapAndReleaseCancelledCapacity() {
        User owner = activeEngineer();
        Item first = action(admin, order(), "ASSIGN", Map.of("engineerId", owner.id()));
        first = action(admin, first, "SCHEDULE", slot(10, 12));
        Item second = action(admin, order(), "SCHEDULE", slot(11, 13));
        Item unassigned = second;
        assertThrows(
                ResponseStatusException.class,
                () -> action(admin, unassigned, "ASSIGN", Map.of("engineerId", owner.id())));
        assertEquals("NEW", s.find(admin, second.id()).status());
        second = action(admin, second, "SCHEDULE", slot(12, 14));
        second = action(admin, second, "ASSIGN", Map.of("engineerId", owner.id()));
        Item scheduled = second;
        assertThrows(
                ResponseStatusException.class,
                () -> action(admin, scheduled, "SCHEDULE", slot(11, 13)));
        assertEquals(
                slot(12, 14).get("appointmentStart"),
                s.find(admin, second.id()).data().get("appointmentStart"));
        action(admin, first, "CANCEL", Map.of());
        second = action(admin, second, "SCHEDULE", slot(10, 12));
        Item secured = second;
        assertThrows(
                ResponseStatusException.class,
                () -> action(owner, secured, "SCHEDULE", slot(14, 15)));
        assertThrows(
                ResponseStatusException.class,
                () -> action(admin, secured, "SCHEDULE", slot(14, 13)));
    }

    @Test
    void reassignmentTransfersUnshippedPartsAndCancelReleasesInventoryAndEntitlement() {
        User old = activeEngineer(), next = activeEngineer();
        Item order =
                action(
                        old,
                        action(admin, order(), "ASSIGN", Map.of("engineerId", old.id())),
                        "ACCEPT",
                        Map.of());
        Item part = action(admin, partFor(order), "APPROVE", Map.of());
        String stock = text(part.data(), "stockId"), contract = text(order.data(), "contractId");
        assertEquals(2, Business.integer(s.find(admin, stock).data(), "reserved", 0, 100));
        order = action(admin, order, "REASSIGN", Map.of("engineerId", next.id()));
        assertEquals("ASSIGNED", order.status());
        assertEquals(next.id(), s.find(next, part.id()).owner());
        String orderId = order.id();
        assertThrows(ResponseStatusException.class, () -> s.find(old, orderId));
        assertThrows(ResponseStatusException.class, () -> s.find(old, part.id()));
        Item assigned = order;
        assertThrows(
                ResponseStatusException.class,
                () -> action(admin, assigned, "ASSIGN", Map.of("engineerId", old.id())));
        order = action(admin, order, "CANCEL", Map.of());
        assertEquals("CANCELLED", order.status());
        assertEquals(0, Business.integer(s.find(admin, stock).data(), "reserved", 0, 100));
        assertEquals("REJECTED", s.find(admin, part.id()).status());
        assertEquals(0, s.referenceCount(admin, "orders", "contractId", contract, "CANCELLED"));
        assertTrue(
                (Boolean)
                        b.entitlement(admin, s.find(admin, text(order.data(), "assetId")), "")
                                .get("covered"));
    }

    @Test
    void shippedOrStartedWorkCannotBeReassignedOrCancelled() {
        User owner = activeEngineer(), next = activeEngineer();
        Item order =
                action(
                        owner,
                        action(admin, order(), "ASSIGN", Map.of("engineerId", owner.id())),
                        "ACCEPT",
                        Map.of());
        Item part = action(admin, partFor(order), "APPROVE", Map.of());
        action(admin, part, "SHIP", Map.of("quantity", 1, "tracking", "测试物流"));
        Item shipped = order;
        assertThrows(
                ResponseStatusException.class, () -> action(admin, shipped, "CANCEL", Map.of()));
        assertThrows(
                ResponseStatusException.class,
                () -> action(admin, shipped, "REASSIGN", Map.of("engineerId", next.id())));
        Item started = action(owner, order, "START", Map.of());
        assertThrows(
                ResponseStatusException.class, () -> action(admin, started, "CANCEL", Map.of()));
    }

    @Test
    void expiredAppointmentsAreScopedAndDisappearAtClose() {
        Item order = order();
        var data = new LinkedHashMap<>(order.data());
        String day = LocalDate.now().minusDays(1).toString();
        data.put("appointmentStart", day + "T10:00");
        data.put("appointmentEnd", day + "T12:00");
        order = s.save(admin, order, "ACCEPTED", engineer.id(), data, "TEST_PAST_APPOINTMENT");
        assertTrue(taskContains(engineer, "overdue", order.id()));
        User other = activeEngineer();
        assertFalse(taskContains(other, "overdue", order.id()));
        order = action(admin, ready(order), "CLOSE", Map.of());
        assertFalse(taskContains(engineer, "overdue", order.id()));
        assertEquals("售后服务报告", documents.generate(engineer, "orders", order.id()).get("title"));
        String id = order.id();
        assertThrows(ResponseStatusException.class, () -> documents.generate(other, "orders", id));
        Item open = order();
        assertThrows(
                ResponseStatusException.class,
                () -> documents.generate(admin, "orders", open.id()));
    }

    @Test
    @SuppressWarnings("unchecked")
    void voidAndReopenRequireReapprovalAndKeepOriginalBillSnapshot() {
        User supplier =
                new User("test-supplier", "default", "supplier", "服务商", "SUPPLIER", "SUP-A");
        Item closed = action(admin, ready(order()), "CLOSE", Map.of());
        Item fee =
                create(
                        "fees",
                        Map.of(
                                "title",
                                "服务商费用",
                                "orderId",
                                closed.id(),
                                "formulaId",
                                formula().id(),
                                "extra",
                                0,
                                "payeeType",
                                "SUPPLIER"));
        fee = action(supplier, action(finance, fee, "APPROVE", Map.of()), "CONFIRM", Map.of());
        Item bill = create("bills", Map.of("title", "月度账单", "feeIds", fee.id()));
        Item locked = s.find(admin, fee.id());
        assertThrows(
                ResponseStatusException.class, () -> action(admin, locked, "REOPEN", Map.of()));
        assertThrows(ResponseStatusException.class, () -> action(supplier, bill, "VOID", Map.of()));
        action(admin, bill, "VOID", Map.of());
        fee = action(finance, s.find(admin, fee.id()), "REOPEN", Map.of());
        fee = action(finance, fee, "EDIT_EXTRA", Map.of("extra", 25, "extraReason", "补充交通费"));
        Item draft = fee;
        assertThrows(
                ResponseStatusException.class, () -> action(finance, draft, "APPROVE", Map.of()));
        assertThrows(
                ResponseStatusException.class,
                () -> create("bills", Map.of("title", "未审核不能汇总", "feeIds", draft.id())));
        fee = action(supplier, action(admin, fee, "APPROVE", Map.of()), "CONFIRM", Map.of());
        var doc = documents.generate(supplier, "bills", bill.id());
        var rows = (List<Map<String, Object>>) doc.get("lines");
        assertEquals(
                "200.0",
                new java.math.BigDecimal(rows.getFirst().get("amount").toString())
                        .setScale(1)
                        .toString());
        assertEquals("VOID", doc.get("status"));
        Item replacement = create("bills", Map.of("title", "修订账单", "feeIds", fee.id()));
        assertEquals(
                0,
                Business.amount(replacement.data(), "amount")
                        .compareTo(new java.math.BigDecimal("225")));
        Item confirmed = action(supplier, replacement, "CONFIRM", Map.of());
        assertThrows(
                ResponseStatusException.class, () -> action(admin, confirmed, "VOID", Map.of()));
        User outsider =
                new User("other-supplier", "default", "other", "其他服务商", "SUPPLIER", "SUP-B");
        assertThrows(
                ResponseStatusException.class,
                () -> documents.generate(outsider, "bills", bill.id()));
    }

    @SuppressWarnings("unchecked")
    boolean taskContains(User user, String queue, String id) {
        return ((List<Workbench.TaskItem>) workbench.tasks(user, queue, 1).get("items"))
                .stream().anyMatch(i -> i.id().equals(id));
    }

    @Test
    void roleTasksMoveWithPartQuantitiesAndStayIsolated() {
        Item order = order();
        assertTrue(taskContains(admin, "dispatch", order.id()));
        order = s.save(admin, order, "ASSIGNED", engineer.id(), order.data(), "TEST_ASSIGN");
        assertFalse(taskContains(admin, "dispatch", order.id()));
        assertTrue(taskContains(engineer, "accept", order.id()));
        User outsider =
                new User("outside-task", "default", "outside", "另一工程师", "ENGINEER", "OTHER");
        assertFalse(taskContains(outsider, "accept", order.id()));
        order = action(engineer, order, "ACCEPT", Map.of());
        assertFalse(taskContains(engineer, "accept", order.id()));
        assertTrue(taskContains(engineer, "service", order.id()));
        var stock =
                create(
                        "stock",
                        Map.of(
                                "title",
                                "待办库存",
                                "sku",
                                UUID.randomUUID().toString(),
                                "warehouse",
                                "仓库",
                                "quantity",
                                3));
        var part =
                create(
                        "parts",
                        Map.of(
                                "title",
                                "待办申请",
                                "orderId",
                                order.id(),
                                "stockId",
                                stock.id(),
                                "quantity",
                                3,
                                "reason",
                                "测试"));
        assertTrue(taskContains(admin, "partsApprove", part.id()));
        part = action(admin, part, "APPROVE", Map.of());
        assertFalse(taskContains(admin, "partsApprove", part.id()));
        assertTrue(taskContains(admin, "ship", part.id()));
        part = action(admin, part, "SHIP", Map.of("quantity", 2, "tracking", "批次一"));
        assertTrue(taskContains(admin, "ship", part.id()));
        assertTrue(taskContains(engineer, "use", part.id()));
        part = action(engineer, part, "USE", Map.of("quantity", 1));
        part = action(engineer, part, "RETURN", Map.of("quantity", 1));
        assertFalse(taskContains(engineer, "use", part.id()));
        assertTrue(taskContains(admin, "inspect", part.id()));
        part = action(admin, part, "INSPECT", Map.of("accepted", 1, "rejected", 0));
        assertFalse(taskContains(admin, "inspect", part.id()));
        part = action(admin, part, "CANCEL_REMAINDER", Map.of());
        assertFalse(taskContains(admin, "ship", part.id()));
        assertThrows(
                ResponseStatusException.class, () -> workbench.tasks(engineer, "feeApprove", 1));
    }

    @Test
    void tasksExcludeSelfApprovalAndCountAllRecordsBeyondFiveThousand() {
        var draft =
                create(
                        "formulas",
                        Map.of(
                                "title",
                                "待复核规则",
                                "base",
                                80,
                                "hourRate",
                                50,
                                "kmRate",
                                2,
                                "description",
                                "独立审核"));
        assertFalse(taskContains(admin, "ruleApprove", draft.id()));
        assertTrue(taskContains(finance, "ruleApprove", draft.id()));
        User isolated =
                new User(
                        "aggregate-owner", "aggregate-tenant", "aggregate", "工程师", "ENGINEER", "S");
        List<Object[]> batch = new ArrayList<>();
        List<Object[]> sourceLinks=new ArrayList<>();
        for (int i = 0; i < 5001; i++) {
            sourceLinks.add(new Object[]{isolated.tenant(),"agg-fee-"+i,"orderId","agg-order-"+i});
            batch.add(
                    new Object[] {
                        "agg-order-" + i,
                        isolated.tenant(),
                        "orders",
                        "统计测试",
                        "CLOSED",
                        isolated.id(),
                        "S",
                        0,
                        1,
                        1,
                        "{}"
                    });
            batch.add(
                    new Object[] {
                        "agg-fee-" + i,
                        isolated.tenant(),
                        "fees",
                        "金额统计测试",
                        "CONFIRMED",
                        isolated.id(),
                        "",
                        0,
                        1,
                        1,
                        "{}"
                    });
        }
        s.db.batchUpdate("INSERT INTO ac_record VALUES (?,?,?,?,?,?,?,?,?,?,?)", batch);
        s.db.batchUpdate("INSERT INTO ac_reference (tenant,source_id,field_name,target_value) VALUES (?,?,?,?)",sourceLinks);
        s.db.update("INSERT INTO ac_projection SELECT tenant,id,NULL,'','','',0,0,0 FROM ac_record WHERE tenant=? AND kind='orders'",isolated.tenant());
        s.db.update(
                "INSERT INTO ac_projection SELECT tenant,id,0.01,'','PERSON','',0,0,0 FROM"
                        + " ac_record WHERE tenant=? AND kind='fees'",
                isolated.tenant());
        var result = workbench.reports(isolated);
        assertEquals(5001L, ((Number) result.get("orders")).longValue());
        assertEquals(
                0,
                new java.math.BigDecimal("50.01")
                        .compareTo((java.math.BigDecimal) result.get("confirmedAmount")));
        assertEquals(
                5001L,
                ((Number) workbench.tasks(isolated, "withdrawCreate", 251).get("total"))
                        .longValue());
        assertEquals(
                1,
                ((List<?>) workbench.tasks(isolated, "withdrawCreate", 251).get("items")).size());
    }

    User admin = new User("test-admin", "default", "test-admin", "管理员", "ADMIN", "");
    User finance = new User("test-finance", "default", "test-finance", "财务", "FINANCE", "");
    User engineer =
            new User("test-engineer", "default", "test-engineer", "工程师", "ENGINEER", "SUP-A");

    Item create(String kind, Map<String, Object> data) {
        return (Item) b.mutate(admin, UUID.randomUUID().toString(), kind, null, "CREATE", data);
    }

    Item action(User user, Item record, String action, Map<String, Object> body) {
        var values = new LinkedHashMap<>(body);
        values.put("version", record.version());
        values.put("reason", "关联流程测试");
        return (Item)
                b.mutate(
                        user,
                        UUID.randomUUID().toString(),
                        record.kind(),
                        record.id(),
                        action,
                        values);
    }

    Item order() {
        var project = create("projects", Map.of("title", "项目", "customer", "客户", "contact", "联系人"));
        var contract =
                create(
                        "contracts",
                        Map.of(
                                "title",
                                "合同",
                                "projectId",
                                project.id(),
                                "startDate",
                                LocalDate.now().minusDays(1).toString(),
                                "endDate",
                                LocalDate.now().plusDays(10).toString(),
                                "maxServices",
                                20,
                                "serviceScope",
                                "维修"));
        var asset =
                create(
                        "assets",
                        Map.of(
                                "title",
                                "设备",
                                "contractId",
                                contract.id(),
                                "serial",
                                UUID.randomUUID().toString(),
                                "category",
                                "PRODUCT",
                                "selfSold",
                                true,
                                "manufacturer",
                                "厂商"));
        return create(
                "orders",
                Map.of(
                        "title",
                        "维修",
                        "assetId",
                        asset.id(),
                        "problem",
                        "故障",
                        "address",
                        "地址",
                        "contact",
                        "联系人",
                        "priority",
                        "NORMAL",
                        "supplier",
                        "SUP-A"));
    }

    Item formula() {
        var rule =
                create(
                        "formulas",
                        Map.of(
                                "title",
                                "规则",
                                "base",
                                80,
                                "hourRate",
                                50,
                                "kmRate",
                                2,
                                "description",
                                "按工时里程结费"));
        return action(finance, rule, "ACTIVATE", Map.of());
    }

    Item ready(Item order) {
        var data = new LinkedHashMap<>(order.data());
        data.put("report", "维修完成");
        data.put("hours", 2);
        data.put("distance", 10);
        data.put("submittedBy", engineer.id());
        return s.save(admin, order, "PENDING_REVIEW", engineer.id(), data, "TEST_READY");
    }

    @Test
    void closingCreatesOneDraftAndLinksPaymentWithoutDataLeak() {
        var rule = formula();
        var order = order();
        order =
                action(
                        finance,
                        order,
                        "SET_SETTLEMENT",
                        Map.of("formulaId", rule.id(), "payeeType", "PERSON"));
        order = ready(order);
        String key = UUID.randomUUID().toString();
        var closeBody = Map.<String, Object>of("version", order.version(), "reason", "独立复核通过");
        Item closed = (Item) b.mutate(admin, key, "orders", order.id(), "CLOSE", closeBody);
        b.mutate(admin, key, "orders", order.id(), "CLOSE", closeBody);
        var fees = s.referencing(admin, "fees", "orderId", closed.id());
        assertEquals(1, fees.size());
        Item fee = fees.getFirst();
        assertEquals("DRAFT", fee.status());
        assertEquals(
                0,
                new java.math.BigDecimal("200.00")
                        .compareTo(new java.math.BigDecimal(fee.data().get("amount").toString())));
        assertThrows(ResponseStatusException.class, () -> action(admin, fee, "APPROVE", Map.of()));
        var adjusted =
                action(finance, fee, "EDIT_EXTRA", Map.of("extra", 20, "extraReason", "按单交通补贴"));
        assertEquals(
                0,
                new java.math.BigDecimal("220.00")
                        .compareTo(
                                new java.math.BigDecimal(
                                        adjusted.data().get("amount").toString())));
        assertThrows(
                ResponseStatusException.class,
                () -> action(finance, adjusted, "APPROVE", Map.of()));
        var approved = action(admin, adjusted, "APPROVE", Map.of());
        assertThrows(
                ResponseStatusException.class,
                () ->
                        action(
                                admin,
                                approved,
                                "EDIT_EXTRA",
                                Map.of("extra", 1, "extraReason", "审核后不可改")));
        var confirmed = action(engineer, approved, "CONFIRM", Map.of());
        Item withdrawal =
                (Item)
                        b.mutate(
                                engineer,
                                UUID.randomUUID().toString(),
                                "withdrawals",
                                null,
                                "CREATE",
                                Map.of(
                                        "title",
                                        "提现",
                                        "feeIds",
                                        confirmed.id(),
                                        "payeeReference",
                                        "test-openid-reference"));
        String own = s.json(view.describe(engineer, s.find(engineer, closed.id())));
        assertTrue(own.contains(fee.id()));
        assertTrue(own.contains(withdrawal.id()));
        User supplier =
                new User("test-supplier", "default", "supplier", "服务商", "SUPPLIER", "SUP-A");
        String visible = s.json(view.describe(supplier, s.find(supplier, closed.id())));
        assertFalse(visible.contains(fee.id()));
        assertFalse(visible.contains(withdrawal.id()));
        User outsider = new User("outsider", "default", "other", "他人工程师", "ENGINEER", "SUP-B");
        assertThrows(ResponseStatusException.class, () -> s.find(outsider, closed.id()));
        assertEquals("CLOSED", closed.status());
    }

    @Test
    void unavailableRuleRollsBackCloseAndCanBeReplaced() {
        var rule = formula();
        var order = order();
        order =
                action(
                        admin,
                        order,
                        "SET_SETTLEMENT",
                        Map.of("formulaId", rule.id(), "payeeType", "SUPPLIER"));
        Item ready = ready(order);
        action(finance, rule, "DISABLE", Map.of());
        assertThrows(ResponseStatusException.class, () -> action(admin, ready, "CLOSE", Map.of()));
        assertEquals("PENDING_REVIEW", s.find(admin, ready.id()).status());
        assertEquals(ready.version(), s.find(admin, ready.id()).version());
        assertEquals(0, s.referenceCount(admin, "fees", "orderId", ready.id(), ""));
        var replacement = formula();
        var updated =
                action(
                        admin,
                        s.find(admin, ready.id()),
                        "SET_SETTLEMENT",
                        Map.of("formulaId", replacement.id(), "payeeType", "SUPPLIER"));
        assertEquals("CLOSED", action(admin, updated, "CLOSE", Map.of()).status());
    }

    @Test
    void returnedPartsMustPassWarehouseInspectionBeforeReportAndAutomaticFee() {
        var configured = action(admin, order(), "SET_SETTLEMENT", Map.of("formulaId", formula().id(), "payeeType", "PERSON"));
        var order = s.save(admin, configured, "IN_PROGRESS", engineer.id(), configured.data(), "TEST_ASSIGN");
        var part = action(admin, partFor(order), "APPROVE", Map.of());
        part = action(admin, part, "SHIP", Map.of("quantity", 2, "tracking", "QA-001"));
        part = action(engineer, part, "USE", Map.of("quantity", 1));
        part = action(engineer, part, "RETURN", Map.of("quantity", 1));
        var report = Map.<String,Object>of("report","更换完成","hours",1,"distance",0);
        var rejected = assertThrows(IllegalStateException.class, () -> action(engineer, order, "SUBMIT", report));
        assertTrue(rejected.getMessage().contains("仓库待质检 1 单"));
        var flow = view.describe(engineer, order);
        assertTrue(((List<?>) flow.get("blockers")).contains(rejected.getMessage()));
        assertEquals(List.of(Map.of("id", part.id(), "title", part.title())), flow.get("unsettledPartLinks"));
        assertEquals(List.of(), view.describe(finance, order).get("unsettledPartLinks"));
        assertEquals("IN_PROGRESS", s.find(admin, order.id()).status());
        assertEquals(0, s.referenceCount(admin, "fees", "orderId", order.id(), ""));
        var complete = action(admin, part, "INSPECT", Map.of("accepted", 1, "rejected", 0));
        assertEquals("COMPLETE", complete.status());
        assertEquals(List.of(), view.describe(engineer, order).get("unsettledPartLinks"));
        var reviewed = action(engineer, order, "SUBMIT", report);
        var closed = action(admin, reviewed, "CLOSE", Map.of());
        assertEquals("CLOSED", closed.status());
        assertEquals(1, s.referenceCount(admin, "fees", "orderId", closed.id(), ""));
    }

    @Test
    void legacyPartZerosAreReadableButTerminalLabelDoesNotOverrideUnreturnedStock() {
        var order = order();
        var assigned = s.save(admin, order, "ACCEPTED", engineer.id(), order.data(), "TEST_ASSIGN");
        var original = partFor(assigned);
        var data = new LinkedHashMap<>(original.data());
        for (var field : List.of("shipped", "used", "returned", "restocked", "writtenOff")) data.remove(field);
        var old = s.save(admin, original, "REQUESTED", engineer.id(), data, "TEST_LEGACY");
        var summary = (Map<?,?>) view.describe(admin, assigned).get("summary");
        assertEquals(0L, summary.get("已使用备件数量"));
        assertEquals(1, summary.get("未结清备件数"));
        var other = activeEngineer();
        var reassigned = action(admin, assigned, "REASSIGN", Map.of("engineerId", other.id()));
        assertEquals(other.id(), s.find(admin, old.id()).owner());
        data.put("shipped", 1);
        var inconsistent = s.save(admin, s.find(admin, old.id()), "COMPLETE", other.id(), data, "TEST_INCONSISTENT");
        var ready = ready(reassigned);
        assertTrue(((List<?>)view.describe(admin, inconsistent).get("blockedActions")).contains("USE"));
        assertEquals("待核对", ((Map<?,?>)view.describe(admin, ready).get("summary")).get("已使用备件数量"));
        assertTrue(assertThrows(IllegalStateException.class, () -> action(admin, ready, "CLOSE", Map.of())).getMessage().contains("须核对原始备件单"));
        assertEquals("PENDING_REVIEW", s.find(admin, ready.id()).status());
        assertEquals(0, s.referenceCount(admin, "fees", "orderId", ready.id(), ""));
        var closedLegacy = s.save(admin, ready, "CLOSED", ready.owner(), ready.data(), "TEST_HISTORICAL_CLOSE");
        var closedView = view.describe(finance, closedLegacy);
        assertEquals(List.of(), closedView.get("next"));
        var rule = formula();
        var blocked = assertThrows(IllegalStateException.class, () -> create("fees", Map.of(
                "title", "补建费用", "orderId", closedLegacy.id(), "formulaId", rule.id(), "payeeType", "PERSON", "extra", 0)));
        assertTrue(((List<?>)closedView.get("blockers")).contains(blocked.getMessage()));
        assertEquals(0, s.referenceCount(admin, "fees", "orderId", ready.id(), ""));
    }

    @Test
    void outstandingPartsBlockCloseAndExposeActionableReason() {
        var order = order();
        order = s.save(admin, order, "IN_PROGRESS", engineer.id(), order.data(), "TEST_ASSIGN");
        var stock =
                create(
                        "stock",
                        Map.of(
                                "title",
                                "备件",
                                "sku",
                                UUID.randomUUID().toString(),
                                "warehouse",
                                "仓库",
                                "quantity",
                                2));
        var part =
                create(
                        "parts",
                        Map.of(
                                "title",
                                "申请",
                                "orderId",
                                order.id(),
                                "stockId",
                                stock.id(),
                                "quantity",
                                1,
                                "reason",
                                "维修更换"));
        Item ready = ready(order);
        var flow = view.describe(engineer, s.find(engineer, ready.id()));
        assertFalse(((List<?>) flow.get("blockers")).isEmpty());
        assertThrows(IllegalStateException.class, () -> action(admin, ready, "CLOSE", Map.of()));
        action(admin, part, "REJECT", Map.of());
        assertEquals(
                "CLOSED", action(admin, s.find(admin, ready.id()), "CLOSE", Map.of()).status());
    }
}
