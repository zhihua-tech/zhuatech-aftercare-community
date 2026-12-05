package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import java.math.BigDecimal;
import java.util.*;

/** 申请人仅可撤销尚未审核的提现，付款后不走此路径。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
final class WithdrawalCancellation {
    private WithdrawalCancellation() {}

    static boolean notSent(Map<String,Object> data) {
        return (text(data,"paymentStatus").isBlank() || text(data,"paymentStatus").equals("NOT_SENT"))
                && !data.containsKey("paymentPayload") && text(data,"paymentMerchant").isBlank()
                && text(data,"providerBillNo").isBlank();
    }

    static Item cancel(Store s, User user, Item withdrawal, Map<String, Object> body) {
        allow(user.is("ENGINEER") && user.id().equals(withdrawal.owner()));
        Business.state(withdrawal, "PENDING");
        var data = new LinkedHashMap<>(withdrawal.data());
        check(notSent(data),"已进入付款流程，不能自行撤销");
        String reason = required(body, "reason", 1000);
        for (Item fee : WithdrawalFees.allocated(s,user,withdrawal)) {
            var value = new LinkedHashMap<>(fee.data());
            value.remove("allocationId");
            s.save(user, fee, fee.status(), fee.owner(), value, "CANCEL_WITHDRAWAL_RELEASE");
        }
        data.put("cancelledBy", user.id());
        data.put("cancelledAt", System.currentTimeMillis());
        data.put("lastReason", reason);
        data.put("paymentStatus", "NOT_SENT");
        return s.save(
                user, withdrawal, "CANCELLED", withdrawal.owner(), data, "CANCEL_withdrawals");
    }
}
