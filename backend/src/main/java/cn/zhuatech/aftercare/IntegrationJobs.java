package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** 接入批次持久化与可审计重试，失败不留下半批业务。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@RestController
@RequestMapping("/api/integrations/jobs")
public class IntegrationJobs {
    final Store s;
    final Accounts accounts;
    final Inbound inbound;
    final TransactionTemplate tx;

    public IntegrationJobs(
            Store s, Accounts a, Inbound inbound, PlatformTransactionManager manager) {
        this.s = s;
        accounts = a;
        this.inbound = inbound;
        tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @PostMapping
    public ResponseEntity<?> submit(
            @RequestHeader("X-Timestamp") String timestamp,
            @RequestHeader("X-Signature") String signature,
            @RequestBody String raw)
            throws Exception {
        inbound.verify("/api/integrations/jobs", timestamp, signature, raw);
        Map<String, Object> body = InboundPayload.read(raw);
        InboundPayload.envelope(body,true);
        String source = required(body, "source", 80), key = required(body, "batchId", 120);
        check(
                body.get("events") instanceof List<?> events
                        && !events.isEmpty()
                        && events.size() <= 100,
                "每批 1—100 条事件");
        User actor = new User("integration", "default", source, "外部系统", "ADMIN", "");
        Map<String, Object> job =
                tx.execute(
                        t -> {
                            s.lock();
                            var existing =
                                    s.db.queryForList(
                                            "SELECT * FROM ac_integration_job WHERE tenant=? AND"
                                                    + " source=? AND request_key=?",
                                            actor.tenant(),
                                            source,
                                            key);
                            if (!existing.isEmpty()) {
                                check(
                                        InboundPayload.sameBatch(existing.getFirst(),raw,body),
                                        "同一批次编号的内容不可修改，请提交新批次");
                                return existing.getFirst();
                            }
                            long pending =
                                    s.db.queryForObject(
                                            "SELECT COUNT(*) FROM ac_integration_job WHERE tenant=?"
                                                + " AND status IN ('PENDING','RUNNING','FAILED')",
                                            Long.class,
                                            actor.tenant());
                            check(pending < 10000, "未完成接入批次过多，请先处理积压");
                            String id = UUID.randomUUID().toString();
                            long now = System.currentTimeMillis();
                            s.db.update(
                                    "INSERT INTO ac_integration_job VALUES"
                                            + " (?,?,?,?,?,?,'PENDING',0,0,?,?,0,'','{}')",
                                    id,
                                    actor.tenant(),
                                    source,
                                    key,
                                    hash(raw),
                                    raw,
                                    now,
                                    now);
                            s.audit(
                                    actor,
                                    "INTEGRATION_ENQUEUE",
                                    id,
                                    Map.of(),
                                    Map.of("source", source, "batchId", key));
                            return job(actor, id);
                        });
        // 重放只返回既有结果，不自动重试失败批次，也不重复增加处理次数。
        if ("PENDING".equals(job.get("status"))) {
            try {
                job = run(actor, job.get("id").toString(), number(job, "version"), "首次处理");
            } catch (ResponseStatusException conflict) {
                if (conflict.getStatusCode().value() != 409) throw conflict;
                job = job(actor, job.get("id").toString());
            }
        }
        return ResponseEntity.accepted().body(view(job));
    }

    Map<String, Object> job(User actor, String id) {
        var rows =
                s.db.queryForList(
                        "SELECT * FROM ac_integration_job WHERE id=? AND tenant=?",
                        id,
                        actor.tenant());
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "接入批次不存在");
        return rows.getFirst();
    }

    static long number(Map<String, Object> m, String key) {
        return ((Number) m.get(key)).longValue();
    }

    static boolean exhaustedLease(Map<String,Object> job,long now) {
        return "RUNNING".equals(job.get("status")) && number(job,"attempts")>=10
                && number(job,"lease_until")<now;
    }

