package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

/** 全部公私钥和凭证都在测试中生成；不包含厂商私钥和客户数据。知华科技 https://www.zhuatech.cn/ */
class ManufacturerTrustTest {
    @TempDir Path temp;
    final ObjectMapper mapper=new ObjectMapper();
    final User user=new User("a","lab","a","测试","ADMIN","");
    final Item asset=new Item("lab-a","assets","样本","ACTIVE","","",0,0,0,Map.of("manufacturer","测试厂","category","PART","serial","P-5"));
    final Map<String,Object> head=Map.of("typ","aftercare-proof+jws","alg","Ed25519","kid","lab-1");
    KeyPair keys;ManufacturerTrust trust;
    Map<String,Object> claims(){
        String date=LocalDate.now(SettlementReports.ZONE).toString();
        return Map.of("tenant","lab","issuer","测试核验中心","manufacturer","测试厂","category","PART","serial","P-5",
                "checkedDate",date,"validUntil",date,"conclusion","AUTHENTIC","reference","TEST-001");
    }
    @BeforeEach void setup() throws Exception {
        keys=KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var file=temp.resolve("trust.json");
        Files.writeString(file,mapper.writeValueAsString(Map.of("keys",List.of(Map.of("kid","lab-1","tenant","lab","manufacturer","测试厂",
                "issuer","测试核验中心","publicKey",Base64.getEncoder().encodeToString(keys.getPublic().getEncoded()))))));
        trust=new ManufacturerTrust(file.toString());
    }
    String sign(String header,String payload,PrivateKey key) throws Exception {
        var enc=Base64.getUrlEncoder().withoutPadding();
        String part=enc.encodeToString(header.getBytes(StandardCharsets.UTF_8))+"."+enc.encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        var signer=Signature.getInstance("Ed25519");signer.initSign(key);signer.update(part.getBytes(StandardCharsets.US_ASCII));
        return part+"."+enc.encodeToString(signer.sign());
    }
    String sign(Map<String,Object> h,Map<String,Object> body) throws Exception {
        return sign(mapper.writeValueAsString(h),mapper.writeValueAsString(body),keys.getPrivate());
    }
    @Test void signatureMustMatchCurrentScopeAndRetainedClaim() throws Exception {
        String raw=sign(head,claims());var saved=new LinkedHashMap<>(trust.verify(user,asset,raw));
        saved.put("signedStatement",raw);assertTrue(trust.matches(user,asset,saved));
        saved.put("conclusion","NOT_AUTHENTIC");assertFalse(trust.matches(user,asset,saved));
        assertThrows(RuntimeException.class,()->trust.verify(new User("x","foreign","x","测试","ADMIN",""),asset,raw));
        assertThrows(RuntimeException.class,()->new ManufacturerTrust("").verify(user,asset,raw));
        for(var key:List.of("issuer","category","serial","manufacturer","tenant","validUntil","checkedDate","conclusion")){
            var bad=new LinkedHashMap<>(claims());bad.put(key,"不同字段");
            var signed=sign(head,bad);assertThrows(RuntimeException.class,()->trust.verify(user,asset,signed),key);
        }
    }
    @Test void rejectsUnexpectedHeadersDuplicateClaimsAndUnpinnedSigner() throws Exception {
        var extra=new LinkedHashMap<>(head);extra.put("jku","https://invalid.example/keys");
        var alg=new LinkedHashMap<>(head);alg.put("alg","none");
        var wrong=KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        for(var token:List.of(sign(extra,claims()),sign(alg,claims()),sign(mapper.writeValueAsString(head),mapper.writeValueAsString(claims()),wrong.getPrivate()),
                sign(mapper.writeValueAsString(head),"{\"reference\":\"dup\","+mapper.writeValueAsString(claims()).substring(1),keys.getPrivate()),
                sign(head,claims())+"=",sign(head,claims())+".extra"))
            assertThrows(RuntimeException.class,()->trust.verify(user,asset,token));
    }
    @Test void unrecognizedKeyOrPrivateConfigurationStopsInitialization() throws Exception {
        var bad=temp.resolve("bad.json");Files.writeString(bad,"{\"keys\":[{\"kid\":\"test\",\"privateKey\":\"not-accepted\"}]}");
        assertThrows(IllegalStateException.class,()->new ManufacturerTrust(bad.toString()));
        assertFalse(new ManufacturerTrust("").available(user,asset));assertTrue(trust.available(user,asset));
    }
}
