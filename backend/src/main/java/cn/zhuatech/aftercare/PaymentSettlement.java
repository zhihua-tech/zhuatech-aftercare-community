package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.*;

/** 查单与通知共用的资金终态边界。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@Service
public class PaymentSettlement {
    final Store s;

    public PaymentSettlement(Store s) {
        this.s = s;
    }

    void validate(Item withdrawal, Map<String, Object> result, String merchant, boolean callback) {
        check(withdrawal.kind().equals("withdrawals"), "付款单据类型不正确");
        check(withdrawal.data().get("paymentPayload") instanceof Map<?, ?>, "单据没有已冻结的付款请求");
        check(PaymentOriginal.matches(withdrawal,withdrawal.data()),"冻结付款请求与原提现不一致，保留费用占用");
        Map<String, Object> payload = s.map(s.json(withdrawal.data().get("paymentPayload")));
        check(merchant.equals(text(withdrawal.data(), "paymentMerchant")), "付款商户不一致");
        if (callback) check(merchant.equals(text(result, "mch_id")), "通知商户不一致");
        check(text(result, "out_bill_no").equals(text(payload, "out_bill_no")), "付款单号不一致");
        check(text(result, "openid").equals(text(payload, "openid")), "付款收款人不一致");
        if (!callback) check(text(result, "appid").equals(text(payload, "appid")), "付款 AppID 不一致");
        long expected =
                Business.amount(withdrawal.data(), "amount").movePointRight(2).longValueExact();
        check(
                expected == Business.integer(payload, "transfer_amount", 1, Long.MAX_VALUE)
                        && expected
                                == Business.integer(result, "transfer_amount", 1, Long.MAX_VALUE),
                "付款金额不一致");
        String bill = required(result, "transfer_bill_no", 64);
        check(
                text(withdrawal.data(), "providerBillNo").isBlank()
                        || text(withdrawal.data(), "providerBillNo").equals(bill),
                "微信转账单号发生变化");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Item terminal(
            User actor,
            Item current,
            Map<String, Object> response,
            String merchant,
            boolean callback) {
        validate(current, response, merchant, callback);
        String remote = text(response, "state");
        check(Set.of("SUCCESS", "FAIL", "CANCELLED").contains(remote), "付款尚未到终态");
        boolean success = remote.equals("SUCCESS");
        if (current.status().equals("PAID")) {
            if (!success)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "已支付单据收到不同终态，需人工核对");
            return current;
        }
        if (Set.of("PAYMENT_FAILED", "REJECTED").contains(current.status())) {
            if (success)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "已失败/释放单据收到成功结果，需人工核对");
            return current;
        }
        Business.state(current, "PAYMENT_PENDING", "PAYMENT_UNKNOWN", "WAIT_USER_CONFIRM");
        var data = new LinkedHashMap<>(current.data());
        data.put("paymentStatus", remote);
        data.put("providerBillNo", text(response, "transfer_bill_no"));
        data.put("paymentLease", 0);
        data.put("paymentCheckedAt", System.currentTimeMillis());
        data.put("paymentMessage", success ? "已核对支付终态" : "支付明确失败/撤销，可审核后释放费用");
        data.put("paymentResultSource", callback ? "CALLBACK" : "QUERY");
        if (!text(response, "fail_reason").isBlank())
            data.put("paymentFailureReason", text(response, "fail_reason"));
        if (success) {
            for (Item fee : WithdrawalFees.allocated(s,actor,current))
                s.save(actor, fee, "PAID", fee.owner(), fee.data(), "FEE_PAID");
        }
        return s.save(
                actor,
                current,
                success ? "PAID" : "PAYMENT_FAILED",
                current.owner(),
                data,
                callback ? "PAYMENT_CALLBACK_RESULT" : "PAYMENT_QUERY_RESULT");
    }
}
