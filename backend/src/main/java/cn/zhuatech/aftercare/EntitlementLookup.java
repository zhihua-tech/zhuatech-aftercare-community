package cn.zhuatech.aftercare;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

/** 工单建单候选的查询投影，不代替实际建单鉴权。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
public final class EntitlementLookup {
    private EntitlementLookup() {}
    public static final String INSERT = "INSERT INTO ac_coverage_lookup "
            + "(tenant,record_id,self_sold,start_day,end_day,max_services,negative_proof) VALUES (?,?,?,?,?,?,?)";

    public static boolean relevant(String kind) {
        return "assets".equals(kind) || "contracts".equals(kind) || "assetEvidence".equals(kind);
    }

    public static Object[] values(String tenant, String id, String kind, Map<?,?> data) {
        Long start = null, end = null, limit = null;
        if ("contracts".equals(kind)) {
            try {
                start = LocalDate.parse(String.valueOf(data.get("startDate"))).toEpochDay();
                end = LocalDate.parse(String.valueOf(data.get("endDate"))).toEpochDay();
                long n = new BigDecimal(String.valueOf(data.get("maxServices"))).longValueExact();
                if (n >= 1 && n <= 1000000) limit = n;
            } catch (java.time.DateTimeException | NumberFormatException | ArithmeticException invalidHistory) {
                // 历史资料不完整时排除建单候选，保留原始档案供核对。
                limit = null;
            }
        }
        return new Object[]{tenant, id, Boolean.TRUE.equals(data.get("selfSold")) ? 1 : 0,
                start, end, limit, "NOT_AUTHENTIC".equals(data.get("conclusion")) ? 1 : 0};
    }

    /** 外层使用 ac_record（服务档案）；按上海业务日期，合同额度为全合同共享。 */
    static String availableForOrder() {
        return " AND EXISTS (SELECT 1 FROM ac_coverage_lookup a WHERE a.tenant=ac_record.tenant"
                + " AND a.record_id=ac_record.id AND a.self_sold=1)"
                + " AND EXISTS (SELECT 1 FROM ac_reference ar JOIN ac_record c ON c.id=ar.target_value"
                + " AND c.tenant=ar.tenant JOIN ac_coverage_lookup t ON t.record_id=c.id AND t.tenant=c.tenant"
                + " WHERE ar.tenant=ac_record.tenant AND ar.source_id=ac_record.id AND ar.field_name='contractId'"
                + " AND c.kind='contracts' AND c.status='ACTIVE' AND ? BETWEEN t.start_day AND t.end_day"
                + RecordOptions.activeProject("c")
                + " AND t.max_services>(SELECT COUNT(*) FROM ac_reference r JOIN ac_record o"
                + " ON o.id=r.source_id AND o.tenant=r.tenant WHERE r.tenant=c.tenant AND r.target_value=c.id"
                + " AND r.field_name='contractId' AND o.kind='orders' AND o.status<>'CANCELLED'))"
                + " AND NOT EXISTS (SELECT 1 FROM ac_reference er JOIN ac_record e"
                + " ON e.tenant=er.tenant AND e.id=er.source_id JOIN ac_coverage_lookup v"
                + " ON v.record_id=e.id AND v.tenant=e.tenant WHERE er.tenant=ac_record.tenant"
                + " AND er.target_value=ac_record.id AND er.field_name='assetId' AND e.kind='assetEvidence'"
                + " AND e.status='APPROVED' AND v.negative_proof=1)"
                + " AND 1>=(SELECT COUNT(*) FROM ac_reference er JOIN ac_record e ON e.tenant=er.tenant AND e.id=er.source_id"
                + " WHERE er.tenant=ac_record.tenant AND er.target_value=ac_record.id AND er.field_name='assetId'"
                + " AND e.kind='assetEvidence' AND e.status='APPROVED')";
    }
}
