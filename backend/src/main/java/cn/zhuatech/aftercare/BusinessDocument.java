package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import org.springframework.stereotype.Service;

import java.util.*;

/** 业务单据只读出具，不等同发票或支付凭证。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@Service
public class BusinessDocument {
    private final Store s;
    private final Business business;

    public BusinessDocument(Store s, Business business) {
        this.s = s;
        this.business = business;
    }

    public Map<String, Object> generate(User user, String kind, String id) {
        business.read(user, kind);
        Item item = business.related(user, id, kind);
        check(Set.of("orders", "bills", "withdrawals").contains(kind), "此模块不支持出具单据");
        Map<String, Object> fields = new LinkedHashMap<>();
        List<Map<String, Object>> lines = new ArrayList<>();
        String title;
        if (kind.equals("orders")) {
            Business.state(item, "CLOSED");
            var approved = ApprovedReport.find(s, user.tenant(), item)
                    .orElseThrow(() -> new IllegalStateException("缺少可核对的关单报告记录，不能出具正式报告"));
            title = "售后服务报告";
            fields.put("工单名称", item.title());
            for (String key : List.of("contact", "address", "problem"))
                fields.put(key, approved.orderData().get(key));
            for (String key : List.of("report", "hours", "distance"))
                fields.put(key, approved.content().get(key));
            fields.put("客户签收", "本报告不包含客户签名，不替代客户签收凭证");
            if (approved.versioned()) {
                var report = approved.content();
                fields.put("报告版本", report.get("revision"));
                fields.put("报告提交人", report.get("submittedByName"));
                if (report.get("attachments") instanceof List<?> files)
                    fields.put(
                            "提交时附件",
                            files.isEmpty()
                                    ? "无"
                                    : String.join(
                                            "\n",
                                            files.stream()
                                                    .map(
                                                            file ->
                                                                    Objects.toString(
                                                                            ((Map<?, ?>) file)
                                                                                    .get("name"),
                                                                            ""))
                                                    .toList()));
            }
            if (approved.content().get(approved.versioned() ? "checklist" : "serviceChecklist") instanceof List<?> checks) {
                List<String> descriptions = new ArrayList<>();
                for (Object raw : checks) {
                    Map<?, ?> check = (Map<?, ?>) raw;
                    String state = Objects.toString(check.get("status"), "");
                    String label =
                            Map.of(
                                            "DONE",
                                            "已完成",
                                            "WAIVED",
                                            "已批准豁免",
                                            "CANCELLED",
                                            "开工前已取消",
                                            "TODO",
                                            "选做项未完成")
                                    .getOrDefault(state, state);
                    descriptions.add(
                            Objects.toString(check.get("title"), "")
                                    + "（"
                                    + label
                                    + "） "
                                    + Objects.toString(check.get("result"), "")
                                    + (check.containsKey("templateCode")
                                            ? "；模板："
                                                    + check.get("templateCode")
                                                    + " 第"
                                                    + check.get("templateRevision")
                                                    + "版"
                                            : "")
                                    + (state.equals("WAIVED")
                                            ? "；豁免原因："
                                                    + check.get("waiverReason")
                                                    + "；复核人："
                                                    + check.get("reviewedByName")
                                            : ""));
                }
                fields.put(
                        "履约检查（报告提交时快照）",
                        descriptions.isEmpty() ? "此工单未设置履约检查项" : String.join("\n", descriptions));
            } else fields.put("履约检查", "历史报告未保存履约检查快照");
            for (Item part : s.referencing(user, "parts", "orderId", id)) {
                if (!part.status().equals("REJECTED"))
                    lines.add(
                            Map.of(
                                    "备件申请",
                                    part.title(),
                                    "已使用",
                                    part.data().getOrDefault("used", 0),
                                    "已退回",
                                    part.data().getOrDefault("returned", 0),
                                    "质检核销",
                                    part.data().getOrDefault("writtenOff", 0)));
            }
        } else {
            title = kind.equals("bills") ? "服务商结算明细单" : "个人提现明细单";
            fields.put("单据名称", item.title());
            fields.put("amount", item.data().get("amount"));
            fields.put("currency", "CNY");
            fields.put("说明", "仅供业务核对，不是发票或支付成功凭证");
            if (kind.equals("bills") && item.data().containsKey("correctionRound")) {
                fields.put(
                        "账单更正状态",
                        item.status().equals("CORRECTED")
                                ? "已更正作废，原明细仅供追溯，不得重复结算"
                                : "存在更正处理历史，以当前账单状态为准");
                fields.put("更正申请原因", item.data().getOrDefault("correctionReason", ""));
                fields.put("最近更正说明", item.data().getOrDefault("correctionLastReason", ""));
            }
            Object snapshot = item.data().get("feeLines");
            if (snapshot instanceof List<?> entries) {
                for (Object entry : entries) {
                    Map<?, ?> line = (Map<?, ?>) entry;
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (String key : List.of("orderTitle", "hours", "distance", "extra", "amount"))
                        row.put(key, line.get(key));
                    row.put("非标费用明细", FeeExpenses.describe(line.get("expenseLines")));
                    lines.add(row);
                }
            } else fields.put("历史单据提示", "该单据创建于明细快照功能上线前，请通过关联费用和审计记录核对");
        }
        s.audit(user, "VIEW_DOCUMENT", id, Map.of(), Map.of("version", item.version()));
        return Map.of(
                "title",
                title,
                "id",
                id,
                "version",
                item.version(),
                "status",
                item.status(),
                "fields",
                fields,
                "lines",
                lines,
                "updatedAt",
                item.updatedAt());
    }
}
