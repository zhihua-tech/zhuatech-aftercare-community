package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import org.springframework.http.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** 微信商家转账通知：验签、解密、核对、幂等后才确认。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@RestController
public class PaymentCallbacks {
    final Store s;
    final WechatTransfer wechat;
    final PaymentSettlement settlement;
    final TransactionTemplate tx;

    public PaymentCallbacks(
            Store s,
            WechatTransfer wechat,
            PaymentSettlement settlement,
            PlatformTransactionManager tm) {
        this.s = s;
        this.wechat = wechat;
        this.settlement = settlement;
        tx = new TransactionTemplate(tm);
        tx.setTimeout(4);
    }

    @PostMapping("/api/payments/wechat/notify")
    public ResponseEntity<?> notify(
            @RequestHeader("Wechatpay-Timestamp") String timestamp,
            @RequestHeader("Wechatpay-Nonce") String nonce,
            @RequestHeader("Wechatpay-Serial") String serial,
            @RequestHeader("Wechatpay-Signature") String signature,
            @RequestBody String raw) {
        try {
            Map<String, Object> envelope =
                    wechat.decodeNotification(timestamp, nonce, serial, signature, raw);
            String event = required(envelope, "eventId", 80);
            Map<String, Object> result = s.map(s.json(envelope.get("resource")));
            String number = required(result, "out_bill_no", 32);
            check(number.matches("[a-f0-9]{32}"), "商户单号不是本系统付款单号");
            String id =
                    number.substring(0, 8)
                            + "-"
                            + number.substring(8, 12)
                            + "-"
                            + number.substring(12, 16)
                            + "-"
                            + number.substring(16, 20)
                            + "-"
                            + number.substring(20);
            String merchant = wechat.config("WECHAT_MCH_ID");
            User actor =
                    new User("wechat-notify", "default", "wechat-notify", "微信付款通知", "ADMIN", "");
            tx.execute(
                    t -> {
                        s.lock();
                        Item current = s.find(actor, id);
                        settlement.validate(current, result, merchant, true);
                        String digest = hash(s.json(new TreeMap<>(result)));
                        var existing =
                                s.db.queryForList(
                                        "SELECT payload_hash,withdrawal_id FROM ac_payment_callback"
                                                + " WHERE merchant=? AND event_id=?",
                                        merchant,
                                        event);
                        if (!existing.isEmpty()) {
                            check(
                                    id.equals(existing.getFirst().get("withdrawal_id"))
                                            && digest.equals(
                                                    existing.getFirst().get("payload_hash")),
                                    "同一通知编号内容不一致");
                            return null;
                        }
                        settlement.terminal(actor, current, result, merchant, true);
                        long now = System.currentTimeMillis();
                        s.db.update(
                                "INSERT INTO ac_payment_callback VALUES (?,?,?,?,?,?,?,?)",
                                event,
                                merchant,
                                actor.tenant(),
                                id,
                                digest,
                                text(result, "state"),
                                now,
                                now);
                        s.audit(
                                actor,
                                "PAYMENT_CALLBACK_RECEIVED",
                                id,
                                Map.of(),
                                Map.of("eventId", event, "state", text(result, "state")));
                        return null;
                    });
            return ResponseEntity.noContent().build();
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode())
                    .body(
                            Map.of(
                                    "code",
                                    "FAIL",
                                    "message",
                                    Objects.toString(e.getReason(), "回调处理失败")));
        } catch (org.springframework.dao.DataAccessException
                | org.springframework.transaction.TransactionException e) {
            return ResponseEntity.status(503)
                    .body(Map.of("code", "FAIL", "message", "付款通知暂未入账，请重试"));
        } catch (Exception e) {
            // 不返回解密报文、密钥路径、SQL 或底层异常；失败需由微信重试或财务查单。
            return ResponseEntity.status(400).body(Map.of("code", "FAIL", "message", "回调验证或处理失败"));
        }
    }
}
