package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Business.*;
import static cn.zhuatech.aftercare.Store.*;

import java.time.LocalDate;
import java.util.*;

/**
 * 厂商凭证人工复核，不将录入信息冒充厂商实时验真。上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
final class AssetEvidence {
    static final String KIND = "assetEvidence";
    static final Set<String> ACTIONS =
            Set.of(
                    "EVIDENCE_SUBMIT",
                    "EVIDENCE_APPROVE",
                    "EVIDENCE_REJECT",
                    "EVIDENCE_CANCEL",
                    "EVIDENCE_REVOKE");

    static List<Item> records(Store s, User user, String asset, String status, int offset) {
        List<Object> args = new ArrayList<>(List.of(user.tenant(), KIND, user.tenant(), asset));
        String where =
                "tenant=? AND kind=? AND id IN (SELECT source_id FROM ac_reference WHERE"
                        + " tenant=? AND field_name='assetId' AND target_value=?)";
        if (!status.isBlank()) {
            where += " AND status=?";
            args.add(status);
        }
        args.add(offset);
        return s.db.query(
                "SELECT * FROM ac_record WHERE "
                        + where
                        + " ORDER BY created_at DESC,id LIMIT 20 OFFSET ?",
                (r, n) -> s.row(r),
                args.toArray());
    }

    static long count(Store s, User user, String asset) {
        return s.referenceCount(user, KIND, "assetId", asset, "");
    }

    static Map<String, Object> summary(Store s, User user, Item asset) {
        return summary(s,user,asset,new ManufacturerTrust(""));
    }
    static Map<String, Object> summary(Store s, User user, Item asset,ManufacturerTrust trust) {
        List<Item> current = records(s, user, asset.id(), "APPROVED", 0);
        if (current.isEmpty())
            return Map.of(
                    "reviewStatus",
                    "NOT_REVIEWED",
                    "blocksNewService",
                    false,
                    "note",
                    "未有有效的已复核凭证；未接入厂商实时验真");
        Item proof = current.getFirst();
        var d = proof.data();
        boolean signed=signed(d);
        if(signed && !trust.matches(user,asset,d))
            return Map.of("reviewStatus","UNTRUSTED_SIGNER","evidenceId",proof.id(),"blocksNewService",true,
                    "note","当前受信公钥不能确认原厂商声明，请独立核对后处理");
        boolean stale = !text(d, "manufacturer").equals(text(asset.data(), "manufacturer"));
        if(current.size()!=1 || !matches(s,user,asset,d) || !periodValid(d) ||
                !Set.of("AUTHENTIC","NOT_AUTHENTIC","INCONCLUSIVE").contains(text(d,"conclusion")))
            return Map.of("reviewStatus","NEEDS_CHECK","evidenceId",proof.id(),"blocksNewService",true,
                    "note","已复核凭证的原件、归属、日期或当前版本待核对");
        boolean expired=LocalDate.now(SettlementReports.ZONE).isAfter(LocalDate.parse(text(d,"validUntil")));
        boolean negative = "NOT_AUTHENTIC".equals(text(d, "conclusion"));
        return Map.of(
                "reviewStatus",
                stale ? "STALE" : expired ? "EXPIRED" : signed?"VERIFIED_STATEMENT":
                        d.containsKey("documentSha256")?"REVIEWED_DOCUMENT":"LEGACY_DOCUMENT",
                "conclusion",
                text(d, "conclusion"),
                "issuer",
                text(d, "issuer"),
                "reference",
                text(d, "reference"),
                "validUntil",
                text(d, "validUntil"),
                "evidenceId",
                proof.id(),
                "blocksNewService",
                negative,
                "note",
                signed?"已核验厂商离线签名，并经独立复核；不等同在线查询或实物未被复制。":
                        "依据留存凭证的人工复核，不是厂商实时接口结果；负面结论须撤销或更正复核后方可新建服务单");
    }

    static boolean signed(Map<String,Object> d){
        return "SIGNED_V1".equals(d.get("evidenceMode"))||d.containsKey("signedStatement")||d.containsKey("signerKeyId");
    }
    private static boolean periodValid(Map<String,Object> d) {
        try {
            var checked=LocalDate.parse(text(d,"checkedDate"));
            return !checked.isAfter(LocalDate.now(SettlementReports.ZONE)) &&
                    !LocalDate.parse(text(d,"validUntil")).isBefore(checked);
        } catch(java.time.DateTimeException invalid) { return false; }
    }
    private static boolean matches(Store s,User u,Item asset,Map<String,Object> d) {
        return asset.id().equals(text(d,"assetId")) && !text(asset.data(),"serial").isEmpty()
                && text(asset.data(),"serial").equals(text(d,"serial"))
                && !text(d,"reference").isEmpty() && !text(d,"issuer").isEmpty()
                && (signed(d) || document(s,u,asset,d).isPresent());
    }

    record Original(String name,byte[] content,String sha256){}
    /** 只读当前有权查看的档案下的一份限长原件。旧凭证缺少摘要时不能倒填成历史已校验。 */
    static Optional<Original> document(Store s,User u,Item asset,Map<String,Object> data){
        var rows=s.db.query("SELECT name,content FROM ac_attachment WHERE tenant=? AND record_id=? AND id=?"
                        +" AND size_bytes BETWEEN 1 AND 4194304 AND OCTET_LENGTH(content)=size_bytes",
                (r,n)->{byte[] bytes=r.getBytes("content");return new Original(r.getString("name"),bytes,hashBytes(bytes));},
                u.tenant(),asset.id(),text(data,"attachmentId"));
        if(rows.size()!=1)return Optional.empty();
        Original file=rows.getFirst();
        if(data.containsKey("documentSha256")&&!file.sha256().equals(data.get("documentSha256")))return Optional.empty();
        return Optional.of(file);
    }

    static Item change(Store s, User user, Item asset, String action, Map<String, Object> input,ManufacturerTrust trust) {
        check(asset.kind().equals("assets"), "仅支持服务档案凭证");
        String reason = required(input, "reason", 1000);
        Item result;
        if (action.equals("EVIDENCE_SUBMIT")) {
            allow(user.is("ADMIN", "DISPATCHER"));
            state(asset, "ACTIVE");
            check(records(s, user, asset.id(), "PENDING", 0).isEmpty(), "已有待复核凭证，请先完成或撤销原申请");
            var data = new LinkedHashMap<String, Object>();
            if(input.containsKey("signedStatement") || "SIGNED_V1".equals(input.get("evidenceMode"))) {
                check(Set.of("signedStatement","evidenceMode","version","reason").containsAll(input.keySet()),
                        "签名声明的结论和日期须从原文读取，不接受手填覆盖");
                Object raw=input.get("signedStatement");check(raw instanceof String,"请选择完整签名声明");
                var claims=trust.verify(user,asset,(String)raw);data.putAll(claims);
                check(!LocalDate.now(SettlementReports.ZONE).isAfter(LocalDate.parse(text(data,"validUntil"))),"该签名凭证已过期");
                var fingerprint=hash(s.json(List.of(data.get("manufacturer"),data.get("issuer"),data.get("reference"))));
                check(s.referenceCount(user,KIND,"signedProofKey",fingerprint,"")==0,"该厂商凭证编号已留存，请查看原申请或要求厂商提供新版编号");
                data.put("signedProofKey",fingerprint);data.put("signedStatement",raw);data.put("evidenceMode","SIGNED_V1");
            } else {
            check(!input.containsKey("evidenceMode") || "DOCUMENT".equals(input.get("evidenceMode")),"凭证类型无效");
            String attachment = required(input, "attachmentId", 36);
            var file=document(s,user,asset,Map.of("attachmentId",attachment));
            check(file.isPresent(), "须选择当前档案下内容完整的厂商凭证附件");
            String conclusion = required(input, "conclusion", 30);
            check(
                    Set.of("AUTHENTIC", "NOT_AUTHENTIC", "INCONCLUSIVE").contains(conclusion),
                    "凭证结论无效");
            LocalDate checked = LocalDate.parse(required(input, "checkedDate", 10)),
                    until = LocalDate.parse(required(input, "validUntil", 10)),
                    now = LocalDate.now(SettlementReports.ZONE);
            check(
                    !checked.isAfter(now) && !until.isBefore(checked) && !until.isBefore(now),
                    "核验日期不得晚于今天，有效期须覆盖今天及核验日期");
            data.put("serial", text(asset.data(), "serial"));
            data.put("manufacturer", text(asset.data(), "manufacturer"));
            data.put("issuer", required(input, "issuer", 120));
            data.put("reference", required(input, "reference", 200));
            data.put("conclusion", conclusion);
            data.put("checkedDate", checked.toString());
            data.put("validUntil", until.toString());
            data.put("attachmentId", attachment);
            data.put("attachmentName", file.get().name());
            data.put("documentSha256",file.get().sha256());
            }
            data.put("assetId", asset.id());
            data.put("createdBy", user.id());
            data.put("submittedBy", user.name());
            data.put("lastReason", reason);
            result =
                    s.insert(
                            user,
                            KIND,
                            "厂商凭证 · " + text(asset.data(), "serial"),
                            "PENDING",
                            user.id(),
                            "",
                            data);
        } else {
            Item proof = s.find(user, required(input, "evidenceId", 36));
            check(
                    proof.kind().equals(KIND) && text(proof.data(), "assetId").equals(asset.id()),
                    "凭证不属于当前档案");
            var data = new LinkedHashMap<>(proof.data());
            String status;
            switch (action) {
                case "EVIDENCE_APPROVE", "EVIDENCE_REJECT" -> {
                    allow(user.is("ADMIN", "REVIEWER"));
                    state(proof, "PENDING");
                    check(!proof.owner().equals(user.id()), "凭证须由另一位复核人处理");
                    status = action.equals("EVIDENCE_APPROVE") ? "APPROVED" : "REJECTED";
                    if (status.equals("APPROVED")) {
                        if(signed(data))check(trust.matches(user,asset,data),"厂商签名或授权已变化，不能批准");
                        else check(data.containsKey("documentSha256"),"历史申请没有留存提交时的原件摘要，请撤回后重新登记");
                        check(matches(s,user,asset,data) && periodValid(data),"原始凭证附件、序列号或日期不符，不能批准");
                        check(Set.of("AUTHENTIC","NOT_AUTHENTIC","INCONCLUSIVE").contains(text(data,"conclusion")),"凭证结论待核对");
                        var originals=records(s,user,asset.id(),"APPROVED",0);
                        check(originals.size()<=1,"存在多个当前结论，请先核对并撤销错误记录");
                        check(!"INCONCLUSIVE".equals(text(data,"conclusion")) ||
                                originals.stream().noneMatch(x->"NOT_AUTHENTIC".equals(text(x.data(),"conclusion"))),
                                "无法确定真伪的凭证不能替换已确认的负面结论");
                        check(
                                text(proof.data(), "manufacturer")
                                        .equals(text(asset.data(), "manufacturer")),
                                "档案制造商已变化，请重新提交凭证");
                        check(
                                !LocalDate.now(SettlementReports.ZONE)
                                        .isAfter(LocalDate.parse(text(proof.data(), "validUntil"))),
                                "凭证已过期，不能批准");
                        for (Item old : originals)
                            s.save(
                                    user,
                                    old,
                                    "SUPERSEDED",
                                    old.owner(),
                                    old.data(),
                                    "EVIDENCE_SUPERSEDED");
                    }
                    data.put("reviewedBy", user.name());
                    data.put("reviewedAt", System.currentTimeMillis());
                }
                case "EVIDENCE_CANCEL" -> {
                    allow(proof.owner().equals(user.id()) && user.is("ADMIN", "DISPATCHER"));
                    state(proof, "PENDING");
                    status = "CANCELLED";
                }
                case "EVIDENCE_REVOKE" -> {
                    allow(user.is("ADMIN", "REVIEWER"));
                    state(proof, "APPROVED");
                    check(!proof.owner().equals(user.id()), "提交人不能自行撤销已复核结论");
                    status = "REVOKED";
                    data.put("revokedBy", user.name());
                    data.put("revokedAt", System.currentTimeMillis());
                }
                default -> throw new IllegalArgumentException("凭证操作无效");
            }
            data.put("lastReason", reason);
            result = s.save(user, proof, status, proof.owner(), data, action);
        }
        var assetData = new LinkedHashMap<>(asset.data());
        assetData.put("lastEvidenceId", result.id());
        assetData.put("lastEvidenceStatus", result.status());
        assetData.put("lastReason", reason);
        return s.save(user, asset, asset.status(), asset.owner(), assetData, action + "_assets");
    }
}
