package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** 完整且有明确上限的筛选导出。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@RestController
public class RecordExports {
    final Store s;
    final Accounts accounts;
    final Business business;

    public RecordExports(Store s, Accounts accounts, Business business) {
        this.s = s;
        this.accounts = accounts;
        this.business = business;
    }

    @GetMapping(value = "/api/export/{kind}", produces = "text/csv;charset=UTF-8")
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public ResponseEntity<String> export(
            HttpServletRequest req,
            @PathVariable String kind,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "") String status) {
        User u = accounts.auth(req);
        business.read(u, kind);
        allow(u.is("ADMIN", "FINANCE", "REVIEWER"));
        var filter = new RecordSearch(s, u, kind, q, status);
        long count =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record" + filter.where,
                        Long.class,
                        filter.args.toArray());
        check(count <= 100000, "导出超过 100000 条，请缩小名称或状态筛选范围后重试；未生成不完整文件");
        var columns = columns(kind);
        StringBuilder out = new StringBuilder("\ufeff编号,名称,状态,版本,服务商,创建时间（北京时间）,更新时间（北京时间）");
        columns.forEach(c -> out.append(',').append(Api.csv(c[1])));
        out.append("\r\n");
        s.db.query(
                "SELECT * FROM ac_record" + filter.where + " ORDER BY created_at DESC,id",
                (RowCallbackHandler)
                        r -> {
                            var item = s.row(r);
                            out.append(Api.csv(r.getString("id")))
                                    .append(',')
                                    .append(Api.csv(r.getString("title")))
                                    .append(',')
                                    .append(Api.csv(r.getString("status")))
                                    .append(',')
                                    .append(r.getLong("version"))
                                    .append(',')
                                    .append(Api.csv(item.supplier()))
                                    .append(',')
                                    .append(Api.csv(time(item.createdAt())))
                                    .append(',')
                                    .append(Api.csv(time(item.updatedAt())));
                            for (var c : columns)
                                out.append(',').append(Api.csv(value(item, c[0])));
                            out.append("\r\n");
                            check(out.length() <= 32 * 1024 * 1024, "导出内容超过32M字符，请缩小查询范围；未生成不完整文件");
                        },
                filter.args.toArray());
        s.audit(
                u,
                "EXPORT_" + kind,
                kind,
                Map.of(),
                Map.of("count", count, "q", q, "status", status));
        return ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=aftercare-" + kind + ".csv")
                .body(out.toString());
    }

    static String time(long value) {
        return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                .withZone(SettlementReports.ZONE)
                .format(Instant.ofEpochMilli(value));
    }

    static String value(Item item, String key) {
        var data = item.data();
        if (key.equals("expenseDetails")) return FeeExpenses.describe(data.get("expenseLines"));
        if (key.equals("allocatable"))
            return Long.toString(
                    Business.integer(data, "available", 0, 100000000)
                            - Business.integer(data, "reserved", 0, 100000000));
        if (key.equals("uninspected"))
            return Long.toString(
                    Business.integer(data, "returned", 0, 100000000)
                            - Business.integer(data, "restocked", 0, 100000000)
                            - Business.integer(data, "writtenOff", 0, 100000000));
        if (key.equals("owner")) return item.owner();
        return text(data, key);
    }

    static List<String[]> columns(String kind) {
        String[][] columns =
                switch (kind) {
                    case "projects" ->
                            new String[][] {
                                {"customer", "客户"},
                                {"contact", "联系人"},
                                {"externalSource", "外部来源"},
                                {"externalId", "外部编号"}
                            };
                    case "contracts" ->
                            new String[][] {
                                {"projectId", "项目编号"},
                                {"startDate", "开始日期"},
                                {"endDate", "结束日期"},
                                {"maxServices", "服务次数上限"},
                                {"serviceScope", "服务范围"},
                                {"externalSource", "外部来源"}
                            };
                    case "assets" ->
                            new String[][] {
                                {"serial", "序列号"},
                                {"category", "档案类型"},
                                {"contractId", "合同编号"},
                                {"selfSold", "是否自销"},
                                {"manufacturer", "制造商"}
                            };
                    case "orders" ->
                            new String[][] {
                                {"assetId", "资产编号"},
                                {"contractId", "合同编号"},
                                {"priority", "优先级"},
                                {"owner", "负责人编号"},
                                {"problem", "故障描述"},
                                {"address", "地址"},
                                {"contact", "联系人"},
                                {"appointmentStart", "预约开始"},
                                {"appointmentEnd", "预约结束"},
                                {"hours", "工时"},
                                {"distance", "里程"},
                                {"report", "服务报告"},
                                {"externalSource", "外部来源"}
                            };
                    case "stock" ->
                            new String[][] {
                                {"sku", "物料编码"},
                                {"warehouse", "仓库"},
                                {"available", "在库数量"},
                                {"reserved", "预占数量"},
                                {"allocatable", "可分配数量"}
                            };
                    case "parts" ->
                            new String[][] {
                                {"orderId", "工单编号"},
                                {"sku", "物料编码"},
                                {"requested", "申请数量"},
                                {"shipped", "发货数量"},
                                {"used", "使用数量"},
                                {"returned", "退返数量"},
                                {"uninspected", "待检数量"},
                                {"restocked", "合格回库"},
                                {"writtenOff", "核销数量"},
                                {"tracking", "最近物流编号"}
                            };
                    case "formulas" ->
                            new String[][] {
                                {"base", "基础费"},
                                {"hourRate", "工时单价"},
                                {"kmRate", "里程单价"},
                                {"description", "规则说明"}
                            };
                    case "fees" ->
                            new String[][] {
                                {"orderId", "工单编号"},
                                {"payeeType", "收款类型"},
                                {"amount", "金额（元）"},
                                {"hours", "工时"},
                                {"distance", "里程"},
                                {"extra", "非标费用"},
                                {"extraReason", "非标费用说明"},
                                {"expenseDetails", "非标费用明细"},
                                {"claim", "申诉说明"},
                                {"resolution", "申诉处理意见"},
                                {"confirmationReason", "最近确认说明"},
                                {"allocationId", "归集单号"}
                            };
                    case "bills" ->
                            new String[][] {
                                {"amount", "账单金额（元）"},
                                {"currency", "币种"},
                                {"claim", "申诉说明"},
                                {"resolution", "申诉处理意见"},
                                {"confirmationReason", "最近确认说明"},
                                {"correctionRound", "更正轮次"},
                                {"correctionReason", "更正申请原因"},
                                {"correctionLastReason", "更正处理说明"}
                            };
                    case "withdrawals" ->
                            new String[][] {
                                {"owner", "申请人编号"},
                                {"amount", "提现金额（元）"},
                                {"currency", "币种"},
                                {"paymentStatus", "支付状态"},
                                {"providerBillNo", "支付渠道单号"}
                            };
                    case "channels" -> new String[][] {{"code", "渠道编码"}, {"contact", "联系人"}};
                    default -> throw new IllegalArgumentException("不支持导出模块");
                };
        return Arrays.asList(columns);
    }
}
