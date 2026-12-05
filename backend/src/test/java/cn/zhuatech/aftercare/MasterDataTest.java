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

/** 档案变更影响权益且不改写历史工单。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:master_data;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Master-Test-Password-382!"
        })
@Transactional
class MasterDataTest {
    @Autowired Store s;
    @Autowired Business b;
    @Autowired WorkflowView workflow;
    final User admin = new User("master-admin", "default", "test", "测试管理员", "ADMIN", "");

    Item create(String kind, Map<String, Object> data) {
        return s.mapper.convertValue(
                b.mutate(admin, UUID.randomUUID().toString(), kind, null, "CREATE", data),
                Item.class);
    }

    Item act(User u, Item item, String action, Map<String, Object> values) {
        var input = new LinkedHashMap<>(values);
        input.put("version", item.version());
        input.put("reason", "测试资料维护");
        return s.mapper.convertValue(
                b.mutate(u, UUID.randomUUID().toString(), item.kind(), item.id(), action, input),
                Item.class);
    }

    Item project() {
        return create("projects", Map.of("title", "原项目", "customer", "客户甲", "contact", "原联系人"));
    }

    Map<String, Object> contractData(Item p) {
        return Map.of(
                "title",
                "维保合同",
                "projectId",
                p.id(),
                "startDate",
                LocalDate.now().minusDays(1).toString(),
                "endDate",
                LocalDate.now().plusDays(30).toString(),
                "maxServices",
                5,
                "serviceScope",
                "设备维护");
    }

    Item asset(Item c) {
        return create(
                "assets",
                Map.of(
                        "title",
                        "服务设备",
                        "contractId",
                        c.id(),
                        "serial",
                        UUID.randomUUID().toString(),
                        "category",
                        "PRODUCT",
                        "selfSold",
                        true,
                        "manufacturer",
                        "测试制造商"));
    }

    @Test
    void newOrdersRetainOriginalTermsWhileContractAndAssetUseCurrentSharedLimits() {
        var project=project();
        var terms=new LinkedHashMap<>(contractData(project));
        terms.put("maxServices",1);
        var contract=create("contracts",terms);
        var device=asset(contract);
        var request=Map.<String,Object>of("title","现场检修","assetId",device.id(),"supplier","维修一组",
                "priority","NORMAL","problem","显示异常","address","一层","contact","值班室");
        var order=create("orders",request);
        Map<?,?> frozen=(Map<?,?>)order.data().get("entitlement");
        assertEquals("设备维护",frozen.get("serviceScope"));
        assertEquals(terms.get("startDate"),frozen.get("validFrom"));
        assertEquals(contract.version(),((Number)frozen.get("contractVersion")).longValue());
        assertEquals(1,((Number)frozen.get("remainingServices")).intValue());
        assertTrue(workflow.describe(admin,contract).get("summary").toString().contains("全部被工单占用"));
        assertThrows(ResponseStatusException.class,()->create("orders",request));
        terms.put("maxServices",2);terms.put("serviceScope","仅检测");
        var revised=act(admin,contract,"UPDATE",terms);
        assertTrue(workflow.describe(admin,revised).get("summary").toString().contains("符合；"));
        var second=create("orders",request);
        assertEquals("仅检测",((Map<?,?>)second.data().get("entitlement")).get("serviceScope"));
        act(admin,revised,"DISABLE",Map.of());
        assertThrows(ResponseStatusException.class,()->create("orders",request));
        assertEquals(frozen,s.find(admin,order.id()).data().get("entitlement"));
    }

    @Test
    void damagedQuotaAndDatesBlockIntakeButDoNotHideTheRecord() {
        var p=project();var contract=create("contracts",contractData(p));var a=asset(contract);
        var broken=new LinkedHashMap<>(contract.data());
        broken.put("maxServices","1.25");broken.put("endDate","legacy");
        var old=s.save(admin,contract,"ACTIVE","",broken,"TEST_LEGACY");
        var view=workflow.describe(admin,old).get("summary").toString();
        assertTrue(view.contains("次数缺失或无效")&&view.contains("有效期缺失或无效"));
        assertEquals(false,b.entitlement(admin,a,"").get("newServiceAllowed"));
    }

    @Test
    void updateDisableEnableHasAuditAndStaleVersionProtection() {
        Item p = project();
        var changed =
                act(
                        admin,
                        p,
                        "UPDATE",
                        Map.of("title", "修改项目", "customer", "客户甲", "contact", "新联系人"));
        assertEquals("修改项目", changed.title());
        assertEquals("新联系人", text(changed.data(), "contact"));
        assertThrows(ResponseStatusException.class, () -> act(admin, p, "DISABLE", Map.of()));
        changed = act(admin, changed, "DISABLE", Map.of());
        assertEquals("DISABLED", changed.status());
        changed = act(admin, changed, "ENABLE", Map.of());
        assertEquals("ACTIVE", changed.status());
        var audit =
                s.db.queryForMap(
                        "SELECT before_json,after_json FROM ac_audit WHERE target_id=? AND"
                                + " action='UPDATE_projects'",
                        p.id());
        assertTrue(audit.get("before_json").toString().contains("原联系人"));
        assertTrue(audit.get("after_json").toString().contains("新联系人"));
    }

    @Test
    void contractLimitAndParentStatusCannotInvalidateExistingAssignments() {
        var p = project();
        var c = create("contracts", contractData(p));
        var a = asset(c);
        for (int i = 0; i < 2; i++)
            s.insert(
                    admin,
                    "orders",
                    "履约记录",
                    "CLOSED",
                    "",
                    "",
                    Map.of("contractId", c.id(), "assetId", a.id()));
        var update = new LinkedHashMap<>(contractData(p));
        update.put("maxServices", 1);
        assertThrows(ResponseStatusException.class, () -> act(admin, c, "UPDATE", update));
        update.put("maxServices", 3);
        var changed = act(admin, c, "UPDATE", update);
        assertTrue((boolean) b.entitlement(admin, a, "").get("covered"));
        p = act(admin, p, "DISABLE", Map.of());
        assertFalse((boolean) b.entitlement(admin, a, "").get("covered"));
        var disabled = act(admin, changed, "DISABLE", Map.of());
        assertThrows(ResponseStatusException.class, () -> act(admin, disabled, "ENABLE", Map.of()));
        assertEquals("DISABLED", s.find(admin, c.id()).status());
    }

    @Test
    void usedAssetCannotChangeIdentityOrContractAndStockQuantityIsProtected() {
        var p = project();
        var c = create("contracts", contractData(p));
        var other = create("contracts", contractData(p));
        var a = asset(c);
        s.insert(
                admin,
                "orders",
                "已有工单",
                "NEW",
                "",
                "",
                Map.of("assetId", a.id(), "contractId", c.id()));
        var update =
                new LinkedHashMap<String, Object>(
                        Map.of(
                                "title",
                                "更正设备名称",
                                "contractId",
                                other.id(),
                                "selfSold",
                                true,
                                "manufacturer",
                                "制造商"));
        assertThrows(ResponseStatusException.class, () -> act(admin, a, "UPDATE", update));
        update.put("contractId", c.id());
        update.put("serial", "replacement-serial");
        assertThrows(ResponseStatusException.class, () -> act(admin, a, "UPDATE", update));
        update.remove("serial");
        Item changed = act(admin, a, "UPDATE", update);
        assertEquals("更正设备名称", changed.title());
        assertEquals(c.id(), text(changed.data(), "contractId"));
        var stock =
                create(
                        "stock",
                        Map.of(
                                "title",
                                "备件",
                                "sku",
                                UUID.randomUUID().toString(),
                                "quantity",
                                10,
                                "warehouse",
                                "一号仓"));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        act(
                                admin,
                                stock,
                                "UPDATE",
                                Map.of("title", "备件", "warehouse", "二号仓", "available", 100)));
        var warehouse = new User("warehouse", "default", "w", "仓管", "WAREHOUSE", "");
        changed = act(warehouse, stock, "UPDATE", Map.of("title", "备件更名", "warehouse", "二号仓"));
        assertEquals(10L, Business.integer(changed.data(), "available", 0, 100));
    }

    @Test
    void stockReceivingStillUsesInventoryTransactionAfterMasterMaintenanceWasAdded() {
        Item stock =
                create(
                        "stock",
                        Map.of(
                                "title",
                                "补货回归",
                                "sku",
                                UUID.randomUUID().toString(),
                                "warehouse",
                                "主仓",
                                "quantity",
                                10));
        var received = act(admin, stock, "RECEIVE", Map.of("quantity", 7));
        assertEquals(17L, Business.integer(received.data(), "available", 0, 100));
        assertThrows(
                ResponseStatusException.class,
                () -> act(admin, stock, "RECEIVE", Map.of("quantity", 7)));
        var disabled = act(admin, received, "DISABLE", Map.of());
        assertThrows(
                ResponseStatusException.class,
                () -> act(admin, disabled, "RECEIVE", Map.of("quantity", 1)));
    }

    @Test
    void synchronizedMasterCannotBeManuallyOverwrittenOrEnabled() {
        var p = project();
        var data = new LinkedHashMap<>(p.data());
        data.put("externalSource", "ERP");
        var external = s.save(admin, p, p.status(), p.owner(), data, "TEST_EXTERNAL");
        assertThrows(
                ResponseStatusException.class,
                () ->
                        act(
                                admin,
                                external,
                                "UPDATE",
                                Map.of("title", "本地覆盖", "customer", "甲", "contact", "乙")));
        var disabled = act(admin, external, "DISABLE", Map.of());
        assertEquals("DISABLED", disabled.status());
        assertThrows(ResponseStatusException.class, () -> act(admin, disabled, "ENABLE", Map.of()));
        var reviewer = new User("reviewer", "default", "r", "审核", "REVIEWER", "");
        assertThrows(
                ResponseStatusException.class, () -> act(reviewer, disabled, "ENABLE", Map.of()));
    }
}
