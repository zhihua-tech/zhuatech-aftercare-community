package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** 工单交接业务、权限和库存守恒回归。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:handover;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Handover-Test-284!"
        })
@Transactional
class OrderHandoversTest {
    @Autowired Store s;
    @Autowired Business business;
    @Autowired Accounts accounts;
    @Autowired OrderHandovers handovers;
    @Autowired Workbench workbench;
    @Autowired WorkflowView workflow;
    final User admin = new User("handover-admin", "default", "admin", "测试调度", "ADMIN", "");

    record Setup(User from, User to, Item order, Item stock, Item part) {}

    User engineer(String supplier) {
        String id =
                accounts.create(
                                admin,
                                Map.of(
                                        "username",
                                        "h"
                                                + UUID.randomUUID()
                                                        .toString()
                                                        .replace("-", "")
                                                        .substring(0, 16),
                                        "password",
                                        "Handover-Engineer-284!",
                                        "name",
                                        "交接工程师",
                                        "role",
                                        "ENGINEER",
                                        "supplier",
                                        supplier),
                                false)
                        .get("id")
                        .toString();
        return new User(id, admin.tenant(), id, "交接工程师", "ENGINEER", supplier);
    }

    Setup setup() {
        User from = engineer("HS1"), to = engineer("HS1");
        Item order =
                s.insert(
                        admin,
                        "orders",
                        "交接测试工单",
                        "IN_PROGRESS",
                        from.id(),
                        "HS1",
                        Map.of("problem", "测试故障"));
        Item stock =
                s.insert(
                        admin,
                        "stock",
                        "测试库存",
                        "ACTIVE",
                        "",
                        "",
                        Map.of("available", 7, "reserved", 2, "sku", "HANDOVER-SKU"));
        Item part =
                s.insert(
                        admin,
                        "parts",
                        "交接备件",
                        "SHIPPED",
                        from.id(),
                        "HS1",
                        Map.of(
                                "orderId",
                                order.id(),
                                "stockId",
                                stock.id(),
                                "sku",
                                "HANDOVER-SKU",
                                "requested",
                                5,
                                "shipped",
                                3,
                                "used",
                                1,
                                "returned",
                                1,
                                "restocked",
                                0,
                                "writtenOff",
                                0));
        return new Setup(from, to, order, stock, part);
    }

    Item item(Object value) {
        return s.mapper.convertValue(value, Item.class);
    }

    Item request(Setup v) {
        return item(
                handovers.mutate(
                        admin,
                        UUID.randomUUID().toString(),
                        null,
                        "CREATE",
                        Map.of(
                                "orderId",
                                v.order.id(),
                                "version",
                                s.find(admin, v.order.id()).version(),
                                "engineerId",
                                v.to.id(),
                                "reason",
                                "调度交接",
                                "progress",
                                "已排查电源，余下一件实物和两件待发申请一并交接")));
    }

    Item act(User u, Item x, String action) {
        return item(
                handovers.mutate(
                        u,
                        UUID.randomUUID().toString(),
                        x.id(),
                        action,
                        Map.of("version", x.version(), "reason", "逐项核对无误", "acknowledged", true)));
    }

    @Test
    void inconsistentReturnLotsBlockNewHandoverWithoutReservingTheOrder() {
        var v=setup();
        s.db.update("INSERT INTO ac_part_return_lot(tenant,part_id,lot_id,received,accepted,rejected) VALUES (?,?,?,2,0,0)",
                admin.tenant(),v.part.id(),"unmatched");
        assertTrue(((List<?>)workflow.describe(admin,v.order).get("blockedActions")).contains("CREATE_HANDOVER"));
        assertThrows(ResponseStatusException.class,()->request(v));
        assertTrue(text(s.find(admin,v.order.id()).data(),"pendingHandoverId").isEmpty());
    }

    @Test
    void warehouseCustodyIsNotTransferredAndDisputeRemainsAvailableOnLedgerMismatch() {
        var v=setup();
        var h=request(v);
        var line=(Map<?,?>)((List<?>)h.data().get("parts")).getFirst();
        assertEquals(1,((Number)line.get("handoverQuantity")).intValue());
        assertEquals(1,((Number)line.get("pendingInspection")).intValue());
        var released=act(v.from,h,"RELEASE");
        s.db.update("INSERT INTO ac_part_return_lot(tenant,part_id,lot_id,received,accepted,rejected) VALUES (?,?,?,1,0,0)",
                admin.tenant(),v.part.id(),"unmatched");
        assertFalse(handovers.detail(v.to,h.id()).get("partsBlocker").toString().isBlank());
        assertThrows(ResponseStatusException.class,()->act(v.to,released,"ACCEPT"));
        assertEquals(v.from.id(),s.find(admin,v.part.id()).owner());
        var dispute=act(v.to,released,"DISPUTE");
        assertEquals("CANCELLED",act(v.from,dispute,"RECALL").status());
        assertEquals(v.stock.data(),s.find(admin,v.stock.id()).data());
    }

