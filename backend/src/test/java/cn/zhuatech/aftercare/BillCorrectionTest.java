package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** 账单更正状态、金额冻结与数据隔离回归。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:bill_correction;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Bill-Correction-Test-873!"
        })
@Transactional
class BillCorrectionTest {
    @Autowired Store s;
    @Autowired Business b;
    @Autowired Workbench workbench;
    @Autowired WorkflowView workflow;
    @Autowired BusinessDocument documents;
    @Autowired ChannelPacket channelPacket;
    @Autowired ChannelReceipts channelReceipts;
    final User author = new User("bill-author", "default", "fin1", "申请财务", "FINANCE", "");
    final User reviewer = new User("bill-reviewer", "default", "fin2", "复核财务", "FINANCE", "");
    final User supplier = new User("bill-supplier", "default", "sup1", "服务商一", "SUPPLIER", "SUP-1");

    Item item(Object value) {
        return s.mapper.convertValue(value, Item.class);
    }

    Item act(User user, Item item, String action) {
        return act(user, item, action, Map.of("unsettledConfirmed", true));
    }

    Item act(User user, Item item, String action, Map<String, Object> fields) {
        var body = new LinkedHashMap<>(fields);
        body.put("version", item.version());
        body.put("reason", "本地账单更正回归，金额有误且未外部结算");
        return item(
                b.mutate(user, UUID.randomUUID().toString(), item.kind(), item.id(), action, body));
    }

    Item bill() {
        return act(supplier,pendingBill(),"CONFIRM");
    }
    private Item approvedPack(){return act(reviewer,act(author,bill(),"PACK_PREPARE"),"PACK_APPROVE");}
    private Map<String,Object> receiptFields(Item b,String result,String ref){
        return Map.of("channel","合成渠道","reference",ref,"receiptDate",java.time.LocalDate.now(SettlementReports.ZONE).toString(),
                "packetId",text(b.data(),"channelPackId"),"outcome",result,"reason","测试渠道原件，非付款");
    }
    private VerifiedFile document(){return new VerifiedFile("test.pdf","application/pdf","%PDF-fixture".getBytes());}
    private Item register(Item bill,String outcome,String ref){return channelReceipts.register(author,bill.id(),UUID.randomUUID().toString(),
            bill.version(),receiptFields(bill,outcome,ref),document());}
    private Item verify(Item bill,Item receipt,String decision){
        return channelReceipts.review(reviewer,bill.id(),receipt.id(),Map.of("version",s.find(author,bill.id()).version(),
                "decision",decision,"reason","已核对测试原件","wrongEvidenceConfirmed",true));
    }
    @Test
    void channelReceiptTracksSourceAndNeverMakesPaymentOrReleasesConfirmedFee(){
        var b=approvedPack();var r=register(b,"RETURNED","RCT-001");var current=s.find(author,b.id());
        assertEquals(1L,workbench.tasks(reviewer,"channelReceiptReview",1).get("total"));
        assertEquals(0L,workbench.tasks(author,"channelReceiptReview",1).get("total"));
        assertThrows(ResponseStatusException.class,()->channelReceipts.review(author,b.id(),r.id(),
                Map.of("version",current.version(),"decision","VERIFY","reason","不能自审")));
        assertThrows(ResponseStatusException.class,()->act(author,current,"CORRECTION_REQUEST"));
        var confirmed=verify(b,r,"VERIFY");assertEquals(r.id(),text(confirmed.data(),"channelConfirmedReceiptId"));
        assertEquals(0L,workbench.tasks(reviewer,"channelReceiptReview",1).get("total"));
        var follow=register(confirmed,"RECEIVED","RCT-002");var finalBill=verify(b,follow,"VERIFY");
        assertEquals("CONFIRMED",finalBill.status());assertTrue(text(finalBill.data(),"paymentStatus").isBlank());
        assertThrows(ResponseStatusException.class,()->register(finalBill,"RETURNED","RCT-003"));
        assertThrows(ResponseStatusException.class,()->act(author,finalBill,"CORRECTION_REQUEST"));
        for(var fee:fees(finalBill))assertEquals(finalBill.id(),text(fee.data(),"allocationId"));
    }
    @Test
    void receiptReplayAndMisfiledRejectionPreserveOriginalEvidence(){
        var b=approvedPack();var input=receiptFields(b,"RECEIVED","ONE");var key=UUID.randomUUID().toString();
        var r=channelReceipts.register(author,b.id(),key,b.version(),input,document());
        assertEquals(r.id(),channelReceipts.register(author,b.id(),key,b.version(),input,document()).id());
        assertThrows(ResponseStatusException.class,()->channelReceipts.register(author,b.id(),key,b.version(),receiptFields(b,"RETURNED","ONE"),document()));
        var current=s.find(author,b.id());
        assertThrows(ResponseStatusException.class,()->channelReceipts.review(reviewer,b.id(),r.id(),Map.of("version",current.version(),
                "decision","REJECT","reason","未确认错录")));
        var rejected=verify(b,r,"REJECT");assertEquals("REJECTED",s.find(author,r.id()).status());
        assertTrue(text(rejected.data(),"channelConfirmedReceiptId").isEmpty());
        assertEquals("CORRECTION_REVIEW",act(author,rejected,"CORRECTION_REQUEST").status());
        assertThrows(ResponseStatusException.class,()->channelReceipts.original(session(supplier),b.id(),r.id()));
    }
    @Test
    void receiptCannotBeVerifiedWithDamagedOriginalOrWrongPacket(){
        var b=approvedPack();var fields=new LinkedHashMap<>(receiptFields(b,"RECEIVED","B"));
        fields.put("packetId",UUID.randomUUID().toString());
        assertThrows(ResponseStatusException.class,()->channelReceipts.register(author,b.id(),UUID.randomUUID().toString(),b.version(),fields,document()));
        var r=register(b,"RETURNED","B");
        s.db.update("UPDATE ac_attachment SET content=? WHERE id=?","other".getBytes(),text(r.data(),"attachmentId"));
        assertThrows(ResponseStatusException.class,()->verify(b,r,"VERIFY"));
        assertThrows(ResponseStatusException.class,()->channelReceipts.original(session(author),b.id(),r.id()));
        assertEquals("REVIEW",s.find(author,r.id()).status());
        var other=approvedPack();assertThrows(ResponseStatusException.class,()->register(other,"RECEIVED","Ｂ"));
        assertThrows(ResponseStatusException.class,()->channelReceipts.review(reviewer,other.id(),r.id(),Map.of("version",other.version(),
                "decision","VERIFY","reason","该记录不是此账单")));
    }