    Map<String, Object> view(Map<String, Object> row) {
        var output = new LinkedHashMap<>(row);
        output.remove("payload");
        output.remove("payload_hash");
        Object rawResult=output.remove("result_json");
        try {
            var value=InboundPayload.read(Objects.toString(rawResult,""));
            output.put("result",value);
        } catch(ResponseStatusException invalid){
            output.put("result",Map.of());
            output.put("resultIncomplete",true);
        }
        return output;
    }

    User authorized(HttpServletRequest req) {
        User u = accounts.auth(req);
        allow(u.is("ADMIN"));
        return u;
    }

    @GetMapping
    public Object list(
            HttpServletRequest req,
            @RequestParam(defaultValue = "") String status,
            @RequestParam(defaultValue = "") String source,
            @RequestParam(defaultValue = "1") int page) {
        User u = authorized(req);
        check(page >= 1 && page <= 100000, "页码无效");
        check(
                status.isEmpty()
                        || Set.of("PENDING", "RUNNING", "FAILED", "SUCCEEDED", "CANCELLED")
                                .contains(status),
                "任务状态无效");
        check(source.length() <= 80, "来源名称过长");
        String where = "tenant=?";
        List<Object> args = new ArrayList<>(List.of(u.tenant()));
        if (!status.isBlank()) {
            where += " AND status=?";
            args.add(status);
        }
        if (!source.isBlank()) {
            where += " AND source=?";
            args.add(source);
        }
        long total =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_integration_job WHERE " + where,
                        Long.class,
                        args.toArray());
        args.add((page - 1) * 20);
        var rows =
                s.db.queryForList(
                        "SELECT id,tenant,source,request_key,status,attempts,version,created_at,updated_at,"
                                + "lease_until,error_text,result_json FROM ac_integration_job WHERE "
                                + where
                                + " ORDER BY created_at DESC,id LIMIT 20 OFFSET ?",
                        args.toArray());
        return Map.of(
                "items",
                rows.stream().map(this::view).toList(),
                "total",
                total,
                "page",
                page,
                "pageSize",
                20);
    }

    @GetMapping("/{id}")
    @org.springframework.transaction.annotation.Transactional(readOnly=true,
            isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Object detail(HttpServletRequest req, @PathVariable String id) {
        User u = authorized(req);
        var j = job(u, id);
        var verified=InboundPayload.recorded(j);
        var input=verified.orElse(Map.of());
        var summary=view(j);
        var result=(Map<?,?>)summary.get("result");
        boolean incomplete=Boolean.TRUE.equals(summary.get("resultIncomplete"))
                || ("SUCCEEDED".equals(j.get("status")) && (! (result.get("results") instanceof List<?> receipts)
                || !(input.get("events") instanceof List<?> events) || receipts.size()!=events.size()));
        return Map.of(
                "item",
                summary,
                "input",
                input,
                "inputVerified",verified.isPresent(),
                "receiptIncomplete",incomplete,
                "records",verified.isEmpty()||incomplete?List.of():records(u,j,input),
                "exhaustedLease",exhaustedLease(j,System.currentTimeMillis()),
                "attempts",
                s.db.queryForList(
                        "SELECT * FROM ac_integration_attempt WHERE job_id=? ORDER BY attempt_no"
                                + " DESC",
                        id));
    }

    /** 回执保留事件顺序；当前状态只认同租户、来源、外部编号、类型和原单编号都吻合的映射。 */
    List<Map<String,Object>> records(User u,Map<String,Object> job,Map<String,Object> input) {
        if (!"SUCCEEDED".equals(job.get("status"))) return List.of();
        Object raw=s.map(job.get("result_json").toString()).get("results");
        if (!(raw instanceof List<?> results) || !(input.get("events") instanceof List<?> events)
                || results.size()>100 || results.isEmpty()) return List.of();
        var ids=new HashSet<String>();
        for(var r:results) if(r instanceof Map<?,?> m && m.get("id") instanceof String id) ids.add(id);
        var args=new ArrayList<Object>(List.of(u.tenant(),job.get("source")));
        args.addAll(ids);
        var live=new HashMap<String,Map<String,Object>>();
        if(!ids.isEmpty()) for(var row:s.db.queryForList("SELECT e.external_id,r.id,r.kind,r.title,r.status FROM ac_external e"
                +" JOIN ac_record r ON r.id=e.record_id WHERE r.tenant=? AND e.source=? AND r.id IN ("
                +String.join(",",Collections.nCopies(ids.size(),"?"))+")",args.toArray()))
            live.put(row.get("external_id").toString(),row);
        var rows=new ArrayList<Map<String,Object>>();
        for(int i=0;i<results.size();i++){
            Map<?,?> r=results.get(i) instanceof Map<?,?> m ? m : Map.of();
            Map<?,?> event=i<events.size() && events.get(i) instanceof Map<?,?> m ? m : Map.of();
            String external=Objects.toString(r.get("externalId"),"");
            var row=new LinkedHashMap<String,Object>();
            row.put("eventNo",i+1); row.put("externalId",external);
            row.put("outcome",Boolean.TRUE.equals(r.get("duplicate"))?"DUPLICATE":Boolean.TRUE.equals(r.get("updated"))?"UPDATED":"CREATED");
            var actual=live.get(external);
            if(actual!=null && external.equals(Objects.toString(event.get("externalId"),"").strip()) && Objects.equals(r.get("id"),actual.get("id"))
                    && Objects.equals(Objects.toString(event.get("kind"),"").strip(),actual.get("kind"))
                    && Set.of("orders","projects","contracts").contains(actual.get("kind"))){
                for(String k:List.of("id","kind","title","status")) row.put(k,actual.get(k));
            }
            rows.add(row);
        }
        return rows;
    }

    @PostMapping("/{id}/retry")
    public Object retry(
            HttpServletRequest req,
            @PathVariable String id,
            @RequestBody Map<String, Object> body) {
        User u = authorized(req);
        String reason = required(body, "reason", 1000);
        return view(
                run(
                        u,
                        id,
                        Business.integer(body, "version", 0, Long.MAX_VALUE),
                        reason,
                        () -> authorized(req)));
    }

    @PostMapping("/{id}/cancel")
    public Object cancel(
            HttpServletRequest req,
            @PathVariable String id,
            @RequestBody Map<String, Object> body) {
        authorized(req);
        String reason = required(body, "reason", 1000);
        return accounts.write(
                req,
                u -> {
                    allow(u.is("ADMIN"));
                    var old = job(u, id);
                    checkVersion(old, Business.integer(body, "version", 0, Long.MAX_VALUE));
                    long now=System.currentTimeMillis();
                    boolean exhausted=exhaustedLease(old,now);
                    check(Set.of("PENDING", "FAILED").contains(old.get("status")) || exhausted,
                            "只能取消待处理、失败或最后一次处理已超时的批次");
                    if(exhausted) s.db.update("UPDATE ac_integration_attempt SET status='INTERRUPTED',finished_at=?,"
                            +"error_text='最后一次处理超时，管理员结束批次' WHERE job_id=? AND status='RUNNING'",now,id);
                    s.db.update(
                            "UPDATE ac_integration_job SET"
                                + " status='CANCELLED',version=version+1,lease_until=0,updated_at=? WHERE id=?",
                            now,
                            id);
                    s.audit(u, "INTEGRATION_CANCEL", id, view(old), Map.of("reason", reason));
                    return view(job(u, id));
                });
    }

    void checkVersion(Map<String, Object> job, long version) {
        if (number(job, "version") != version)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "批次已变化，请刷新后重试");
    }

    Map<String, Object> run(User actor, String id, long version, String reason) {
        return run(actor, id, version, reason, () -> {});
    }

    Map<String, Object> run(
            User actor, String id, long version, String reason, Runnable authorization) {
        Map<String, Object> claimed =
                tx.execute(
                        t -> {
                            s.lock();
                            authorization.run();
                            var old = job(actor, id);
                            checkVersion(old, version);
                            check(InboundPayload.recorded(old).isPresent(),"接入原文与留存摘要或批次归属不符，不能重新处理；请核对来源");
                            String state = old.get("status").toString();
                            check(
                                    Set.of("PENDING", "FAILED", "RUNNING").contains(state),
                                    "该批次不能重试");
                            check(
                                    !state.equals("RUNNING")
                                            || number(old, "lease_until")
                                                    < System.currentTimeMillis(),
                                    "批次正在处理中");
                            check(number(old, "attempts") < 10, "已达到 10 次处理上限，请排查原因后提交新批次");
                            long now = System.currentTimeMillis();
                            if (state.equals("RUNNING"))
                                s.db.update(
                                        "UPDATE ac_integration_attempt SET"
                                            + " status='INTERRUPTED',finished_at=?,error_text='处理中断，已重新领取'"
                                            + " WHERE job_id=? AND status='RUNNING'",
                                        now,
                                        id);
                            s.db.update(
                                    "UPDATE ac_integration_job SET"
                                        + " status='RUNNING',attempts=attempts+1,version=version+1,updated_at=?,lease_until=?,error_text=''"
                                        + " WHERE id=?",
                                    now,
                                    now + 300000,
                                    id);
                            var current = job(actor, id);
                            s.db.update(
                                    "INSERT INTO ac_integration_attempt VALUES"
                                            + " (?,?,?,?,?,0,'RUNNING','')",
                                    UUID.randomUUID().toString(),
                                    id,
                                    number(current, "attempts"),
                                    actor.id(),
                                    now);
                            s.audit(
                                    actor,
                                    "INTEGRATION_PROCESS",
                                    id,
                                    view(old),
                                    Map.of("attempt", current.get("attempts"), "reason", reason));
                            return current;
                        });
        try {
            return tx.execute(
                    t -> {
                        s.lock();
                        var current = job(actor, id);
                        checkVersion(current, number(claimed, "version"));
                        check(InboundPayload.recorded(current).isPresent(),"接入原文校验未通过，未写入业务单据");
                        Object result = inbound.process(current.get("payload").toString());
                        finish(actor, id, claimed, "SUCCEEDED", "", result);
                        return job(actor, id);
                    });
        } catch (RuntimeException e) {
            String message =
                    e instanceof ResponseStatusException r && r.getReason() != null
                            ? r.getReason()
                            : "接入数据或服务处理异常，请核对字段、日期和关联数据后重试";
            String safe = message.length() > 1000 ? message.substring(0, 1000) : message;
            return tx.execute(
                    t -> {
                        s.lock();
                        var current = job(actor, id);
                        if (number(current, "version") == number(claimed, "version")
                                && "RUNNING".equals(current.get("status")))
                            finish(actor, id, claimed, "FAILED", safe, Map.of());
                        return job(actor, id);
                    });
        }
    }

    void finish(
            User actor,
            String id,
            Map<String, Object> claimed,
            String state,
            String error,
            Object result) {
        long now = System.currentTimeMillis();
        s.db.update(
                "UPDATE ac_integration_job SET"
                    + " status=?,version=version+1,updated_at=?,lease_until=0,error_text=?,result_json=?"
                    + " WHERE id=?",
                state,
                now,
                error,
                s.json(result),
                id);
        s.db.update(
                "UPDATE ac_integration_attempt SET status=?,finished_at=?,error_text=? WHERE"
                        + " job_id=? AND attempt_no=?",
                state,
                now,
                error,
                id,
                number(claimed, "attempts"));
        s.audit(
                actor,
                "INTEGRATION_RESULT",
                id,
                Map.of(),
                Map.of("status", state, "attempt", claimed.get("attempts"), "error", error));
    }
}