    @Test
    void wrongServiceCompanyCannotBeMovedWithOtherwiseValidPart() {
        var v=setup();
        s.db.update("UPDATE ac_record SET supplier=? WHERE id=?","HS2",v.part.id());
        assertTrue(((List<?>)workflow.describe(admin,v.order).get("blockedActions")).contains("CREATE_HANDOVER"));
        assertThrows(ResponseStatusException.class,()->request(v));
    }

    @Test
    void disabledReceiverCannotStrandPhysicalTransferAndDispatchTracksActualHandler() {
        var v=setup();
        var h=request(v);
        var dispatch=new User("dispatch",admin.tenant(),"d","调度","DISPATCHER","");
        assertEquals(1L,EngineerContinuity.impact(s,admin.tenant(),v.to.id()).get("openHandovers"));
        accounts.change(admin,v.to.id(),Map.of("status","DISABLED","version",0,"reason","临时停用"));
        assertEquals(true,handovers.detail(v.from,h.id()).get("releaseBlocked"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->act(v.from,h,"RELEASE"));
        assertEquals("REQUESTED",s.find(admin,h.id()).status());
        assertTask(dispatch,"disabledEngineerTransfers",h,true);
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                ()->workbench.tasks(v.from,"disabledEngineerTransfers",1));
        accounts.change(admin,v.to.id(),Map.of("status","ACTIVE","version",1,"reason","恢复"));
        var released=act(v.from,h,"RELEASE");
        accounts.change(admin,v.from.id(),Map.of("status","DISABLED","version",0,"reason","移交后停用"));
        assertTask(dispatch,"disabledEngineerTransfers",h,false); // 下一步是仍有效的接收人
        assertTask(dispatch,"disabledEngineerOrders",v.order,false); // 不把冻结工单当成待改派
        act(v.to,released,"ACCEPT");
        assertEquals(v.to.id(),s.find(admin,v.order.id()).owner());
        assertEquals(v.to.id(),s.find(admin,v.part.id()).owner());
        assertEquals(0L,EngineerContinuity.impact(s,admin.tenant(),v.from.id()).get("fieldOrders"));
        accounts.change(admin,v.to.id(),Map.of("status","DISABLED","version",2,"reason","停用"));
        assertTask(dispatch,"disabledEngineerOrders",v.order,true);
        assertEquals(0L,EngineerContinuity.impact(s,"unrelated",v.to.id()).get("fieldOrders"));
    }

    @Test
    void completeTransfersPermissionAndObligationsWithoutInventoryMovement() {
        var v = setup();
        var h = request(v);
        assertEquals("REQUESTED", h.status());
        assertEquals(1L, workbench.tasks(v.from, "handoverRelease", 1).get("total"));
        assertThrows(ResponseStatusException.class, () -> s.find(v.to, v.order.id()));
        assertEquals(
                v.order.id(),
                ((Item) handovers.detail(v.to, h.id()).get("item")).data().get("orderId"));
        var released = act(v.from, h, "RELEASE");
        assertEquals(1L, workbench.tasks(v.to, "handoverReceive", 1).get("total"));
        var done = act(v.to, released, "ACCEPT");
        assertEquals("COMPLETE", done.status());
        assertEquals(v.to.id(), s.find(v.to, v.order.id()).owner());
        assertEquals("IN_PROGRESS", s.find(v.to, v.order.id()).status());
        assertTrue(text(s.find(admin, v.order.id()).data(), "pendingHandoverId").isBlank());
        assertEquals(v.to.id(), s.find(v.to, v.part.id()).owner());
        assertEquals(v.part.data(), s.find(admin, v.part.id()).data());
        assertEquals(v.stock.data(), s.find(admin, v.stock.id()).data());
        assertThrows(ResponseStatusException.class, () -> s.find(v.from, v.order.id()));
        assertThrows(ResponseStatusException.class, () -> s.find(v.from, v.part.id()));
        assertEquals(0L, workbench.tasks(v.to, "handoverReceive", 1).get("total"));
        assertEquals(
                1,
                ((Number)
                                ((Map<?, ?>) ((List<?>) h.data().get("parts")).getFirst())
                                        .get("handoverQuantity"))
                        .intValue());
    }

