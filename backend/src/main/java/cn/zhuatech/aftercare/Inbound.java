package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** 标准外部工单及项目合同接入：整批原子写入、签名、事件去重。知华科技 https://www.zhuatech.cn/ */
@RestController
public class Inbound {
    final Store s;
    final Business business;
    final String secret;
    final IntegrationAccess access;

    public Inbound(
            Store s,
            Business business,
            @Value("${app.integration-secret}") String secret,
            IntegrationAccess access) {
        this.s = s;
        this.business = business;
        this.secret = secret;
        this.access = access;
    }

    @PostMapping("/api/integrations/inbound")
    @Transactional
    public Object accept(
            @RequestHeader("X-Timestamp") String timestamp,
            @RequestHeader("X-Signature") String signature,
            @RequestBody String raw)
            throws Exception {
        verify("/api/integrations/inbound", timestamp, signature, raw);
        return process(raw);
    }

    void verify(String path, String timestamp, String signature, String raw) throws Exception {
        if (access.configured()) {
            access.verify(path, "write", timestamp, signature, raw);
            return;
        }
        allow(secret.length() >= 32);
        check(raw.length() <= 200000, "批次过大");
        check(timestamp.matches("[0-9]{10,12}"), "签名时间无效");
        long ts = Long.parseLong(timestamp), now = System.currentTimeMillis() / 1000;
        check(ts >= now - 300 && ts <= now + 300, "签名时间已过期");
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String expected =
                HexFormat.of()
                        .formatHex(
                                mac.doFinal(
                                        (timestamp + "." + raw).getBytes(StandardCharsets.UTF_8)));
        allow(
                java.security.MessageDigest.isEqual(
                        expected.getBytes(StandardCharsets.UTF_8),
                        signature.getBytes(StandardCharsets.UTF_8)));
    }

