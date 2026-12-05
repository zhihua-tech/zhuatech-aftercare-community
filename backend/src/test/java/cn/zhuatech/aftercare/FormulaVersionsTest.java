package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.*;

/** 公式版本、定价快照与结费重算回归。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:formula_versions;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Formula-Version-328!"
        })
@Transactional
class FormulaVersionsTest {
    @Autowired Store s;
    @Autowired Business b;
    final User admin = new User("fv-admin", "default", "a", "管理员", "ADMIN", "");
    final User finance = new User("fv-finance", "default", "f", "财务", "FINANCE", "");
    final User reviewer = new User("fv-reviewer", "default", "r", "复核财务", "FINANCE", "");
    final User engineer = new User("fv-engineer", "default", "e", "工程师", "ENGINEER", "SUP-FV");

    Map<String, Object> rules(String base) {
        return Map.of(
                "base", base, "hourRate", "25.00", "kmRate", "2.00", "description", "基础费+工时+里程");
    }

    Item object(Object value) {
        return s.mapper.convertValue(value, Item.class);
    }

    Item create() {
        var v = new LinkedHashMap<>(rules("100.00"));
        v.put("title", "标准维修结费");
        return object(b.mutate(admin, UUID.randomUUID().toString(), "formulas", null, "CREATE", v));
    }

    Item act(User user, Item x, String action, Map<String, Object> values) {
        var v = new LinkedHashMap<>(values);
        v.put("version", x.version());
        v.put("reason", "测试规则版本");
        return object(b.mutate(user, UUID.randomUUID().toString(), x.kind(), x.id(), action, v));
    }

    Item active() {
        return act(finance, create(), "ACTIVATE", Map.of());
    }

    Item closedOrder(Item rule) {
        return s.insert(
                admin,
                "orders",
                "公式测试工单",
                "CLOSED",
                engineer.id(),
                engineer.supplier(),
                Map.of("hours", "2.00", "distance", "10.00", "formulaId", rule.id()));
    }

    Item fee(Item order, Item rule) {
        return object(
                b.mutate(
                        admin,
                        UUID.randomUUID().toString(),
                        "fees",
                        null,
                        "CREATE",
                        Map.of(
                                "title",
                                "测试费用",
                                "orderId",
                                order.id(),
                                "formulaId",
                                rule.id(),
                                "extra",
                                0,
                                "payeeType",
                                "PERSON")));
    }

    void amountEquals(String expected, Object value) {
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(value.toString())));
    }

    @Test
    void draftEditingKeepsOriginalCreatorAndRequiresIndependentFinalReviewer() {
        Item draft = create();
        Item edit = act(finance, draft, "UPDATE_DRAFT", rules("120"));
        assertEquals(admin.id(), edit.data().get("createdBy"));
        assertEquals(finance.id(), edit.data().get("lastEditedBy"));
        assertThrows(ResponseStatusException.class, () -> act(admin, edit, "ACTIVATE", Map.of()));
        assertThrows(ResponseStatusException.class, () -> act(finance, edit, "ACTIVATE", Map.of()));
        Item live = act(reviewer, edit, "ACTIVATE", Map.of());
        assertEquals("ACTIVE", live.status());
        assertThrows(
                ResponseStatusException.class,
                () -> act(admin, live, "UPDATE_DRAFT", rules("500")));
    }

    @Test
    void revisionOnlyReplacesPreviousWhenIndependentlyActivated() {
        Item original = active();
        Item next = act(admin, original, "REVISE", rules("200"));
        assertEquals("DRAFT", next.status());
        assertEquals("ACTIVE", s.find(admin, original.id()).status());
        assertEquals(2, ((Number) next.data().get("ruleVersion")).intValue());
        assertEquals(original.id(), next.data().get("supersedesFormulaId"));
        assertThrows(ResponseStatusException.class, () -> act(admin, next, "ACTIVATE", Map.of()));
        Item live = act(finance, next, "ACTIVATE", Map.of());
        assertEquals("ACTIVE", live.status());
        Item old = s.find(admin, original.id());
        assertEquals("SUPERSEDED", old.status());
        amountEquals("100", old.data().get("base"));
        assertEquals(live.id(), old.data().get("supersededByFormulaId"));
        assertEquals(
                1,
                FormulaVersions.family(s, admin, live).stream()
                        .filter(i -> i.status().equals("ACTIVE"))
                        .count());
    }

    @Test
    void pendingDraftPreventsForkAndCancellationKeepsVersionHistory() {
        Item original = active();
        Item draft = act(admin, original, "REVISE", rules("150"));
        assertThrows(
                ResponseStatusException.class,
                () -> act(finance, original, "REVISE", rules("200")));
        Item cancelled = act(finance, draft, "CANCEL_DRAFT", Map.of());
        assertEquals("CANCELLED", cancelled.status());
        assertThrows(
                ResponseStatusException.class,
                () -> act(reviewer, cancelled, "ACTIVATE", Map.of()));
        Item next = act(admin, original, "REVISE", rules("175"));
        assertEquals(3, ((Number) next.data().get("ruleVersion")).intValue());
        act(finance, next, "ACTIVATE", Map.of());
        assertThrows(
                ResponseStatusException.class,
                () -> act(admin, s.find(admin, original.id()), "REVISE", rules("200")));
    }

    @Test
    void legacyFormulaCanStartVersionChainWithoutDataRewrite() {
        var data = new LinkedHashMap<>(rules("90"));
        data.put("createdBy", admin.id());
        Item old = s.insert(admin, "formulas", "历史规则", "ACTIVE", "", "", data);
        Item draft = act(admin, old, "REVISE", rules("110"));
        assertEquals(old.id(), draft.data().get("formulaFamilyId"));
        assertEquals(2, FormulaVersions.family(s, admin, draft).size());
        act(finance, draft, "ACTIVATE", Map.of());
        assertEquals("SUPERSEDED", s.find(admin, old.id()).status());
    }

    @Test
    void retiredRuleIsUsableOnlyByAlreadyConfiguredOrderAndSnapshotStaysFixed() {
        Item old = active(),
                beforeOrder = closedOrder(old),
                beforeFee = fee(beforeOrder, old),
                assigned = closedOrder(old);
        Item draft = act(admin, old, "REVISE", rules("300"));
        Item latest = act(finance, draft, "ACTIVATE", Map.of());
        assertThrows(ResponseStatusException.class, () -> fee(assigned, latest));
        Item fee = fee(assigned, s.find(admin, old.id()));
        amountEquals("170", fee.data().get("amount"));
        Item unconfigured =
                s.insert(
                        admin,
                        "orders",
                        "未配置旧价工单",
                        "CLOSED",
                        engineer.id(),
                        engineer.supplier(),
                        Map.of("hours", 2, "distance", 10));
        assertThrows(
                ResponseStatusException.class, () -> fee(unconfigured, s.find(admin, old.id())));
        amountEquals("370", fee(unconfigured, latest).data().get("amount"));
        assertEquals(
                beforeFee.data().get("formulaSnapshot"),
                s.find(admin, beforeFee.id()).data().get("formulaSnapshot"));
    }

    @Test
    void replacementFeeCannotRedirectSupplierSettlementToIndividual() {
        Item rule = active();
        Item order = s.insert(admin, "orders", "已配置服务商结费", "CLOSED",
                engineer.id(), engineer.supplier(), Map.of("hours", 1, "distance", 0,
                "formulaId", rule.id(), "payeeType", "SUPPLIER"));
        assertThrows(ResponseStatusException.class, () -> fee(order, rule));
        assertEquals(0, s.referenceCount(admin, "fees", "orderId", order.id(), "REJECTED"));
        var result = object(b.mutate(admin, UUID.randomUUID().toString(), "fees", null, "CREATE",
                Map.of("title","补建费用","orderId",order.id(),"formulaId",rule.id(),"extra",0,"payeeType","SUPPLIER")));
        assertEquals(engineer.supplier(), result.supplier());
    }

    @Test
    void explicitDisableStillBlocksConfiguredOrderAndDoesNotTouchExistingFees() {
        Item old = active(),
                order = closedOrder(old),
                paidDraft = fee(order, old),
                other = closedOrder(old);
        Item draft = act(admin, old, "REVISE", rules("180"));
        act(finance, draft, "ACTIVATE", Map.of());
        Item disabled = act(finance, s.find(admin, old.id()), "DISABLE", Map.of());
        assertThrows(ResponseStatusException.class, () -> fee(other, disabled));
        amountEquals("170", s.find(admin, paidDraft.id()).data().get("amount"));
    }

    @Test
    void calculationRoundsOnlyFinalTotalAndRejectsInvalidAmounts() {
        var result =
                FormulaVersions.calculate(
                        Map.of("base", "0.01", "hourRate", "0.01", "kmRate", "0.01"),
                        Map.of("hours", "0.25", "distance", "0.25", "extra", "0"));
        amountEquals("0.02", result.get("amount"));
        amountEquals("0.0025", result.get("labor"));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        FormulaVersions.calculate(
                                rules("1"), Map.of("hours", "-1", "distance", 0, "extra", 0)));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        FormulaVersions.calculate(
                                rules("1"), Map.of("hours", "0.001", "distance", 0, "extra", 0)));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        FormulaVersions.calculate(
                                rules("1"),
                                Map.of("hours", "100000000", "distance", 0, "extra", 0)));
    }

    @Test
    void extraEditsAndDisputeAmountsKeepConsistentCalculationBreakdown() {
        Item rule = active(), fee = fee(closedOrder(rule), rule);
        Item extra = act(finance, fee, "EDIT_EXTRA", Map.of("extra", 20, "extraReason", "交通费用"));
        amountEquals("190", ((Map<?, ?>) extra.data().get("calculation")).get("amount"));
        Item approved = act(admin, extra, "APPROVE", Map.of());
        Item dispute = act(engineer, approved, "DISPUTE", Map.of());
        Item resolved = act(finance, dispute, "RESOLVE", Map.of("amount", 185));
        var breakdown = (Map<?, ?>) resolved.data().get("calculation");
        amountEquals("190", breakdown.get("formulaAmount"));
        amountEquals("-5", breakdown.get("adjustment"));
        amountEquals("185", breakdown.get("amount"));
        Item recalculated =
                act(finance, resolved, "EDIT_EXTRA", Map.of("extra", 15, "extraReason", "核实后的交通费"));
        amountEquals("185", recalculated.data().get("amount"));
        assertFalse(((Map<?, ?>) recalculated.data().get("calculation")).containsKey("adjustment"));
    }

    @Test
    void rolesTenantAndVersionsRemainEnforced() {
        Item rule = active();
        assertThrows(
                ResponseStatusException.class, () -> act(engineer, rule, "REVISE", rules("10")));
        User outsider = new User("fv-other", "other", "o", "外部", "ADMIN", "");
        assertThrows(
                ResponseStatusException.class, () -> act(outsider, rule, "REVISE", rules("10")));
        Item draft = act(admin, rule, "REVISE", rules("120"));
        act(finance, draft, "UPDATE_DRAFT", rules("130"));
        assertThrows(
                ResponseStatusException.class, () -> act(reviewer, draft, "ACTIVATE", Map.of()));
    }
}