    @Test
    void frozenWorkLeavesOperationalQueuesAndFollowsActualOwnerAfterHandover() {
        var v=setup();
        var warehouse=new User("warehouse-h",admin.tenant(),"warehouse","仓库","WAREHOUSE","");
        var requested=s.insert(admin,"parts","待审批申请","REQUESTED",v.from.id(),"HS1",
                Map.of("orderId",v.order.id(),"requested",1));
        var other=s.insert(admin,"parts","其他工单待审批","REQUESTED",v.from.id(),"HS1",
                Map.of("orderId","unrelated-order","requested",1));
        assertTask(v.from,"service",v.order,true);
        assertTask(v.from,"use",v.part,true);
        var h=request(v);
        assertTask(v.from,"service",v.order,false);
        assertTask(v.from,"use",v.part,false);
        assertTask(warehouse,"partsApprove",requested,false);
        assertTask(warehouse,"partsApprove",other,true);
        assertTask(warehouse,"ship",v.part,false);
        assertTask(warehouse,"inspect",v.part,false);
        assertTask(v.from,"handoverRelease",h,true);
        h=act(v.from,h,"RELEASE");
        h=act(v.to,h,"DISPUTE");
        assertTask(warehouse,"ship",v.part,false);
        act(v.from,h,"RECALL");
        assertTask(v.from,"service",v.order,true);
        assertTask(v.from,"use",v.part,true);
        assertTask(warehouse,"inspect",v.part,true);
        h=act(v.from,request(v),"RELEASE");
        assertTask(v.to,"handoverReceive",h,true);
        act(v.to,h,"ACCEPT");
        assertTask(v.from,"service",v.order,false);
        assertTask(v.to,"service",v.order,true);
        assertTask(v.to,"use",v.part,true);
        assertTask(v.to,"handoverReceive",h,false);
        assertTask(warehouse,"ship",v.part,true);
        assertTask(warehouse,"partsApprove",requested,true);
    }

    private void assertTask(User u,String queue,Item item,boolean visible) {
        var page=workbench.tasks(u,queue,1);
        assertEquals(visible,((List<?>)page.get("items")).stream()
                .map(r->(Workbench.TaskItem)r).anyMatch(r->r.id().equals(item.id())),queue);
        var counter=((List<?>)page.get("queues")).stream().map(r->(Map<?,?>)r)
                .filter(r->queue.equals(r.get("key"))).findFirst().orElseThrow();
        assertEquals(page.get("total"),counter.get("count"));
    }

