package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * 接入方按自己的外部编号读取处理结果；不返回内部账号、联系方式、付款或附件内容。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
@RestController
@RequestMapping("/api/integrations/query")
public class IntegrationQuery {
    final Store s;
    final IntegrationAccess access;

    public IntegrationQuery(Store s, IntegrationAccess access) {
        this.s = s;
        this.access = access;
    }

    static List<String> identifiers(Map<String, Object> body, String field, Set<String> keys) {
        check(keys.containsAll(body.keySet()), "查询包含未支持的字段");
        check(body.get(field) instanceof List<?>, field + " 必须是数组");
        List<?> values = (List<?>) body.get(field);
        check(!values.isEmpty() && values.size() <= 50, "每次查询1至50个编号");
        List<String> result = new ArrayList<>();
        for (Object value : values) {
            check(value instanceof String, "编号必须为字符串");
            String id = value.toString();
            check(!id.isBlank() && id.equals(id.strip()) && id.length() <= 120, "编号无效");
            check(!result.contains(id), "编号不能重复");
            result.add(id);
        }
        return result;
    }

    @PostMapping("/records")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object records(
            @RequestHeader("X-Timestamp") String timestamp,
            @RequestHeader("X-Signature") String signature,
            @RequestBody String raw)
            throws Exception {
        String source =
                access.verify("/api/integrations/query/records", "read", timestamp, signature, raw);
        var body = s.map(raw);
        var ids = identifiers(body, "externalIds", Set.of("source", "kind", "externalIds"));
        String kind = required(body, "kind", 30);
        check(Set.of("projects", "contracts", "orders").contains(kind), "仅查询项目、合同及工单");
        List<Object> results = new ArrayList<>();
        for (String external : ids) {
            var rows =
                    s.db.query(
                            "SELECT r.* FROM ac_external e JOIN ac_record r ON r.id=e.record_id"
                                + " WHERE e.source=? AND e.external_id=? AND r.tenant='default' AND"
                                + " r.kind=?",
                            (r, n) -> s.row(r),
                            source,
                            external,
                            kind);
            if (rows.isEmpty()) {
                results.add(Map.of("externalId", external, "found", false));
                continue;
            }
            var item = rows.getFirst();
            var value = new LinkedHashMap<String, Object>();
            value.put("externalId", external);
            value.put("found", true);
            value.put("kind", item.kind());
            value.put("title", item.title());
            value.put("status", item.status());
            value.put("version", item.version());
            value.put("updatedAt", item.updatedAt());
            value.put("createdAt", item.createdAt());
            var detail = new LinkedHashMap<String, Object>();
            if (kind.equals("contracts")) {
                for (String key : List.of("startDate", "endDate", "maxServices", "serviceScope"))
                    if (item.data().containsKey(key)) detail.put(key, item.data().get(key));
            } else if (kind.equals("orders")) {
                for (String key : List.of("priority", "appointmentStart", "appointmentEnd"))
                    if (item.data().containsKey(key)) detail.put(key, item.data().get(key));
                // 只回传采购/运营方已复核关闭的正式报告，不暴露待审核草稿及内部审批意见。
                if (item.status().equals("CLOSED")) {
                    var approved = ApprovedReport.find(s, "default", item);
                    detail.put("reportAvailable", approved.isPresent());
                    detail.put("closedAt", approved.isPresent() ? approved.get().closedAt() : null);
                    approved.ifPresent(snapshot -> {
                        var report = snapshot.content();
                        for (String key : List.of("report", "hours", "distance"))
                            if (report.containsKey(key)) detail.put(key, report.get(key));
                        if (snapshot.versioned()) detail.put("reportRevision", report.get("revision"));
                    });
                }
            }
            value.put("data", detail);
            results.add(value);
        }
        return Map.of("source", source, "items", results, "queriedAt", System.currentTimeMillis());
    }

    @PostMapping("/jobs")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object jobs(
            @RequestHeader("X-Timestamp") String timestamp,
            @RequestHeader("X-Signature") String signature,
            @RequestBody String raw)
            throws Exception {
        String source =
                access.verify("/api/integrations/query/jobs", "read", timestamp, signature, raw);
        var ids = identifiers(s.map(raw), "batchIds", Set.of("source", "batchIds"));
        List<Object> results = new ArrayList<>();
        for (String id : ids) {
            var rows =
                    s.db.queryForList(
                            "SELECT status,attempts,version,created_at,updated_at,error_text FROM"
                                + " ac_integration_job WHERE tenant='default' AND source=? AND"
                                + " request_key=?",
                            source,
                            id);
            if (rows.isEmpty()) {
                results.add(Map.of("batchId", id, "found", false));
                continue;
            }
            var row = rows.getFirst();
            var answer=new LinkedHashMap<String,Object>(
                    Map.of(
                            "batchId",
                            id,
                            "found",
                            true,
                            "status",
                            row.get("status"),
                            "attempts",
                            row.get("attempts"),
                            "version",
                            row.get("version"),
                            "createdAt",
                            row.get("created_at"),
                            "updatedAt",
                            row.get("updated_at")));
            if("FAILED".equals(row.get("status"))) {
                // 只回传本批事件位置；原错误可能包含客户数据或内部标识，不直接外发。
                var position=java.util.regex.Pattern.compile("^第 ([1-9][0-9]{0,2}) 条事件：")
                        .matcher(Objects.toString(row.get("error_text"),""));
                if(position.find() && Integer.parseInt(position.group(1))<=100)
                    answer.put("failedEventNo",Integer.parseInt(position.group(1)));
            }
            results.add(answer);
        }
        return Map.of("source", source, "items", results, "queriedAt", System.currentTimeMillis());
    }
}
