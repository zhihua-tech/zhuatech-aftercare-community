package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

/** 定时查单使用模拟网关，不发送真实付款。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:payment_checks;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Check-Test-Password-382!"
        })
class PaymentReconciliationTest {
    @Autowired Store s;
    @Autowired PaymentReconciliation checks;
    @Autowired Payments payments;
    @Autowired Business business;
    @Autowired PlatformTransactionManager tm;
    @MockitoBean WechatTransfer gateway;
    final User admin = new User("test-check", "default", "test", "测试", "ADMIN", "");

    @BeforeEach
    void configure() {
        when(gateway.enabled()).thenReturn(true);
        when(gateway.config("WECHAT_MCH_ID")).thenReturn("1900000001");
    }

    Item prepare() {
        return new TransactionTemplate(tm)
                .execute(
                        t -> {
                            s.lock();
                            String owner = UUID.randomUUID().toString();
                            Item fee =
                                    s.insert(
                                            admin,
                                            "fees",
                                            "核对测试费用",
                                            "CONFIRMED",
                                            owner,
                                            "",
                                            Map.of("amount", "12.00", "payeeType", "PERSON"));
                            var data =
                                    new LinkedHashMap<String, Object>(
                                            Map.of(
                                                    "amount",
                                                    "12.00",
                                                    "feeIds",
                                                    List.of(fee.id()),
                                                    "paymentMerchant",
                                                    "1900000001",
                                                    "payeeReference",
                                                    "openid-123456789"));
                            Item withdrawal =
                                    s.insert(
                                            admin,
                                            "withdrawals",
                                            "核对测试提现",
                                            "PAYMENT_UNKNOWN",
                                            owner,
                                            "",
                                            data);
                            data.put(
                                    "paymentPayload",
                                    Map.of(
                                            "appid",
                                            "app-test",
                                            "openid",
                                            "openid-123456789",
                                            "out_bill_no",
                                            withdrawal.id().replace("-", ""),
                                            "transfer_amount",
                                            1200));
                            withdrawal =
                                    s.save(
                                            admin,
                                            withdrawal,
                                            withdrawal.status(),
                                            owner,
                                            data,
                                            "TEST_PREPARE");
                            var body = new LinkedHashMap<>(fee.data());
                            body.put("allocationId", withdrawal.id());
                            s.save(admin, fee, fee.status(), owner, body, "TEST_ALLOCATE");
                            return withdrawal;
                        });
    }

    void success() throws Exception {
        when(gateway.request(anyMap(), eq(true)))
                .thenAnswer(
                        inv -> {
                            Map<String, Object> data =
                                    new LinkedHashMap<>((Map<String, Object>) inv.getArgument(0));
                            data.put("state", "SUCCESS");
                            data.put("transfer_bill_no", "wx-" + data.get("out_bill_no"));
                            return data;
                        });
    }

    @Test
    void queriesOriginalNumberAndRecordsFinalResult() throws Exception {
        Item item = prepare();
        success();
        checks.reconcile(item);
        assertEquals("PAID", s.find(admin, item.id()).status());
        var log =
                s.db.queryForMap("SELECT * FROM ac_payment_check WHERE withdrawal_id=?", item.id());
        assertEquals("FINAL", log.get("outcome"));
        assertEquals("PAID", log.get("after_status"));
        verify(gateway)
                .request(
                        argThat(p -> p.get("out_bill_no").equals(item.id().replace("-", ""))),
                        eq(true));
        verify(gateway, never()).request(anyMap(), eq(false));
        checks.reconcile(s.find(admin, item.id()));
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_payment_check WHERE withdrawal_id=?",
                        Integer.class,
                        item.id()));
    }

    @Test
    void unknownKeepsAllocationAndLaterQueryCanSettle() throws Exception {
        Item item = prepare();
        when(gateway.request(anyMap(), eq(true)))
                .thenThrow(new java.io.IOException("test timeout"));
        checks.reconcile(item);
        Item unknown = s.find(admin, item.id());
        assertEquals("PAYMENT_UNKNOWN", unknown.status());
        String fee = ((List<?>) item.data().get("feeIds")).getFirst().toString();
        assertEquals(item.id(), text(s.find(admin, fee).data(), "allocationId"));
        assertEquals("CONFIRMED", s.find(admin, fee).status());
        assertEquals(
                "UNKNOWN",
                s.db.queryForObject(
                        "SELECT outcome FROM ac_payment_check WHERE withdrawal_id=?",
                        String.class,
                        item.id()));
        reset(gateway);
        configure();
        success();
        checks.reconcile(unknown);
        assertEquals("PAID", s.find(admin, item.id()).status());
        assertEquals(
                2,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_payment_check WHERE withdrawal_id=?",
                        Integer.class,
                        item.id()));
    }

    @Test
    void disabledSchedulerAndActiveLeaseNeverCallGateway() throws Exception {
        Item item = prepare();
        checks.scheduled();
        verify(gateway, never()).request(anyMap(), anyBoolean());
        Item leased =
                new TransactionTemplate(tm)
                        .execute(
                                t -> {
                                    var data = new LinkedHashMap<>(item.data());
                                    data.put("paymentLease", System.currentTimeMillis() + 60000);
                                    return s.save(
                                            admin,
                                            item,
                                            item.status(),
                                            item.owner(),
                                            data,
                                            "TEST_LEASE");
                                });
        checks.reconcile(leased);
        verify(gateway, never()).request(anyMap(), anyBoolean());
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_payment_check WHERE withdrawal_id=?",
                        Integer.class,
                        item.id()));
    }

    @Test
    void waitConfirmationQueryKeepsOriginalPackage() throws Exception {
        Item original = prepare();
        Item item =
                new TransactionTemplate(tm)
                        .execute(
                                t -> {
                                    var data = new LinkedHashMap<>(original.data());
                                    data.put("packageInfo", "existing-confirmation-package");
                                    return s.save(
                                            admin,
                                            original,
                                            "WAIT_USER_CONFIRM",
                                            original.owner(),
                                            data,
                                            "TEST_CONFIRM_PACKAGE");
                                });
        when(gateway.request(anyMap(), eq(true)))
                .thenAnswer(
                        inv -> {
                            var data =
                                    new LinkedHashMap<>((Map<String, Object>) inv.getArgument(0));
                            data.put("state", "WAIT_USER_CONFIRM");
                            data.put("transfer_bill_no", "wx-test-confirm");
                            return data;
                        });
        checks.reconcile(item);
        Item after = s.find(admin, item.id());
        assertEquals("WAIT_USER_CONFIRM", after.status());
        assertEquals("existing-confirmation-package", text(after.data(), "packageInfo"));
    }

    @Test
    void allocatedFeeCannotBeReleasedOrPaidTwiceAfterTransferStarted() throws Exception {
        Item original = prepare();
        String fee = ((List<?>) original.data().get("feeIds")).getFirst().toString();
        for (String status : List.of("PAYMENT_UNKNOWN","WAIT_USER_CONFIRM","PAYMENT_PENDING","APPROVED_NOT_CONFIGURED","PENDING")) {
            Item current=s.find(admin,original.id());
            Item item=s.save(admin,current,status,current.owner(),current.data(),"TEST_STATE");
            var action=Map.<String,Object>of("version",item.version(),"reason","隔离核对","recipientVerified",true);
            assertThrows(org.springframework.web.server.ResponseStatusException.class,()->payments.process(admin,item.id(),"PAY",action));
            assertThrows(org.springframework.web.server.ResponseStatusException.class,()->business.mutate(admin,UUID.randomUUID().toString(),"withdrawals",item.id(),"REJECT",action));
            assertEquals(item.version(),s.find(admin,item.id()).version());
            assertEquals(item.id(),text(s.find(admin,fee).data(),"allocationId"));
        }
        verify(gateway,never()).request(anyMap(),anyBoolean());
    }

    @Test
    void missingOriginalRemainsPendingWithOneLocalExceptionAndNoGatewayCall() throws Exception {
        Item item=s.insert(admin,"withdrawals","历史异常提现","PAYMENT_PENDING","eng","",Map.of());
        checks.reconcile(item);
        checks.reconcile(item);
        var outcomes=s.db.queryForList("SELECT outcome FROM ac_payment_check WHERE withdrawal_id=?",String.class,item.id());
        assertEquals(List.of("NO_REQUEST"),outcomes);
        assertEquals(item.version(),s.find(admin,item.id()).version());
        verify(gateway,never()).request(anyMap(),anyBoolean());
    }
    @Test
    void damagedSourcesAndMalformedLeasesAreQuarantinedWithoutGatewayCalls() throws Exception{
        for(String field:List.of("out_bill_no","openid","transfer_amount","paymentLease")){
            var original=prepare();var data=new LinkedHashMap<>(original.data());
            if(field.equals("paymentLease"))data.put(field,"旧系统未知");
            else{var p=s.map(s.json(data.get("paymentPayload")));p.put(field,field.equals("transfer_amount")?99:"another-reference");data.put("paymentPayload",p);}
            var damaged=s.save(admin,original,original.status(),original.owner(),data,"TEST_CONFLICT");
            checks.reconcile(damaged);checks.reconcile(damaged);
            assertEquals(List.of("INVALID_SOURCE"),s.db.queryForList("SELECT outcome FROM ac_payment_check WHERE withdrawal_id=?",String.class,damaged.id()));
            assertThrows(org.springframework.web.server.ResponseStatusException.class,()->payments.process(admin,damaged.id(),"QUERY",
                    Map.of("version",damaged.version(),"reason","核对原单")));
            assertEquals(damaged.version(),s.find(admin,damaged.id()).version());
            assertEquals(damaged.id(),text(s.find(admin,((List<?>)data.get("feeIds")).getFirst().toString()).data(),"allocationId"));
        }
        verify(gateway,never()).request(anyMap(),anyBoolean());
    }

    org.springframework.mock.web.MockHttpServletRequest request(String tenant,String role) {
        String id=UUID.randomUUID().toString(),token=UUID.randomUUID().toString();
        s.db.update("INSERT INTO ac_user (id,tenant,username,name,password_hash,role,supplier,status,profile) VALUES (?,?,?,?,?,?,?,?,?)",
                id,tenant,id,"隔离核对","unused",role,"","ACTIVE","{}");
        s.db.update("INSERT INTO ac_session VALUES (?,?,?)",hash(token),id,System.currentTimeMillis()+60000);
        var req=new org.springframework.mock.web.MockHttpServletRequest();
        req.addHeader("Authorization","Bearer "+token);
        return req;
    }

    @Test
    void queueIncludesNeverCheckedPagesButNotOtherTenantsOrTerminalRecords() {
        String tenant=UUID.randomUUID().toString();
        var user=new User("finance",tenant,"qa","测试","FINANCE","");
        var req=request(tenant,"FINANCE");
        Set<String> expected=new HashSet<>();
        for(int i=0;i<21;i++) expected.add(s.insert(user,"withdrawals","提现"+i,List.of("PAYMENT_PENDING","PAYMENT_UNKNOWN","WAIT_USER_CONFIRM").get(i%3),
                "engineer","",Map.of("payeeReference","sensitive-test-only")).id());
        s.insert(user,"withdrawals","已付","PAID","engineer","",Map.of());
        s.insert(user,"withdrawals","待首次付款","APPROVED_NOT_CONFIGURED","engineer","",Map.of());
        s.insert(admin,"withdrawals","其他租户","PAYMENT_UNKNOWN","engineer","",Map.of());
        for(int page=1;page<=2;page++) {
            var result=s.map(s.json(checks.checks(req,page,"pending")));
            var rows=(List<?>)result.get("items");
            assertEquals(page==1?20:1,rows.size());
            assertEquals(21,((Number)result.get("pending")).intValue());
            for(Object obj:rows) {
                var row=(Map<?,?>)obj;
                assertTrue(expected.remove(row.get("id")));
                assertNull(row.get("last_check_at"));
                assertFalse(row.containsKey("data"));
                assertFalse(row.containsKey("payeeReference"));
            }
        }
        assertTrue(expected.isEmpty());
        var history=s.map(s.json(checks.checks(req,1,"history")));
        assertEquals(0,((Number)history.get("total")).intValue());
        for(String role:List.of("SUPPLIER","ENGINEER")) {
            var restricted=request(tenant,role);
            assertEquals(403,assertThrows(org.springframework.web.server.ResponseStatusException.class,()->checks.checks(restricted,1,"pending")).getStatusCode().value());
        }
    }
}
