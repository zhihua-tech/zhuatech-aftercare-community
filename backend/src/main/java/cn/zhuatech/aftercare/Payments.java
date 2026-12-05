package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.function.Supplier;

/** 付款先持久化原单号再访问网关；不以超时或 HTTP 200 认定到账。知华科技 https://www.zhuatech.cn/ */
@RestController
public class Payments {
    final Store s;
    final Accounts accounts;
    final WechatTransfer wechat;
    final TransactionTemplate tx;
    final PaymentSettlement settlement;
    final WechatIdentities identities;

    public Payments(
            Store s,
            Accounts a,
            WechatTransfer w,
            PlatformTransactionManager tm,
            PaymentSettlement settlement,
            WechatIdentities identities) {
        this.s = s;
        accounts = a;
        wechat = w;
        tx = new TransactionTemplate(tm);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.settlement = settlement;
        this.identities = identities;
    }

    @PostMapping("/api/withdrawals/{id}/payment/{action}")
    public Object execute(
            HttpServletRequest req,
            @PathVariable String id,
            @PathVariable String action,
            @RequestBody Map<String, Object> b) {
        User user = accounts.auth(req);
        return process(user, id, action, b, () -> accounts.auth(req));
    }

    Object process(User user, String id, String action, Map<String, Object> b) {
        return process(user, id, action, b, () -> user);
    }

    Object process(
            User user,
            String id,
            String action,
            Map<String, Object> b,
            Supplier<User> authorization) {
        allow(user.is("ADMIN", "FINANCE"));
        check(Set.of("PAY", "QUERY").contains(action), "付款操作无效");
        if (!wechat.enabled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "支付商户尚未配置，没有发起真实付款");
        }
        wechat.validateConfig();
        Item prepared =
                tx.execute(
                        t -> {
                            s.lock();
                            User currentActor = authorization.get();
                            allow(
                                    currentActor.is("ADMIN", "FINANCE")
                                            && currentActor.id().equals(user.id())
                                            && currentActor.tenant().equals(user.tenant()));
                            Item x = s.find(user, id);
                            check(x.kind().equals("withdrawals"), "不是提现单据");
                            allow(!x.owner().equals(user.id()));
                            if (Business.integer(b, "version", 0, Long.MAX_VALUE) != x.version()) {
                                throw new ResponseStatusException(HttpStatus.CONFLICT, "请刷新提现单据");
                            }
                            Business.state(
                                    x,
                                    "APPROVED_NOT_CONFIGURED",
                                    "PAYMENT_UNKNOWN",
                                    "PAYMENT_PENDING",
                                    "WAIT_USER_CONFIRM");
                            Map<String, Object> data = new LinkedHashMap<>(x.data());
                            if (action.equals("PAY"))
                                check(x.status().equals("APPROVED_NOT_CONFIGURED") && WithdrawalCancellation.notSent(data),
                                        "已存在付款请求或流水，只能核对原单，不能再次提交付款");
                            else check(data.get("paymentPayload") instanceof Map<?,?>,
                                    "没有可核对的原付款请求，不能发起网关查询");
                            long lease=PaymentOriginal.lease(data);
                            check(lease>=0,"原付款处理标记异常，请人工核对");
                            check(lease < System.currentTimeMillis(), "正在处理付款，请稍后查单");
                            required(b, "reason", 1000);
                            if (action.equals("PAY")) {
                                identities.requirePayment(user, x, wechat.config("WECHAT_APP_ID"));
                                WithdrawalFees.verifySource(s,user,x,WithdrawalFees.allocated(s,user,x));
                                check(
                                        "true".equals(text(b, "recipientVerified")),
                                        "财务须先核对收款人 OpenID 和身份");
                                data.put("recipientVerifiedBy", user.name());
                                data.put("recipientVerifiedAt", System.currentTimeMillis());
                            }
                            if (!data.containsKey("paymentPayload")) {
                                check(action.equals("PAY"), "该单尚未发起付款");
                                data.put("paymentPayload", wechat.payload(x));
                                data.put("paymentMerchant", wechat.config("WECHAT_MCH_ID"));
                            }
                            check(PaymentOriginal.matches(x,data),"冻结请求与原提现单不一致，未访问网关");
                            check(
                                    text(data, "paymentMerchant")
                                            .equals(wechat.config("WECHAT_MCH_ID")),
                                    "付款商户发生变化，禁止跨商户重试");
                            data.put("paymentLease", System.currentTimeMillis() + 60000);
                            data.put("paymentStatus", "REQUESTING");
                            data.put("lastReason", text(b, "reason"));
                            return s.save(
                                    user,
                                    x,
                                    "PAYMENT_PENDING",
                                    x.owner(),
                                    data,
                                    "PAYMENT_PREPARED");
                        });
        Map<String, Object> result = null;
        String error = "";
        try {
            result =
                    wechat.request(
                            s.map(s.json(prepared.data().get("paymentPayload"))),
                            action.equals("QUERY"));
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            error = "网关结果未确认，请使用原单号查单。";
        }
        final Map<String, Object> response = result;
        final String failure = error;
        return tx.execute(
                t -> {
                    s.lock();
                    Item current = s.find(user, id);
                    if (current.version() != prepared.version()) {
                        return current;
                    }
                    if (response != null
                            && action.equals("QUERY")
                            && Set.of("SUCCESS", "FAIL", "CANCELLED")
                                    .contains(text(response, "state"))) {
                        return settlement.terminal(
                                user, current, response, wechat.config("WECHAT_MCH_ID"), false);
                    }
                    Map<String, Object> data = new LinkedHashMap<>(current.data());
                    String status = "PAYMENT_UNKNOWN";
                    data.put("paymentLease", 0);
                    data.put("paymentCheckedAt", System.currentTimeMillis());
                    if (response == null) {
                        data.put("paymentStatus", "UNKNOWN");
                        data.put("paymentMessage", failure);
                    } else {
                        String remote = text(response, "state");
                        data.put("paymentStatus", remote);
                        data.put("providerBillNo", text(response, "transfer_bill_no"));
                        // 查询接口未返回 package_info 时保留发起转账的确认凭据。
                        if (!text(response, "package_info").isBlank()) {
                            data.put("packageInfo", text(response, "package_info"));
                        }
                        // 只允许验签并核对金额/收款人的查询结果进入资金终态。
                        status =
                                remote.equals("WAIT_USER_CONFIRM")
                                        ? "WAIT_USER_CONFIRM"
                                        : "PAYMENT_PENDING";
                        data.put(
                                "paymentMessage",
                                status.equals("WAIT_USER_CONFIRM")
                                        ? "请收款人在微信内登录本人账号确认收款；须先配置微信网页授权"
                                        : "以查单终态为准");
                    }
                    return s.save(user, current, status, current.owner(), data, "PAYMENT_RESULT");
                });
    }
}
