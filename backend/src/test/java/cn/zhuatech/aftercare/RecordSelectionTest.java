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

/** 大数据量选择/导出和隔离回归。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:selection;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Selection-Test-Password-382!"
        })
@Transactional
class RecordSelectionTest {
    @Autowired Store s;
    @Autowired RecordOptions options;
    @Autowired RecordExports exports;
    @Autowired Business business;
    final User admin = new User("selection-admin", "default", "test", "测试", "ADMIN", "");

    MockHttpServletRequest request(String role, String id, String supplier) {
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
                supplier,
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

    Map<String, Object> lookup(
            MockHttpServletRequest req,
            String kind,
            String q,
            int page,
            String purpose,
            String record,
            String first,
            String selected) {
        return s.map(s.json(options.options(req, kind, q, page, purpose, record, first, selected, "")));
    }

    @Test
    void orderPickerUsesLiveContractQuotaDatesSelfSaleAndReviewedEvidence() {
        var req = request("ADMIN", "coverage-picker", "");
        var today = java.time.LocalDate.now(SettlementReports.ZONE);
        var project = s.insert(admin, "projects", "项目", "ACTIVE", "", "", Map.of());
        var terms = new HashMap<String,Object>(Map.of("projectId",project.id(),"startDate",today.toString(),
                "endDate",today.toString(),"maxServices",1));
        var contract = s.insert(admin,"contracts","单次合同","ACTIVE","","",terms);
        var asset = s.insert(admin,"assets","覆盖测试A","ACTIVE","","",Map.of("contractId",contract.id(),"selfSold",true,"manufacturer","M"));
        s.insert(admin,"assets","覆盖测试B","ACTIVE","","",Map.of("contractId",contract.id(),"selfSold",false));
        java.util.function.Consumer<Boolean> eligible = expected -> {
            var result = lookup(req,"assets","覆盖测试",1,"orders","","",asset.id());
            assertEquals(expected ? 1 : 0, ((Number)result.get("total")).intValue());
            assertEquals(expected ? 1 : 0, ((List<?>)result.get("items")).size());
            assertEquals(expected ? 1 : 0, ((List<?>)result.get("selected")).size());
            assertEquals(expected,business.entitlement(admin,asset,"").get("newServiceAllowed"));
        };
        eligible.accept(true); // 今天既是生效日也是最后一天
        var order = s.insert(admin,"orders","另一档案的服务单","NEW","","",Map.of("contractId",contract.id(),"assetId","other"));
        eligible.accept(false);
        assertEquals(1L,business.entitlement(admin,asset,"").get("reservedServices"));
        order = s.save(admin,order,"CLOSED","",order.data(),"TEST_CLOSE");
        eligible.accept(false);
        assertEquals(1L,business.entitlement(admin,asset,"").get("usedServices"));
        // 分别验证历史已关闭与已取消两种单据的额度口径，不开放真实工单从已关闭撤销。
        s.save(admin,order,"CANCELLED","",order.data(),"TEST_CANCELLED_FIXTURE");
        eligible.accept(true);
        var proof = s.insert(admin,"assetEvidence","厂商凭证","PENDING","","",Map.of("assetId",asset.id(),
                "conclusion","NOT_AUTHENTIC","manufacturer","M","validUntil",today.minusDays(1).toString()));
        eligible.accept(true);
        proof = s.save(admin,proof,"APPROVED","",proof.data(),"TEST_REVIEW");
        eligible.accept(false); // 过期负面结论也不能自动放行
        s.save(admin,proof,"REVOKED","",proof.data(),"TEST_REVOKE");
        eligible.accept(true);
        terms.put("endDate",today.minusDays(1).toString());
        var changed = s.save(admin,contract,"ACTIVE","",terms,"TEST_TERMS");
        eligible.accept(false);
        terms.put("startDate",today.plusDays(1).toString());
        terms.put("endDate",today.plusDays(4).toString());
        s.save(admin,changed,"ACTIVE","",terms,"TEST_TERMS");
        eligible.accept(false);
    }

    @Test
    void selectionPagesAndSearchIncludeRecordsBeyondFiveThousand() {
        var req = request("ADMIN", "lookup-admin", "");
        for (int i = 0; i < 5001; i++)
            s.db.update(
                    "INSERT INTO ac_record VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    "record-" + i,
                    "default",
                    "projects",
                    "测试项目 " + i,
                    "ACTIVE",
                    "",
                    "",
                    0,
                    i,
                    i,
                    "{}");
        var page = lookup(req, "projects", "", 101, "contracts", "", "", "");
        assertEquals(5001, page.get("total"));
        assertEquals(1, ((List<?>) page.get("items")).size());
        assertTrue(s.json(page.get("items")).contains("record-0"));
        var result = lookup(req, "projects", "测试项目 0", 1, "contracts", "", "", "record-5000");
        assertEquals(1, result.get("total"));
        assertTrue(s.json(result.get("selected")).contains("record-5000"));
        String csv = exports.export(req, "projects", "", "").getBody();
        assertEquals(5002, csv.lines().count());
        assertTrue(csv.contains("record-0"));
        assertTrue(csv.contains("record-5000"));
        assertEquals(
                2, exports.export(req, "projects", "测试项目 0", "ACTIVE").getBody().lines().count());
    }

    @Test
    void feeOptionsRespectOwnerTypeAllocationAndSupplier() {
        var req = request("ENGINEER", "lookup-engineer", "");
        var finance = request("FINANCE", "lookup-finance", "");
        var own =
                s.insert(
                        admin,
                        "fees",
                        "本人可提现",
                        "CONFIRMED",
                        "lookup-engineer",
                        "",
                        Map.of("orderId",s.insert(admin,"orders","本人已关单","CLOSED","lookup-engineer","",Map.of()).id(),"payeeType", "PERSON", "amount", "10.00"));
        s.insert(
                admin,
                "fees",
                "他人费用",
                "CONFIRMED",
                "someone",
                "",
                Map.of("payeeType", "PERSON", "amount", "10.00"));
        s.insert(
                admin,
                "fees",
                "已占用费用",
                "CONFIRMED",
                "lookup-engineer",
                "",
                Map.of("payeeType", "PERSON", "amount", "10.00", "allocationId", "old-withdrawal"));
        var a =
                s.insert(
                        admin,
                        "fees",
                        "服务商甲",
                        "CONFIRMED",
                        "engineer-a",
                        "supplier-a",
                        Map.of("orderId",s.insert(admin,"orders","甲已关单","CLOSED","engineer-a","supplier-a",Map.of()).id(),"payeeType", "SUPPLIER", "amount", "10.00"));
        var b =
                s.insert(
                        admin,
                        "fees",
                        "服务商乙",
                        "CONFIRMED",
                        "engineer-b",
                        "supplier-b",
                        Map.of("orderId",s.insert(admin,"orders","乙已关单","CLOSED","engineer-b","supplier-b",Map.of()).id(),"payeeType", "SUPPLIER", "amount", "20.00"));
        var result = lookup(req, "fees", "", 1, "withdrawals", "", "", own.id());
        assertEquals(1, result.get("total"));
        assertTrue(s.json(result).contains("本人可提现"));
        assertFalse(s.json(result).contains("他人费用"));
        result = lookup(finance, "fees", "", 1, "bills", "", a.id(), b.id());
        assertEquals(1, result.get("total"));
        assertTrue(s.json(result).contains("服务商甲"));
        assertEquals(List.of(), result.get("selected"));
        assertThrows(
                ResponseStatusException.class,
                () -> lookup(req, "fees", "", 1, "withdrawals", "", b.id(), ""));
        assertThrows(ResponseStatusException.class, () -> exports.export(req, "fees", "", ""));
    }

    @Test
    void orderAndEngineerOptionsApplyWorkflowFilters() {
        var req = request("DISPATCHER", "lookup-dispatcher", "");
        var order =
                s.insert(
                        admin,
                        "orders",
                        "可申请备件",
                        "IN_PROGRESS",
                        "engineer-a",
                        "supplier-a",
                        Map.of());
        s.insert(admin, "orders", "未接单", "NEW", "engineer-a", "supplier-a", Map.of());
        request("ENGINEER", "engineer-a", "supplier-a");
        request("ENGINEER", "engineer-b", "supplier-b");
        assertEquals(1, lookup(req, "orders", "", 1, "parts", "", "", "").get("total"));
        assertEquals(1, lookup(req, "engineers", "", 1, "orders", order.id(), "", "").get("total"));
        s.insert(
                new User("foreign", "other", "foreign", "其他企业", "ADMIN", ""),
                "orders",
                "其他企业",
                "IN_PROGRESS",
                "foreign",
                "supplier-a",
                Map.of());
        assertEquals(1, lookup(req, "orders", "", 1, "parts", "", "", "").get("total"));
    }

    @Test
    void dispatchCandidatesMatchAllVisitsAndReleaseCompletedSlots() {
        var req=request("DISPATCHER","slot-dispatch","");
        request("ENGINEER","slot-busy","S");
        request("ENGINEER","slot-free","S");
        request("ENGINEER","slot-foreign-supplier","T");
        var early=Map.<String,Object>of("appointmentStart","2031-08-04T09:00","appointmentEnd","2031-08-04T10:00");
        var late=Map.<String,Object>of("appointmentStart","2031-08-04T10:00","appointmentEnd","2031-08-04T11:00");
        Item first=s.insert(admin,"orders","上午第一单","NEW","","S",early);
        Item second=s.insert(admin,"orders","上午第二单","NEW","","S",late);
        Item booked=s.insert(admin,"orders","另一项服务","ASSIGNED","slot-busy","S",late);
        String batch=first.id()+","+second.id();
        assertEquals(2,lookup(req,"engineers","",1,"assign",first.id(),"","").get("total"));
        var result=s.map(s.json(options.options(req,"engineers","",1,"batch","","","slot-busy",batch)));
        assertEquals(1,result.get("total"));
        assertEquals(List.of(),result.get("selected"));
        assertTrue(s.json(result.get("items")).contains("slot-free"));
        assertEquals(0,lookup(req,"engineers","slot-busy",1,"orders",second.id(),"","slot-busy").get("total"));
        Item reassigned=s.insert(admin,"orders","已指派","ACCEPTED","slot-free","S",Map.of());
        assertFalse(s.json(lookup(req,"engineers","",1,"reassign",reassigned.id(),"","slot-free")).contains("slot-free"));
        assertFalse(s.json(lookup(req,"engineers","",1,"handover",reassigned.id(),"","slot-free")).contains("slot-free"));
        s.save(admin,booked,"CLOSED",booked.owner(),booked.data(),"TEST_CLOSE");
        assertEquals(2,s.map(s.json(options.options(req,"engineers","",1,"batch","","","",batch))).get("total"));
    }

    @Test
    void dispatchBatchCandidatesRejectOverlapMixedSupplierOrInvisibleOrder() {
        var req=request("DISPATCHER","slot-validation","");
        var time=Map.<String,Object>of("appointmentStart","2031-08-04T10:00","appointmentEnd","2031-08-04T11:00");
        Item first=s.insert(admin,"orders","第一单","NEW","","S",time);
        Item overlap=s.insert(admin,"orders","重叠","NEW","","S",time);
        Item other=s.insert(admin,"orders","其他服务商","NEW","","T",Map.of());
        var foreign=new User("external","elsewhere","foreign","其他企业","ADMIN","");
        Item outside=s.insert(foreign,"orders","外部工单","NEW","","S",Map.of());
        for (String invalid : List.of(overlap.id(),other.id(),first.id()))
            assertEquals(400,assertThrows(ResponseStatusException.class,()->options.options(req,"engineers","",1,
                    "batch","","","",first.id()+","+invalid)).getStatusCode().value());
        assertEquals(404,assertThrows(ResponseStatusException.class,()->options.options(req,"engineers","",1,
                "batch","","","",first.id()+","+outside.id())).getStatusCode().value());
    }

    @Test
    void settlementPickerHonorsClosedOrderDefaultsAndExistingFees() {
        var req = request("FINANCE", "picker-finance", "");
        Item old = s.insert(admin, "formulas", "原合同价", "SUPERSEDED", "", "", Map.of());
        Item live = s.insert(admin, "formulas", "新合同价", "ACTIVE", "", "", Map.of());
        Item order = s.insert(admin, "orders", "允许补建", "CLOSED", "", "甲",
                Map.of("formulaId",old.id(),"payeeType","SUPPLIER","contact","PRIVATE_CONTACT"));
        s.insert(admin, "fees", "已驳回费用", "REJECTED", "", "甲", Map.of("orderId",order.id()));
        Item other = s.insert(admin, "orders", "已有费用", "CLOSED", "", "甲", Map.of());
        s.insert(admin, "fees", "有效费用", "DRAFT", "", "甲", Map.of("orderId",other.id()));
        var orders = lookup(req,"orders","",1,"fees","","",other.id());
        assertEquals(1,orders.get("total"));
        assertEquals(List.of(),orders.get("selected"));
        assertTrue(s.json(orders).contains(old.id()));
        assertTrue(s.json(orders).contains("SUPPLIER"));
        assertFalse(s.json(orders).contains("PRIVATE_CONTACT"));
        var formulas = lookup(req,"formulas","",1,"fees",order.id(),"",live.id());
        assertEquals(1,formulas.get("total"));
        assertTrue(s.json(formulas.get("items")).contains(old.id()));
        assertEquals(List.of(),formulas.get("selected"));
        assertFalse(s.json(lookup(req,"formulas","",1,"fees",other.id(),"",old.id())).contains(old.id()));
        var engineer = request("ENGINEER", "picker-engineer", "甲");
        assertThrows(ResponseStatusException.class, () -> lookup(engineer,"orders","",1,"fees","","",""));
    }

    @Test
    void handoverPreventsPickingOrderForPartsUntilReleased() {
        var req = request("DISPATCHER","handover-picker","");
        Item order = s.insert(admin,"orders","正在交接","IN_PROGRESS","eng","甲",Map.of("pendingHandoverId","handover-1"));
        var blocked = lookup(req,"orders","正在交接",1,"parts","","",order.id());
        assertEquals(0,blocked.get("total"));
        assertEquals(List.of(),blocked.get("selected"));
        s.save(admin,order,order.status(),order.owner(),Map.of(),"HANDOVER_RELEASE");
        assertEquals(1,lookup(req,"orders","正在交接",1,"parts","","",order.id()).get("total"));
    }

    @Test
    void identifiersAndLiteralWildcardCharactersAreSearchableWithSameExportFilter() {
        var req = request("ADMIN", "literal-search-admin", "");
        Item stock =
                s.insert(
                        admin,
                        "stock",
                        "电源模块",
                        "ACTIVE",
                        "",
                        "",
                        Map.of(
                                "sku",
                                "POWER_50%!A",
                                "warehouse",
                                "主仓",
                                "available",
                                12,
                                "reserved",
                                4));
        s.insert(
                admin,
                "stock",
                "另一个模块",
                "ACTIVE",
                "",
                "",
                Map.of("sku", "POWERX50XXA", "warehouse", "副仓", "available", 20, "reserved", 0));
        assertEquals(1, lookup(req, "stock", "POWER_50%!A", 1, "parts", "", "", "").get("total"));
        assertEquals(1L, business.list(admin, "stock", 1, "POWER_50%!A", "").get("total"));
        assertEquals(1L, business.list(admin, "stock", 1, stock.id(), "").get("total"));
        String csv = exports.export(req, "stock", "POWER_50%!A", "").getBody();
        assertEquals(2, csv.lines().count());
        assertTrue(csv.contains("物料编码"));
        assertTrue(csv.contains("可分配数量"));
        assertTrue(csv.contains("\"12\",\"4\",\"8\""));
        assertFalse(csv.contains("另一个模块"));
        Item project = s.insert(admin, "projects", "查询测试项目", "ACTIVE", "", "", Map.of());
        Item contract = s.insert(admin, "contracts", "查询测试合同", "ACTIVE", "", "",
                Map.of("projectId", project.id(), "maxServices", 1, "startDate", "2000-01-01", "endDate", "2099-12-31"));
        Item asset =
                s.insert(
                        admin,
                        "assets",
                        "同名设备",
                        "ACTIVE",
                        "",
                        "",
                        Map.of("serial", "SN_ONLY_123", "category", "PRODUCT", "contractId", contract.id(), "selfSold", true));
        s.insert(admin, "assets", "未关联合同的历史档案", "ACTIVE", "", "",
                Map.of("serial", "SN_ONLY_123_UNLINKED"));
        assertEquals(1, lookup(req, "assets", "SN_ONLY_123", 1, "orders", "", "", "").get("total"));
        assertTrue(
                s.json(business.list(admin, "assets", 1, "SN_ONLY_123", "")).contains(asset.id()));
    }

    @Test
    void businessExportExcludesPaymentPayloadAndInternalVerificationSecrets() {
        var req = request("ADMIN", "safe-export-admin", "");
        s.insert(
                admin,
                "withdrawals",
                "支付导出",
                "WAIT_USER_CONFIRM",
                "engineer",
                "",
                Map.of(
                        "amount",
                        "12.00",
                        "currency",
                        "CNY",
                        "paymentStatus",
                        "WAIT_USER_CONFIRM",
                        "packageInfo",
                        "must-not-export-package",
                        "payeeReference",
                        "must-not-export-openid",
                        "paymentPayload",
                        Map.of("openid", "must-not-export-payload")));
        String csv = exports.export(req, "withdrawals", "", "").getBody();
        assertTrue(csv.contains("提现金额（元）"));
        assertTrue(csv.contains("\"12.00\""));
        assertFalse(csv.contains("must-not-export"));
        s.insert(
                admin,
                "assets",
                "产品",
                "ACTIVE",
                "",
                "",
                Map.of("serial", "SN-SAFE", "verificationCode", "must-not-export-code"));
        assertFalse(
                exports.export(req, "assets", "", "").getBody().contains("must-not-export-code"));
    }

    @Test
    void exportFilterPermissionsAndMultilineFormulaEscaping() {
        var req = request("ADMIN", "export-admin", "");
        s.insert(admin, "projects", "=formula\nsecond line", "ACTIVE", "", "", Map.of());
        s.insert(admin, "projects", "plain project", "DISABLED", "", "", Map.of());
        String csv = exports.export(req, "projects", "", "ACTIVE").getBody();
        assertTrue(csv.contains("\"'=formula\nsecond line\""));
        assertFalse(csv.contains("plain project"));
        assertEquals("\"'  =1+1\"", Api.csv("  =1+1"));
        assertEquals("\"'\n@SUM(1)\"", Api.csv("\n@SUM(1)"));
        var finance = request("FINANCE", "export-finance", "");
        assertThrows(
                ResponseStatusException.class, () -> exports.export(finance, "projects", "", ""));
        assertThrows(
                ResponseStatusException.class,
                () -> lookup(finance, "projects", "", 1, "", "", "", ""));
    }
}