    @Test
    void pendingHandoverFreezesOrderAndAllPartMutations() {
        var v = setup();
        request(v);
        Item order = s.find(admin, v.order.id());
        assertThrows(
                ResponseStatusException.class,
                () ->
                        business.mutate(
                                v.from,
                                UUID.randomUUID().toString(),
                                "orders",
                                order.id(),
                                "WAIT",
                                Map.of("version", order.version(), "reason", "不能同时变更")));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        business.mutate(
                                v.from,
                                UUID.randomUUID().toString(),
                                "parts",
                                v.part.id(),
                                "USE",
                                Map.of(
                                        "version",
                                        v.part.version(),
                                        "quantity",
                                        1,
                                        "reason",
                                        "不能消耗")));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        business.mutate(
                                admin,
                                UUID.randomUUID().toString(),
                                "parts",
                                v.part.id(),
                                "INSPECT",
                                Map.of(
                                        "version",
                                        v.part.version(),
                                        "accepted",
                                        1,
                                        "rejected",
                                        0,
                                        "reason",
                                        "不能质检")));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        business.mutate(
                                v.from,
                                UUID.randomUUID().toString(),
                                "parts",
                                null,
                                "CREATE",
                                Map.of(
                                        "title",
                                        "不能新增",
                                        "orderId",
                                        order.id(),
                                        "stockId",
                                        v.stock.id(),
                                        "quantity",
                                        1,
                                        "reason",
                                        "交接中")));
        assertThrows(ResponseStatusException.class, () -> request(v));
    }

    @Test
    void actorsScopeAndExplicitAcknowledgementAreRequired() {
        var v = setup();
        var h = request(v);
        User stranger = engineer("HS1");
        assertThrows(ResponseStatusException.class, () -> handovers.detail(stranger, h.id()));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        handovers.detail(
                                new User("other", "other-tenant", "x", "x", "ADMIN", ""), h.id()));
        assertEquals(0L, handovers.list(stranger, "", "", 1).get("total"));
        assertThrows(ResponseStatusException.class, () -> act(admin, h, "RELEASE"));
        assertThrows(ResponseStatusException.class, () -> act(v.to, h, "ACCEPT"));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        handovers.mutate(
                                v.from,
                                UUID.randomUUID().toString(),
                                h.id(),
                                "RELEASE",
                                Map.of("version", h.version(), "reason", "未核对")));
    }

    @Test
    void disputeKeepsFrozenUntilSenderConfirmsItemsReturned() {
        var v = setup();
        var h = act(v.from, request(v), "RELEASE");
        assertThrows(ResponseStatusException.class, () -> act(admin, h, "CANCEL"));
        var disputed = act(v.to, h, "DISPUTE");
        assertEquals("DISPUTED", disputed.status());
        assertFalse(text(s.find(admin, v.order.id()).data(), "pendingHandoverId").isBlank());
        assertThrows(ResponseStatusException.class, () -> act(admin, disputed, "RECALL"));
        var recalled = act(v.from, disputed, "RECALL");
        assertEquals("CANCELLED", recalled.status());
        assertEquals(v.from.id(), s.find(v.from, v.part.id()).owner());
        assertEquals(v.stock.data(), s.find(admin, v.stock.id()).data());
        assertTrue(text(s.find(admin, v.order.id()).data(), "pendingHandoverId").isBlank());
    }

    @Test
    void requestCanBeCancelledOrDeclinedOnlyBeforeRelease() {
        var v = setup();
        var h = request(v);
        assertEquals("CANCELLED", act(admin, h, "CANCEL").status());
        var again = request(v);
        assertEquals("REJECTED", act(v.from, again, "DECLINE").status());
        assertTrue(text(s.find(admin, v.order.id()).data(), "pendingHandoverId").isBlank());
    }

    @Test
    void recipientMustRemainActiveAndSnapshotsMustMatch() {
        var v = setup();
        var h = act(v.from, request(v), "RELEASE");
        s.db.update("UPDATE ac_user SET status='DISABLED' WHERE id=?", v.to.id());
        assertThrows(ResponseStatusException.class, () -> act(v.to, h, "ACCEPT"));
        s.db.update("UPDATE ac_user SET status='ACTIVE' WHERE id=?", v.to.id());
        s.save(
                admin,
                v.part,
                v.part.status(),
                v.part.owner(),
                v.part.data(),
                "ISOLATED_TEST_CHANGED_VERSION");
        assertThrows(ResponseStatusException.class, () -> act(v.to, h, "ACCEPT"));
        assertEquals(v.from.id(), s.find(admin, v.order.id()).owner());
    }

    @Test
    void replayAndOldVersionsCannotTransferTwice() {
        var v = setup();
        var h = act(v.from, request(v), "RELEASE");
        String key = UUID.randomUUID().toString();
        var body =
                Map.<String, Object>of(
                        "version", h.version(), "reason", "已接收", "acknowledged", true);
        Item first = item(handovers.mutate(v.to, key, h.id(), "ACCEPT", body));
        assertEquals(first.id(), item(handovers.mutate(v.to, key, h.id(), "ACCEPT", body)).id());
        assertEquals(2, s.find(admin, v.order.id()).version());
        assertThrows(ResponseStatusException.class, () -> act(v.to, h, "ACCEPT"));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        handovers.mutate(
                                v.to,
                                key,
                                h.id(),
                                "ACCEPT",
                                Map.of(
                                        "version",
                                        h.version(),
                                        "reason",
                                        "变更请求",
                                        "acknowledged",
                                        true)));
    }

    @Test
    void requestRejectsDifferentSupplierAndEndedOrder() {
        var v = setup();
        User other = engineer("OTHER");
        assertThrows(
                ResponseStatusException.class,
                () ->
                        handovers.mutate(
                                admin,
                                UUID.randomUUID().toString(),
                                null,
                                "CREATE",
                                Map.of(
                                        "orderId",
                                        v.order.id(),
                                        "version",
                                        0,
                                        "engineerId",
                                        other.id(),
                                        "reason",
                                        "跨服务商",
                                        "progress",
                                        "不支持")));
        s.save(admin, v.order, "CLOSED", v.from.id(), v.order.data(), "TEST_CLOSED");
        assertThrows(ResponseStatusException.class, () -> request(v));
    }
}
