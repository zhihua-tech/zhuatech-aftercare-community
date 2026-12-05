package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** 费用台账按同一条件汇总、分页和导出。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@RestController
@RequestMapping("/api/reports/settlement")
public class SettlementReports {
    private final Store s;
    private final Accounts accounts;
    private final Business business;
    static final Set<String> STATES =
            Set.of("DRAFT", "APPROVED", "CONFIRMED", "DISPUTED", "REJECTED", "PAID");
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public SettlementReports(Store s, Accounts accounts, Business business) {
        this.s = s;
        this.accounts = accounts;
        this.business = business;
    }

    record Filter(String sql, List<Object> args) {}
    // 零元与缺值分开。上限适用于单笔费用，不限制多笔求和。
    static final String KNOWN = "p.amount_value BETWEEN 0 AND 100000000";
    static final String KNOWN_SUM = "COALESCE(SUM(CASE WHEN " + KNOWN + " THEN p.amount_value ELSE 0 END),0)";
    static final String UNKNOWN_COUNT = "COUNT(*)-COUNT(CASE WHEN " + KNOWN + " THEN 1 END)";

    /** 每个目标沿用详情权限。联表查询使明细、导出在同一快照内读取实际归集状态。 */
    private String target(User u,String kind,String alias,String on,List<Object> args) {
        String visibility;
        if (business.readable(u,kind)) {
            args.add(u.tenant());
            args.add(kind);
            visibility="tenant=? AND kind=?"+s.scope(u,kind,args);
        } else visibility="1=0";
        return " LEFT JOIN (SELECT tenant,id,status FROM ac_record WHERE "+visibility+") "+alias
                +" ON "+alias+".tenant=f.tenant AND "+on;
    }

    private String detailSql(User u, Filter f, List<Object> args) {
        args.addAll(f.args());
        return "SELECT f.id,f.title,f.status,f.supplier,f.owner_id,f.created_at,p.payee_type,"
                +"CASE WHEN "+KNOWN+" THEN p.amount_value ELSE NULL END AS amount_value,p.record_id AS projection_id,"
                +"p.allocation_id,o.id AS visible_order,COALESCE(b.id,w.id) AS visible_allocation,"
                +"COALESCE(b.status,w.status) AS allocation_status, CASE WHEN f.status='CONFIRMED' AND p.allocation_id='' AND "
                +FeeSource.eligible("f")+" THEN 1 ELSE 0 END AS ready FROM (SELECT * FROM ac_record WHERE "+f.sql()+") f"
                +" LEFT JOIN ac_projection p ON p.record_id=f.id AND p.tenant=f.tenant"
                +" LEFT JOIN ac_reference r ON r.tenant=f.tenant AND r.source_id=f.id AND r.field_name='orderId'"
                +target(u,"orders","o","o.id=r.target_value",args)
                +target(u,"bills","b","b.id=p.allocation_id AND p.payee_type='SUPPLIER'",args)
                +target(u,"withdrawals","w","w.id=p.allocation_id AND p.payee_type='PERSON'",args)
                +" ORDER BY f.created_at DESC,f.id";
    }

    private static String col(java.sql.ResultSet r,String key) throws java.sql.SQLException {
        return Objects.toString(r.getString(key),"");
    }

    Filter filter(
            User user, String start, String end, String status, String payee, String supplier) {
        business.read(user, "fees");
        LocalDate from, until;
        try {
            from = LocalDate.parse(start);
            until = LocalDate.parse(end);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("请输入有效的起止日期");
        }
        check(
                !until.isBefore(from) && ChronoUnit.DAYS.between(from, until) <= 366,
                "查询区间须为 1 至 367 天");
        check(status.isEmpty() || STATES.contains(status), "费用状态无效");
        check(payee.isEmpty() || Set.of("PERSON", "SUPPLIER").contains(payee), "收款主体无效");
        check(supplier.length() <= 120, "服务商编号过长");
        List<Object> args =
                new ArrayList<>(
                        List.of(
                                user.tenant(),
                                "fees",
                                from.atStartOfDay(ZONE).toInstant().toEpochMilli(),
                                until.plusDays(1).atStartOfDay(ZONE).toInstant().toEpochMilli()));
        String sql =
                "tenant=? AND kind=? AND created_at>=? AND created_at<?"
                        + s.scope(user, "fees", args);
        if (!status.isEmpty()) {
            sql += " AND status=?";
            args.add(status);
        }
        if (!supplier.isEmpty()) {
            sql += " AND supplier=?";
            args.add(supplier);
        }
        if (!payee.isEmpty()) {
            sql += " AND id IN (SELECT record_id FROM ac_projection WHERE tenant=? AND payee_type=?)";
            args.add(user.tenant());
            args.add(payee);
        }
        return new Filter(sql, args);
    }

