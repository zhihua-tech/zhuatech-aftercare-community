package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;
import java.math.BigDecimal;
import java.util.*;

/** 账单和提现共用同一种已冻结的费用行格式。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
final class FrozenFeeLines {
    private FrozenFeeLines() {}

    private static boolean sameJson(Object left,Object right) {
        if(left instanceof Number x && right instanceof Number y)
            return new BigDecimal(x.toString()).compareTo(new BigDecimal(y.toString()))==0;
        if(left instanceof List<?> x && right instanceof List<?> y){
            if(x.size()!=y.size()) return false;
            for(int i=0;i<x.size();i++) if(!sameJson(x.get(i),y.get(i))) return false;
            return true;
        }
        if(left instanceof Map<?,?> x && right instanceof Map<?,?> y){
            if(!x.keySet().equals(y.keySet())) return false;
            for(var k:x.keySet()) if(!sameJson(x.get(k),y.get(k))) return false;
            return true;
        }
        return Objects.equals(left,right);
    }

    static void verify(Item bill,List<Item> fees) {
        Object raw=bill.data().get("feeLines");
        check(raw instanceof List<?> && ((List<?>)raw).size()==fees.size(),"缺少完整的归集费用快照，无法逐笔确认");
        var byId=new HashMap<String,Item>();
        for(var fee:fees) byId.put(fee.id(),fee);
        BigDecimal total=BigDecimal.ZERO;
        int index=0;
        for(Object row:(List<?>)raw) {
            String prefix="归集明细第 "+(++index)+" 笔：";
            check(row instanceof Map<?,?>,prefix+"快照行格式无效");
            Map<?,?> line=(Map<?,?>)row;
            Item fee=byId.remove(line.get("feeId"));
            check(fee!=null && !text(fee.data(),"orderId").isBlank()
                    && text(fee.data(),"orderId").equals(line.get("orderId")),prefix+"原费用或来源工单编号不一致");
            Object original=fee.data().getOrDefault("expenseLines",List.of());
            Object frozen=line.containsKey("expenseLines") ? line.get("expenseLines") : List.of();
            check(original instanceof List<?> && frozen instanceof List<?> && sameJson(original,frozen),prefix+"非标明细或凭证与原费用不一致");
            try {
                for(String key:List.of("amount","extra","hours","distance")) {
                    BigDecimal current=Business.amount(fee.data(),key);
                    check(current.compareTo(Business.amount(Map.of(key,Objects.toString(line.get(key),"")),key))==0,
                            prefix+switch(key){case "amount" -> "结费金额";case "extra" -> "非标费用";
                                case "hours" -> "工时"; default -> "里程";}+"与原费用不一致");
                    if(key.equals("amount")) total=total.add(current);
                }
            } catch(IllegalArgumentException ex) { check(false,prefix+"单据或原费用包含无效数字"); }
        }
        try {
            check(total.signum()>0 && total.compareTo(Business.amount(bill.data(),"amount"))==0,"归集金额与费用明细不一致");
        } catch(IllegalArgumentException ex) { check(false,"归集金额格式无效"); }
    }
}