    @Transactional
    public Object process(String raw) {
        var input = InboundPayload.read(raw);
        InboundPayload.envelope(input,false);
        String source = required(input, "source", 80);
        Object events = input.get("events");
        check(events instanceof List<?>, "events 必须是数组");
        var list = (List<?>) events;
        check(!list.isEmpty() && list.size() <= 100, "每批 1—100 条");
        s.lock();
        User system = new User("integration", "default", source, "外部系统", "ADMIN", "");
        List<Object> results = new ArrayList<>();
        for (int index = 0; index < list.size(); index++) {
            try {
                Object event = list.get(index);
                var item = InboundPayload.object(event,"事件格式错误");
                check(Set.of("externalId","kind","operation","revision","data").containsAll(item.keySet()),
                        "事件包含不支持的字段");
                check(item.get("externalId") instanceof String && item.get("kind") instanceof String,
                        "外部编号和业务类型必须为字符串");
                String external = required(item, "externalId", 120),
                        kind = required(item, "kind", 30);
                check(Set.of("projects", "contracts", "orders").contains(kind), "仅接收项目、合同及工单");
                var supplied = InboundPayload.object(item.get("data"),"缺少数据");
                Set<String> allowedFields =
                        switch (kind) {
                            case "projects" -> Set.of("title", "customer", "contact", "status");
                            case "contracts" ->
                                    Set.of(
                                            "title",
                                            "projectId",
                                            "externalProjectId",
                                            "startDate",
                                            "endDate",
                                            "maxServices",
                                            "serviceScope",
                                            "status");
                            default ->
                                    Set.of(
                                            "title",
                                            "assetId",
                                            "problem",
                                            "address",
                                            "contact",
                                            "priority",
                                            "supplier",
                                            "channelId");
                        };
                var unknown = new TreeSet<>(supplied.keySet());
                unknown.removeAll(allowedFields);
                check(unknown.isEmpty(), "存在不支持的业务字段：" + String.join(",", unknown));
                for(var field:supplied.entrySet()){
                    boolean numeric=field.getKey().equals("maxServices") && field.getValue() instanceof Number;
                    check(numeric||field.getValue() instanceof String,"业务字段格式无效：" + field.getKey());
                }
                if(item.containsKey("operation")) check(item.get("operation") instanceof String,"operation 必须为字符串");
                boolean upsert = "UPSERT".equals(text(item, "operation"));
                check(text(item, "operation").isEmpty() || upsert, "operation 仅支持 UPSERT 或省略（新增）");
                check(!upsert || !kind.equals("orders"), "工单必须按实际业务流程处理，不能由外部覆盖状态");
                check(upsert || (!supplied.containsKey("status") && !item.containsKey("revision")),
                        "状态和版本只能在项目/合同 UPSERT 中传入；新增事件请去掉 status 和 revision");
                long revision = upsert ? Business.integer(item, "revision", 1, Long.MAX_VALUE) : 0;
                String digest = hash(s.json(InboundPayload.ordered(event)));
                var existing =
                        s.db.queryForList(
                                "SELECT record_id,digest FROM ac_external WHERE source=? AND"
                                        + " external_id=?",
                                source,
                                external);
                if (!existing.isEmpty()) {
                    Object priorDigest = existing.getFirst().get("digest");
                    boolean legacyExact = !digest.equals(priorDigest) && hash(s.json(item)).equals(priorDigest);
                    if (legacyExact) {
                        // 历史仅保存原序摘要，首次完全吻合后升级；不能凭同名记录推测旧正文。
                        s.db.update("UPDATE ac_external SET digest=? WHERE source=? AND external_id=?",
                                digest,source,external);
                    }
                    if (!legacyExact && !digest.equals(priorDigest)) {
                        check(upsert, "同一外部事件内容不一致；请使用新事件号");
                        Item old = s.find(system, existing.getFirst().get("record_id").toString());
                        check(old.kind().equals(kind), "外部编号已绑定其他类型记录");
                        check(old.data().containsKey("externalRevision"), "原记录不是版本同步数据，不能覆盖");
                        check(
                                revision
                                        > Business.integer(
                                                old.data(), "externalRevision", 1, Long.MAX_VALUE),
                                "同步版本过旧或同版本内容冲突");
                        var data = resolveReferences(system, source, supplied);
                        Item updated = updateMaster(system, old, data, revision);
                        s.db.update(
                                "UPDATE ac_external SET digest=? WHERE source=? AND external_id=?",
                                digest,
                                source,
                                external);
                        results.add(
                                Map.of(
                                        "externalId",
                                        external,
                                        "id",
                                        updated.id(),
                                        "duplicate",
                                        false,
                                        "updated",
                                        true,
                                        "revision",
                                        revision));
                        continue;
                    }
                    results.add(
                            Map.of(
                                    "externalId",
                                    external,
                                    "id",
                                    existing.getFirst().get("record_id"),
                                    "duplicate",
                                    true));
                    continue;
                }
                var data = resolveReferences(system, source, supplied);
                Item created = upsert ? business.createSyncedMaster(system,kind,data,syncStatus(data))
                        : business.create(system, kind, data);
                var origin = new LinkedHashMap<>(created.data());
                origin.put("externalSource", source);
                origin.put("externalId", external);
                if (upsert) origin.put("externalRevision", revision);
                String initialStatus = upsert ? syncStatus(data) : created.status();
                created =
                        s.save(
                                system,
                                created,
                                initialStatus,
                                created.owner(),
                                origin,
                                "EXTERNAL_REFERENCE");
                s.db.update(
                        "INSERT INTO ac_external VALUES (?,?,?,?)",
                        source,
                        external,
                        created.id(),
                        digest);
                s.audit(
                        system,
                        "INBOUND",
                        created.id(),
                        Map.of(),
                        Map.of("source", source, "event", external));
                results.add(Map.of("externalId", external, "id", created.id(), "duplicate", false));
            } catch (org.springframework.web.server.ResponseStatusException ex) {
                throw new org.springframework.web.server.ResponseStatusException(
                        ex.getStatusCode(),
                        "第 " + (index + 1) + " 条事件：" + Objects.toString(ex.getReason(), "业务校验失败"));
            } catch (IllegalArgumentException | java.time.DateTimeException ex) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST,
                        "第 " + (index + 1) + " 条事件：字段格式、数字或日期无效");
            }
        }
        return Map.of("results", results);
    }

    Map<String, Object> resolveReferences(User u, String source, Map<String, Object> input) {
        var data = new LinkedHashMap<>(input);
        String externalProject = text(data, "externalProjectId");
        if (!externalProject.isEmpty()) {
            check(text(data, "projectId").isEmpty(), "projectId 与 externalProjectId 不能同时传入");
            var refs =
                    s.db.queryForList(
                            "SELECT record_id FROM ac_external WHERE source=? AND external_id=?",
                            source,
                            externalProject);
            check(!refs.isEmpty(), "外部项目尚未同步：" + externalProject);
            Item project = s.find(u, refs.getFirst().get("record_id").toString());
            check(project.kind().equals("projects"), "外部项目编号类型错误");
            data.put("projectId", project.id());
        }
        return data;
    }

    String syncStatus(Map<String, Object> data) {
        String status = text(data, "status");
        if (status.isEmpty()) status = "ACTIVE";
        check(Set.of("ACTIVE", "DISABLED").contains(status), "同步主数据状态仅支持 ACTIVE/DISABLED");
        return status;
    }

    Item updateMaster(User u, Item old, Map<String, Object> input, long revision) {
        String title = required(input, "title", 200), status = syncStatus(input);
        var data = new LinkedHashMap<>(old.data());
        if (old.kind().equals("projects")) {
            data.put("customer", required(input, "customer", 200));
            data.put("contact", required(input, "contact", 200));
        } else {
            String project = required(input, "projectId", 36);
            check(project.equals(text(old.data(), "projectId")), "合同不能换绑项目，请新建合同");
            Item parent = business.related(u, project, "projects");
            check(!status.equals("ACTIVE") || parent.status().equals("ACTIVE"), "所属项目已停用，合同不能生效");
            LocalDate start = LocalDate.parse(required(input, "startDate", 10)),
                    end = LocalDate.parse(required(input, "endDate", 10));
            check(!end.isBefore(start), "合同结束日期早于开始日期");
            long max = Business.integer(input, "maxServices", 1, 1000000);
            check(
                    status.equals("DISABLED")
                            || max
                                    >= s.referenceCount(
                                            u, "orders", "contractId", old.id(), "CANCELLED"),
                    "服务次数不能少于已使用及已占用次数");
            data.put("startDate", start.toString());
            data.put("endDate", end.toString());
            data.put("maxServices", max);
            data.put("serviceScope", required(input, "serviceScope", 1000));
        }
        data.put("externalRevision", revision);
        return s.saveNamed(u, old, title, status, old.owner(), data, "EXTERNAL_MASTER_UPDATE");
    }
}
