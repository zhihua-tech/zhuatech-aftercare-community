package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** 不同事务并发，覆盖最后库存、权益与费用占用。知华科技 https://www.zhuatech.cn/ */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:concurrent_business;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Concurrent-Test-Password-382!"
        })
class ConcurrentBusinessTest {
    @Autowired Store s;
    @Autowired Business b;
    @Autowired Accounts accounts;
    @Autowired PlatformTransactionManager tm;
    final User admin = new User("concurrent-admin", "default", "a", "测试管理员", "ADMIN", "");

    @Test
    void concurrentAdministratorDisablingCannotLockOutWholeEnterprise() throws Exception {
        String tenant = UUID.randomUUID().toString(),
                one = UUID.randomUUID().toString(),
                two = UUID.randomUUID().toString();
        for (String id : List.of(one, two))
            s.db.update(
                    "INSERT INTO"
                        + " ac_user(id,tenant,username,name,password_hash,role,supplier,status,profile)"
                        + " VALUES(?,?,?,?,?,?,?,?,?)",
                    id,
                    tenant,
                    id,
                    "并发管理员",
                    "unused",
                    "ADMIN",
                    "",
                    "ACTIVE",
                    "{}");
        User a = new User(one, tenant, one, "管理员一", "ADMIN", ""),
                c = new User(two, tenant, two, "管理员二", "ADMIN", "");
        var input =
                Map.<String, Object>of("version", 0, "status", "DISABLED", "reason", "并发停用边界测试");
        var result =
                race(
                        () -> {
                            accounts.change(a, two, input);
                            return true;
                        },
                        () -> {
                            accounts.change(c, one, input);
                            return true;
                        });
        assertEquals(1, result.stream().filter(Boolean::booleanValue).count());
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_user WHERE tenant=? AND role='ADMIN' AND"
                            + " status='ACTIVE'",
                        Integer.class,
                        tenant));
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE tenant=? AND"
                            + " action='ACCOUNT_DISABLED'",
                        Integer.class,
                        tenant));
    }

    @Test
    void withdrawalApprovalAndOwnerCancellationCannotBothSucceed() throws Exception {
        User engineer = new User("race-withdraw-owner", "default", "rwo", "并发申请人", "ENGINEER", "");
        Item fee =
                new TransactionTemplate(tm)
                        .execute(
                                t -> {
                                    s.lock();
                                    Item order =
                                            s.insert(
                                                    admin,
                                                    "orders",
                                                    "提现竞争测试工单",
                                                    "CLOSED",
                                                    engineer.id(),
                                                    "",
                                                    Map.of());
                                    return s.insert(
                                            admin,
                                            "fees",
                                            "提现竞争费用",
                                            "CONFIRMED",
                                            engineer.id(),
                                            "",
                                            Map.of(
                                                    "orderId",
                                                    order.id(),
                                                    "payeeType",
                                                    "PERSON",
                                                    "amount",
                                                    "20.00",
                                                    "hours",
                                                    "1.00",
                                                    "distance",
                                                    "0.00",
                                                    "extra",
                                                    "0.00"));
                                });
        Item withdrawal =
                item(
                        b.mutate(
                                engineer,
                                UUID.randomUUID().toString(),
                                "withdrawals",
                                null,
                                "CREATE",
                                Map.of(
                                        "title",
                                        "审批撤销竞争",
                                        "feeIds",
                                        fee.id(),
                                        "payeeReference",
                                        "offline-only")));
        var body = Map.<String, Object>of("version", withdrawal.version(), "reason", "并发审批与撤销测试");
        var result =
                race(
                        () ->
                                b.mutate(
                                        admin,
                                        UUID.randomUUID().toString(),
                                        "withdrawals",
                                        withdrawal.id(),
                                        "APPROVE",
                                        body),
                        () ->
                                b.mutate(
                                        engineer,
                                        UUID.randomUUID().toString(),
                                        "withdrawals",
                                        withdrawal.id(),
                                        "CANCEL",
                                        body));
        assertEquals(1, result.stream().filter(Boolean::booleanValue).count());
        Item current = s.find(admin, withdrawal.id()), updatedFee = s.find(admin, fee.id());
        assertTrue(Set.of("CANCELLED", "APPROVED_NOT_CONFIGURED").contains(current.status()));
        assertEquals(
                current.status().equals("CANCELLED") ? "" : withdrawal.id(),
                text(updatedFee.data(), "allocationId"));
    }

    Item item(Object v) {
        return s.mapper.convertValue(v, Item.class);
    }

    Item create(String kind, Map<String, Object> data) {
        return item(b.mutate(admin, UUID.randomUUID().toString(), kind, null, "CREATE", data));
    }

    Object act(Item x, String action, Map<String, Object> values) {
        var data = new LinkedHashMap<>(values);
        data.put("version", x.version());
        data.put("reason", "并发回归");
        return b.mutate(admin, UUID.randomUUID().toString(), x.kind(), x.id(), action, data);
    }

    List<Boolean> race(Supplier<Object> one, Supplier<Object> two) throws Exception {
        var gate = new CountDownLatch(1);
        var ready = new CountDownLatch(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            List<Future<Boolean>> results = new ArrayList<>();
            for (var task : List.of(one, two))
                results.add(
                        pool.submit(
                                () -> {
                                    ready.countDown();
                                    if (!gate.await(10, TimeUnit.SECONDS))
                                        throw new IllegalStateException("测试同步超时");
                                    try {
                                        task.get();
                                        return true;
                                    } catch (ResponseStatusException e) {
                                        assertTrue(
                                                Set.of(400, 409)
                                                        .contains(e.getStatusCode().value()),
                                                e.toString());
                                        return false;
                                    }
                                }));
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            gate.countDown();
            return List.of(
                    results.get(0).get(20, TimeUnit.SECONDS),
                    results.get(1).get(20, TimeUnit.SECONDS));
        }
    }

    @Test
    void competingReservationsCannotOversellLastStock() throws Exception {
        Item stock =
                create(
                        "stock",
                        Map.of(
                                "title",
                                "并发库存",
                                "sku",
                                UUID.randomUUID().toString(),
                                "warehouse",
                                "测试仓",
                                "quantity",
                                10));
        var parts =
                new TransactionTemplate(tm)
                        .execute(
                                t -> {
                                    s.lock();
                                    Item order =
                                            s.insert(
                                                    admin,
                                                    "orders",
                                                    "工单",
                                                    "ACCEPTED",
                                                    "engineer",
                                                    "SUP-C",
                                                    Map.of());
                                    var input =
                                            Map.<String, Object>of(
                                                    "orderId",
                                                    order.id(),
                                                    "stockId",
                                                    stock.id(),
                                                    "sku",
                                                    text(stock.data(), "sku"),
                                                    "requested",
                                                    7,
                                                    "shipped",
                                                    0,
                                                    "used",
                                                    0,
                                                    "returned",
                                                    0,
                                                    "restocked",
                                                    0,
                                                    "writtenOff",
                                                    0);
                                    return List.of(
                                            s.insert(
                                                    admin,
                                                    "parts",
                                                    "备件一",
                                                    "REQUESTED",
                                                    "engineer",
                                                    "SUP-C",
                                                    input),
                                            s.insert(
                                                    admin,
                                                    "parts",
                                                    "备件二",
                                                    "REQUESTED",
                                                    "engineer",
                                                    "SUP-C",
                                                    input));
                                });
        var results =
                race(
                        () -> act(parts.get(0), "APPROVE", Map.of()),
                        () -> act(parts.get(1), "APPROVE", Map.of()));
        assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
        Item current = s.find(admin, stock.id());
        assertEquals(10L, Business.integer(current.data(), "available", 0, 100));
        assertEquals(7L, Business.integer(current.data(), "reserved", 0, 100));
        assertEquals(
                1,
                parts.stream()
                        .filter(p -> s.find(admin, p.id()).status().equals("APPROVED"))
                        .count());
    }

    @Test
    void finalServiceEntitlementCannotBeConsumedByTwoOrders() throws Exception {
        Item p = create("projects", Map.of("title", "并发项目", "customer", "测试客户", "contact", "联系人"));
        String today = LocalDate.now(SettlementReports.ZONE).toString();
        Item c =
                create(
                        "contracts",
                        Map.of(
                                "title",
                                "一次权益",
                                "projectId",
                                p.id(),
                                "startDate",
                                today,
                                "endDate",
                                today,
                                "maxServices",
                                1,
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
                                "manufacturer",
                                "测试",
                                "selfSold",
                                true));
        var input =
                Map.<String, Object>of(
                        "title",
                        "争用最后权益",
                        "assetId",
                        a.id(),
                        "problem",
                        "故障",
                        "address",
                        "地址",
                        "contact",
                        "联系人",
                        "priority",
                        "NORMAL",
                        "supplier",
                        "SUP-C");
        var results = race(() -> create("orders", input), () -> create("orders", input));
        assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
        assertEquals(1L, s.referenceCount(admin, "orders", "contractId", c.id(), "CANCELLED"));
    }

    @Test
    void twoBillsCannotAllocateSameConfirmedFee() throws Exception {
        Item fee =
                new TransactionTemplate(tm)
                        .execute(
                                t -> {
                                    s.lock();
                                    Item order =
                                            s.insert(
                                                    admin,
                                                    "orders",
                                                    "已关单",
                                                    "CLOSED",
                                                    "engineer",
                                                    "SUP-C",
                                                    Map.of());
                                    return s.insert(
                                            admin,
                                            "fees",
                                            "待归集费用",
                                            "CONFIRMED",
                                            "engineer",
                                            "SUP-C",
                                            Map.of(
                                                    "orderId",
                                                    order.id(),
                                                    "amount",
                                                    "100.00",
                                                    "hours",
                                                    "1.00",
                                                    "distance",
                                                    "0.00",
                                                    "extra",
                                                    "0.00",
                                                    "payeeType",
                                                    "SUPPLIER"));
                                });
        var input = Map.<String, Object>of("title", "并发账单", "feeIds", fee.id());
        var results = race(() -> create("bills", input), () -> create("bills", input));
        assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
        assertEquals(1L, s.referenceCount(admin, "bills", "feeIds", fee.id(), "VOID"));
        assertFalse(text(s.find(admin, fee.id()).data(), "allocationId").isBlank());
    }

    @Test
    void concurrentReceiptsWithOldVersionDoNotDoubleIncreaseInventory() throws Exception {
        Item stock =
                create(
                        "stock",
                        Map.of(
                                "title",
                                "版本冲突库存",
                                "sku",
                                UUID.randomUUID().toString(),
                                "warehouse",
                                "测试仓",
                                "quantity",
                                10));
        var results =
                race(
                        () -> act(stock, "RECEIVE", Map.of("quantity", 5)),
                        () -> act(stock, "RECEIVE", Map.of("quantity", 5)));
        assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
        assertEquals(15L, Business.integer(s.find(admin, stock.id()).data(), "available", 0, 100));
    }
}
