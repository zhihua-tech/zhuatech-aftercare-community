package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** 实物内部标签绑定签发范围，补签替换不改写原工单的核验快照。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
final class AssetLabels {
    private AssetLabels() {}
    static Item visible(Item a,boolean maySeeCode) {
        if(maySeeCode || !"assets".equals(a.kind()) || !a.data().containsKey("verificationCode")) return a;
        var safe=new LinkedHashMap<>(a.data());safe.remove("verificationCode");
        return new Item(a.id(),a.kind(),a.title(),a.status(),a.owner(),a.supplier(),a.version(),a.createdAt(),a.updatedAt(),safe);
    }
    private static String mac(String secret,String value) {
        try {
            var h=Mac.getInstance("HmacSHA256");
            h.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            return HexFormat.of().formatHex(h.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch(java.security.GeneralSecurityException e) {throw new IllegalStateException("标签签名配置不可用",e);}
    }
    private static String canonical(String tenant,String id,Map<String,Object> data,String nonce) {
        // 长度前缀消除任意序列号文本的拼接歧义；不可编辑字段才参与签名。
        var content=new StringBuilder("zhuatech-aftercare:asset-label:v2|");
        for(String part:List.of(tenant,id,text(data,"category"),text(data,"serial"),nonce))
            content.append(part.length()).append(':').append(part);
        return content.toString();
    }
    static String issue(String secret,User u,String id,Map<String,Object> data) {
        check(!secret.isBlank(),"未配置内部标签签名密钥");
        String nonce=UUID.randomUUID().toString().replace("-","");
        return "AC2."+nonce+"."+mac(secret,canonical(u.tenant(),id,data,nonce));
    }
    private static boolean equal(String a,String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8),b.getBytes(StandardCharsets.UTF_8));
    }
    static String verify(Store s,String secret,User u,Item asset,String code) {
        if(secret.isBlank()) return "NOT_CONFIGURED";
        if(code.isBlank()) return "NOT_CHECKED";
        if(!equal(code,text(asset.data(),"verificationCode"))) return "INVALID";
        if(code.matches("AC2\\.[0-9a-f]{32}\\.[0-9a-f]{64}")) {
            var parts=code.split("\\.");
            return equal(parts[2],mac(secret,canonical(u.tenant(),asset.id(),asset.data(),parts[1])))
                    ? "VERIFIED_INTERNAL":"INVALID";
        }
        if(!code.matches("[a-f0-9]{64}") || !equal(code,mac(secret,text(asset.data(),"serial")))) return "INVALID";
        // 老码仅签序列号。保留唯一的原档案；同号或索引缺失禁止跨档案调剂，界面不披露其他租户。
        var matches=s.db.queryForList("SELECT r.source_id FROM ac_reference r JOIN ac_record a"
                +" ON a.id=r.source_id AND a.tenant=r.tenant WHERE a.kind='assets' AND r.field_name='serial'"
                +" AND r.target_value=? LIMIT 2",String.class,text(asset.data(),"serial"));
        return matches.equals(List.of(asset.id()))?"VERIFIED_INTERNAL":"REISSUE_REQUIRED";
    }
}
