package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import org.springframework.stereotype.Service;

import java.util.*;

/** 单据上下游与办理入口，沿用原单据权限。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@Service
public class WorkflowView {
    private final Store s;
    private final Business business;

    public WorkflowView(Store s, Business business) {
        this.s = s;
        this.business = business;
    }

    public Map<String, Object> describe(User user, Item item) {
        Map<String, Object> related = RelatedRecords.page(s, business, user, item, 1, 100);
        List<Map<String, Object>> next = new ArrayList<>();
        List<String> blockers = new ArrayList<>();
        List<String> blockedActions = new ArrayList<>();
        List<String> notices = new ArrayList<>();
        List<Map<String,String>> unsettledPartLinks = new ArrayList<>();
        Map<String, Object> summary = new LinkedHashMap<>();
        boolean handoverPending = !text(item.data(), "pendingHandoverId").isBlank();
        if (item.kind().equals("parts")) {
            Item order = s.find(s.internal(user), text(item.data(), "orderId"));
            handoverPending = !text(order.data(), "pendingHandoverId").isBlank();
        }
        if (handoverPending) blockers.add("关联工单正在交接，交接双方确认完成或结束交接后才能继续办理工单和备件。");
        switch (item.kind()) {
            case "projects" -> {
                if (user.is("ADMIN", "DISPATCHER") && item.status().equals("ACTIVE"))
                    next.add(next("contracts", "创建合同", "projectId", item));
            }
            case "contracts" -> {
                boolean activeProject=business.contractProjectActive(user, item);
                if (user.is("ADMIN", "DISPATCHER")) {
                    if (!activeProject) {
                        blockers.add("所属项目已停用或不可用，不能登记新的服务档案或恢复合同。");
                        blockedActions.add("ENABLE");
                        if (item.status().equals("ACTIVE")) blockedActions.add("UPDATE");
                    } else if (item.status().equals("ACTIVE")) {
                        next.add(next("assets", "登记服务档案", "contractId", item));
                    }
                }
                var usage = business.contractUsage(user, item);
                var reasons=business.contractBlocks(item,activeProject,usage);
                summary.put("新工单受理（合同条件）",reasons.isEmpty()
                        ? "符合；建单时另核验具体设备" : "不可受理："+String.join("；",reasons));
                summary.put("合同服务总次数", usage.maximum() > 0 ? usage.maximum() : "待核对");
                summary.put("已关单使用次数", usage.closed());
                summary.put("在途工单占用次数", usage.reserved());
                summary.put("剩余服务次数", usage.maximum() > 0 ? usage.remaining() : "待核对");
            }
            case "assets" -> {
                if(!business.authenticityConfigured()) blockedActions.add("REISSUE_LABEL");
                var check = business.entitlement(user, item, "");
                ((List<?>) check.get("serviceBlocks")).forEach(reason -> blockers.add(reason.toString()));
                if (item.status().equals("DISABLED") && (user.is("ADMIN", "DISPATCHER"))) {
                    Item contract = business.related(user, text(item.data(), "contractId"), "contracts");
                    if (!contract.status().equals("ACTIVE") || !business.contractProjectActive(user, contract))
                        blockedActions.add("ENABLE");
                }
                if (user.is("ADMIN", "DISPATCHER")) {
                    if (Boolean.TRUE.equals(check.get("newServiceAllowed")))
                        next.add(next("orders", "创建工单", "assetId", item));
                }
            }
            case "parts" -> {
                var data = item.data();
                boolean invalid = false;
                if (data.containsKey("requested")) {
                    try {
                        var balance = OrderPartsClearance.checkedBalance(item);
                        if(!PartReturns.matches(s,user,item,balance)) {
                            blockers.add(PartReturns.MISMATCH);
                            blockedActions.addAll(List.of("RETURN","INSPECT"));
                        }
                        summary.put("待发数量", item.status().equals("REJECTED")
                                ? 0 : balance.requested() - balance.shipped());
                        summary.put("工程师持有数量", balance.held());
                        summary.put("退返待检数量", balance.pendingInspection());
                    } catch (IllegalArgumentException | org.springframework.web.server.ResponseStatusException ex) {
                        invalid = true;
                    }
                }
                if (invalid || !data.containsKey("requested") || text(data, "stockId").isBlank()) {
                    blockers.add(invalid ? "备件状态与数量待核对，不能办理数量变动；仍可查看记录和附件。" : "这条历史记录缺少原始申请数量或库存档案，不能继续数量办理；仍可查看记录和附件。");
                    blockedActions.addAll(List.of("APPROVE", "REJECT", "SHIP", "CANCEL_REMAINDER",
                            "USE", "RETURN", "INSPECT"));
                } else if (Set.of("REQUESTED","APPROVED","SHIPPED").contains(item.status()) && user.is("ADMIN", "WAREHOUSE")) {
                    Item stock;
                    try {stock=business.related(s.internal(user), text(data, "stockId"), "stock");}
                    catch(org.springframework.web.server.ResponseStatusException missing) {
                        blockers.add("库存档案不存在或关联类型不符，请核对原申请。");
                        blockedActions.addAll(List.of("APPROVE","REJECT","SHIP","CANCEL_REMAINDER","INSPECT"));
                        break;
                    }
                    if (item.status().equals("REQUESTED") && !stock.status().equals("ACTIVE")) {
                        blockers.add("物料已停用，不能新增预占；可驳回或取消申请。");
                        blockedActions.add("APPROVE");
                    }
                    if(((Number)summary.get("待发数量")).longValue()>0){
                        var review=StockReservations.review(s,user,stock,0);
                        if(!review.problem().isEmpty()) {
                            blockers.add(review.problem());
                            blockedActions.addAll(List.of("APPROVE","SHIP"));
                            if(!item.status().equals("REQUESTED")) blockedActions.add("CANCEL_REMAINDER");
                        } else if(item.status().equals("REQUESTED") && review.onHand()-review.reserved()<((Number)summary.get("待发数量")).longValue()){
                            blockers.add("可分配库存不足，不能审核预占。");
                            blockedActions.add("APPROVE");
                        }
                    }
                }
            }
            case "stock" -> {
                Long allocatable=StockReservations.balance(item).allocatable();
                summary.put("账面可分配数量", allocatable==null?"待核对":allocatable);
            }
            case "orders" -> {
                if (EngineerContinuity.needsFollowUp(s,user,item)) {
                    notices.add("负责工程师已停用。未开工且未发货的工单可直接改派；已开工或发货的请先核对现场进度和备件，不能代替原工程师签收。");
                    blockedActions.add("CREATE_HANDOVER");
                }
                if ("CLOSED".equals(item.status()) && ApprovedReport.find(s,user.tenant(),item).isEmpty()) {
                    notices.add("此工单缺少可核对的关单报告记录，不能出具正式报告。");
                    blockedActions.add("PRINT_REPORT");
                }
                var checklist = ServiceChecklist.tasks(s, user, item);
                summary.put("履约检查项", checklist.size());
                long pendingChecks = ServiceChecklist.pending(checklist);
                summary.put("待完成或豁免待审检查项", pendingChecks);
                if (pendingChecks > 0 && !Set.of("CLOSED", "CANCELLED").contains(item.status())) {
                    blockers.add("有 " + pendingChecks + " 项履约检查未完成或豁免待审，不能提交复核和关单。");
                    blockedActions.addAll(List.of("SUBMIT", "CLOSE"));
                }
                var policy = BusinessPolicy.orderPolicy(item);
                if (Boolean.TRUE.equals(policy.get("appointmentRequired"))
                        && text(item.data(), "appointmentStart").isBlank()
                        && Set.of("NEW", "ASSIGNED", "ACCEPTED").contains(item.status())) {
                    blockers.add("本工单要求先登记上门预约，再开始处理。");
                    blockedActions.add("START");
                }
                if (Boolean.TRUE.equals(policy.get("reportAttachmentRequired"))
                        && Set.of("NEW", "ASSIGNED", "ACCEPTED", "IN_PROGRESS", "WAITING_PARTS")
                                .contains(item.status())
                        && s.db.queryForObject(
                                        "SELECT COUNT(*) FROM ac_attachment WHERE tenant=? AND"
                                                + " record_id=?",
                                        Long.class,
                                        user.tenant(),
                                        item.id())
                                == 0) {
                    blockers.add("本工单要求上传服务报告附件后再提交复核。");
                    blockedActions.add("SUBMIT");
                }
                if (!text(item.data(), "appointmentStart").isBlank()) {
                    summary.put(
                            "上门预约（北京时间）",
                            text(item.data(), "appointmentStart").replace('T', ' ')
                                    + " 至 "
                                    + text(item.data(), "appointmentEnd").replace('T', ' '));
                    if (!Set.of("CLOSED", "CANCELLED", "PENDING_REVIEW").contains(item.status())
                            && Appointments.instant(text(item.data(), "appointmentEnd"))
                                    < System.currentTimeMillis())
                        summary.put("预约提醒", "已超过预约结束时间，请跟进服务进度或调整预约");
                }
                var parts = s.referencing(s.internal(user), "parts", "orderId", item.id());
                // 仅给出已通过关联单据角色与归属校验的快捷入口，阻断判断仍覆盖整单。
                Set<Object> visibleParts = new HashSet<>();
                for (Object row : (List<?>) related.get("items")) {
                    if (row instanceof Map<?,?> link && "parts".equals(link.get("kind"))) visibleParts.add(link.get("id"));
                }
                var clearance = OrderPartsClearance.inspect(s,user,item.id(),parts, part -> {
                    if (unsettledPartLinks.size() < 3 && visibleParts.contains(part.id()))
                        unsettledPartLinks.add(Map.of("id", part.id(), "title", part.title()));
                });
                summary.put("备件申请数", parts.size());
                summary.put("未结清备件数", clearance.pending());
                if (user.is("ADMIN","DISPATCHER") && Set.of("IN_PROGRESS","ACCEPTED","WAITING_PARTS").contains(item.status())
                        && (clearance.anomalies()>0 || parts.stream().anyMatch(p -> !OrderHandovers.custodyMatches(item,p)))) {
                    blockers.add("备件数量、退返批次或责任归属待核对，不能发起交接。");
                    blockedActions.add("CREATE_HANDOVER");
                }
                if (clearance.anomalies() == 0) summary.put("已使用备件数量", clearance.used());
                else summary.put("已使用备件数量", "待核对");
                if (clearance.pending() > 0) {
                    blockers.add(clearance.blocker(item.status().equals("CLOSED")));
                    blockedActions.addAll(List.of("SUBMIT", "CLOSE"));
                }
                if (user.is("ADMIN", "DISPATCHER")
                        && Set.of("NEW", "ASSIGNED", "ACCEPTED").contains(item.status())
                        && (clearance.everShipped() || clearance.anomalies() > 0)) {
                    blockers.add(clearance.anomalies() > 0 ? "备件数据待核对，不能直接改派或取消。" : "已登记备件发货，不能直接改派或取消；需要转交请办理工单交接。");
                    blockedActions.addAll(List.of("REASSIGN", "CANCEL"));
                }
                if (user.is("ADMIN", "DISPATCHER", "ENGINEER")
                        && Set.of("ACCEPTED", "IN_PROGRESS", "WAITING_PARTS")
                                .contains(item.status()))
                    next.add(next("parts", "申请备件", "orderId", item));
                if (user.is("ADMIN", "FINANCE")
                        && item.status().equals("CLOSED")
                        && clearance.pending() == 0
                        && s.referenceCount(user, "fees", "orderId", item.id(), "REJECTED") == 0)
                    next.add(next("fees", "生成待审结费", "orderId", item));
                if (user.is("ADMIN", "FINANCE", "REVIEWER"))
                    summary.put(
                            "关单结费",
                            text(item.data(), "formulaId").isBlank()
                                    ? "未配置自动结费，可在关单后生成"
                                    : "关单时自动生成待审费用，不自动审核或付款");
            }
            case "fees" -> {
                if (user.is("ADMIN", "FINANCE")) {
                    if (item.status().equals("DRAFT") && user.id().equals(text(item.data(), "createdBy"))) {
                        blockers.add("制单人不能审核或驳回自己的费用，请由另一位财务或管理员复核。");
                        blockedActions.addAll(List.of("APPROVE", "REJECT"));
                    }
                    if (item.status().equals("CONFIRMED") && !text(item.data(), "allocationId").isBlank()) {
                        blockers.add("费用已被账单或提现占用，不能直接退回重审。");
                        blockedActions.add("REOPEN");
                    }
                }
                if (item.status().equals("CONFIRMED")
                        && text(item.data(), "allocationId").isBlank()) {
                    boolean matches=FeeSource.allMatch(s,user,List.of(item.id()));
                    if(!matches) blockers.add(FeeSource.BLOCK);
                    if (matches && user.is("ENGINEER") && text(item.data(), "payeeType").equals("PERSON"))
                        next.add(next("withdrawals", "申请提现", "feeIds", item));
                    if (matches && user.is("ADMIN", "FINANCE")
                            && text(item.data(), "payeeType").equals("SUPPLIER"))
                        next.add(next("bills", "生成服务商账单", "feeIds", item));
                }
            }
            case "formulas" -> {
                if (user.is("ADMIN", "FINANCE") && item.status().equals("DRAFT")
                        && (user.id().equals(text(item.data(), "createdBy"))
                                || user.id().equals(text(item.data(), "lastEditedBy")))) {
                    blockers.add("制单人或最后修改人不能启用该公式，请由另一位财务或管理员复核。");
                    blockedActions.add("ACTIVATE");
                }
            }
            case "bills" -> {
                if(Set.of("PENDING","DISPUTED","CONFIRMED","CORRECTION_REVIEW","CORRECTION_CONFIRM").contains(item.status())) {
                    List<Item> fees=null;
                    try { fees=BillCorrection.allocatedFees(s,user,item); }
                    catch(org.springframework.web.server.ResponseStatusException ex) {
                        blockers.add(ex.getReason()); blockedActions.add("VOID");
                    }
                    boolean matched=false;
                    if(fees!=null) {
                        try { BillCorrection.matchSnapshot(s,user,item,fees); matched=true; }
                        catch(org.springframework.web.server.ResponseStatusException ex) { blockers.add(ex.getReason()); }
                    }
                    summary.put("归集核对",matched ? fees.size()+" 笔费用的来源工单编号、结费明细及占用一致" : "待核对");
                    if(!matched) {
                        blockedActions.addAll(List.of("CONFIRM","RESOLVE","CORRECTION_REQUEST","CORRECTION_APPROVE","CORRECTION_CONFIRM","PACK_PREPARE","PACK_APPROVE","PACK_DOWNLOAD"));
                        if(item.status().equals("DISPUTED") && user.is("ADMIN","FINANCE"))
                            notices.add("原费用尚未核对一致，不能退回服务商确认。请核对原单；未结算且占用完整的账单可作废后重新归集。");
                    }
                    try { BillCorrection.requireUnsettled(s,user,item); }
                    catch(org.springframework.web.server.ResponseStatusException ex) {
                        notices.add(ex.getReason());
                        blockedActions.addAll(List.of("VOID","CORRECTION_REQUEST","CORRECTION_APPROVE","CORRECTION_CONFIRM","PACK_PREPARE","PACK_APPROVE"));
                        try {BillCorrection.requireNoExternalMarkers(item.data());}
                        catch(org.springframework.web.server.ResponseStatusException marker){blockedActions.add("PACK_DOWNLOAD");}
                    }
                }
                if (user.is("ADMIN", "FINANCE") && item.status().equals("CONFIRMED") && text(item.data(),"channelPackId").isEmpty())
                    notices.add("外部结费渠道尚未接入，本系统不提供账单发送操作。");
            }
            case "withdrawals" -> {
                if (Set.of("PENDING","APPROVED_NOT_CONFIGURED","PAYMENT_FAILED").contains(item.status())) {
                    List<Item> fees=null;
                    try { fees=WithdrawalFees.allocated(s,user,item); }
                    catch(org.springframework.web.server.ResponseStatusException e) {
                        blockers.add(e.getReason());
                        blockedActions.addAll(List.of("CANCEL","REJECT","APPROVE","PAY"));
                    }
                    if(fees!=null && !item.status().equals("PAYMENT_FAILED")) {
                        try {
                            WithdrawalFees.verifySource(s,user,item,fees);
                            summary.put("提现核对",fees.size()+" 笔本人费用，与原工单和申请金额一致");
                        } catch(org.springframework.web.server.ResponseStatusException e) {
                            blockers.add(e.getReason());
                            blockedActions.addAll(List.of("APPROVE","PAY"));
                        }
                    }
                }
                if (user.is("ADMIN","FINANCE")) {
                    if (Set.of("PENDING","APPROVED_NOT_CONFIGURED").contains(item.status())
                            && !WithdrawalCancellation.notSent(item.data())) {
                        blockedActions.addAll(List.of("APPROVE","PAY","REJECT"));
                        notices.add("单据状态与付款记录不一致，请核对原单，不可重复付款或释放费用。");
                    }
                    if(Set.of("PAYMENT_PENDING","PAYMENT_UNKNOWN","WAIT_USER_CONFIRM").contains(item.status())
                            && !(item.data().get("paymentPayload") instanceof Map<?,?>)) {
                        blockedActions.add("QUERY");
                        notices.add("缺少原付款请求，须人工核对商户记录，不可重新付款。");
                    }
                }
                if (user.is("ENGINEER") && user.id().equals(item.owner())) {
                    if (item.status().equals("WAIT_USER_CONFIRM"))
                        notices.add("请在微信内登录本人账号确认收款。微信页面返回后，仍以本系统的到账状态为准。");
                    else if (Set.of("PAYMENT_PENDING", "PAYMENT_UNKNOWN").contains(item.status()))
                        notices.add("付款结果尚未确认，请刷新原单或联系财务核对，不要重复申请这笔费用。");
                }
            }
            default -> {}
        }
        if (handoverPending) next.clear();
        return Map.of(
                "handoverPending",
                handoverPending,
                "links",
                related.get("items"),
                "unsettledPartLinks",
                unsettledPartLinks,
                "total",
                related.get("total"),
                "next",
                next,
                "blockers",
                blockers,
                "blockedActions",
                blockedActions.stream().distinct().toList(),
                "notices",
                notices,
                "summary",
                summary);
    }

    private Map<String, Object> next(String kind, String label, String field, Item source) {
        var initial = new LinkedHashMap<String, Object>();
        initial.put(field, source.id());
        initial.put("title", source.title() + " / " + label);
        if (kind.equals("orders")) initial.put("priority", "NORMAL");
        if (kind.equals("fees")) {
            initial.put("extra", 0);
            if (!text(source.data(), "formulaId").isBlank())
                initial.put("formulaId", text(source.data(), "formulaId"));
            if (!text(source.data(), "payeeType").isBlank())
                initial.put("payeeType", text(source.data(), "payeeType"));
        }
        return Map.of("kind", kind, "label", label, "field", field, "initial", initial);
    }
}
