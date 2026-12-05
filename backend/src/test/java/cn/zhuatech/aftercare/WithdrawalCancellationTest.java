package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** 本人待审核提现撤销与资金占用回归。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:withdraw_cancel;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Withdrawal-Cancel-Test-329!"
        })
@Transactional
class WithdrawalCancellationTest {
    @Autowired Store s;
    @Autowired Business b;
    @Autowired Workbench workbench;
    @Autowired WorkflowView workflow;
    final User engineer = new User("cancel-engineer", "default", "ce", "申请人", "ENGINEER", "");
    final User finance = new User("cancel-finance", "default", "cf", "财务", "FINANCE", "");

    Item item(Object value) {
        return s.mapper.convertValue(value, Item.class);
    }

    Item create() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            Item order =
                    s.insert(engineer, "orders", "撤销提现测试工单", "CLOSED", engineer.id(), "", Map.of());
            Item fee =
                    s.insert(
                            engineer,
                            "fees",
                            "本人确认费用",
                            "CONFIRMED",
                            engineer.id(),
                            "",
                            Map.of(
                                    "orderId",
                                    order.id(),
                                    "payeeType",
                                    "PERSON",
                                    "amount",
                                    "100.00",
                                    "hours",
                                    "1.00",
                                    "distance",
                                    "0.00",
                                    "extra",
                                    "0.00"));
            ids.add(fee.id());
        }
        return item(
                b.mutate(
                        engineer,
                        UUID.randomUUID().toString(),
                        "withdrawals",
                        null,
                        "CREATE",
                        Map.of(
                                "title",
                                "待审核撤销测试",
                                "feeIds",
                                String.join(",", ids),
                                "payeeReference",
                                "offline-test-not-real-recipient")));
    }

    Item act(User user, Item x, String action) {
        return item(
                b.mutate(
                        user,
                        UUID.randomUUID().toString(),
                        "withdrawals",
                        x.id(),
                        action,
                        Map.of("version", x.version(), "reason", "本地撤销测试")));
    }

    List<Item> fees(Item x) {
        return ((List<?>) x.data().get("feeIds"))
                .stream().map(id -> s.find(engineer, id.toString())).toList();
    }

    @Test
    void sameTotalWithDifferentProofBlocksApprovalButAllowsSafeReturn() {
        Item application=create();
        Item fee=fees(application).getFirst();
        var data=new LinkedHashMap<>(fee.data());
        data.put("expenseLines",List.of(Map.of("description","不同凭证","attachments",List.of(Map.of("id","test-proof")))));
        s.save(finance,fee,"CONFIRMED",fee.owner(),data,"TEST_DETAIL");
        var flow=workflow.describe(finance,application);
        assertTrue(flow.get("blockers").toString().contains("非标明细或凭证"));
        assertTrue(((List<?>)flow.get("blockedActions")).contains("APPROVE"));
        assertThrows(ResponseStatusException.class,()->act(finance,application,"APPROVE"));
        assertEquals("REJECTED",act(finance,application,"REJECT").status());
        for(var f:fees(application))assertEquals("",text(f.data(),"allocationId"));
    }

    @Test
    void extraReverseAllocationCannotBeReleasedByApplicantOrFinance() {
        Item application=create();
        var extra=s.insert(finance,"fees","未列入申请的费用","CONFIRMED","another-owner","",Map.of(
                "allocationId",application.id(),"payeeType","PERSON","amount","100.00"));
        assertThrows(ResponseStatusException.class,()->act(engineer,application,"CANCEL"));
        assertThrows(ResponseStatusException.class,()->act(finance,application,"REJECT"));
        assertThrows(ResponseStatusException.class,()->act(finance,application,"APPROVE"));
        for(var f:fees(application))assertEquals(application.id(),text(f.data(),"allocationId"));
        assertEquals(application.id(),text(s.find(finance,extra.id()).data(),"allocationId"));
    }

    @Test
    void orderMustStillBeClosedAndBelongToPayeeOnApproval() {
        Item application=create();
        Item order=s.find(finance,text(fees(application).getFirst().data(),"orderId"));
        Item changed=s.save(finance,order,"IN_PROGRESS",order.owner(),order.data(),"TEST_ORDER");
        assertThrows(ResponseStatusException.class,()->act(finance,application,"APPROVE"));
        s.save(finance,changed,"CLOSED","another-owner",changed.data(),"TEST_OWNER");
        assertThrows(ResponseStatusException.class,()->act(finance,application,"APPROVE"));
        assertEquals("PENDING",s.find(finance,application.id()).status());
    }

    @Test
    void onlyApplicantSeesConfirmationTaskAndItDoesNotReturnPaymentEnvelope() {
        Item pending = create();
        var data = new LinkedHashMap<>(pending.data());
        data.put("paymentPayload", Map.of("appid", "synthetic-payment-envelope"));
        data.put("packageInfo", "synthetic-confirmation-package");
        var waiting = s.save(finance, pending, "WAIT_USER_CONFIRM", engineer.id(), data, "TEST_ONLY");
        var stranger = new User("other-engineer", "default", "other", "其他工程师", "ENGINEER", "");
        s.insert(finance, "withdrawals", "他人提现", "WAIT_USER_CONFIRM", stranger.id(), "", data);
        var tasks = workbench.tasks(engineer, "withdrawConfirm", 1);
        assertEquals(1L, tasks.get("total"));
        long persistedUpdate = s.find(engineer, waiting.id()).updatedAt();
        assertEquals(List.of(new Workbench.TaskItem(waiting.id(), "withdrawals", waiting.title(),
                "WAIT_USER_CONFIRM", persistedUpdate)), tasks.get("items"));
        var encoded = s.json(tasks);
        assertFalse(encoded.contains("synthetic"));
        assertFalse(encoded.contains("payeeReference"));
        assertFalse(encoded.contains("feeIds"));
        assertFalse(encoded.contains("他人提现"));
        assertThrows(ResponseStatusException.class, () -> workbench.tasks(finance, "withdrawConfirm", 1));
        assertTrue(workflow.describe(engineer, waiting).get("notices").toString().contains("登录本人账号"));

        var unknown = s.save(finance, waiting, "PAYMENT_UNKNOWN", engineer.id(), data, "TEST_ONLY");
        assertEquals(0L, workbench.tasks(engineer, "withdrawConfirm", 1).get("total"));
        assertTrue(workflow.describe(engineer, unknown).get("notices").toString().contains("不要重复申请"));
        var paid = s.save(finance, unknown, "PAID", engineer.id(), data, "TEST_ONLY");
        assertEquals(0L, workbench.tasks(engineer, "withdrawConfirm", 1).get("total"));
        assertEquals(List.of(), workflow.describe(engineer, paid).get("notices"));
    }

    @Test
    void cancellationReleasesAllFeesAndCanApplyAgain() {
        Item x = create();
        Item cancelled = act(engineer, x, "CANCEL");
        assertEquals("CANCELLED", cancelled.status());
        assertEquals("NOT_SENT", cancelled.data().get("paymentStatus"));
        for (Item fee : fees(x)) assertEquals("", text(fee.data(), "allocationId"));
        Item next =
                item(
                        b.mutate(
                                engineer,
                                UUID.randomUUID().toString(),
                                "withdrawals",
                                null,
                                "CREATE",
                                Map.of(
                                        "title",
                                        "重新申请",
                                        "feeIds",
                                        String.join(",", fees(x).stream().map(Item::id).toList()),
                                        "payeeReference",
                                        "offline-test-not-real-recipient")));
        assertEquals("PENDING", next.status());
        assertNotEquals(x.id(), next.id());
    }

    @Test
    void onlyOwnerBeforeApprovalCanCancel() {
        Item pending = create();
        assertThrows(ResponseStatusException.class, () -> act(finance, pending, "CANCEL"));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        act(
                                new User("other", "default", "o", "他人", "ENGINEER", ""),
                                pending,
                                "CANCEL"));
        Item approved = act(finance, pending, "APPROVE");
        assertThrows(ResponseStatusException.class, () -> act(engineer, approved, "CANCEL"));
        for (Item fee : fees(approved))
            assertEquals(approved.id(), text(fee.data(), "allocationId"));
    }

    @Test
    void abnormalPaymentOrFeeStateNeverReleasesMoney() {
        Item x = create();
        var data = new LinkedHashMap<>(x.data());
        data.put("paymentPayload", Map.of("out_bill_no", "unexpected"));
        Item suspicious = s.save(finance, x, "PENDING", x.owner(), data, "TEST_ONLY");
        assertThrows(ResponseStatusException.class, () -> act(engineer, suspicious, "CANCEL"));
        data.remove("paymentPayload");
        Item pending = s.save(finance, suspicious, "PENDING", x.owner(), data, "TEST_ONLY");
        List<Item> fees = fees(x);
        var changed = new LinkedHashMap<>(fees.get(1).data());
        changed.put("allocationId", "other-allocation");
        s.save(finance, fees.get(1), "CONFIRMED", engineer.id(), changed, "TEST_ONLY");
        assertThrows(ResponseStatusException.class, () -> act(engineer, pending, "CANCEL"));
        assertEquals(
                pending.id(), text(s.find(engineer, fees.getFirst().id()).data(), "allocationId"));
    }

    @Test
    void duplicateCancellationDoesNotReleaseLaterApplication() {
        Item x = create();
        String key = UUID.randomUUID().toString();
        var body = Map.<String, Object>of("version", x.version(), "reason", "幂等撤销测试");
        Item first = item(b.mutate(engineer, key, "withdrawals", x.id(), "CANCEL", body));
        Item next =
                item(
                        b.mutate(
                                engineer,
                                UUID.randomUUID().toString(),
                                "withdrawals",
                                null,
                                "CREATE",
                                Map.of(
                                        "title",
                                        "再次申请",
                                        "feeIds",
                                        String.join(",", fees(x).stream().map(Item::id).toList()),
                                        "payeeReference",
                                        "offline-test-not-real-recipient")));
        Item replay = item(b.mutate(engineer, key, "withdrawals", x.id(), "CANCEL", body));
        assertEquals(first.version(), replay.version());
        for (Item fee : fees(next)) assertEquals(next.id(), text(fee.data(), "allocationId"));
        assertThrows(ResponseStatusException.class, () -> act(engineer, first, "CANCEL"));
    }
}