    @Test
    void aLostParentMarkerNeverReleasesFundsOrEnablesAnotherReceipt(){
        var b=approvedPack();var r=register(b,"RECEIVED","LOST-MARKER");var latest=s.find(author,b.id());
        var fields=new LinkedHashMap<>(latest.data());fields.remove("channelReceiptState");fields.remove("channelReceiptId");
        var broken=s.save(author,latest,"CONFIRMED",latest.owner(),fields,"TEST_MISSING_POINTER");
        assertThrows(ResponseStatusException.class,()->act(author,broken,"CORRECTION_REQUEST"));
        assertThrows(ResponseStatusException.class,()->register(broken,"RETURNED","DUPLICATE"));
        assertTrue(((List<?>)workflow.describe(author,broken).get("blockedActions")).contains("CORRECTION_REQUEST"));
        assertEquals("REVIEW",s.find(author,r.id()).status());frozen(broken);
    }
    @Test
    void restoringAnOldReturnedPointerCannotReplaceAnAlreadyReceivedPacket(){
        var b=approvedPack();var first=register(b,"RETURNED","RETURN-ONCE");var returned=verify(b,first,"VERIFY");
        var second=register(returned,"RECEIVED","RECEIVED-ONCE");var received=verify(b,second,"VERIFY");
        var previous=s.save(author,received,received.status(),received.owner(),returned.data(),"TEST_OLD_HEADER");
        assertThrows(ResponseStatusException.class,()->register(previous,"RETURNED","THIRD"));
        assertThrows(ResponseStatusException.class,()->act(author,previous,"CORRECTION_REQUEST"));frozen(previous);
    }
    org.springframework.mock.web.MockHttpServletRequest session(User u) {
        s.db.update("INSERT INTO ac_user(id,tenant,username,name,password_hash,role,supplier,status,profile) VALUES (?,?,?,?,?,?,?,'ACTIVE','{}')",
                u.id(),u.tenant(),u.username(),u.name(),"unused",u.role(),u.supplier());
        String token=UUID.randomUUID().toString();
        s.db.update("INSERT INTO ac_session VALUES (?,?,?)",hash(token),u.id(),System.currentTimeMillis()+60000);
        var req=new org.springframework.mock.web.MockHttpServletRequest();
        req.addHeader("Authorization","Bearer "+token); return req;
    }

