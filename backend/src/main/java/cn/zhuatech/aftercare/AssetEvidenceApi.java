package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * 档案凭证沿用业务数据权限。知华科技（上海如静知华信息科技有限公司）https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
@RestController
public class AssetEvidenceApi {
    final Store s;
    final Accounts accounts;
    final Business business;

    private final ManufacturerTrust trust;
    public AssetEvidenceApi(Store s, Accounts accounts, Business business, ManufacturerTrust trust) {
        this.s = s;
        this.accounts = accounts;
        this.business = business;
        this.trust = trust;
    }

    @GetMapping("/api/assets/{id}/evidence")
    Object list(
            HttpServletRequest request,
            @PathVariable String id,
            @RequestParam(defaultValue = "1") int page) {
        return list(accounts.auth(request), id, page);
    }

    Map<String, Object> list(User user, String id, int page) {
        business.read(user, "assets");
        check(page > 0 && page <= 100000, "页码无效");
        Item asset = business.related(user, id, "assets");
        return Map.of(
                "items",
                AssetEvidence.records(s, user, id, "", (page - 1) * 20).stream().map(AssetEvidenceApi::metadata).toList(),
                "total",
                AssetEvidence.count(s, user, id),
                "summary",
                AssetEvidence.summary(s, user, asset,trust),
                "signedEvidenceAvailable",trust.available(user,asset),
                "page",
                page,
                "pageSize",
                20);
    }
    private static Item metadata(Item row){
        var d=new LinkedHashMap<>(row.data());d.remove("signedStatement");d.remove("signedProofKey");
        return new Item(row.id(),row.kind(),row.title(),row.status(),row.owner(),row.supplier(),row.version(),row.createdAt(),row.updatedAt(),d);
    }
    @GetMapping("/api/assets/{id}/evidence/{proofId}/document-original")
    org.springframework.http.ResponseEntity<byte[]> document(HttpServletRequest req,@PathVariable String id,@PathVariable String proofId){
        var user=accounts.auth(req);business.read(user,"assets");var asset=business.related(user,id,"assets");
        var proof=s.find(user,proofId);
        check(proof.kind().equals(AssetEvidence.KIND) && id.equals(text(proof.data(),"assetId")) && !AssetEvidence.signed(proof.data()),
                "本档案无此人工凭证");
        var original=AssetEvidence.document(s,user,asset,proof.data());
        check(original.isPresent(),"原件缺失、归属不符或内容与登记摘要不一致");
        return org.springframework.http.ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .header("Content-Disposition",org.springframework.http.ContentDisposition.attachment()
                        .filename(original.get().name(),java.nio.charset.StandardCharsets.UTF_8).build().toString())
                .contentType(org.springframework.http.MediaType.APPLICATION_OCTET_STREAM).body(original.get().content());
    }
    @GetMapping("/api/assets/{id}/evidence/{proofId}/signed-original")
    org.springframework.http.ResponseEntity<byte[]> original(HttpServletRequest req,@PathVariable String id,@PathVariable String proofId){
        var user=accounts.auth(req);business.read(user,"assets");business.related(user,id,"assets");
        var proof=s.find(user,proofId);
        check(proof.kind().equals(AssetEvidence.KIND) && id.equals(text(proof.data(),"assetId"))
                && AssetEvidence.signed(proof.data()) && !text(proof.data(),"signedStatement").isEmpty(),"本档案无此签名原文");
        return org.springframework.http.ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .header("Content-Disposition","attachment; filename=manufacturer-statement.jws")
                .contentType(org.springframework.http.MediaType.APPLICATION_OCTET_STREAM)
                .body(text(proof.data(),"signedStatement").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }
}
