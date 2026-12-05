package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** 定时查单只查询原单号，不会发起新转账。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@RestController
public class PaymentReconciliation {
    final Store s;
    final Accounts accounts;
    final Payments payments;
    final WechatTransfer wechat;
    final boolean enabled;
    final TransactionTemplate tx;
    final User system =
            new User("payment-reconcile", "default", "payment-reconcile", "定时付款核对", "FINANCE", "");

    public PaymentReconciliation(
            Store s,
            Accounts accounts,
            Payments payments,
            WechatTransfer wechat,
            @Value("${app.payment-reconcile-enabled:false}") boolean enabled,
            PlatformTransactionManager tm) {
        this.s = s;
        this.accounts = accounts;
        this.payments = payments;
        this.wechat = wechat;
        this.enabled = enabled;
        tx = new TransactionTemplate(tm);
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void scheduled() {
        if (!enabled || !wechat.enabled()) return;
        try {
            wechat.validateConfig();
        } catch (RuntimeException invalid) {
            return;
        }
        // 依据最近查单时间轮转；每轮最多3笔，避免待确认单长期占据队列。
        var rows =
                s.db.query(
                        "SELECT r.* FROM ac_record r WHERE r.tenant=? AND r.kind='withdrawals' AND"
                            + " r.status IN"
                            + " ('PAYMENT_PENDING','PAYMENT_UNKNOWN','WAIT_USER_CONFIRM') AND NOT EXISTS"
                            + " (SELECT 1 FROM ac_payment_check c WHERE c.tenant=r.tenant AND c.withdrawal_id=r.id"
                            + " AND c.outcome IN ('NO_REQUEST','INVALID_SOURCE') AND c.finished_at>=r.updated_at) ORDER BY"
                            + " COALESCE((SELECT MAX(c.started_at) FROM ac_payment_check c WHERE"
                            + " c.tenant=r.tenant AND c.withdrawal_id=r.id),0),r.updated_at,r.id"
                            + " LIMIT 3",
                        (r, n) -> s.row(r),
                        system.tenant());
        for (Item item : rows) reconcile(item);
    }

    void reconcile(Item selected) {
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        Boolean claimed =
                tx.execute(
                        t -> {
                            s.lock();
                            Item current = s.find(system, selected.id());
                            if (current.version() != selected.version()
                                    || !Set.of(
                                                    "PAYMENT_PENDING",
                                                    "PAYMENT_UNKNOWN",
                                                    "WAIT_USER_CONFIRM")
                                            .contains(current.status())) return false;
                            long lease=PaymentOriginal.lease(current.data());
                            boolean missing=!(current.data().get("paymentPayload") instanceof Map<?,?>);
                            if (missing || lease<0 || !PaymentOriginal.matches(current,current.data())) {
                                String outcome=missing?"NO_REQUEST":"INVALID_SOURCE";
                                long prior=s.db.queryForObject("SELECT COUNT(*) FROM ac_payment_check WHERE tenant=?"
                                        +" AND withdrawal_id=? AND outcome=? AND finished_at>=?",
                                        Long.class,system.tenant(),current.id(),outcome,current.updatedAt());
                                if(prior==0) s.db.update("INSERT INTO ac_payment_check VALUES"
                                        +" (?,?,?,?,?,?,?,?,?)",id,system.tenant(),current.id(),
                                        current.status(),current.status(),outcome,missing?"缺少原付款请求，未访问网关，请人工核对":"原提现资料或处理标记不一致，保留费用占用，未访问网关",now,now);
                                return false;
                            }
                            if (lease >= System.currentTimeMillis()) return false;
                            long running =
                                    s.db.queryForObject(
                                            "SELECT COUNT(*) FROM ac_payment_check WHERE tenant=?"
                                                + " AND withdrawal_id=? AND outcome='RUNNING' AND"
                                                + " started_at>?",
                                            Long.class,
                                            system.tenant(),
                                            current.id(),
                                            now - 120000);
                            if (running > 0) return false;
                            s.db.update(
                                    "UPDATE ac_payment_check SET"
                                        + " outcome='INTERRUPTED',finished_at=?,message='查单进程中断，后续仍使用原单号核对'"
                                        + " WHERE tenant=? AND withdrawal_id=? AND"
                                        + " outcome='RUNNING'",
                                    now,
                                    system.tenant(),
                                    current.id());
                            s.db.update(
                                    "INSERT INTO ac_payment_check VALUES"
                                        + " (?,?,?,?,?,'RUNNING','',?,0)",
                                    id,
                                    system.tenant(),
                                    current.id(),
                                    current.status(),
                                    current.status(),
                                    now);
                            return true;
                        });
        if (!Boolean.TRUE.equals(claimed)) return;
        String outcome = "PENDING", message = "支付尚未到终态";
        try {
            payments.process(
                    system,
                    selected.id(),
                    "QUERY",
                    Map.of("version", selected.version(), "reason", "定时核对原付款单号"));
        } catch (ResponseStatusException e) {
            outcome = "ERROR";
            message = Objects.toString(e.getReason(), "自动查单失败");
        } catch (RuntimeException e) {
            outcome = "ERROR";
            message = "自动查单未完成，请由财务核对原单号";
        }
        String result = outcome, reason = message;
        tx.execute(
                t -> {
                    s.lock();
                    Item current = s.find(system, selected.id());
                    String finalOutcome = result, finalMessage = reason;
                    if (Set.of("PAID", "PAYMENT_FAILED", "REJECTED").contains(current.status())) {
                        finalOutcome = "FINAL";
                        finalMessage = "已核对资金终态";
                    } else if (current.status().equals("PAYMENT_UNKNOWN")) {
                        finalOutcome = "UNKNOWN";
                        finalMessage = "网关结果未确认，保留占用并继续原单号查单";
                    }
                    s.db.update(
                            "UPDATE ac_payment_check SET"
                                + " after_status=?,outcome=?,message=?,finished_at=? WHERE id=?",
                            current.status(),
                            finalOutcome,
                            finalMessage,
                            System.currentTimeMillis(),
                            id);
                    s.audit(
                            system,
                            "PAYMENT_RECONCILE",
                            current.id(),
                            Map.of("status", selected.status()),
                            Map.of(
                                    "status",
                                    current.status(),
                                    "outcome",
                                    finalOutcome,
                                    "message",
                                    finalMessage));
                    return null;
                });
    }

    @GetMapping("/api/payments/checks")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object checks(HttpServletRequest req, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "history") String view) {
        User u = accounts.auth(req);
        allow(u.is("ADMIN", "FINANCE"));
        check(page >= 1 && page <= 100000, "页码无效");
        check(Set.of("history","pending").contains(view),"核对视图无效");
        String pendingWhere=" FROM ac_record r WHERE r.tenant=? AND r.kind='withdrawals' AND"
                +" r.status IN ('PAYMENT_PENDING','PAYMENT_UNKNOWN','WAIT_USER_CONFIRM')";
        long pending=s.db.queryForObject("SELECT COUNT(*)"+pendingWhere,Long.class,u.tenant());
        long total = view.equals("pending") ? pending :
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_payment_check WHERE tenant=?",
                        Long.class,
                        u.tenant());
        var rows = view.equals("pending") ? s.db.queryForList(
                "SELECT r.id,r.title,r.status,r.updated_at,(SELECT MAX(c.started_at) FROM ac_payment_check c"
                        +" WHERE c.tenant=r.tenant AND c.withdrawal_id=r.id) last_check_at"+pendingWhere
                        +" ORDER BY r.updated_at,r.id LIMIT 20 OFFSET ?",u.tenant(),(page-1)*20) :
                s.db.queryForList(
                        "SELECT c.*,r.title,r.id AS source_id FROM ac_payment_check c LEFT JOIN ac_record r ON"
                            + " r.id=c.withdrawal_id AND r.tenant=c.tenant AND r.kind='withdrawals' WHERE c.tenant=? ORDER"
                            + " BY c.started_at DESC,c.id LIMIT 20 OFFSET ?",
                        u.tenant(),
                        (page - 1) * 20);
        boolean configured = true;
        try {
            wechat.validateConfig();
        } catch (RuntimeException e) {
            configured = false;
        }
        return Map.of(
                "view",view,
                "items",
                rows,
                "total",
                total,
                "page",
                page,
                "pending",
                pending,
                "enabled",
                enabled,
                "configured",
                configured,
                "note",
                "自动核对每分钟最多3笔，仅查询已发起的原付款单号，不发起新转账、不释放未知结果费用；此记录不是银行资金对账单。");
    }
}