    @Test
    void onlyIndependentlyApprovedPacketCanBeDownloadedAndCorrectionRetiresIt() {
        var original=bill(); var prepared=act(author,original,"PACK_PREPARE");
        String id=text(prepared.data(),"channelPackId"); var finance=session(author);
        assertEquals(1L,workbench.tasks(reviewer,"channelPackReview",1).get("total"));
        assertEquals(0L,workbench.tasks(author,"channelPackReview",1).get("total"));
        assertThrows(ResponseStatusException.class,()->channelPacket.download(finance,original.id(),id));
        assertThrows(ResponseStatusException.class,()->act(author,prepared,"PACK_APPROVE"));
        assertThrows(ResponseStatusException.class,()->act(supplier,prepared,"PACK_APPROVE"));
        var approved=act(reviewer,prepared,"PACK_APPROVE");
        var response=channelPacket.download(finance,original.id(),id);
        String csv=new String(response.getBody(),java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(text(approved.data(),"channelPackDigest"),hash(csv));
        assertEquals(3,csv.lines().count()); assertTrue(csv.contains("非付款指令"));
        for(var fee:fees(approved)){assertTrue(csv.contains(fee.id()));assertTrue(csv.contains(text(fee.data(),"orderId")));}
        assertEquals(0L,workbench.tasks(reviewer,"channelPackReview",1).get("total"));
        var partner=session(supplier);
        assertThrows(ResponseStatusException.class,()->channelPacket.download(partner,original.id(),id));
        assertThrows(ResponseStatusException.class,()->channelPacket.download(finance,original.id(),UUID.randomUUID().toString()));
        var correction=act(author,approved,"CORRECTION_REQUEST");
        assertEquals("INVALIDATED",text(correction.data(),"channelPackState"));
        var cancelled=act(author,correction,"CORRECTION_CANCEL");
        assertThrows(ResponseStatusException.class,()->channelPacket.download(finance,cancelled.id(),id));
        var replacement=act(author,cancelled,"PACK_PREPARE");
        assertNotEquals(id,text(replacement.data(),"channelPackId"));
        assertEquals("CONFIRMED",replacement.status());
        assertTrue(text(replacement.data(),"paymentStatus").isBlank());
    }

    @Test
    void packReviewRechecksSourcesAndPreservesReturnAndWithdrawalPaths() {
        var original=bill(); var prepared=act(author,original,"PACK_PREPARE");
        assertThrows(ResponseStatusException.class,()->act(reviewer,prepared,"PACK_CANCEL"));
        var cancelled=act(author,prepared,"PACK_CANCEL");
        var next=act(author,cancelled,"PACK_PREPARE");
        var fee=fees(next).getFirst();
        s.db.update("UPDATE ac_record SET status='IN_PROGRESS' WHERE id=?",text(fee.data(),"orderId"));
        assertThrows(ResponseStatusException.class,()->act(reviewer,next,"PACK_APPROVE"));
        assertTrue(((List<?>)workflow.describe(reviewer,next).get("blockedActions")).contains("PACK_APPROVE"));
        var returned=act(reviewer,next,"PACK_RETURN");
        assertEquals("RETURNED",text(returned.data(),"channelPackState"));
        assertEquals(original.id(),text(s.find(author,fee.id()).data(),"allocationId"));
        assertThrows(ResponseStatusException.class,()->act(author,returned,"PACK_PREPARE"));
    }

    @Test
    void nearlyIdenticalServiceCompaniesHaveDistinctListsQueuesReportsAndFeeSources() {
        String company="SÉRVICE-A";
        var member=new User("scope-member",author.tenant(),"suite","服务商","SUPPLIER",company);
        var mine=s.insert(author,"orders","原单","CLOSED","engineer",company,Map.of());
        for(String other : List.of("SERVICE-A","sérvice-a","SE\u0301RVICE-A")) {
            var order=s.insert(author,"orders","其他归属","CLOSED","engineer",other,Map.of());
            s.insert(author,"bills","其他账单","PENDING","",other,Map.of());
            assertThrows(ResponseStatusException.class,()->s.find(member,order.id()));
        }
        var bill=s.insert(author,"bills","本人账单","PENDING","",company,Map.of());
        assertEquals(List.of(mine.id()),s.all(member,"orders").stream().map(Item::id).toList());
        assertEquals(1L,workbench.reports(member).get("orders"));
        assertEquals(1L,workbench.tasks(member,"billConfirm",1).get("total"));
        assertEquals(bill.id(),s.find(member,bill.id()).id());
        var wrong=s.insert(author,"fees","归属不相同","CONFIRMED","engineer","SERVICE-A",
                Map.of("orderId",mine.id(),"payeeType","SUPPLIER","amount","20.00"));
        assertFalse(FeeSource.allMatch(s,author,List.of(wrong.id())));
    }

    @Test
    void similarTenantNamesDoNotShareBusinessListsDetailsOrCounters() {
        var east=new User("east-test","Field-East","test","操作员","ADMIN","");
        var west=new User("west-test","field-east","test","操作员","ADMIN","");
        var order=s.insert(east,"orders","东区工单","IN_PROGRESS","engineer","供应商",Map.of());
        assertThrows(ResponseStatusException.class,()->s.find(west,order.id()));
        assertTrue(s.all(west,"orders").isEmpty());
        assertEquals(0L,workbench.reports(west).get("orders"));
        assertEquals(1L,workbench.reports(east).get("orders"));
    }

    Item pendingBill() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            Item order =
                    s.insert(author, "orders", "已关单测试工单", "CLOSED", "engineer", "SUP-1", Map.of());
            Item fee =
                    s.insert(
                            author,
                            "fees",
                            "确认费用",
                            "CONFIRMED",
                            "engineer",
                            "SUP-1",
                            Map.of(
                                    "orderId",
                                    order.id(),
                                    "payeeType",
                                    "SUPPLIER",
                                    "amount",
                                    "100.00",
                                    "hours",
                                    "1.00",
                                    "distance",
                                    "2.00",
                                    "extra",
                                    "0.00"));
            ids.add(fee.id());
        }
        Item pending =
                item(
                        b.mutate(
                                author,
                                UUID.randomUUID().toString(),
                                "bills",
                                null,
                                "CREATE",
                                Map.of("title", "待更正账单", "feeIds", String.join(",", ids))));
        return pending;
    }

    List<Item> fees(Item bill) {
        return ((List<?>) bill.data().get("feeIds"))
                .stream().map(id -> s.find(author, id.toString())).toList();
    }

    void frozen(Item bill) {
        for (Item fee : fees(bill)) assertEquals(bill.id(), text(fee.data(), "allocationId"));
    }

    @Test
    void invalidSourceCannotBeIncludedInNewBillAndLeavesOtherFeesFree() {
        var order=s.insert(author,"orders","现场工单","CLOSED","e","OTHER",Map.of());
        var data=Map.<String,Object>of("orderId",order.id(),"amount","12","payeeType","SUPPLIER",
                "extra","0","hours","1","distance","0");
        var fee=s.insert(author,"fees","异常费用","CONFIRMED","e","SUP-1",data);
        assertTrue(workflow.describe(author,fee).get("blockers").toString().contains(FeeSource.BLOCK));
        assertFalse(workflow.describe(author,fee).get("next").toString().contains("生成服务商账单"));
        assertEquals(0L,workbench.tasks(author,"billCreate",1).get("total"));
        assertThrows(ResponseStatusException.class,()->b.mutate(author,UUID.randomUUID().toString(),"bills",null,
                "CREATE",Map.of("title","错误归集","feeIds",fee.id())));
        assertEquals("",text(s.find(author,fee.id()).data(),"allocationId"));
        assertTrue(s.all(author,"bills").isEmpty());
    }

    @Test
    void duplicateLiveFeeOrUnclosedOrderBlocksConfirmationNotSafeVoid() {
        var bill=pendingBill();
        var fee=fees(bill).getFirst();
        var duplicate=s.insert(author,"fees","重复费用","DRAFT",fee.owner(),fee.supplier(),fee.data());
        var free=new LinkedHashMap<>(duplicate.data());free.remove("allocationId");
        duplicate=s.save(author,duplicate,"DRAFT",fee.owner(),free,"TEST_DUPLICATE");
        assertThrows(ResponseStatusException.class,()->act(supplier,bill,"CONFIRM"));
        assertTrue(((List<?>)workflow.describe(supplier,bill).get("blockedActions")).contains("CONFIRM"));
        s.save(author,duplicate,"REJECTED",duplicate.owner(),free,"TEST_REJECT");
        assertFalse(((List<?>)workflow.describe(supplier,bill).get("blockedActions")).contains("CONFIRM"));
        var order=s.find(author,text(fee.data(),"orderId"));
        s.save(author,order,"PENDING_REVIEW",order.owner(),order.data(),"TEST_NOT_CLOSED");
        assertThrows(ResponseStatusException.class,()->act(supplier,bill,"CONFIRM"));
        assertEquals("VOID",act(author,bill,"VOID").status());
        assertEquals("",text(s.find(author,fee.id()).data(),"allocationId"));
    }

    @Test
    void lineDisputeReturnsToTheSameSupplierAndNeverRewritesCharges() {
        var bill = pendingBill();
        var fee = fees(bill).getFirst();
        var disputed = act(supplier,bill,"DISPUTE",Map.of("claimFeeId",fee.id()));
        assertEquals("第 1 笔",disputed.data().get("claimLine"));
        assertEquals(1L,workbench.tasks(author,"billClaim",1).get("total"));
        assertEquals(0L,workbench.tasks(supplier,"billConfirm",1).get("total"));
        var answered = act(author,disputed,"RESOLVE");
        assertEquals(0L,workbench.tasks(author,"billClaim",1).get("total"));
        assertEquals(1L,workbench.tasks(supplier,"billConfirm",1).get("total"));
        var whole = act(supplier,answered,"DISPUTE");
        assertFalse(whole.data().containsKey("resolution"));
        assertFalse(whole.data().containsKey("claimFeeId"));
        assertEquals("整张账单",whole.data().get("claimLine"));
        var confirmed = act(supplier,act(reviewer,whole,"RESOLVE"),"CONFIRM");
        assertEquals(bill.id(),confirmed.id());
        assertEquals(bill.data().get("feeLines"),confirmed.data().get("feeLines"));
        frozen(confirmed);
    }

    @Test
    void cannotAttachAnotherBillsFeeOrReturnAnUnconfirmableBill() {
        var bill = pendingBill();
        var foreignFee = fees(pendingBill()).getFirst();
        assertThrows(ResponseStatusException.class,
                () -> act(supplier,bill,"DISPUTE",Map.of("claimFeeId",foreignFee.id())));
        assertEquals("PENDING",s.find(author,bill.id()).status());
        var other = new User("other","default","other","另一服务商","SUPPLIER","SUP-2");
        assertThrows(ResponseStatusException.class,()->act(other,bill,"DISPUTE"));
        var dispute = act(supplier,bill,"DISPUTE");
        var fee = fees(bill).getFirst();
        var data = new LinkedHashMap<>(fee.data());
        data.put("amount","150.00");
        s.save(author,fee,fee.status(),fee.owner(),data,"TEST_DRIFT");
        assertTrue(((List<?>)workflow.describe(author,dispute).get("blockedActions")).contains("RESOLVE"));
        assertThrows(ResponseStatusException.class,()->act(author,dispute,"RESOLVE"));
        assertEquals("DISPUTED",s.find(author,bill.id()).status());
        frozen(dispute);
        assertEquals(0L,workbench.tasks(other,"billConfirm",1).get("total"));
    }

    @Test
    void offsettingRowDifferencesPreventConfirmationButDoNotSuppressDisputeOrSafeVoid() {
        var pending=pendingBill();
        var fees=fees(pending);
        for(int i=0;i<fees.size();i++){
            var fee=fees.get(i);var data=new LinkedHashMap<>(fee.data());
            data.put("amount",i==0?"101.00":"99.00");
            s.save(author,fee,fee.status(),fee.owner(),data,"TEST_DRIFT");
        }
        var blocked=(List<?>)workflow.describe(supplier,pending).get("blockedActions");
        assertTrue(blocked.contains("CONFIRM"));assertFalse(blocked.contains("DISPUTE"));
        assertTrue(workflow.describe(supplier,pending).get("blockers").toString().contains("第 1 笔：结费金额"));
        assertThrows(ResponseStatusException.class,()->act(supplier,pending,"CONFIRM"));frozen(pending);
        var disputed=act(supplier,pending,"DISPUTE");
        var voided=act(author,disputed,"VOID");assertEquals("VOID",voided.status());
        assertEquals(pending.data().get("feeLines"),voided.data().get("feeLines"));
        for(var fee:fees(voided))assertEquals("",text(fee.data(),"allocationId"));
    }

    @Test
    void afterIndependentReviewChangedDetailsKeepOriginalBillFrozen() {
        var ready=act(reviewer,act(author,bill(),"CORRECTION_REQUEST"),"CORRECTION_APPROVE");
        var fee=fees(ready).getFirst();var drift=new LinkedHashMap<>(fee.data());
        drift.put("hours","2.00");s.save(author,fee,"CONFIRMED",fee.owner(),drift,"TEST_DRIFT");
        assertThrows(ResponseStatusException.class,()->act(supplier,ready,"CORRECTION_CONFIRM"));
        frozen(ready);
        assertEquals("CONFIRMED",act(supplier,ready,"CORRECTION_DECLINE").status());
        frozen(ready);
    }

    @Test
    void missingSnapshotOrWrongOrderCannotBeConfirmedAndPaidBillCannotBeVoided() {
        var pending=pendingBill();
        var data=new LinkedHashMap<>(pending.data());data.remove("feeLines");
        var legacy=s.save(author,pending,"PENDING",pending.owner(),data,"TEST_LEGACY");
        assertThrows(ResponseStatusException.class,()->act(supplier,legacy,"CONFIRM"));
        var fee=fees(legacy).getFirst();var changed=new LinkedHashMap<>(fee.data());
        changed.put("orderId","other-order");s.save(author,fee,"CONFIRMED",fee.owner(),changed,"TEST_WRONG_ORDER");
        data=new LinkedHashMap<>(pending.data());data.put("externalBillNo","already-sent");
        var sent=s.save(author,legacy,"PENDING",legacy.owner(),data,"TEST_SENT");
        assertThrows(ResponseStatusException.class,()->act(supplier,sent,"CONFIRM"));
        assertThrows(ResponseStatusException.class,()->act(author,sent,"VOID"));frozen(sent);
        assertTrue(((List<?>)workflow.describe(author,sent).get("blockedActions")).contains("VOID"));
    }

    @Test
    void completeCorrectionRequiresThreePartiesAndPreservesSnapshot() {
        Item original = bill();
        Object lines = original.data().get("feeLines");
        Item requested = act(author, original, "CORRECTION_REQUEST");
        assertEquals("CORRECTION_REVIEW", requested.status());
        frozen(requested);
        assertThrows(
                ResponseStatusException.class, () -> act(author, requested, "CORRECTION_APPROVE"));
        Item reviewed = act(reviewer, requested, "CORRECTION_APPROVE");
        assertEquals("CORRECTION_CONFIRM", reviewed.status());
        frozen(reviewed);
        assertEquals(1L, workbench.tasks(supplier, "billCorrectionConfirm", 1).get("total"));
        Item corrected = act(supplier, reviewed, "CORRECTION_CONFIRM");
        assertEquals("CORRECTED", corrected.status());
        assertEquals(original.data().get("amount"), corrected.data().get("amount"));
        assertEquals(lines, corrected.data().get("feeLines"));
        for (Item fee : fees(corrected)) {
            assertEquals("", text(fee.data(), "allocationId"));
            assertEquals(corrected.id(), text(fee.data(), "lastCorrectedBillId"));
        }
        assertEquals(0L, workbench.tasks(supplier, "billCorrectionConfirm", 1).get("total"));
        assertTrue(s.json(documents.generate(author, "bills", corrected.id())).contains("不得重复结算"));
        Item reopened = act(author, fees(corrected).getFirst(), "REOPEN");
        assertEquals("DRAFT", reopened.status());
        assertThrows(ResponseStatusException.class, () -> act(supplier, corrected, "CONFIRM"));
    }

    @Test
    void rejectionCancellationAndSupplierDeclineRetainFrozenAmount() {
        Item original = bill();
        Item requested = act(author, original, "CORRECTION_REQUEST");
        Item rejected = act(reviewer, requested, "CORRECTION_REJECT");
        assertEquals("CONFIRMED", rejected.status());
        frozen(rejected);
        Item requestedAgain = act(author, rejected, "CORRECTION_REQUEST");
        assertEquals(2L, ((Number) requestedAgain.data().get("correctionRound")).longValue());
        Item cancelled = act(author, requestedAgain, "CORRECTION_CANCEL");
        frozen(cancelled);
        Item ready =
                act(reviewer, act(author, cancelled, "CORRECTION_REQUEST"), "CORRECTION_APPROVE");
        Item declined = act(supplier, ready, "CORRECTION_DECLINE");
        assertEquals("CONFIRMED", declined.status());
        frozen(declined);
    }

    @Test
    void acknowledgementsAndExternalSettlementFailClosed() {
        Item original = bill();
        assertThrows(
                ResponseStatusException.class,
                () -> act(author, original, "CORRECTION_REQUEST", Map.of()));
        var data = new LinkedHashMap<>(original.data());
        data.put("paymentStatus", "PAID");
        Item paid = s.save(author, original, "CONFIRMED", original.owner(), data, "TEST_ONLY");
        assertThrows(ResponseStatusException.class, () -> act(author, paid, "CORRECTION_REQUEST"));
        frozen(paid);
        data.put("paymentStatus", "NOT_SENT");
        data.put("externalBillNo", "outside-123");
        Item sent = s.save(author, paid, "CONFIRMED", paid.owner(), data, "TEST_ONLY");
        assertThrows(ResponseStatusException.class, () -> act(author, sent, "CORRECTION_REQUEST"));
    }

    @Test
    void supplierIsolationAndRoleSeparation() {
        Item requested = act(author, bill(), "CORRECTION_REQUEST");
        assertThrows(
                ResponseStatusException.class, () -> act(reviewer, requested, "CORRECTION_CANCEL"));
        Item ready = act(reviewer, requested, "CORRECTION_APPROVE");
        for (User other :
                List.of(
                        new User("s2", "default", "s2", "另一服务商", "SUPPLIER", "SUP-2"),
                        new User("s3", "other", "s3", "跨企业服务商", "SUPPLIER", "SUP-1"),
                        reviewer))
            assertThrows(
                    ResponseStatusException.class, () -> act(other, ready, "CORRECTION_CONFIRM"));
        frozen(ready);
    }

    @Test
    void mismatchedAllocationRejectsBeforeAnyFeeIsReleased() {
        Item ready = act(reviewer, act(author, bill(), "CORRECTION_REQUEST"), "CORRECTION_APPROVE");
        List<Item> fees = fees(ready);
        var data = new LinkedHashMap<>(fees.get(1).data());
        data.put("allocationId", "unexpected-other-bill");
        s.save(author, fees.get(1), "CONFIRMED", fees.get(1).owner(), data, "TEST_ONLY");
        assertThrows(
                ResponseStatusException.class, () -> act(supplier, ready, "CORRECTION_CONFIRM"));
        assertEquals(ready.id(), text(s.find(author, fees.getFirst().id()).data(), "allocationId"));
        assertEquals("CORRECTION_CONFIRM", s.find(author, ready.id()).status());
    }

    @Test
    void duplicateSubmissionIsIdempotentAndStaleVersionCannotChangeState() {
        Item original = bill();
        String key = UUID.randomUUID().toString();
        var body =
                Map.<String, Object>of(
                        "version",
                        original.version(),
                        "reason",
                        "更正验收",
                        "unsettledConfirmed",
                        true);
        Item first =
                item(b.mutate(author, key, "bills", original.id(), "CORRECTION_REQUEST", body));
        Item replay =
                item(b.mutate(author, key, "bills", original.id(), "CORRECTION_REQUEST", body));
        assertEquals(first.version(), replay.version());
        assertThrows(
                ResponseStatusException.class, () -> act(author, original, "CORRECTION_REQUEST"));
        frozen(first);
    }
}