    @GetMapping
    @Transactional(
            readOnly = true,
            isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Object report(
            HttpServletRequest req,
            @RequestParam String start,
            @RequestParam String end,
            @RequestParam(defaultValue = "") String status,
            @RequestParam(defaultValue = "") String payee,
            @RequestParam(defaultValue = "") String supplier,
            @RequestParam(defaultValue = "1") int page) {
        User user = accounts.auth(req);
        check(page >= 1 && page <= 100000, "页码无效");
        Filter f = filter(user, start, end, status, payee, supplier);
        long count =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record WHERE " + f.sql(),
                        Long.class,
                        f.args().toArray());
        List<Object> args = new ArrayList<>();
        String rows=detailSql(user,f,args);
        args.add((page - 1) * 20);
        var items =
                s.db.query(
                        rows+" LIMIT 20 OFFSET ?",
                        (r,n)->{
                            var data=new LinkedHashMap<String,Object>(Map.of("payeeType",col(r,"payee_type"),
                                "orderId",col(r,"visible_order"),"allocated",!col(r,"allocation_id").isBlank(),
                                "allocationKnown",!col(r,"projection_id").isEmpty(),"allocationId",col(r,"visible_allocation"),
                                "allocationStatus",col(r,"allocation_status"),"ready",r.getBoolean("ready")));
                            data.put("amount",r.getBigDecimal("amount_value"));
                            return Map.of("id",col(r,"id"),"title",col(r,"title"),"status",col(r,"status"),
                                    "supplier",col(r,"supplier"),"createdAt",r.getLong("created_at"),"data",data);
                        },
                        args.toArray());
        var summary =
                s.db.query(
                        "SELECT r.status,COUNT(*) AS n,"+KNOWN_SUM+" AS total,"+UNKNOWN_COUNT+" AS unknown_count,"
                            + " COALESCE(SUM(CASE WHEN r.status='CONFIRMED' AND p.allocation_id='' AND "+FeeSource.eligible("r")+" THEN p.amount_value ELSE"
                            + " 0 END),0) AS unallocated FROM (SELECT * FROM ac_record WHERE "
                                + f.sql()
                                + ") r LEFT JOIN ac_projection p ON p.record_id=r.id AND"
                                + " p.tenant=r.tenant GROUP BY r.status ORDER BY r.status",
                        (r,n)->{
                            long unknown=r.getLong("unknown_count");
                            var row=new LinkedHashMap<String,Object>(Map.of("status",r.getString("status"),
                                    "count",r.getLong("n"),"knownAmount",r.getBigDecimal("total"),
                                    "unknownAmountCount",unknown,"unallocated",r.getBigDecimal("unallocated")));
                            row.put("amount",unknown==0?r.getBigDecimal("total"):null);
                            row.put("knownAmountText",r.getBigDecimal("total").toPlainString());
                            row.put("unallocatedText",r.getBigDecimal("unallocated").toPlainString());
                            return row;
                        },
                        f.args().toArray());
        return Map.of(
                "items",
                items,
                "total",
                count,
                "page",
                page,
                "pageSize",
                20,
                "summary",
                summary,
                "basis",
                "按费用创建时间（北京时间）筛选，不是收付款流水。可归集金额只计来源已关单、收款归属及金额有效、没有重复结费且尚未归集的已确认费用。");
    }

    @GetMapping("/export")
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public ResponseEntity<byte[]> export(
            HttpServletRequest req,
            @RequestParam String start,
            @RequestParam String end,
            @RequestParam(defaultValue = "") String status,
            @RequestParam(defaultValue = "") String payee,
            @RequestParam(defaultValue = "") String supplier) {
        User user = accounts.auth(req);
        // 工程师与服务商只能导出本人/本企业可见费用，不能通过导出扩大查询范围。
        Filter f = filter(user, start, end, status, payee, supplier);
        long count =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record WHERE " + f.sql(),
                        Long.class,
                        f.args().toArray());
        check(count <= 100000, "结果超过 100000 条，请缩小日期或状态范围后导出；没有截断数据");
        StringBuilder csv =
                new StringBuilder(
                        "\ufeff费用编号,费用名称,状态,收款主体,服务商编号,收款方编号,金额（元）,工单编号,归集单据编号,创建时间（北京时间）,关联工程师编号,归集情况,归集单据状态\r\n");
        List<Object> exportArgs=new ArrayList<>();
        s.db.query(
                detailSql(user,f,exportArgs),
                (org.springframework.jdbc.core.RowCallbackHandler)
                        r -> {
                            List<Object> cells =
                                    List.of(
                                            col(r,"id"), col(r,"title"), col(r,"status"),col(r,"payee_type"),
                                            col(r,"supplier"),col(r,col(r,"payee_type").equals("PERSON")?"owner_id":"supplier"),
                                            r.getBigDecimal("amount_value")==null?"待核对":r.getBigDecimal("amount_value").toPlainString(), col(r,"visible_order"),
                                            col(r,"visible_allocation"),
                                            Instant.ofEpochMilli(r.getLong("created_at"))
                                                    .atZone(ZONE)
                                                    .toLocalDateTime()
                                                    .toString(),col(r,"owner_id"),
                                            col(r,"projection_id").isEmpty()?"归集待核对":col(r,"allocation_id").isBlank()?(r.getBoolean("ready")?"可归集":col(r,"status").equals("CONFIRMED")?"来源待核对":"未归集"):"已归集",col(r,"allocation_status"));
                            csv.append(
                                            String.join(
                                                    ",",
                                                    cells.stream()
                                                            .map(v -> Api.csv(v.toString()))
                                                            .toList()))
                                    .append("\r\n");
                        },
                exportArgs.toArray());
        s.audit(
                user,
                "EXPORT_SETTLEMENT_REPORT",
                "fees",
                Map.of(),
                Map.of(
                        "start",
                        start,
                        "end",
                        end,
                        "status",
                        status,
                        "payee",
                        payee,
                        "supplier",
                        supplier,
                        "rows",
                        count));
        return ResponseEntity.ok()
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=settlement-report.csv")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv.toString().getBytes(StandardCharsets.UTF_8));
    }
}
