package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Business.*;
import static cn.zhuatech.aftercare.Store.*;

import java.time.LocalDate;
import java.util.*;

/** 档案维护沿用原业务事务/版本/审计，不允许改写已发生的履约关联。知华科技 https://www.zhuatech.cn/ */
final class MasterData {
    static final Set<String> KINDS = Set.of("projects", "contracts", "assets", "stock", "channels");

    static Item change(
            Store s,
            Business business,
            User u,
            Item old,
            String action,
            Map<String, Object> input) {
        allow(
                switch (old.kind()) {
                    case "stock" -> u.is("ADMIN", "WAREHOUSE");
                    case "channels" -> u.is("ADMIN");
                    default -> u.is("ADMIN", "DISPATCHER");
                });
        check(Set.of("UPDATE", "ENABLE", "DISABLE").contains(action), "档案操作无效");
        state(old, "ACTIVE", "DISABLED");
        var data = new LinkedHashMap<>(old.data());
        String title = old.title(), status = old.status();
        data.put("lastReason", required(input, "reason", 1000));
        if (action.equals("DISABLE")) {
            state(old, "ACTIVE");
            status = "DISABLED";
        } else {
            check(text(old.data(), "externalSource").isBlank(), "同步档案请由来源系统提交新版本；本地仅支持紧急停用");
            if (action.equals("ENABLE")) {
                state(old, "DISABLED");
                status = "ACTIVE";
            } else {
                title = required(input, "title", 200);
                switch (old.kind()) {
                    case "projects" -> {
                        data.put("customer", required(input, "customer", 200));
                        data.put("contact", required(input, "contact", 200));
                    }
                    case "contracts" -> {
                        if (input.containsKey("projectId"))
                            check(
                                    text(input, "projectId").equals(text(data, "projectId")),
                                    "合同所属项目不可直接更换，请新建合同");
                        LocalDate start = LocalDate.parse(required(input, "startDate", 10)),
                                end = LocalDate.parse(required(input, "endDate", 10));
                        check(!end.isBefore(start), "合同结束日期早于开始日期");
                        data.put("startDate", start.toString());
                        data.put("endDate", end.toString());
                        data.put("maxServices", integer(input, "maxServices", 1, 1000000));
                        data.put("serviceScope", required(input, "serviceScope", 1000));
                    }
                    case "assets" -> {
                        for (String immutable : List.of("serial", "category"))
                            if (input.containsKey(immutable))
                                check(
                                        text(input, immutable).equals(text(data, immutable)),
                                        "序列号和档案类型不可直接修改，请新建档案");
                        String contract = required(input, "contractId", 36);
                        if (!contract.equals(text(data, "contractId"))) {
                            check(
                                    s.referenceCount(u, "orders", "assetId", old.id(), "") == 0,
                                    "已被工单引用的档案不能更换合同，以免改变履约依据");
                            business.activeContractForAsset(u, contract);
                            data.put("contractId", contract);
                        }
                        String sold = required(input, "selfSold", 5);
                        check(Set.of("true", "false").contains(sold), "是否自销必须为 true 或 false");
                        data.put("selfSold", Boolean.parseBoolean(sold));
                        String manufacturer = required(input, "manufacturer", 120);
                        if (!manufacturer.equals(text(data, "manufacturer")))
                            check(
                                    AssetEvidence.records(s, u, old.id(), "PENDING", 0).isEmpty()
                                            && AssetEvidence.records(s, u, old.id(), "APPROVED", 0)
                                                    .isEmpty(),
                                    "存在待复核或有效厂商凭证，请先撤销或完成复核并撤销结论，再更改制造商");
                        data.put("manufacturer", manufacturer);
                    }
                    case "stock" -> {
                        if (input.containsKey("sku"))
                            check(text(input, "sku").equals(text(data, "sku")), "物料编码不可直接修改");
                        check(
                                !input.containsKey("quantity")
                                        && !input.containsKey("available")
                                        && !input.containsKey("reserved"),
                                "档案维护不能修改库存数量");
                        data.put("warehouse", required(input, "warehouse", 120));
                    }
                    case "channels" -> {
                        if (input.containsKey("code"))
                            check(text(input, "code").equals(text(data, "code")), "渠道编码不可直接修改");
                        data.put("contact", required(input, "contact", 120));
                    }
                }
            }
            if (status.equals("ACTIVE")) {
                if (old.kind().equals("contracts")) {
                    state(business.related(u, text(data, "projectId"), "projects"), "ACTIVE");
                    check(
                            integer(data, "maxServices", 1, 1000000)
                                    >= s.referenceCount(
                                            u, "orders", "contractId", old.id(), "CANCELLED"),
                            "合同次数不能少于已使用及占用次数");
                }
                if (old.kind().equals("assets") && action.equals("ENABLE")) {
                    business.activeContractForAsset(u, text(data, "contractId"));
                }
            }
        }
        return s.saveNamed(u, old, title, status, old.owner(), data, action + "_" + old.kind());
    }
}
