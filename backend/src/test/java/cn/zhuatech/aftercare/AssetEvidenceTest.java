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

/** 厂商凭证独立复核及负面结论联动。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:asset_evidence;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Evidence-Test-Password-382!"
        })
@Transactional
class AssetEvidenceTest {
    @Autowired Store s;
    @Autowired Business business;
    @Autowired AssetEvidenceApi api;
    @Autowired Workbench workbench;
    @Autowired WorkflowView workflow;
    final User author =
            new User("evidence-author", "default", "dispatcher", "测试调度", "DISPATCHER", "");
    final User admin = new User("evidence-admin", "default", "admin", "测试管理员", "ADMIN", "");
    final User reviewer =
            new User("evidence-reviewer", "default", "reviewer", "测试复核员", "REVIEWER", "");
    final User engineer =
            new User("evidence-engineer", "default", "engineer", "测试工程师", "ENGINEER", "SUP-1");

    LocalDate today() {
        return LocalDate.now(SettlementReports.ZONE);
    }

    Item item(Object value) {
        return s.mapper.convertValue(value, Item.class);
    }

    Item create(String kind, Map<String, Object> body) {
        return item(
                business.mutate(author, UUID.randomUUID().toString(), kind, null, "CREATE", body));
    }

    Item asset() {
        Item project =
                create("projects", Map.of("title", "凭证测试项目", "customer", "测试客户", "contact", "联系人"));
        Item contract =
                create(
                        "contracts",
                        Map.of(
                                "title",
                                "凭证测试合同",
                                "projectId",
                                project.id(),
                                "startDate",
                                today().minusDays(30).toString(),
                                "endDate",
                                today().plusDays(30).toString(),
                                "maxServices",
                                20,
                                "serviceScope",
                                "维修"));
        return create(
                "assets",
                Map.of(
                        "title",
                        "凭证测试档案",
                        "category",
                        "PRODUCT",
                        "serial",
                        UUID.randomUUID().toString(),
                        "manufacturer",
                        "测试制造商",
                        "contractId",
                        contract.id(),
                        "selfSold",
                        true));
    }

    String attachment(Item asset) {
        String id = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO ac_attachment VALUES (?,?,?,?,?,?,?,?,?)",
                id,
                asset.id(),
                "default",
                "test-evidence.pdf",
                "application/pdf",
                "%PDF-test".length(),
                "%PDF-test".getBytes(),
                author.id(),
                System.currentTimeMillis());
        return id;
    }

    Item act(User u, Item asset, String action, Map<String, Object> values) {
        var body = new LinkedHashMap<>(values);
        body.put("version", asset.version());
        body.put("reason", "测试凭证处理");
        return item(
                business.mutate(
                        u, UUID.randomUUID().toString(), "assets", asset.id(), action, body));
    }

    Map<String, Object> input(Item asset, String conclusion) {
        return Map.of(
                "issuer",
                "测试制造商服务中心",
                "reference",
                "DOC-" + UUID.randomUUID(),
                "conclusion",
                conclusion,
                "checkedDate",
                today().toString(),
                "validUntil",
                today().plusDays(30).toString(),
                "attachmentId",
                attachment(asset));
    }

    Item submit(Item asset, String conclusion) {
        return act(author, asset, "EVIDENCE_SUBMIT", input(asset, conclusion));
    }

    Item review(Item asset, String action) {
        return act(
                reviewer,
                asset,
                action,
                Map.of("evidenceId", text(asset.data(), "lastEvidenceId")));
    }

    Item order(Item asset) {
        return create(
                "orders",
                Map.of(
                        "title",
                        "凭证联动工单",
                        "assetId",
                        asset.id(),
                        "supplier",
                        "SUP-1",
                        "priority",
                        "NORMAL",
                        "contact",
                        "测试联系人",
                        "address",
                        "测试地址",
                        "problem",
                        "测试故障"));
    }

    @Test
    void submissionNeedsOwnAttachmentAndIndependentReviewWithAudit() {
        Item a = asset(), other = asset();
        var wrong = new LinkedHashMap<>(input(a, "AUTHENTIC"));
        wrong.put("attachmentId", attachment(other));
        assertThrows(ResponseStatusException.class, () -> act(author, a, "EVIDENCE_SUBMIT", wrong));
        assertEquals(0, AssetEvidence.count(s, author, a.id()));
        Item pending = submit(a, "AUTHENTIC");
        String id = text(pending.data(), "lastEvidenceId");
        assertThrows(
                ResponseStatusException.class,
                () ->
                        act(
                                new User(
                                        author.id(),
                                        author.tenant(),
                                        author.username(),
                                        author.name(),
                                        "ADMIN",
                                        ""),
                                pending,
                                "EVIDENCE_APPROVE",
                                Map.of("evidenceId", id)));
        Item approved = review(pending, "EVIDENCE_APPROVE");
        var summary = AssetEvidence.summary(s, reviewer, approved);
        assertEquals("REVIEWED_DOCUMENT", summary.get("reviewStatus"));
        assertEquals("AUTHENTIC", summary.get("conclusion"));
        assertEquals(false, summary.get("blocksNewService"));
        assertEquals(
                2,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE target_id=? AND action LIKE"
                            + " 'EVIDENCE_%_assets'",
                        Integer.class, a.id()));
        assertThrows(
                ResponseStatusException.class,
                () -> act(reviewer, pending, "EVIDENCE_REVOKE", Map.of("evidenceId", id)));
        assertEquals("NEW", order(approved).status());
    }

    @Test
    void negativeFindingBlocksNewOrdersAndCorrectionKeepsHistory() {
        Item negative = review(submit(asset(), "NOT_AUTHENTIC"), "EVIDENCE_APPROVE");
        String negativeId = text(negative.data(), "lastEvidenceId");
        var result = business.entitlement(author, negative, "");
        assertEquals(true, result.get("covered"));
        assertEquals(false, result.get("newServiceAllowed"));
        assertEquals(List.of("存在已复核的负面厂商凭证，请先核实处理"), result.get("serviceBlocks"));
        assertThrows(ResponseStatusException.class, () -> order(negative));
        assertTrue(((List<?>) workflow.describe(author, negative).get("next")).isEmpty());
        Item corrected = review(submit(negative, "AUTHENTIC"), "EVIDENCE_APPROVE");
        assertEquals("SUPERSEDED", s.find(admin, negativeId).status());
        assertEquals(2, AssetEvidence.count(s, admin, negative.id()));
        assertEquals("NEW", order(corrected).status());
        Item revoked = review(corrected, "EVIDENCE_REVOKE");
        assertEquals("NOT_REVIEWED", AssetEvidence.summary(s, admin, revoked).get("reviewStatus"));
        assertEquals("REVOKED", s.find(admin, text(revoked.data(), "lastEvidenceId")).status());
    }

    @Test
    void reviewedAuthenticityDoesNotGrantExpiredServiceEntitlement() {
        Item current = review(submit(asset(), "AUTHENTIC"), "EVIDENCE_APPROVE");
        Item contract = s.find(admin, text(current.data(), "contractId"));
        var data = new LinkedHashMap<>(contract.data());
        data.put("endDate", today().minusDays(1).toString());
        s.save(admin, contract, contract.status(), contract.owner(), data, "TEST_EXPIRE");
        var result = business.entitlement(author, current, "");
        assertEquals(false, result.get("covered"));
        assertEquals(false, result.get("newServiceAllowed"));
        assertEquals(List.of("合同已到期"), result.get("serviceBlocks"));
        assertEquals(
                "AUTHENTIC", s.map(s.json(result.get("manufacturerReview"))).get("conclusion"));
        assertThrows(ResponseStatusException.class, () -> order(current));
    }

    @Test
    void quotaExhaustionDoesNotAffectProofAndCancellationReleasesEntitlement() {
        Item a = asset();
        var contract = s.find(admin, text(a.data(), "contractId"));
        var data = new LinkedHashMap<>(contract.data());
        data.put("maxServices", 1);
        s.save(admin, contract, contract.status(), contract.owner(), data, "TEST_LIMIT");
        var active = order(a);
        var exhausted = business.entitlement(admin, a, "");
        assertEquals(0L, exhausted.get("remainingServices"));
        assertFalse((Boolean) exhausted.get("newServiceAllowed"));
        assertEquals(List.of("合同服务次数已用完或全部被工单占用"), exhausted.get("serviceBlocks"));
        assertThrows(ResponseStatusException.class, () -> order(a));
        business.mutate(admin, UUID.randomUUID().toString(), "orders", active.id(), "CANCEL",
                Map.of("version", active.version(), "reason", "测试取消释放权益"));
        var restored = business.entitlement(admin, a, "");
        assertEquals(1L, restored.get("remainingServices"));
        assertTrue((Boolean) restored.get("newServiceAllowed"));
    }

    @Test
    void submittedPhysicalCodeCannotBeIgnoredWhenVerifierIsUnconfigured() {
        var a = asset();
        var unconfigured = new Business(s,"",null);
        var result = unconfigured.entitlement(author,a,"label");
        assertEquals("NOT_CONFIGURED",result.get("authenticity"));
        assertEquals(true,result.get("covered"));
        assertEquals(false,result.get("newServiceAllowed"));
        assertThrows(ResponseStatusException.class,()->unconfigured.create(author,"orders",
                Map.of("title","未配置验码","assetId",a.id(),"serviceCode","label","supplier","SUP-1",
                        "priority","NORMAL","contact","现场","address","现场","problem","维修")));
        assertEquals(true,unconfigured.entitlement(author,a,"").get("newServiceAllowed"));
    }

    @Test
    void queuesPermissionsAndCrossAssetReferencesAreEnforced() {
        Item pending = submit(asset(), "INCONCLUSIVE"), other = asset();
        String id = text(pending.data(), "lastEvidenceId");
        assertEquals(1L, workbench.tasks(reviewer, "evidenceReview", 1).get("total"));
        assertThrows(ResponseStatusException.class, () -> api.list(engineer, pending.id(), 1));
        assertThrows(
                ResponseStatusException.class,
                () ->
                        api.list(
                                new User("foreign", "foreign", "foreign", "其他企业", "ADMIN", ""),
                                pending.id(),
                                1));
        assertThrows(
                ResponseStatusException.class,
                () -> act(reviewer, other, "EVIDENCE_APPROVE", Map.of("evidenceId", id)));
        assertThrows(
                ResponseStatusException.class,
                () -> act(author, pending, "EVIDENCE_APPROVE", Map.of("evidenceId", id)));
        review(pending, "EVIDENCE_REJECT");
        assertEquals(0L, workbench.tasks(reviewer, "evidenceReview", 1).get("total"));
        assertEquals("REJECTED", s.find(admin, id).status());
    }

    @Test
    void duplicatePendingAndManufacturerChangesCannotBypassReview() {
        Item pending = submit(asset(), "AUTHENTIC");
        assertThrows(ResponseStatusException.class, () -> submit(pending, "AUTHENTIC"));
        var update = new LinkedHashMap<>(pending.data());
        update.put("title", pending.title());
        update.put("manufacturer", "另一个制造商");
        assertThrows(ResponseStatusException.class, () -> act(author, pending, "UPDATE", update));
        Item cancelled =
                act(
                        author,
                        pending,
                        "EVIDENCE_CANCEL",
                        Map.of("evidenceId", text(pending.data(), "lastEvidenceId")));
        Item updated = act(author, cancelled, "UPDATE", update);
        assertEquals("另一个制造商", text(updated.data(), "manufacturer"));
    }

    @Test
    void datesExpiryAndReplayDoNotSilentlyChangeConclusions() {
        Item a = asset();
        var invalid = new LinkedHashMap<>(input(a, "AUTHENTIC"));
        invalid.put("checkedDate", today().plusDays(1).toString());
        assertThrows(
                ResponseStatusException.class, () -> act(author, a, "EVIDENCE_SUBMIT", invalid));
        var body = new LinkedHashMap<>(input(a, "AUTHENTIC"));
        body.put("version", a.version());
        body.put("reason", "幂等验收");
        String key = UUID.randomUUID().toString();
        Item first = item(business.mutate(author, key, "assets", a.id(), "EVIDENCE_SUBMIT", body));
        assertEquals(
                first.id(),
                item(business.mutate(author, key, "assets", a.id(), "EVIDENCE_SUBMIT", body)).id());
        assertEquals(1, AssetEvidence.count(s, author, a.id()));
        Item approved = review(first, "EVIDENCE_APPROVE");
        Item proof = s.find(admin, text(approved.data(), "lastEvidenceId"));
        var values = new LinkedHashMap<>(proof.data());
        values.put("checkedDate", today().minusDays(7).toString());
        values.put("validUntil", today().minusDays(1).toString());
        s.save(admin, proof, proof.status(), proof.owner(), values, "TEST_EXPIRE_PROOF");
        assertEquals("EXPIRED", AssetEvidence.summary(s, admin, approved).get("reviewStatus"));
    }

    @Test
    void inconclusiveDocumentCannotRemoveNegativeOrderBlock() {
        Item negative=review(submit(asset(),"NOT_AUTHENTIC"),"EVIDENCE_APPROVE");
        Item pending=submit(negative,"INCONCLUSIVE");
        assertThrows(ResponseStatusException.class,()->review(pending,"EVIDENCE_APPROVE"));
        assertTrue((Boolean)AssetEvidence.summary(s,admin,pending).get("blocksNewService"));
        assertThrows(ResponseStatusException.class,()->order(pending));
        var rejected=review(pending,"EVIDENCE_REJECT");
        assertEquals("NOT_AUTHENTIC",AssetEvidence.summary(s,admin,rejected).get("conclusion"));
    }

    @Test
    void aReplacedManualDocumentCannotBeApprovedOrUsedToOpenAnotherOrder(){
        var pending=submit(asset(),"AUTHENTIC");var proof=s.find(admin,text(pending.data(),"lastEvidenceId"));
        assertEquals(hash("%PDF-test"),text(proof.data(),"documentSha256"));
        String id=text(proof.data(),"attachmentId");
        s.db.update("UPDATE ac_attachment SET content=? WHERE id=?","%PDF-fake".getBytes(),id);
        assertThrows(ResponseStatusException.class,()->review(pending,"EVIDENCE_APPROVE"));
        s.db.update("UPDATE ac_attachment SET content=? WHERE id=?","%PDF-test".getBytes(),id);
        var ok=review(pending,"EVIDENCE_APPROVE");
        s.db.update("UPDATE ac_attachment SET content=? WHERE id=?","%PDF-fake".getBytes(),id);
        assertEquals("NEEDS_CHECK",AssetEvidence.summary(s,admin,ok).get("reviewStatus"));
        assertThrows(ResponseStatusException.class,()->order(ok));
    }

    @Test
    void oldManualDocumentsWithoutDigestNeverGetPromotedToNewVerifiedEvidence(){
        var pending=submit(asset(),"NOT_AUTHENTIC");var proof=s.find(admin,text(pending.data(),"lastEvidenceId"));
        var old=new LinkedHashMap<>(proof.data());old.remove("documentSha256");
        var historical=s.save(admin,proof,"PENDING",proof.owner(),old,"TEST_OLD");
        assertThrows(ResponseStatusException.class,()->review(pending,"EVIDENCE_APPROVE"));
        s.save(admin,historical,"APPROVED",proof.owner(),old,"TEST_HISTORIC_REVIEW");
        var summary=AssetEvidence.summary(s,admin,pending);
        assertEquals("LEGACY_DOCUMENT",summary.get("reviewStatus"));assertEquals(true,summary.get("blocksNewService"));
    }

    @Test
    void corruptOrMissingApprovedEvidenceBlocksNewServiceButHistoryIsReadable() {
        var a=review(submit(asset(),"AUTHENTIC"),"EVIDENCE_APPROVE");
        var proof=s.find(admin,text(a.data(),"lastEvidenceId"));
        var corrupt=new LinkedHashMap<>(proof.data());corrupt.put("validUntil","未知日期");
        var changed=s.save(admin,proof,"APPROVED",proof.owner(),corrupt,"TEST_BAD_DATE");
        assertEquals("NEEDS_CHECK",AssetEvidence.summary(s,admin,a).get("reviewStatus"));
        assertThrows(ResponseStatusException.class,()->order(a));
        var detached=new LinkedHashMap<>(proof.data());detached.put("attachmentId",UUID.randomUUID().toString());
        s.save(admin,changed,"APPROVED",changed.owner(),detached,"TEST_LOST_ATTACHMENT");
        assertEquals("NEEDS_CHECK",AssetEvidence.summary(s,admin,a).get("reviewStatus"));
        assertEquals(1L,api.list(reviewer,a.id(),1).get("total"));
        assertEquals("NOT_REVIEWED",AssetEvidence.summary(s,admin,review(a,"EVIDENCE_REVOKE")).get("reviewStatus"));
    }

    @Test
    void replacedLabelBindsTenantAndAssetAndCannotReopenOldCode() {
        var b=new Business(s,"local-test-label-secret-32-char-long",null);
        var a=asset();var data=new LinkedHashMap<>(a.data());data.put("title",a.title());data.put("serial",UUID.randomUUID().toString());
        var issued=b.create(author,"assets",data);String original=text(issued.data(),"verificationCode");
        assertTrue(original.startsWith("AC2."));
        assertEquals("VERIFIED_INTERNAL",b.entitlement(author,issued,original).get("authenticity"));
        var outsider=new User("other","other","other","隔离用户","ADMIN","");
        assertEquals("INVALID",AssetLabels.verify(s,"local-test-label-secret-32-char-long",outsider,issued,original));
        var copied=s.insert(author,"assets","复制档案","ACTIVE","","",issued.data());
        assertEquals("INVALID",b.entitlement(author,copied,original).get("authenticity"));
        var input=Map.<String,Object>of("reason","原标签损坏","version",issued.version());
        assertThrows(ResponseStatusException.class,()->b.act(reviewer,issued,"REISSUE_LABEL",input));
        var key=UUID.randomUUID().toString();
        var updated=item(b.mutate(author,key,"assets",issued.id(),"REISSUE_LABEL",input));
        assertEquals(updated,item(b.mutate(author,key,"assets",issued.id(),"REISSUE_LABEL",input)));
        var current=text(updated.data(),"verificationCode");
        assertNotEquals(original,current);
        assertEquals(false,b.entitlement(author,updated,original).get("newServiceAllowed"));
        assertEquals(true,b.entitlement(author,updated,current).get("newServiceAllowed"));
        assertFalse(b.list(author,"assets",1,"","").toString().contains(current));
        assertFalse(AssetLabels.visible(updated,false).toString().contains(current));
        assertFalse(AuditTrail.redact(Map.of("data",updated.data())).toString().contains(current));
    }

    @Test
    void uniqueRecordedLegacyLabelCanBeUsedButAmbiguousOrUnissuedCannot() throws Exception {
        var a=asset();String key="synthetic-legacy-label-secret";
        var h=javax.crypto.Mac.getInstance("HmacSHA256");
        h.init(new javax.crypto.spec.SecretKeySpec(key.getBytes(java.nio.charset.StandardCharsets.UTF_8),"HmacSHA256"));
        var code=HexFormat.of().formatHex(h.doFinal(text(a.data(),"serial").getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertEquals("INVALID",AssetLabels.verify(s,key,author,a,code));
        var d=new LinkedHashMap<>(a.data());d.put("verificationCode",code);
        var legacy=s.save(author,a,"ACTIVE",a.owner(),d,"TEST_LEGACY");
        assertEquals("VERIFIED_INTERNAL",AssetLabels.verify(s,key,author,legacy,code));
        s.insert(new User("other","other","other","隔离用户","ADMIN",""),"assets","同号旧档案","ACTIVE","","",d);
        assertEquals("REISSUE_REQUIRED",AssetLabels.verify(s,key,author,legacy,code));
        assertFalse(new Business(s,key,null).entitlement(author,legacy,code).get("newServiceAllowed").equals(true));
    }
}
