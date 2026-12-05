package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 外部工单、合同接入的无歧义 JSON 和重试比较，不改变报文签名。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
final class InboundPayload {
    private InboundPayload() {}
    private static final JsonMapper PARSER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    @SuppressWarnings("unchecked")
    static Map<String,Object> read(String raw) {
        check(raw != null && raw.length() <= 200000, "批次过大");
        try {
            var value = PARSER.readValue(raw, Map.class);
            check(value != null, "请求内容须为单一 JSON 对象");
            return value;
        } catch (JacksonException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求须为单一 JSON 对象，不能有重复字段或尾随内容");
        }
    }

    // 只忽略对象字段顺序和排版；数组顺序、值类型、空值与字段缺省都是业务内容。
    static Object ordered(Object value) {
        if (value instanceof Map<?,?> m) {
            var sorted = new TreeMap<String,Object>();
            m.forEach((key, field) -> sorted.put((String)key, ordered(field)));
            return sorted;
        }
        if (value instanceof List<?> l) return l.stream().map(InboundPayload::ordered).toList();
        return value;
    }

    static void envelope(Map<String,Object> body, boolean batch) {
        check(Set.of("source","events","batchId").containsAll(body.keySet()),"接入正文包含不支持的字段");
        check(body.get("source") instanceof String,"source 必须为字符串");
        if(batch || body.containsKey("batchId")) check(body.get("batchId") instanceof String,"batchId 必须为字符串");
    }

    @SuppressWarnings("unchecked")
    static Map<String,Object> object(Object value,String error) {
        check(value instanceof Map<?,?>,error);
        return (Map<String,Object>)value;
    }

    static boolean sameBatch(Map<String,Object> row, String raw, Map<String,Object> body) {
        String stored = Objects.toString(row.get("payload"), "");
        if (!hash(stored).equals(row.get("payload_hash"))) return false;
        if (raw.equals(stored)) return true;
        try {
            return body.equals(read(stored));
        } catch (ResponseStatusException invalidLegacy) {
            return false;
        }
    }

    static Optional<Map<String,Object>> recorded(Map<String,Object> job) {
        String raw=Objects.toString(job.get("payload"),"");
        if(!hash(raw).equals(job.get("payload_hash"))) return Optional.empty();
        try {
            var input=read(raw);
            return Objects.equals(job.get("source"),text(input,"source"))
                    && Objects.equals(job.get("request_key"),text(input,"batchId"))
                    && input.get("events") instanceof List<?> list && !list.isEmpty() && list.size()<=100
                    ? Optional.of(input) : Optional.empty();
        } catch(ResponseStatusException invalid){return Optional.empty();}
    }
}
