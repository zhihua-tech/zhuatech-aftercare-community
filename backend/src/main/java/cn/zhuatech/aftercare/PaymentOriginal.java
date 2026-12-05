package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;
import java.util.Map;

/** 核对本地冻结请求与原提现单；不从今日收款账号重建历史付款。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
final class PaymentOriginal {
    private PaymentOriginal(){}
    static boolean matches(Item w,Map<String,Object> data){
        if(!"withdrawals".equals(w.kind()) || !(data.get("paymentPayload") instanceof Map<?,?> p))return false;
        try{
            var value=p.get("transfer_amount");
            return w.id().replace("-","").equals(p.get("out_bill_no")) && p.get("appid") instanceof String app && !app.isBlank()
                    && (text(data,"payeeAppId").isEmpty() || app.equals(text(data,"payeeAppId")))
                    && !text(data,"payeeReference").isBlank() && text(data,"payeeReference").equals(p.get("openid"))
                    && value instanceof Number && new java.math.BigDecimal(value.toString()).longValueExact()>0
                    && Business.amount(data,"amount").movePointRight(2).longValueExact()==new java.math.BigDecimal(value.toString()).longValueExact();
        }catch(ArithmeticException|IllegalArgumentException|org.springframework.web.server.ResponseStatusException invalid){return false;}
    }
    static long lease(Map<String,Object> data){
        if(!data.containsKey("paymentLease"))return 0;
        try{
            long v=Long.parseLong(String.valueOf(data.get("paymentLease")));return v<0?-1:v;
        }catch(NumberFormatException invalid){return -1;}
    }
}
