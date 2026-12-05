package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import java.util.*;

/** 单据已授权后解析服务端维护的经办人引用，不提供任意账号查询。知华科技 https://www.zhuatech.cn/ */
final class RecordParticipants {
    private RecordParticipants() {}

    static final Set<String> FIELDS =
            Set.of(
                    "createdBy",
                    "submittedBy",
                    "approvedBy",
                    "lastEditedBy",
                    "activatedBy",
                    "disabledBy",
                    "cancelledBy",
                    "correctionRequestedBy",
                    "channelPackMaker",
                    "channelPackReviewer",
                    "correctionReviewedBy",
                    "correctionConfirmedBy",
                    "expenseEditedBy",
                    "lastDeclinedBy",
                    "previousEngineerId",
                    "recipientVerifiedBy",
                    "lastProgressBy");

    static Map<String, Object> describe(Store s, User user, Item item) {
        allow(
                user.tenant()
                        .equals(
                                s.db.queryForObject(
                                        "SELECT tenant FROM ac_record WHERE id=?",
                                        String.class,
                                        item.id())));
        var ids = new LinkedHashSet<String>();
        if (item.owner().matches("[a-zA-Z0-9_-]{1,36}")) ids.add(item.owner());
        for (String field : FIELDS) {
            String id = text(item.data(), field);
            if (id.matches("[a-zA-Z0-9_-]{1,36}")) ids.add(id);
        }
        if (ids.isEmpty()) return Map.of();
        var args = new ArrayList<Object>();
        args.add(user.tenant());
        args.addAll(ids);
        var rows =
                s.db.queryForList(
                        "SELECT id,name,status FROM ac_user WHERE tenant=? AND id IN ("
                                + String.join(",", Collections.nCopies(ids.size(), "?"))
                                + ")",
                        args.toArray());
        var result = new LinkedHashMap<String, Object>();
        for (var row : rows)
            result.put(
                    row.get("id").toString(),
                    Map.of("name", row.get("name"), "status", row.get("status")));
        return result;
    }
}
