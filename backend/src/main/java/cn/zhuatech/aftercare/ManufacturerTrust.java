package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.time.LocalDate;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 厂家离线声明验签，只接受部署方预先核实的公钥，不接受凭证自带密钥或远程公钥地址。
 * 上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@Component
final class ManufacturerTrust {
    private record Issuer(String tenant,String manufacturer,String issuer,PublicKey key){}
    private final Map<String,Issuer> keys;
    private static final Set<String> CLAIMS=Set.of("tenant","manufacturer","issuer","category","serial","reference","conclusion","checkedDate","validUntil");
    ManufacturerTrust(@Value("${MANUFACTURER_TRUST_FILE:}") String path) {
        if(path.isBlank()) {keys=Map.of();return;}
        try {
            var file=Path.of(path);
            if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))throw new IllegalArgumentException();
            try {var p=Files.getPosixFilePermissions(file,LinkOption.NOFOLLOW_LINKS);
                if(p.contains(java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE)||p.contains(java.nio.file.attribute.PosixFilePermission.GROUP_WRITE))
                    throw new IllegalArgumentException();
            } catch(UnsupportedOperationException nonPosix){/* 权限由部署时 ACL 管理。 */}
            byte[] bytes;
            try(var stream=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){bytes=stream.readNBytes(65537);}
            if(bytes.length>65536)throw new IllegalArgumentException();
            var config=InboundPayload.read(utf8(bytes));
            if(!config.keySet().equals(Set.of("keys")) || !(config.get("keys") instanceof List<?> list)
                    || list.isEmpty() || list.size()>64) throw new IllegalArgumentException();
            var entries=new HashMap<String,Issuer>();
            for(var entry:list){
                var m=InboundPayload.object(entry,"无效密钥记录");
                if(!m.keySet().equals(Set.of("kid","tenant","manufacturer","issuer","publicKey")))throw new IllegalArgumentException();
                String id=field(m,"kid",80);
                if(!id.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,79}"))throw new IllegalArgumentException();
                var key=KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(field(m,"publicKey",150))));
                if(!(key instanceof java.security.interfaces.EdECPublicKey ec) || !"Ed25519".equals(ec.getParams().getName()))throw new IllegalArgumentException();
                if(entries.put(id,new Issuer(field(m,"tenant",36),field(m,"manufacturer",120),field(m,"issuer",120),key))!=null)
                    throw new IllegalArgumentException();
            }
            keys=Map.copyOf(entries);
        } catch(Exception e){throw new IllegalStateException("厂商公钥配置无效，请检查文件权限、租户、签发方及 Ed25519 公钥");}
    }
    boolean available(User u,Item a){return keys.values().stream().anyMatch(k->k.tenant().equals(u.tenant())&&k.manufacturer().equals(text(a.data(),"manufacturer")));}
    private static String utf8(byte[] bytes) throws java.nio.charset.CharacterCodingException{
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }
    private static byte[] segment(String s){
        check(s.matches("[a-zA-Z0-9_-]+"),"签名声明编码无效");
        var raw=Base64.getUrlDecoder().decode(s);
        check(Base64.getUrlEncoder().withoutPadding().encodeToString(raw).equals(s),"签名声明编码不规范");return raw;
    }
    private static String field(Map<String,Object> m,String name,int max){
        Object v=m.get(name);check(v instanceof String && !((String)v).isBlank() && v.equals(((String)v).strip())
                && ((String)v).length()<=max && ((String)v).codePoints().noneMatch(Character::isISOControl),"声明字段无效："+name);
        return (String)v;
    }
    /** 验签覆盖原始编码；不对签名载荷重排或重编码。 */
    Map<String,Object> verify(User user,Item asset,String compact) {
        check(compact!=null && compact.length()<=8192,"厂商签名声明为空或过长");
        try{
            var fields=compact.split("\\.",-1);check(fields.length==3,"需要完整 JWS 签名声明");
            var head=InboundPayload.read(utf8(segment(fields[0])));
            check(head.keySet().equals(Set.of("alg","typ","kid")) && "Ed25519".equals(head.get("alg"))
                    && "aftercare-proof+jws".equals(head.get("typ")),"签名类型或算法不受支持");
            String kid=field(head,"kid",80);var signer=keys.get(kid);
            check(signer!=null && signer.tenant().equals(user.tenant()) && signer.manufacturer().equals(text(asset.data(),"manufacturer")),
                    "当前档案没有对应的受信厂商公钥");
            var signature=segment(fields[2]);check(signature.length==64,"签名长度无效");
            Signature sig=Signature.getInstance("Ed25519");sig.initVerify(signer.key());
            sig.update((fields[0]+"."+fields[1]).getBytes(StandardCharsets.US_ASCII));check(sig.verify(signature),"厂商签名校验失败");
            var payload=InboundPayload.read(utf8(segment(fields[1])));
            check(payload.keySet().equals(CLAIMS),"厂商声明字段不完整或存在额外字段");
            check(field(payload,"tenant",36).equals(user.tenant()) && field(payload,"issuer",120).equals(signer.issuer())
                    && field(payload,"manufacturer",120).equals(signer.manufacturer())
                    && field(payload,"serial",100).equals(text(asset.data(),"serial"))
                    && field(payload,"category",20).equals(text(asset.data(),"category")),"声明与租户、签发方或实物档案不匹配");
            field(payload,"reference",200);
            check(Set.of("AUTHENTIC","NOT_AUTHENTIC","INCONCLUSIVE").contains(field(payload,"conclusion",30)),"厂商声明结论无效");
            var start=LocalDate.parse(field(payload,"checkedDate",10));var end=LocalDate.parse(field(payload,"validUntil",10));
            check(!start.isAfter(LocalDate.now(SettlementReports.ZONE)) && !end.isBefore(start),"厂商声明日期无效");
            var result=new LinkedHashMap<>(payload);result.remove("tenant");result.put("signerKeyId",kid);return result;
        }catch(org.springframework.web.server.ResponseStatusException e){throw e;}
        catch(Exception malformed){throw new IllegalArgumentException("厂商声明编码、签名或日期无效");}
    }
    boolean matches(User u,Item a,Map<String,Object> retained){
        try{return verify(u,a,text(retained,"signedStatement")).entrySet().stream()
                .allMatch(e->Objects.equals(retained.get(e.getKey()),e.getValue()));}
        catch(RuntimeException invalid){return false;}
    }
}
