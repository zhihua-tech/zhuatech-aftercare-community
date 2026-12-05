package cn.zhuatech.aftercare;

import java.text.Normalizer;
import java.util.*;

/** 业务关联索引。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
public final class RecordReferences {
    private RecordReferences() {}

    public static Map<String, Set<String>> values(Map<?, ?> body) {
        Map<String, Set<String>> result = new LinkedHashMap<>();
        for (String field :
                List.of(
                        "projectId",
                        "contractId",
                        "assetId",
                        "orderId",
                        "stockId",
                        "partId",
                        "formulaId",
                        "formulaFamilyId",
                        "templateFamilyId",
                        "templateId",
                        "supersedesFormulaId",
                        "supersededByFormulaId",
                        "lastEditedBy",
                        "waiverRequestedBy",
                        "allocationId",
                        "channelPackState",
                        "channelPackMaker",
                        "channelReceiptState",
                        "channelReceiptMaker",
                        "receiptBillId",
                        "receiptReferenceKey",
                        "signedProofKey",
                        "lastCorrectedBillId",
                        "incomingEngineerId",
                        "pendingHandoverId",
                        "lastHandoverId",
                        "channelId",
                        "serial",
                        "sku")) {
            Object value = body.get(field);
            if (value instanceof String text && !text.isBlank()) result.put(field, Set.of(text));
        }
        if (body.get("code") instanceof String code && !code.isBlank()) {
            result.put("code", Set.of(code.strip()));
            result.put("channelCodeKey", Set.of(channelCodeKey(code)));
        }
        if (body.get("feeIds") instanceof List<?> ids) {
            Set<String> values = new LinkedHashSet<>();
            for (Object id : ids) values.add(id.toString());
            result.put("feeIds", values);
        }
        return result;
    }

    /** 渠道编码按NFKC及统一大写生成固定摘要，在H2/MySQL不同排序规则下保持相同判重口径。 */
    public static String channelCodeKey(String code) {
        return Store.hash(
                Normalizer.normalize(code.strip(), Normalizer.Form.NFKC).toUpperCase(Locale.ROOT));
    }
}
