package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;
import java.util.*;

/** 归集依据为同租户已关单的唯一有效工单费用；引用投影与单据在同一事务维护。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
final class FeeSource {
    private FeeSource() {}
    static final String BLOCK = "原工单、收款归属、费用金额或有效结费笔数不符，请核对后再归集";

    /** 别名只由本工程内查询指定，所有业务输入通过查询参数传入。 */
    static String eligible(String fee) {
        if (!Set.of("ac_record","r","f").contains(fee)) throw new IllegalArgumentException("未知费用表别名");
        return "EXISTS (SELECT 1 FROM ac_reference src JOIN ac_record ord"
                +" ON ord.tenant=src.tenant AND ord.id=src.target_value"
                +" JOIN ac_projection fp ON fp.tenant=src.tenant AND fp.record_id=src.source_id"
                +" JOIN ac_projection op ON op.tenant=ord.tenant AND op.record_id=ord.id"
                +" WHERE src.tenant="+fee+".tenant AND src.source_id="+fee+".id AND src.field_name='orderId'"
                +" AND ord.kind='orders' AND ord.status='CLOSED' AND fp.amount_value>0 AND fp.amount_value<=100000000"
                +" AND (op.payee_type='' OR op.payee_type=fp.payee_type)"
                +" AND ((fp.payee_type='PERSON' AND "+fee+".owner_id<>'' AND ord.owner_id="+fee+".owner_id)"
                +" OR (fp.payee_type='SUPPLIER' AND "+fee+".supplier<>'' AND ord.supplier="+fee+".supplier))"
                +" AND NOT EXISTS (SELECT 1 FROM ac_reference other_ref JOIN ac_record other_fee"
                +" ON other_fee.tenant=other_ref.tenant AND other_fee.id=other_ref.source_id"
                +" WHERE other_ref.tenant=src.tenant AND other_ref.target_value=ord.id AND other_ref.field_name='orderId'"
                +" AND other_fee.kind='fees' AND other_fee.status<>'REJECTED' AND other_fee.id<>src.source_id))";
    }

    static boolean allMatch(Store s, User user, List<String> ids) {
        if(ids.isEmpty() || ids.size()>100 || new HashSet<>(ids).size()!=ids.size()) return false;
        var args=new ArrayList<Object>(List.of(user.tenant()));
        args.addAll(ids);
        String marks=String.join(",",Collections.nCopies(ids.size(),"?"));
        long n=s.db.queryForObject("SELECT COUNT(*) FROM ac_record f WHERE f.tenant=? AND f.kind='fees' AND f.id IN ("
                +marks+") AND "+eligible("f"),Long.class,args.toArray());
        return n==ids.size();
    }
}
