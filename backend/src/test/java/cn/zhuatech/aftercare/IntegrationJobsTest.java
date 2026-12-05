package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.CompletableFuture;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** 接入失败持久化、整批回滚、版本同步与权限。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:integration_jobs;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Integration-Test-Password-382!",
            "app.integration-secret=integration-jobs-test-secret-123456789"
        })
class IntegrationJobsTest {
    @LocalServerPort int port;
    @Autowired Store s;
    @Autowired Accounts accounts;
    @Autowired Business business;
    final HttpClient http = HttpClient.newHttpClient();

    HttpResponse<String> send(String path, String body, String token) throws Exception {
        var req =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path))
                        .header("Content-Type", "application/json");
        if (token != null) req.header("Authorization", "Bearer " + token);
        if (body != null) req.POST(HttpRequest.BodyPublishers.ofString(body));
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }

    String token(String role) {
        String id =
                accounts.add(
                        "u" + UUID.randomUUID().toString(),
                        "测试",
                        "Integration-Test-Password-382!",
                        role,
                        "",
                        "ACTIVE");
        String token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO ac_session VALUES (?,?,?)",
                hash(token),
                id,
                System.currentTimeMillis() + 600000);
        return token;
    }

    HttpResponse<String> signed(String path, Map<String, Object> input) throws Exception {
        return signedRaw(path,s.json(input));
    }

    HttpResponse<String> signedRaw(String path,String raw) throws Exception {
        String ts = Long.toString(System.currentTimeMillis() / 1000);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(
                new SecretKeySpec(
                        "integration-jobs-test-secret-123456789".getBytes(StandardCharsets.UTF_8),
                        "HmacSHA256"));
        String signature =
                HexFormat.of()
                        .formatHex(mac.doFinal((ts + "." + raw).getBytes(StandardCharsets.UTF_8)));
        return http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path))
                        .header("Content-Type", "application/json")
                        .header("X-Timestamp", ts)
                        .header("X-Signature", signature)
                        .POST(HttpRequest.BodyPublishers.ofString(raw))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    Map<String, Object> project(String id, String title) {
        return Map.of(
                "externalId",
                id,
                "kind",
                "projects",
                "data",
                Map.of("title", title, "customer", "企业", "contact", "联系人"));
    }

    Map<String, Object> jobBody(String source, String batch, List<?> events) {
        return Map.of("source", source, "batchId", batch, "events", events);
    }

    Map<String, Object> body(HttpResponse<String> r, int status) {
        assertEquals(status, r.statusCode(), r.body());
        return s.map(r.body());
    }

    @Test
    void transportOnlyChangesReplaySameBatchAndRecordButEventOrderRemainsSignificant() throws Exception {
        String source="transport-"+UUID.randomUUID(), path="/integrations/jobs";
        String event="{\"externalId\":\"p\",\"kind\":\"projects\",\"data\":{\"title\":\"项目\",\"customer\":\"企业\",\"contact\":\"联系人\"}}";
        String reordered="{\"data\":{\"contact\":\"联系人\",\"customer\":\"企业\",\"title\":\"项目\"},\"kind\":\"projects\",\"externalId\":\"p\"}";
        String raw="{\"batchId\":\"b\",\"source\":\""+source+"\",\"events\":["+event+","+event.replace("\"p\"","\"q\"")+"]}";
        String equivalent="{ \"events\": ["+reordered+", "+reordered.replace("\"p\"","\"q\"")+"] ,\"source\":\""+source+"\",   \"batchId\":\"b\"}";
        var original=body(signedRaw(path,raw),202);
        assertEquals("SUCCEEDED",original.get("status"));
        var replay=body(signedRaw(path,equivalent),202);
        assertEquals(original.get("id"),replay.get("id"));assertEquals(1,replay.get("attempts"));
        body(signedRaw(path,equivalent.replace("\"q\"","\"r\"")),400);
        body(signedRaw(path,equivalent.replace("\"p\"","\"swap\"").replace("\"q\"","\"p\"").replace("\"swap\"","\"q\"")),400);
        var next=body(signedRaw(path,equivalent.replace("\"b\"","\"c\"")),202);
        assertEquals("SUCCEEDED",next.get("status"));
        assertTrue(((List<?>)((Map<?,?>)next.get("result")).get("results")).stream()
                .allMatch(r->Boolean.TRUE.equals(((Map<?,?>)r).get("duplicate"))));
        assertEquals(2,s.db.queryForObject("SELECT COUNT(*) FROM ac_external WHERE source=?",Integer.class,source));
        // 模拟升级前仅保存旧序摘要的记录，不可通过假设字段顺序接受有差异的重放。
        s.db.update("UPDATE ac_external SET digest=? WHERE source=? AND external_id='p'",hash(s.json(s.map(event))),source);
        body(signedRaw("/integrations/inbound","{\"source\":\""+source+"\",\"events\":["+event+"]}"),200);
        body(signedRaw("/integrations/inbound","{\"source\":\""+source+"\",\"events\":["+reordered+"]}"),200);
        body(signedRaw("/integrations/inbound","{\"source\":\""+source+"\",\"events\":["+event.replace("项目","改单")+"]}"),400);
    }

    @Test
    void changedStoredInputCannotDriveRetryOrDetailsAndBadReceiptDoesNotBlockOtherBatches() throws Exception {
        String source="proof-"+UUID.randomUUID(),admin=token("ADMIN"),path="/integrations/jobs";
        var tracked=body(signed(path,jobBody(source,"b",List.of(Map.of("kind","unknown")))),202);
        String detail=path+"/"+tracked.get("id");
        var payload=s.json(jobBody(source,"b",List.of(project("unexpected","不应被导入"))));
        s.db.update("UPDATE ac_integration_job SET payload=? WHERE id=?",payload,tracked.get("id"));
        var shown=body(send(detail,null,admin),200);
        assertEquals(false,shown.get("inputVerified"));assertFalse(shown.toString().contains("不应被导入"));
        var intent=s.json(Map.of("reason","重新核对","version",tracked.get("version")));
        body(send(detail+"/retry",intent,admin),400);
        assertEquals(1,((Map<?,?>)body(send(detail,null,admin),200).get("item")).get("attempts"));
        assertEquals("CANCELLED",body(send(detail+"/cancel",intent,admin),200).get("status"));
        var valid=body(signed(path,jobBody(source,"c",List.of(project("legit","已入库项目")))),202);
        s.db.update("UPDATE ac_integration_job SET result_json='truncated' WHERE id=?",valid.get("id"));
        var history=body(send(path+"/"+valid.get("id"),null,admin),200);
        assertEquals(true,history.get("inputVerified"));assertEquals(true,history.get("receiptIncomplete"));
        assertTrue(((List<?>)history.get("records")).isEmpty());
        assertEquals(2,body(send(path+"?source="+source,null,admin),200).get("total"));
        assertEquals(1,s.db.queryForObject("SELECT COUNT(*) FROM ac_external WHERE source=?",Integer.class,source));
    }

    @Test
    void signedAmbiguousOrMistypedFieldsCannotCreateOrPartiallyWriteRecords() throws Exception {
        String source="typed-"+UUID.randomUUID(),path="/integrations/jobs";
        String valid=s.json(jobBody(source,"b",List.of(project("p","项目"))));
        body(signedRaw(path,valid.replace("\"externalId\":","\"externalId\":\"ambiguous\",\"externalId\":")),400);
        body(signedRaw(path,valid+" {}"),400);body(signedRaw(path,"null"),400);
        assertEquals(0,s.db.queryForObject("SELECT COUNT(*) FROM ac_integration_job WHERE source=?",Integer.class,source));
        var invalid=Map.of("externalId","q","kind","projects","data",Map.of("title",List.of("错误"),"customer","企业","contact","联系人"));
        var failed=body(signed(path,jobBody(source,"bad-type",List.of(project("first","应回滚"),invalid))),202);
        assertEquals("FAILED",failed.get("status"));assertTrue(failed.get("error_text").toString().contains("第 2 条事件"));
        String fractional=valid.replace("\"externalId\":","\"operation\":\"UPSERT\",\"revision\":1.0000000000000001,\"externalId\":");
        body(signedRaw("/integrations/inbound",fractional),400);
        assertEquals(0,s.db.queryForObject("SELECT COUNT(*) FROM ac_external WHERE source=?",Integer.class,source));
    }

    @Test
    void validChineseBatchMayExceedOneMysqlTextWithoutLosingDataOrRetryReceipt() throws Exception {
        String source="utf8-"+UUID.randomUUID(), value="维".repeat(160);
        List<Object> events=new ArrayList<>();
        for(int i=0;i<55;i++)events.add(Map.of("externalId","p"+i,"kind","projects",
                "data",Map.of("title",value+i,"customer",value,"contact",value)));
        String raw=s.json(jobBody(source,"big",events));
        assertTrue(raw.getBytes(StandardCharsets.UTF_8).length>65535);
        var job=body(signedRaw("/integrations/jobs",raw),202);
        assertEquals("SUCCEEDED",job.get("status"));assertEquals(55,((List<?>)((Map<?,?>)job.get("result")).get("results")).size());
        assertEquals(job.get("id"),body(signedRaw("/integrations/jobs"," "+raw),202).get("id"));
        assertEquals(raw,s.db.queryForObject("SELECT payload FROM ac_integration_job WHERE id=?",String.class,job.get("id")));
    }

    @Test
    void originalReceiptIsNotLiveStatusAndRepeatedEventsKeepTheirPositions() throws Exception {
        String source="trace-"+UUID.randomUUID(),admin=token("ADMIN");
        var event=project("same","隔离项目");
        var batch=body(signed("/integrations/jobs",jobBody(source,"trace",List.of(event,event))),202);
        String path="/integrations/jobs/"+batch.get("id");
        var rows=(List<?>)body(send(path,null,admin),200).get("records");
        assertEquals(2,rows.size());
        var first=(Map<?,?>)rows.getFirst();var second=(Map<?,?>)rows.getLast();
        assertEquals("CREATED",first.get("outcome"));assertEquals("DUPLICATE",second.get("outcome"));
        assertEquals(2,second.get("eventNo"));assertEquals(first.get("id"),second.get("id"));
        User actor=new User("qa","default","qa","回归","ADMIN","");
        var original=s.find(actor,first.get("id").toString());
        s.save(actor,original,"DISABLED",original.owner(),original.data(),"TEST_LIVE_STATUS");
        rows=(List<?>)body(send(path,null,admin),200).get("records");
        assertEquals("DISABLED",((Map<?,?>)rows.getFirst()).get("status"));
        // 映射缺失时保留原回执，但不允许按回执里的旧编号直接跳转。
        s.db.update("DELETE FROM ac_external WHERE source=? AND external_id=?",source,"same");
        rows=(List<?>)body(send(path,null,admin),200).get("records");
        assertFalse(((Map<?,?>)rows.getFirst()).containsKey("id"));
        assertEquals("CREATED",((Map<?,?>)rows.getFirst()).get("outcome"));
    }

    @Test
    void onlyExpiredFinalRunningLeaseCanBeCancelledWithCurrentVersion() throws Exception {
        String source="last-"+UUID.randomUUID(),admin=token("ADMIN");
        var batch=body(signed("/integrations/jobs",jobBody(source,"last",List.of(Map.of("externalId","x","kind","unsupported","data",Map.of())))),202);
        Object id=batch.get("id");String path="/integrations/jobs/"+id;
        String reason=s.json(Map.of("version",batch.get("version"),"reason","进程中断经核实后结束"));
        s.db.update("UPDATE ac_integration_job SET status='RUNNING',lease_until=0,attempts=9 WHERE id=?",id);
        assertEquals(400,send(path+"/cancel",reason,admin).statusCode());
        s.db.update("UPDATE ac_integration_job SET attempts=10,lease_until=? WHERE id=?",System.currentTimeMillis()+60000,id);
        assertEquals(400,send(path+"/cancel",reason,admin).statusCode());
        s.db.update("UPDATE ac_integration_job SET lease_until=0 WHERE id=?",id);
        s.db.update("UPDATE ac_integration_attempt SET attempt_no=10,status='RUNNING',finished_at=0 WHERE job_id=?",id);
        assertEquals(true,body(send(path,null,admin),200).get("exhaustedLease"));
        assertEquals(409,send(path+"/cancel",s.json(Map.of("version",0,"reason","旧版本")),admin).statusCode());
        assertEquals(403,send(path+"/cancel",reason,token("ENGINEER")).statusCode());
        assertEquals("CANCELLED",body(send(path+"/cancel",reason,admin),200).get("status"));
        var detail=body(send(path,null,admin),200);
        var attempt=(Map<?,?>)((List<?>)detail.get("attempts")).getFirst();
        assertEquals("INTERRUPTED",attempt.get("status"));assertTrue(((Number)attempt.get("finished_at")).longValue()>0);
        assertTrue(((List<?>)detail.get("records")).isEmpty());
    }

    @Test
    void unknownFieldsAreRejectedWithEventIndexWithoutPartialWrite() throws Exception {
        String source = "strict-" + UUID.randomUUID();
        var unknown =
                Map.of(
                        "externalId",
                        "bad-field",
                        "kind",
                        "projects",
                        "data",
                        Map.of(
                                "title",
                                "不能静默忽略",
                                "customer",
                                "甲",
                                "contact",
                                "乙",
                                "unexpectedValue",
                                "reject-this-field"));
        var failed =
                body(
                        signed(
                                "/integrations/jobs",
                                jobBody(
                                        source,
                                        "unknown-fields",
                                        List.of(project("first", "应回滚"), unknown))),
                        202);
        assertEquals("FAILED", failed.get("status"));
        assertTrue(failed.get("error_text").toString().contains("第 2 条事件"));
        assertTrue(failed.get("error_text").toString().contains("unexpectedValue"));
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_external WHERE source=?", Integer.class, source));
    }

    @Test
    void unversionedEventCannotSilentlyIgnoreExplicitStatusOrRevision() throws Exception {
        String source = "unversioned-" + UUID.randomUUID();
        var disabled = Map.of("externalId", "p", "kind", "projects", "data", Map.of(
                "title", "未版本化停用", "customer", "甲", "contact", "乙", "status", "DISABLED"));
        var batch = body(signed("/integrations/jobs",
                jobBody(source, "invalid-status", List.of(project("first", "应回滚"), disabled))), 202);
        assertEquals("FAILED", batch.get("status"));
        assertTrue(batch.get("error_text").toString().contains("第 2 条事件"));
        assertTrue(batch.get("error_text").toString().contains("UPSERT"));
        var revisionOnly = new LinkedHashMap<>(project("p", "版本字段无操作类型"));
        revisionOnly.put("revision", 1);
        var rejected = body(signed("/integrations/inbound",
                Map.of("source", source, "events", List.of(revisionOnly))), 400);
        assertTrue(rejected.get("error").toString().contains("UPSERT"));
        assertEquals(0, s.db.queryForObject(
                "SELECT COUNT(*) FROM ac_external WHERE source=?", Integer.class, source));
    }

    @Test
    void failureRollsBackWholeBatchThenRetryResolvesDependency() throws Exception {
        String source = "retry-" + UUID.randomUUID();
        String admin = token("ADMIN");
        var contract =
                Map.of(
                        "externalId",
                        "contract",
                        "kind",
                        "contracts",
                        "data",
                        Map.of(
                                "title",
                                "关联合同",
                                "externalProjectId",
                                "dependency",
                                "startDate",
                                "2026-01-01",
                                "endDate",
                                "2027-12-31",
                                "maxServices",
                                50,
                                "serviceScope",
                                "维修"));
        var input = jobBody(source, "batch", List.of(project("first", "本批项目"), contract));
        var failed = body(signed("/integrations/jobs", input), 202);
        assertEquals("FAILED", failed.get("status"));
        assertTrue(failed.get("error_text").toString().contains("第 2 条事件"));
        assertEquals(1, failed.get("attempts"));
        assertFalse(failed.containsKey("payload"));
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_external WHERE source=?", Integer.class, source));
        var repeat = body(signed("/integrations/jobs", input), 202);
        assertEquals(failed.get("id"), repeat.get("id"));
        assertEquals(1, repeat.get("attempts"));
        var inputChanged = jobBody(source, "batch", List.of(project("first", "修改数据")));
        assertEquals(400, signed("/integrations/jobs", inputChanged).statusCode());
        body(
                signed(
                        "/integrations/inbound",
                        Map.of(
                                "source",
                                source,
                                "events",
                                List.of(project("dependency", "补齐依赖项目")))),
                200);
        String path = "/integrations/jobs/" + failed.get("id");
        assertEquals(
                403,
                send(
                                path + "/retry",
                                s.json(Map.of("version", failed.get("version"), "reason", "已补依赖")),
                                token("ENGINEER"))
                        .statusCode());
        var success =
                body(
                        send(
                                path + "/retry",
                                s.json(Map.of("version", failed.get("version"), "reason", "已补依赖")),
                                admin),
                        200);
        assertEquals("SUCCEEDED", success.get("status"));
        assertEquals(2, success.get("attempts"));
        assertEquals(
                3,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_external WHERE source=?", Integer.class, source));
        assertEquals(
                409,
                send(
                                path + "/retry",
                                s.json(Map.of("version", failed.get("version"), "reason", "过期重试")),
                                admin)
                        .statusCode());
        var detail = body(send(path, null, admin), 200);
        assertEquals(2, ((List<?>) detail.get("attempts")).size());
        assertEquals(403, send(path, null, token("SUPPLIER")).statusCode());
        assertEquals(401, send(path, null, null).statusCode());
    }

    @Test
    void revisionsUpdateContractAndStopEntitlementWithoutOverwritingOrders() throws Exception {
        String source = "revision-" + UUID.randomUUID();
        var p = new LinkedHashMap<>(project("p", "项目原名"));
        p.put("operation", "UPSERT");
        p.put("revision", 1);
        var contractData =
                new LinkedHashMap<String, Object>(
                        Map.of(
                                "title",
                                "服务合同",
                                "externalProjectId",
                                "p",
                                "startDate",
                                LocalDate.now().minusDays(2).toString(),
                                "endDate",
                                LocalDate.now().plusDays(2).toString(),
                                "maxServices",
                                20,
                                "serviceScope",
                                "维修"));
        var c =
                new LinkedHashMap<String, Object>(
                        Map.of(
                                "externalId",
                                "c",
                                "kind",
                                "contracts",
                                "operation",
                                "UPSERT",
                                "revision",
                                1,
                                "data",
                                contractData));
        var initial =
                body(signed("/integrations/jobs", jobBody(source, "initial", List.of(p, c))), 202);
        assertEquals("SUCCEEDED", initial.get("status"));
        var filtered = body(send("/entities/contracts?summary=true&q=" + source, null, token("ADMIN")), 200);
        assertEquals(1, ((Number) filtered.get("total")).intValue());
        assertTrue(filtered.get("items").toString().contains("服务合同"));
        String contractId =
                s.db.queryForObject(
                        "SELECT record_id FROM ac_external WHERE source=? AND external_id='c'",
                        String.class,
                        source);
        User admin = new User("integration-test", "default", "test", "测试", "ADMIN", "");
        Item asset =
                (Item)
                        business.mutate(
                                admin,
                                UUID.randomUUID().toString(),
                                "assets",
                                null,
                                "CREATE",
                                Map.of(
                                        "title",
                                        "设备",
                                        "contractId",
                                        contractId,
                                        "serial",
                                        UUID.randomUUID().toString(),
                                        "category",
                                        "PRODUCT",
                                        "selfSold",
                                        true,
                                        "manufacturer",
                                        "测试"));
        assertEquals(true, business.entitlement(admin, asset, "").get("covered"));
        contractData.put("status", "DISABLED");
        contractData.put("title", "已撤销服务合同");
        c.put("revision", 2);
        var changed =
                body(signed("/integrations/jobs", jobBody(source, "changed", List.of(c))), 202);
        assertEquals("SUCCEEDED", changed.get("status"));
        assertEquals(false, business.entitlement(admin, asset, "").get("covered"));
        assertEquals(List.of("服务合同已停用"),
                business.entitlement(admin, asset, "").get("serviceBlocks"));
        assertEquals("已撤销服务合同", s.find(admin, contractId).title());
        c.put("revision", 1);
        assertEquals(
                "FAILED",
                body(signed("/integrations/jobs", jobBody(source, "stale", List.of(c))), 202)
                        .get("status"));
        assertEquals(
                2, ((Number) s.find(admin, contractId).data().get("externalRevision")).intValue());
        var forbidden =
                Map.of(
                        "externalId",
                        "o",
                        "kind",
                        "orders",
                        "operation",
                        "UPSERT",
                        "revision",
                        1,
                        "data",
                        Map.of("title", "错误工单"));
        assertEquals(
                "FAILED",
                body(
                                signed(
                                        "/integrations/jobs",
                                        jobBody(source, "order-update", List.of(forbidden))),
                                202)
                        .get("status"));
    }

    @Test
    void cancelIsVersionedAndConcurrentReplayCreatesOneBatch() throws Exception {
        String source = "parallel-" + UUID.randomUUID();
        var input = jobBody(source, "same", List.of(project("p", "并发项目")));
        List<CompletableFuture<HttpResponse<String>>> tasks = new ArrayList<>();
        for (int i = 0; i < 4; i++)
            tasks.add(
                    CompletableFuture.supplyAsync(
                            () -> {
                                try {
                                    return signed("/integrations/jobs", input);
                                } catch (Exception e) {
                                    throw new RuntimeException(e);
                                }
                            }));
        for (var t : tasks) body(t.join(), 202);
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_integration_job WHERE source=?",
                        Integer.class,
                        source));
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_external WHERE source=?", Integer.class, source));
        var bad =
                body(
                        signed(
                                "/integrations/jobs",
                                jobBody(
                                        source,
                                        "bad",
                                        List.of(
                                                Map.of(
                                                        "externalId",
                                                        "b",
                                                        "kind",
                                                        "stock",
                                                        "data",
                                                        Map.of())))),
                        202);
        String token = token("ADMIN"), path = "/integrations/jobs/" + bad.get("id");
        var cancelled =
                body(
                        send(
                                path + "/cancel",
                                s.json(Map.of("version", bad.get("version"), "reason", "来源字段错误")),
                                token),
                        200);
        assertEquals("CANCELLED", cancelled.get("status"));
        assertEquals(
                400,
                send(
                                path + "/retry",
                                s.json(
                                        Map.of(
                                                "version",
                                                cancelled.get("version"),
                                                "reason",
                                                "不能重试")),
                                token)
                        .statusCode());
    }
}
