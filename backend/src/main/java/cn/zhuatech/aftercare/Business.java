package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import cn.zhuatech.aftercare.domain.SpareBalance;
import cn.zhuatech.aftercare.domain.WorkOrderFlow;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;


/** 售后业务事务边界。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@Service
public class Business {
    final Store s;
    private final String authenticitySecret;
    private final WechatIdentities identities;
    private final ManufacturerTrust manufacturerTrust;
    static final Set<String> KINDS =
            Set.of(
                    "projects",
                    "contracts",
                    "assets",
                    "orders",
                    "stock",
                    "parts",
                    "formulas",
                    "fees",
                    "bills",
                    "withdrawals",
                    "channels");

    public Business(
            Store s,String secret,WechatIdentities identities) {
        this(s,secret,identities,new ManufacturerTrust(""));
    }
    @org.springframework.beans.factory.annotation.Autowired
    public Business(
            Store s,
            @Value("${app.authenticity-secret}") String authenticitySecret,
            WechatIdentities identities,ManufacturerTrust manufacturerTrust) {
        this.s = s;
        this.authenticitySecret = authenticitySecret;
        this.identities = identities;
        this.manufacturerTrust=manufacturerTrust;
    }

    public boolean authenticityConfigured() {
        return !authenticitySecret.isBlank();
    }

    boolean readable(User u, String kind) {
        return switch (u.role()) {
            case "ADMIN" -> KINDS.contains(kind);
            case "ENGINEER" -> Set.of("orders", "parts", "fees", "withdrawals").contains(kind);
            case "SUPPLIER" -> Set.of("orders", "parts", "fees", "bills").contains(kind);
            case "DISPATCHER" ->
                    Set.of("projects", "contracts", "assets", "orders", "parts", "channels")
                            .contains(kind);
            case "WAREHOUSE" -> Set.of("orders", "stock", "parts").contains(kind);
            case "REVIEWER" ->
                    Set.of("projects", "contracts", "assets", "orders", "parts").contains(kind);
            case "FINANCE" ->
                    Set.of("orders", "formulas", "fees", "bills", "withdrawals").contains(kind);
            default -> false;
        };
    }

    void read(User u, String kind) {
        check(KINDS.contains(kind), "模块不存在");
        allow(readable(u, kind));
    }

    Item related(User u, String id, String kind) {
        Item x = s.find(u, id);
        check(x.kind().equals(kind), "关联记录类型错误");
        return x;
    }

    /** 服务档案新增、换绑、启用均要求合同和它的项目仍在使用。 */
    Item activeContractForAsset(User user, String contractId) {
        Item contract = related(user, contractId, "contracts");
        check(contract.status().equals("ACTIVE"), "服务合同已停用，不能关联或启用服务档案");
        check(contractProjectActive(user, contract), "所属项目已停用或不可用，不能关联或启用服务档案");
        return contract;
    }

    boolean contractProjectActive(User user, Item contract) {
        return s.db.queryForObject(
                "SELECT COUNT(*) FROM ac_record WHERE id=? AND tenant=? AND kind='projects' AND status='ACTIVE'",
                Long.class, text(contract.data(), "projectId"), user.tenant()) == 1L;
    }

    private static long stockReserved(Map<String,Object> inventory) {
        return inventory.containsKey("reserved") ? integer(inventory,"reserved",0,100000000) : 0;
    }

    static long integer(Map<String, Object> m, String k, long min, long max) {
        try {
            long n = new BigDecimal(required(m, k, 24)).longValueExact();
            check(n >= min && n <= max, "数量超出范围: " + k);
            return n;
        } catch (NumberFormatException | ArithmeticException ex) {
            throw new IllegalArgumentException("请输入整数: " + k);
        }
    }

    static BigDecimal amount(Map<String, Object> m, String k) {
        try {
            BigDecimal v = new BigDecimal(required(m, k, 30));
            check(
                    v.signum() >= 0
                            && v.compareTo(new BigDecimal("100000000")) <= 0
                            && v.scale() <= 2,
                    "金额或工时无效: " + k);
            return v.setScale(2);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("数字格式错误: " + k);
        }
    }

    static void state(Item x, String... states) {
        check(Arrays.asList(states).contains(x.status()), "当前状态不允许此操作");
    }

    static Map<String, Object> copy(Map<String, Object> b, String... keys) {
        Map<String, Object> d = new LinkedHashMap<>();
        for (String k : keys) {
            if (b.containsKey(k)) {
                d.put(k, b.get(k));
            }
        }
        return d;
    }

    Map<String, Object> list(User u, String kind, int page, String query, String status) {
        read(u, kind);
        check(page > 0 && page <= 100000, "页码无效");
        var search = new RecordSearch(s, u, kind, query, status);
        List<Object> args = search.args;
        String filter = search.where;
        long total =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_record" + filter, Long.class, args.toArray());
        args.add(20);
        args.add((page - 1) * 20);
        var rows =
                s.db.query(
                        "SELECT * FROM ac_record"
                                + filter
                                + " ORDER BY created_at DESC,id LIMIT ? OFFSET ?",
                        (r, n) -> AssetLabels.visible(s.row(r),false),
                        args.toArray());
        return Map.of("items", rows, "total", total, "page", page, "pageSize", 20);
    }

    @Transactional
    public Object mutate(
            User u, String key, String kind, String id, String action, Map<String, Object> b) {
        check(key != null && key.matches("[a-zA-Z0-9_-]{16,80}"), "缺少有效的重复提交保护标识");
        check(s.json(b).length() <= 20000, "请求内容过大");
        read(u, kind);
        s.lock();
        String digest = hash(kind + "/" + id + "/" + action + "/" + s.json(b));
        var old =
                s.db.queryForList(
                        "SELECT * FROM ac_receipt WHERE actor_id=? AND request_key=?", u.id(), key);
        if (!old.isEmpty()) {
            check(digest.equals(old.getFirst().get("request_hash")), "提交标识已用于其他请求");
            var response = s.map(old.getFirst().get("response_json").toString());
            // 成功回执不是永久读取权限；改派、交接或服务商变更后仍检查当前归属。
            try {
                related(u, required(response, "id", 36), kind);
            } catch (ResponseStatusException ex) {
                // 本人拒单会立即失去归属，只确认该次拒单已受理，不返回历史或当前工单内容。
                if (ex.getStatusCode().value() == 404
                        && kind.equals("orders")
                        && action.equals("DECLINE")
                        && u.is("ENGINEER")
                        && text(response, "status").equals("NEW")
                        && text(response, "owner").isBlank())
                    return Map.of(
                            "id",
                            required(response, "id", 36),
                            "action",
                            "DECLINE",
                            "applied",
                            true,
                            "accessEnded",
                            true);
                throw ex;
            }
            if(kind.equals("assets") && !u.is("ADMIN","DISPATCHER"))
                return AssetLabels.visible(s.mapper.convertValue(response,Item.class),false);
            return response;
        }
        Item result;
        if (id == null) {
            result = create(u, kind, b);
        } else {
            Item current = related(u, id, kind);
            if (integer(b, "version", 0, Long.MAX_VALUE) != current.version()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "数据已变化，请刷新后重试");
            }
            result = act(u, current, action, b);
        }
        s.db.update(
                "INSERT INTO ac_receipt VALUES (?,?,?,?,?)",
                key,
                u.id(),
                digest,
                s.json(result),
                System.currentTimeMillis());
        return AssetLabels.visible(result,u.is("ADMIN","DISPATCHER"));
    }

    Item create(User u, String kind, Map<String, Object> b) {
        return createWithInitialStatus(u,kind,b,"ACTIVE");
    }

    /** 仅用于已验签的项目/合同版本同步。停用主数据按原状态归档，不产生一条虚假的首次生效记录。 */
    Item createSyncedMaster(User u,String kind,Map<String,Object> b,String state) {
        check(Set.of("projects","contracts").contains(kind) && Set.of("ACTIVE","DISABLED").contains(state),
                "来源主数据类型或状态无效");
        return createWithInitialStatus(u,kind,b,state);
    }

    private Item createWithInitialStatus(User u,String kind,Map<String,Object> b,String initialStatus) {
        Map<String, Object> d = new LinkedHashMap<>();
        String title = required(b, "title", 200), status = initialStatus, owner = "", supplier = "";
        switch (kind) {
            case "projects" -> {
                allow(u.is("ADMIN", "DISPATCHER"));
                d.put("customer", required(b, "customer", 200));
                d.put("contact", required(b, "contact", 200));
            }
            case "contracts" -> {
                allow(u.is("ADMIN", "DISPATCHER"));
                Item p = related(u, required(b, "projectId", 36), "projects");
                if(status.equals("DISABLED")) state(p,"ACTIVE","DISABLED");
                else state(p,"ACTIVE");
                d.put("projectId", p.id());
                d.put("startDate", LocalDate.parse(required(b, "startDate", 10)).toString());
                d.put("endDate", LocalDate.parse(required(b, "endDate", 10)).toString());
                check(
                        !LocalDate.parse(text(d, "endDate"))
                                .isBefore(LocalDate.parse(text(d, "startDate"))),
                        "合同结束日期早于开始日期");
                d.put("maxServices", integer(b, "maxServices", 1, 1000000));
                d.put("serviceScope", required(b, "serviceScope", 1000));
            }
            case "assets" -> {
                allow(u.is("ADMIN", "DISPATCHER"));
                Item c = activeContractForAsset(u, required(b, "contractId", 36));
                String serial = required(b, "serial", 100);
                check(s.referenceCount(u, "assets", "serial", serial, "") == 0, "序列号已存在");
                String category = required(b, "category", 20);
                check(Set.of("PART", "PRODUCT").contains(category), "档案类型无效");
                d.put("serial", serial);
                d.put("category", category);
                d.put("contractId", c.id());
                String sold = required(b, "selfSold", 5);
                check(Set.of("true", "false").contains(sold), "是否自销必须为 true 或 false");
                d.put("selfSold", Boolean.parseBoolean(sold));
                d.put("manufacturer", required(b, "manufacturer", 120));
                // 自建防伪凭证不是制造商真伪鉴定；密钥外置。
                String id=UUID.randomUUID().toString();
                if (!authenticitySecret.isBlank())
                    d.put("verificationCode",AssetLabels.issue(authenticitySecret,u,id,d));
                return s.insertWithId(u,id,kind,title,status,owner,supplier,d);
            }
            case "stock" -> {
                allow(u.is("ADMIN", "WAREHOUSE"));
                String sku = required(b, "sku", 80);
                check(s.referenceCount(u, "stock", "sku", sku, "") == 0, "物料编码已存在");
                d.put("sku", sku);
                d.put("available", integer(b, "quantity", 0, 100000000));
                d.put("reserved", 0);
                d.put("warehouse", required(b, "warehouse", 120));
            }
            case "orders" -> {
                allow(u.is("ADMIN", "DISPATCHER"));
                Item asset = related(u, required(b, "assetId", 36), "assets");
                Map<String, Object> entitlement = entitlement(u, asset, text(b,"serviceCode"));
                var reasons = ((List<?>) entitlement.get("serviceBlocks")).stream()
                        .map(Object::toString).toList();
                check(
                        Boolean.TRUE.equals(entitlement.get("newServiceAllowed")),
                        "不能新建工单：" + String.join("；", reasons));
                d.put("assetId", asset.id());
                d.put("contractId", text(asset.data(), "contractId"));
                d.put("entitlement", entitlement);
                d.put("problem", required(b, "problem", 2000));
                d.put("address", required(b, "address", 400));
                d.put("contact", required(b, "contact", 120));
                String priority = required(b, "priority", 20);
                check(Set.of("NORMAL", "URGENT", "CRITICAL").contains(priority), "优先级无效");
                d.put("priority", priority);
                d.put("businessPolicy", BusinessPolicy.current(s, u.tenant()));
                supplier = required(b, "supplier", 120);
                d.put("supplier", supplier);
                status = "NEW";
                String channel = text(b, "channelId");
                if (!channel.isBlank()) {
                    state(related(u, channel, "channels"), "ACTIVE");
                    d.put("channelId", channel);
                }
            }
            case "parts" -> {
                allow(u.is("ADMIN", "DISPATCHER", "ENGINEER"));
                Item order = related(u, required(b, "orderId", 36), "orders");
                state(order, "ACCEPTED", "IN_PROGRESS", "WAITING_PARTS");
                OrderHandovers.guard(order);
                Item stock = related(s.internal(u), required(b, "stockId", 36), "stock");
                state(stock, "ACTIVE");
                owner = order.owner();
                supplier = order.supplier();
                d.put("orderId", order.id());
                d.put("stockId", stock.id());
                d.put("sku", text(stock.data(), "sku"));
                d.put("requested", integer(b, "quantity", 1, 1000000));
                for (String k : List.of("shipped", "used", "returned", "restocked", "writtenOff")) {
                    d.put(k, 0);
                }
                d.put("reason", required(b, "reason", 1000));
                status = "REQUESTED";
            }
            case "formulas" -> {
                allow(u.is("ADMIN", "FINANCE"));
                d.putAll(FormulaVersions.initial(u, b));
                status = "DRAFT";
            }
            case "fees" -> {
                allow(u.is("ADMIN", "FINANCE"));
                Item order = related(u, required(b, "orderId", 36), "orders");
                state(order, "CLOSED");
                check(
                        s.referenceCount(u, "fees", "orderId", order.id(), "REJECTED") == 0,
                        "工单已生成结费");
                var clearance = OrderPartsClearance.inspect(s,u,order.id(),s.referencing(s.internal(u), "parts", "orderId", order.id()),p->{});
                if (clearance.pending() > 0) throw new IllegalStateException(clearance.blocker(true));
                Item formula = related(u, required(b, "formulaId", 36), "formulas");
                FormulaVersions.usableForOrder(formula, order);
                BigDecimal hours = amount(order.data(), "hours"),
                        km = amount(order.data(), "distance"),
                        extra = amount(b, "extra");
                var calculation =
                        FormulaVersions.calculate(
                                formula.data(),
                                Map.of("hours", hours, "distance", km, "extra", extra));
                BigDecimal total = (BigDecimal) calculation.get("amount");
                check(
                        total.signum() > 0 && total.compareTo(new BigDecimal("100000000")) <= 0,
                        "结费金额超出范围");
                d.put("orderId", order.id());
                d.put("formulaId", formula.id());
                d.put("formulaSnapshot", formula.data());
                d.put("calculation", calculation);
                d.put("formulaRuleVersion", FormulaVersions.number(formula));
                d.put("hours", hours);
                d.put("distance", km);
                d.put("extra", extra);
                d.put("extraReason", extra.signum() > 0 ? required(b, "extraReason", 1000) : "");
                d.put("amount", total);
                d.put("currency", "CNY");
                d.put("createdBy", u.id());
                String payee = required(b, "payeeType", 20);
                check(Set.of("PERSON", "SUPPLIER").contains(payee), "收款类型无效");
                String configuredPayee = text(order.data(), "payeeType");
                check(configuredPayee.isBlank() || configuredPayee.equals(payee), "收款主体必须与工单结费配置一致");
                d.put("payeeType", payee);
                owner = order.owner();
                supplier = payee.equals("PERSON") ? "" : order.supplier();
                status = "DRAFT";
            }
            case "bills", "withdrawals" -> {
                boolean withdrawal = kind.equals("withdrawals");
                allow(withdrawal ? u.is("ENGINEER") : u.is("ADMIN", "FINANCE"));
                String raw = required(b, "feeIds", 4000);
                var ids =
                        Arrays.stream(raw.split(","))
                                .map(String::strip)
                                .filter(x -> !x.isBlank())
                                .toList();
                check(
                        !ids.isEmpty()
                                && ids.size() <= 100
                                && new HashSet<>(ids).size() == ids.size(),
                        "请选择 1—100 条不同结费记录");
                BigDecimal total = BigDecimal.ZERO;
                List<Map<String, Object>> feeLines = new ArrayList<>();
                String commonSupplier = null;
                // 先按当前身份读取每笔费用，不能让仅知道编号的人据错误信息判断费用来源。
                for (String feeId : ids) {
                    Item fee = related(u, feeId, "fees");
                    state(fee, "CONFIRMED");
                    check(
                            text(fee.data(), "payeeType")
                                    .equals(withdrawal ? "PERSON" : "SUPPLIER"),
                            "结费收款类型不一致");
                    check(text(fee.data(), "allocationId").isBlank(), "结费已被账单或提现占用");
                    if (commonSupplier == null) {
                        commonSupplier = fee.supplier();
                    }
                    check(commonSupplier.equals(fee.supplier()), "账单需同一供应商");
                    total = total.add(amount(fee.data(), "amount"));
                    Item feeOrder = related(u, text(fee.data(), "orderId"), "orders");
                    if (withdrawal) check(feeOrder.status().equals("CLOSED") && u.id().equals(feeOrder.owner())
                            && u.id().equals(fee.owner()),"提现费用必须来自本人已关闭的工单");
                    feeLines.add(
                            Map.of(
                                    "feeId",
                                    fee.id(),
                                    "orderId",
                                    feeOrder.id(),
                                    "orderTitle",
                                    feeOrder.title(),
                                    "amount",
                                    amount(fee.data(), "amount"),
                                    "hours",
                                    amount(fee.data(), "hours"),
                                    "distance",
                                    amount(fee.data(), "distance"),
                                    "extra",
                                    amount(fee.data(), "extra"),
                                    "expenseLines",
                                    fee.data().getOrDefault("expenseLines", List.of())));
                }
                check(FeeSource.allMatch(s,u,ids), FeeSource.BLOCK);
                check(
                        total.signum() > 0 && total.compareTo(new BigDecimal("100000000")) <= 0,
                        "归集总额须大于0且不超过100000000元，请拆分归集");
                d.put("feeIds", ids);
                check(s.json(feeLines).length() <= 512000, "归集明细超过512000字符，请将费用分批归集，未生成截断账单");
                d.put("feeLines", feeLines);
                d.put("amount", total);
                d.put("currency", "CNY");
                d.put("createdBy", u.id());
                if (withdrawal) {
                    var policy = BusinessPolicy.current(s, u.tenant());
                    BusinessPolicy.checkWithdrawal(policy, total);
                    d.put("businessPolicy", policy);
                    if (identities.enabled()) identities.populate(u, b, d);
                    else d.put("payeeReference", required(b, "payeeReference", 150));
                    owner = u.id();
                }
                supplier = Objects.requireNonNull(commonSupplier);
                status = "PENDING";
                Item allocated = s.insert(u, kind, title, status, owner, supplier, d);
                for (String feeId : ids) {
                    Item f = s.find(u, feeId);
                    var body = new LinkedHashMap<>(f.data());
                    body.put("allocationId", allocated.id());
                    s.save(u, f, f.status(), f.owner(), body, "ALLOCATE_FEE");
                }
                return allocated;
            }
            case "channels" -> {
                allow(u.is("ADMIN"));
                String code = required(b, "code", 80);
                check(
                        s.referenceCount(
                                        u,
                                        "channels",
                                        "channelCodeKey",
                                        RecordReferences.channelCodeKey(code),
                                        "")
                                == 0,
                        "渠道编码已存在（忽略大小写及全半角差异），停用编码也不能重复使用");
                d.put("code", code);
                d.put("contact", required(b, "contact", 120));
            }
            default -> throw new IllegalArgumentException("未知模块");
        }
        return s.insert(u, kind, title, status, owner, supplier, d);
    }

    record ContractUsage(long maximum, long closed, long reserved) {
        long occupied() { return closed + reserved; }
        long remaining() { return Math.max(0, maximum - occupied()); }
    }

    ContractUsage contractUsage(User u, Item contract) {
        // 旧合同仍可查询；缺失或无效的上限不能作为可用权益。
        final long limit = contractLimit(contract);
        return s.db.queryForObject("SELECT COUNT(*), COUNT(CASE WHEN o.status='CLOSED' THEN 1 END)"
                + " FROM ac_reference r JOIN ac_record o ON o.id=r.source_id AND o.tenant=r.tenant"
                + " WHERE r.tenant=? AND r.field_name='contractId' AND r.target_value=? AND o.kind='orders'"
                + " AND o.status<>'CANCELLED'", (r,n) -> new ContractUsage(limit,r.getLong(2),r.getLong(1)-r.getLong(2)),
                u.tenant(), contract.id());
    }

    private static long contractLimit(Item contract) {
        try { return integer(contract.data(), "maxServices", 1, 1000000); }
        catch (IllegalArgumentException | org.springframework.web.server.ResponseStatusException invalidLimit) { return 0; }
    }

    /** 合同层受理口径与具体设备的权益、来源核验分开。 */
    List<String> contractBlocks(Item c, boolean activeProject, ContractUsage usage) {
        LocalDate now = LocalDate.now(SettlementReports.ZONE);
        List<String> blocks = new ArrayList<>();
        if (!"ACTIVE".equals(c.status())) blocks.add("服务合同已停用");
        if (!activeProject) blocks.add("所属项目已停用或不可用");
        try {
            var start = LocalDate.parse(text(c.data(), "startDate"));
            var end = LocalDate.parse(text(c.data(), "endDate"));
            if (end.isBefore(start)) blocks.add("合同有效期有误，请核对合同");
            else if (now.isBefore(start)) blocks.add("合同尚未生效");
            else if (now.isAfter(end)) blocks.add("合同已到期");
        } catch (java.time.DateTimeException invalidDate) { blocks.add("合同有效期缺失或无效，请核对合同"); }
        if (usage.maximum() == 0) blocks.add("合同服务次数缺失或无效，请核对合同");
        else if (usage.occupied() >= usage.maximum()) blocks.add("合同服务次数已用完或全部被工单占用");
        return List.copyOf(blocks);
    }

    Map<String, Object> entitlement(User u, Item asset, String code) {
        check(code.length() <= 128, "内部签发码过长，请检查输入");
        Item c = related(s.internal(u), text(asset.data(), "contractId"), "contracts");
        var usage = contractUsage(u, c);
        long occupied = usage.occupied(), maximum = usage.maximum();
        List<String> blocks = new ArrayList<>(contractBlocks(c, contractProjectActive(u,c), usage));
        if (!"ACTIVE".equals(asset.status())) blocks.add("服务档案已停用");
        if (!Boolean.TRUE.equals(asset.data().get("selfSold"))) blocks.add("不是自销档案");
        boolean covered = blocks.isEmpty();
        var proof = AssetEvidence.summary(s, u, asset, manufacturerTrust);
        if (Boolean.TRUE.equals(proof.get("blocksNewService")))
            blocks.add("UNTRUSTED_SIGNER".equals(proof.get("reviewStatus"))?"厂商签名或受信公钥已变化，请重新核对":
                    "NEEDS_CHECK".equals(proof.get("reviewStatus")) ? "厂商凭证记录不完整或存在多个当前结论，请先核对"
                    : "存在已复核的负面厂商凭证，请先核实处理");
        String authentic = AssetLabels.verify(s,authenticitySecret,u,asset,code);
        // 权益与内部码分开；主动提交了码，不能忽略核验失败继续受理。
        if (!code.isBlank() && !"VERIFIED_INTERNAL".equals(authentic))
            blocks.add(switch(authentic) {
                case "INVALID" -> "内部签发码与服务档案不匹配";
                case "REISSUE_REQUIRED" -> "旧标签不能唯一确认本档案，请换签后核验";
                default -> "未配置签发密钥，不能核验已填写的内部签发码";
            });
        return Map.ofEntries(
                Map.entry("covered", covered),
                Map.entry("contract", c.title()),
                Map.entry("contractVersion", c.version()),
                Map.entry("validFrom", text(c.data(), "startDate")),
                Map.entry("serviceScope", text(c.data(), "serviceScope")),
                Map.entry("validUntil", text(c.data(), "endDate")),
                Map.entry("usedOrReserved", occupied),
                Map.entry("usedServices", usage.closed()),
                Map.entry("reservedServices", usage.reserved()),
                Map.entry("maxServices", maximum),
                Map.entry("remainingServices", usage.remaining()),
                Map.entry("newServiceAllowed", blocks.isEmpty()),
                Map.entry("serviceBlocks", List.copyOf(blocks)),
                Map.entry("authenticity", authentic),
                Map.entry("manufacturerReview", proof),
                Map.entry("note", "内部签发码校验，不代替制造商鉴定"));
    }

    static SpareBalance balance(Item x) {
        var b = new LinkedHashMap<>(x.data());
        // 迁移前的备件未登记零值字段，缺省为零；非数字或不守恒仍拒绝。
        for (String quantity : List.of("shipped", "used", "returned", "restocked", "writtenOff"))
            b.putIfAbsent(quantity, 0);
        return new SpareBalance(
                integer(b, "requested", 0, 100000000),
                integer(b, "shipped", 0, 100000000),
                integer(b, "used", 0, 100000000),
                integer(b, "returned", 0, 100000000),
                integer(b, "restocked", 0, 100000000),
                integer(b, "writtenOff", 0, 100000000));
    }

    Item act(User u, Item x, String action, Map<String, Object> b) {
        if(x.kind().equals("assets") && action.equals("REISSUE_LABEL")) {
            allow(u.is("ADMIN","DISPATCHER"));
            state(x,"ACTIVE");
            var d=new LinkedHashMap<>(x.data());
            d.put("lastReason",required(b,"reason",1000));
            d.put("verificationCode",AssetLabels.issue(authenticitySecret,u,x.id(),d));
            return s.save(u,x,x.status(),x.owner(),d,"REISSUE_LABEL_assets");
        }
        String reason = required(b, "reason", 1000);
        if (x.kind().equals("orders")) OrderHandovers.guard(x);
        if (x.kind().equals("parts"))
            OrderHandovers.guard(
                    related(s.internal(u), required(x.data(), "orderId", 36), "orders"));
        if (x.kind().equals("withdrawals") && action.equals("CANCEL"))
            return WithdrawalCancellation.cancel(s, u, x, b);
        if (x.kind().equals("bills") && BillCorrection.ACTIONS.contains(action))
            return BillCorrection.change(s, u, x, action, b);
        if (x.kind().equals("bills") && ChannelPacket.ACTIONS.contains(action))
            return ChannelPacket.change(s,u,x,action,b);
        if (x.kind().equals("assets") && AssetEvidence.ACTIONS.contains(action))
            return AssetEvidence.change(s, u, x, action, b,manufacturerTrust);
        if (x.kind().equals("formulas") && FormulaVersions.ACTIONS.contains(action))
            return FormulaVersions.change(s, u, x, action, b);
        if (x.kind().equals("fees") && action.equals("EDIT_EXPENSE_LINES"))
            return FeeExpenses.change(s, u, x, b);
        if (MasterData.KINDS.contains(x.kind())
                && Set.of("UPDATE", "ENABLE", "DISABLE").contains(action))
            return MasterData.change(s, this, u, x, action, b);
        Map<String, Object> d = new LinkedHashMap<>(x.data());
        d.put("lastReason", reason);
        String status = x.status(), owner = x.owner();
        switch (x.kind()) {
            case "orders" -> {
                if (action.equals("SET_SETTLEMENT")) {
                    allow(u.is("ADMIN", "FINANCE"));
                    check(!Set.of("CLOSED", "CANCELLED").contains(x.status()), "已结束工单不能再配置结费");
                    Item formula = related(u, required(b, "formulaId", 36), "formulas");
                    state(formula, "ACTIVE");
                    String payee = required(b, "payeeType", 20);
                    check(Set.of("PERSON", "SUPPLIER").contains(payee), "收款类型无效");
                    d.put("formulaId", formula.id());
                    d.put("formulaRuleVersion", FormulaVersions.number(formula));
                    d.put("payeeType", payee);
                    d.put("settlementConfiguredBy", u.id());
                    return s.save(u, x, status, owner, d, "SET_SETTLEMENT_orders");
                }
                if (action.equals("SCHEDULE")) {
                    allow(u.is("ADMIN", "DISPATCHER"));
                    state(x, "NEW", "ASSIGNED", "ACCEPTED", "IN_PROGRESS", "WAITING_PARTS");
                    String start = required(b, "appointmentStart", 30),
                            end = required(b, "appointmentEnd", 30);
                    long from = Appointments.instant(start), to = Appointments.instant(end);
                    check(to > from && to - from <= 86400000L, "预约结束时间须晚于开始时间，单次最多24小时");
                    check(to > System.currentTimeMillis(), "预约结束时间不能早于当前时间");
                    d.put("appointmentStart", start);
                    d.put("appointmentEnd", end);
                    d.put("appointmentContact", required(b, "appointmentContact", 120));
                    Appointments.checkSlot(s, u, x.id(), x.owner(), d);
                    return s.save(u, x, status, owner, d, "SCHEDULE_orders");
                }
                if (action.equals("REASSIGN") || action.equals("CANCEL")) {
                    allow(u.is("ADMIN", "DISPATCHER"));
                    state(x, "NEW", "ASSIGNED", "ACCEPTED");
                    var parts = s.referencing(s.internal(u), "parts", "orderId", x.id());
                    var clearance = OrderPartsClearance.inspect(s,u,x.id(),parts,p->{});
                    check(clearance.anomalies() == 0, "存在状态或数量异常的备件，请先核对原始备件单");
                    check(
                            !clearance.everShipped(),
                            "已有发货记录，不能直接改派或取消；请完成原工程师交接及退件处理");
                    if (action.equals("REASSIGN")) {
                        String engineerId = required(b, "engineerId", 36);
                        check(!engineerId.equals(owner), "请选择不同工程师");
                        long active =
                                s.db.queryForObject(
                                        "SELECT COUNT(*) FROM ac_user WHERE id=? AND tenant=? AND"
                                            + " role='ENGINEER' AND status='ACTIVE' AND supplier=?",
                                        Long.class,
                                        engineerId,
                                        u.tenant(),
                                        x.supplier());
                        check(active == 1, "需选择同一服务商的有效工程师");
                        Appointments.checkSlot(s, u, x.id(), engineerId, d);
                        d.put("previousEngineerId", owner);
                        owner = engineerId;
                        status = "ASSIGNED";
                        for (Item part : parts)
                            if (!part.status().equals("REJECTED"))
                                s.save(
                                        u,
                                        part,
                                        part.status(),
                                        owner,
                                        part.data(),
                                        "REASSIGN_parts");
                    } else {
                        for (Item part : parts)
                            if (!Set.of("REJECTED", "COMPLETE").contains(part.status()))
                                act(
                                        s.internal(u),
                                        part,
                                        "CANCEL_REMAINDER",
                                        Map.of("reason", reason));
                        status = "CANCELLED";
                    }
                    return s.save(u, x, status, owner, d, action + "_orders");
                }
                WorkOrderFlow.Action a = WorkOrderFlow.Action.valueOf(action);
                WorkOrderFlow.Role role;
                if (a == WorkOrderFlow.Action.ASSIGN) {
                    allow(u.is("ADMIN", "DISPATCHER"));
                    state(x, "NEW");
                    role = WorkOrderFlow.Role.DISPATCHER;
                    var engineer =
                            s.db.queryForList(
                                    "SELECT id FROM ac_user WHERE id=? AND tenant=? AND"
                                            + " role='ENGINEER' AND status='ACTIVE' AND supplier=?",
                                    required(b, "engineerId", 36),
                                    u.tenant(),
                                    x.supplier());
                    check(!engineer.isEmpty(), "需选择本供应商的已审核工程师");
                    Appointments.checkSlot(s, u, x.id(), text(b, "engineerId"), d);
                } else if (a == WorkOrderFlow.Action.RETURN || a == WorkOrderFlow.Action.CLOSE) {
                    allow(u.is("ADMIN", "REVIEWER"));
                    role = WorkOrderFlow.Role.REVIEWER;
                } else {
                    allow(u.is("ENGINEER"));
                    role = WorkOrderFlow.Role.ENGINEER;
                }
                if (a == WorkOrderFlow.Action.SUBMIT || a == WorkOrderFlow.Action.CLOSE) {
                    var clearance = OrderPartsClearance.inspect(s,u,x.id(),s.referencing(s.internal(u), "parts", "orderId", x.id()),p->{});
                    if (clearance.pending() > 0) throw new IllegalStateException(clearance.blocker());
                }
                if (a == WorkOrderFlow.Action.SUBMIT) {
                    d.put("serviceChecklist", ServiceChecklist.readySnapshot(s, u, x));
                    if (Boolean.TRUE.equals(
                            BusinessPolicy.orderPolicy(x).get("reportAttachmentRequired"))) {
                        check(
                                s.db.queryForObject(
                                                "SELECT COUNT(*) FROM ac_attachment WHERE tenant=?"
                                                        + " AND record_id=?",
                                                Long.class,
                                                u.tenant(),
                                                x.id())
                                        > 0,
                                "此工单要求上传服务报告附件后才能提交");
                    }
                    d.put("report", required(b, "report", 4000));
                    d.put("hours", amount(b, "hours"));
                    d.put("distance", amount(b, "distance"));
                    ServiceReportHistory.capture(s, u, x, d);
                }
                if (a == WorkOrderFlow.Action.DECLINE) {
                    check(
                            s.referencing(s.internal(u), "parts", "orderId", x.id()).stream()
                                    .allMatch(part -> part.status().equals("REJECTED")),
                            "存在备件申请，不能直接退回派单，请联系调度办理交接");
                    d.put("lastDeclinedBy", u.id());
                    d.put("lastDeclinedAt", System.currentTimeMillis());
                    d.put("lastDeclineReason", reason);
                    d.put(
                            "declineCount",
                            d.containsKey("declineCount")
                                    ? integer(d, "declineCount", 0, 999999) + 1
                                    : 1);
                }
                if (a == WorkOrderFlow.Action.START
                        && Boolean.TRUE.equals(
                                BusinessPolicy.orderPolicy(x).get("appointmentRequired"))) {
                    check(!text(d, "appointmentStart").isBlank(), "此工单须先由调度登记上门预约，再开始处理");
                }
                boolean ready = !text(d, "report").isBlank();
                if (a == WorkOrderFlow.Action.CLOSE) ServiceChecklist.readySnapshot(s, u, x);
                var before =
                        new WorkOrderFlow.Snapshot(
                                WorkOrderFlow.State.valueOf(x.status()),
                                x.version(),
                                x.owner(),
                                text(x.data(), "submittedBy"));
                var after =
                        WorkOrderFlow.apply(
                                before,
                                x.version(),
                                a,
                                role,
                                u.id(),
                                text(b, "engineerId"),
                                reason,
                                ready);
                status = after.state().name();
                owner = Objects.toString(after.engineerId(), "");
                d.put("submittedBy", Objects.toString(after.submittedBy(), ""));
            }
            case "parts" -> {
                SpareBalance bal = OrderPartsClearance.checkedBalance(x);
                Item stock = related(s.internal(u), text(d, "stockId"), "stock");
                var inventory = new LinkedHashMap<>(stock.data());
                long delta = 0, reserveDelta = 0;
                switch (action) {
                    case "APPROVE" -> {
                        allow(u.is("ADMIN", "WAREHOUSE"));
                        state(x, "REQUESTED");
                        check(stock.status().equals("ACTIVE"), "物料已停用，不能新增库存预占");
                        reserveDelta = bal.requested();
                        check(
                                integer(inventory, "available", 0, 100000000) - stockReserved(inventory)
                                        >= reserveDelta,
                                "可分配库存不足，不能审核预占");
                        status = "APPROVED";
                    }
                    case "REJECT" -> {
                        allow(u.is("ADMIN", "WAREHOUSE"));
                        state(x, "REQUESTED");
                        status = "REJECTED";
                    }
                    case "SHIP" -> {
                        allow(u.is("ADMIN", "WAREHOUSE"));
                        state(x, "APPROVED", "SHIPPED");
                        long q = integer(b, "quantity", 1, 1000000);
                        bal = bal.ship(q);
                        delta = -q;
                        reserveDelta = -q;
                        d.put("tracking", required(b, "tracking", 160));
                        ShipmentBatches.record(s, u, x, b, q);
                        status = "SHIPPED";
                    }
                    case "CANCEL_REMAINDER" -> {
                        allow(u.is("ADMIN", "WAREHOUSE"));
                        state(x, "REQUESTED", "APPROVED", "SHIPPED");
                        long remainder = bal.requested() - bal.shipped();
                        check(remainder > 0, "没有待发数量");
                        if (!x.status().equals("REQUESTED")) {
                            reserveDelta = -remainder;
                        }
                        d.put("originalRequested", bal.requested());
                        if (bal.shipped() == 0) {
                            status = "REJECTED";
                        } else {
                            bal =
                                    new SpareBalance(
                                            bal.shipped(),
                                            bal.shipped(),
                                            bal.used(),
                                            bal.returned(),
                                            bal.restocked(),
                                            bal.writtenOff());
                            d.put("requested", bal.requested());
                        }
                    }
                    case "USE" -> {
                        allow(u.is("ENGINEER") && x.owner().equals(u.id()));
                        state(x, "SHIPPED");
                        bal = bal.consume(integer(b, "quantity", 1, 1000000));
                    }
                    case "RETURN" -> {
                        allow(u.is("ENGINEER") && x.owner().equals(u.id()));
                        state(x, "SHIPPED");
                        long q=integer(b,"quantity",1,1000000);
                        var before=bal;
                        bal = bal.receiveReturn(q);
                        PartReturns.receive(s,u,x,before,d,q,reason);
                    }
                    case "INSPECT" -> {
                        allow(u.is("ADMIN", "WAREHOUSE"));
                        state(x, "SHIPPED");
                        long accepted = integer(b, "accepted", 0, 1000000),
                                rejected = integer(b, "rejected", 0, 1000000);
                        var before=bal;
                        bal = bal.inspect(accepted, rejected);
                        PartReturns.inspect(s,u,x,before,d,text(b,"returnLotId"),accepted,rejected);
                        delta = accepted;
                    }
                    default -> throw new IllegalArgumentException("不支持此备件操作");
                }
                if (delta != 0 || reserveDelta != 0) {
                    if(reserveDelta!=0) StockReservations.review(s,u,stock,0).requireMatched();
                    long reserved=stockReserved(inventory);
                    long available = integer(inventory, "available", 0, 100000000);
                    check(
                            available + delta >= 0
                                    && available + delta <= 100000000
                                    && reserved + reserveDelta >= 0
                                    && reserved + reserveDelta <= available + delta,
                            "库存或预占数量不一致");
                    inventory.put("available", available + delta);
                    inventory.put("reserved", reserved + reserveDelta);
                    inventory.put("lastOrderId", text(d, "orderId"));
                    inventory.put("lastPartId", x.id());
                    if(action.equals("INSPECT"))inventory.put("lastInspectionLotId",d.get("lastInspectionLotId"));
                    inventory.put("lastReason", reason);
                    s.save(u, stock, stock.status(), stock.owner(), inventory, "STOCK_" + action);
                }
                d.put("shipped", bal.shipped());
                d.put("used", bal.used());
                d.put("returned", bal.returned());
                d.put("restocked", bal.restocked());
                d.put("writtenOff", bal.writtenOff());
                if (bal.shipped() == bal.requested() && bal.allShippedAccountedFor()) {
                    status = "COMPLETE";
                }
            }
            case "stock" -> {
                allow(u.is("ADMIN", "WAREHOUSE"));
                check(action.equals("RECEIVE"), "仅支持补充入库");
                state(x, "ACTIVE");
                long count =
                        integer(d, "available", 0, 100000000) + integer(b, "quantity", 1, 1000000);
                check(count <= 100000000, "库存上限");
                d.put("available", count);
            }
            case "formulas" -> {
                throw new IllegalArgumentException("不支持的公式操作");
            }
            case "fees" -> {
                if (action.equals("EDIT_EXTRA")) {
                    allow(u.is("ADMIN", "FINANCE"));
                    state(x, "DRAFT");
                    check(!d.containsKey("expenseLines"), "本单已采用费用明细，请维护明细而不是直接覆盖合计");
                    BigDecimal extra = amount(b, "extra");
                    @SuppressWarnings("unchecked")
                    Map<String, Object> rule = (Map<String, Object>) d.get("formulaSnapshot");
                    var calculation =
                            FormulaVersions.calculate(
                                    rule,
                                    Map.of(
                                            "hours",
                                            amount(d, "hours"),
                                            "distance",
                                            amount(d, "distance"),
                                            "extra",
                                            extra));
                    BigDecimal total = (BigDecimal) calculation.get("amount");
                    check(
                            total.signum() > 0 && total.compareTo(new BigDecimal("100000000")) <= 0,
                            "结费金额超出范围");
                    d.put("extra", extra);
                    d.put(
                            "extraReason",
                            extra.signum() > 0 ? required(b, "extraReason", 1000) : "");
                    d.put("amount", total);
                    d.put("calculation", calculation);
                    d.remove("resolution");
                    d.put("createdBy", u.id());
                } else if (action.equals("REVISE_REJECTED")) {
                    allow(u.is("ADMIN", "FINANCE"));
                    state(x, "REJECTED");
                    check(text(d, "allocationId").isBlank(), "费用已有归集占用，不能恢复草稿");
                    String order = required(d, "orderId", 36);
                    check(
                            s.referenceCount(u, "fees", "orderId", order, "REJECTED") == 0,
                            "该工单已有另一张有效费用，请处理现有结费，不能重复恢复");
                    d.put("revisionReason", reason);
                    d.put("createdBy", u.id());
                    status = "DRAFT";
                } else if (action.equals("REOPEN")) {
                    allow(u.is("ADMIN", "FINANCE"));
                    state(x, "CONFIRMED");
                    check(text(d, "allocationId").isBlank(), "费用已占用，先作废未确认账单或驳回未付款提现");
                    d.put("createdBy", u.id());
                    d.put("reopenReason", reason);
                    status = "DRAFT";
                } else if (action.equals("APPROVE") || action.equals("REJECT")) {
                    allow(u.is("ADMIN", "FINANCE"));
                    allow(!u.id().equals(text(d, "createdBy")));
                    state(x, "DRAFT");
                    status = action.equals("APPROVE") ? "APPROVED" : "REJECTED";
                } else if (action.equals("CONFIRM") || action.equals("DISPUTE")) {
                    allow(
                            text(d, "payeeType").equals("PERSON")
                                    ? u.is("ENGINEER") && u.id().equals(x.owner())
                                    : u.is("SUPPLIER") && u.supplier().equals(x.supplier()));
                    state(x, "APPROVED");
                    status = action.equals("CONFIRM") ? "CONFIRMED" : "DISPUTED";
                    if (action.equals("DISPUTE")) {
                        d.put("claim", reason);
                        d.remove("resolution");
                    } else {
                        d.put("confirmationReason", reason);
                    }
                } else if (action.equals("RESOLVE")) {
                    allow(u.is("ADMIN", "FINANCE"));
                    state(x, "DISPUTED");
                    BigDecimal resolved = amount(b, "amount");
                    check(resolved.signum() > 0, "申诉处理后的结费金额须大于0");
                    @SuppressWarnings("unchecked")
                    var rule = (Map<String, Object>) d.get("formulaSnapshot");
                    var calculation = new LinkedHashMap<>(FormulaVersions.calculate(rule, d));
                    BigDecimal formulaAmount = (BigDecimal) calculation.get("amount");
                    calculation.put("formulaAmount", formulaAmount);
                    calculation.put("adjustment", resolved.subtract(formulaAmount));
                    calculation.put("amount", resolved);
                    d.put("calculation", calculation);
                    d.put("amount", resolved);
                    d.put("resolution", reason);
                    status = "DRAFT";
                    d.put("createdBy", u.id());
                } else {
                    throw new IllegalArgumentException("不支持此结费操作");
                }
            }
            case "bills" -> {
                if (action.equals("VOID")) {
                    allow(u.is("ADMIN", "FINANCE"));
                    state(x, "PENDING", "DISPUTED");
                    BillCorrection.requireUnsettled(s,u,x);
                    for (Item fee : BillCorrection.allocatedFees(s,u,x)) {
                        var body = new LinkedHashMap<>(fee.data());
                        body.remove("allocationId");
                        s.save(u, fee, fee.status(), fee.owner(), body, "VOID_BILL_RELEASE");
                    }
                    status = "VOID";
                } else if (action.equals("CONFIRM") || action.equals("DISPUTE")) {
                    allow(u.is("SUPPLIER"));
                    state(x, "PENDING");
                    if(action.equals("CONFIRM")) BillCorrection.validateFees(s,u,x);
                    status = action.equals("CONFIRM") ? "CONFIRMED" : "DISPUTED";
                    if (action.equals("DISPUTE")) {
                        BillCorrection.identifyClaim(d, text(b,"claimFeeId"));
                        d.put("claim", reason);
                        d.remove("resolution");
                    } else {
                        d.put("confirmationReason", reason);
                    }
                } else if (action.equals("RESOLVE")) {
                    allow(u.is("ADMIN", "FINANCE"));
                    state(x, "DISPUTED");
                    BillCorrection.validateFees(s,u,x);
                    status = "PENDING";
                    d.put("resolution", reason);
                } else if (action.equals("SUBMIT_EXTERNAL")) {
                    allow(u.is("ADMIN", "FINANCE"));
                    state(x, "CONFIRMED");
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "外部结费渠道尚未配置，账单未发送");
                } else {
                    throw new IllegalArgumentException("不支持此账单操作");
                }
            }
            case "withdrawals" -> {
                allow(u.is("ADMIN", "FINANCE"));
                allow(!u.id().equals(x.owner()));
                if (action.equals("APPROVE")) {
                    state(x, "PENDING");
                    check(WithdrawalCancellation.notSent(d),"已有付款记录，不能重新审批");
                    WithdrawalFees.verifySource(s,u,x,WithdrawalFees.allocated(s,u,x));
                    status = "APPROVED_NOT_CONFIGURED";
                    d.put("approvedBy", u.id());
                    d.put("paymentStatus", "NOT_SENT");
                } else if (action.equals("REJECT")) {
                    state(x, "PENDING", "APPROVED_NOT_CONFIGURED", "PAYMENT_FAILED");
                    if(!x.status().equals("PAYMENT_FAILED")) check(WithdrawalCancellation.notSent(d),
                            "存在付款请求或流水，不能驳回释放费用");
                    status = "REJECTED";
                    for (Item f : WithdrawalFees.allocated(s,u,x)) {
                        var body = new LinkedHashMap<>(f.data());
                        body.remove("allocationId");
                        s.save(u, f, f.status(), f.owner(), body, "RELEASE_FEE");
                    }
                } else if (action.equals("PAY") || action.equals("QUERY")) {
                    state(x, "APPROVED_NOT_CONFIGURED");
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT, "支付渠道未接入商户与验签配置；未发起任何资金操作");
                } else {
                    throw new IllegalArgumentException("不支持此提现操作");
                }
            }
            default -> {
                allow(u.is("ADMIN", "DISPATCHER"));
                check(action.equals("DISABLE"), "仅支持业务停用；历史不删除");
                state(x, "ACTIVE");
                status = "DISABLED";
            }
        }
        Item saved = s.save(u, x, status, owner, d, action + "_" + x.kind());
        if (x.kind().equals("orders")
                && action.equals("CLOSE")
                && !text(d, "formulaId").isBlank()) {
            // 关单与待审费用同一事务；不绕过独立费用审核或收款人确认。
            create(
                    s.internal(u),
                    "fees",
                    Map.of(
                            "title",
                            x.title() + " / 结费",
                            "orderId",
                            x.id(),
                            "formulaId",
                            text(d, "formulaId"),
                            "payeeType",
                            text(d, "payeeType"),
                            "extra",
                            0));
        }
        return saved;
    }
}
