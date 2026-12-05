package cn.zhuatech.aftercare;

import java.util.Map;

/** 工程师账号与履约责任的只读联查。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
final class EngineerContinuity {
    private EngineerContinuity() {}
    static final String FIELD_STATES = "('ASSIGNED','ACCEPTED','IN_PROGRESS','WAITING_PARTS')";
    static final String OPEN_TRANSFER = "('REQUESTED','WAIT_RECEIPT','DISPUTED')";
    private static final String DISABLED_OWNER = "EXISTS (SELECT 1 FROM ac_user u WHERE u.tenant=ac_record.tenant"
            + " AND u.id=ac_record.owner_id AND u.role='ENGINEER' AND u.status='DISABLED')";
    static final String ORDER_QUEUE = "status IN " + FIELD_STATES + " AND " + DISABLED_OWNER
            + " AND NOT EXISTS (SELECT 1 FROM ac_reference h WHERE h.tenant=ac_record.tenant"
            + " AND h.source_id=ac_record.id AND h.field_name='pendingHandoverId')";
    static final String HANDOVER_QUEUE = "((status IN ('REQUESTED','DISPUTED') AND " + DISABLED_OWNER
            + ") OR (status IN ('REQUESTED','WAIT_RECEIPT') AND EXISTS (SELECT 1 FROM ac_reference h JOIN ac_user u"
            + " ON u.id=h.target_value AND u.tenant=h.tenant WHERE h.tenant=ac_record.tenant"
            + " AND h.source_id=ac_record.id AND h.field_name='incomingEngineerId' AND u.role='ENGINEER' AND u.status='DISABLED')))";

    static boolean needsFollowUp(Store store, Store.User user, Store.Item item) {
        if (!user.is("ADMIN","DISPATCHER") || !("orders".equals(item.kind()) || "handovers".equals(item.kind()))) return false;
        String condition = "orders".equals(item.kind()) ? ORDER_QUEUE : HANDOVER_QUEUE;
        return store.db.queryForObject("SELECT COUNT(*) FROM ac_record WHERE tenant=? AND id=? AND kind=? AND "
                + condition, Long.class, user.tenant(), item.id(), item.kind()) > 0;
    }

    static Map<String, Object> impact(Store store, String tenant, String id) {
        long orders = store.db.queryForObject("SELECT COUNT(*) FROM ac_record WHERE tenant=? AND kind='orders'"
                + " AND owner_id=? AND status IN " + FIELD_STATES,Long.class,tenant,id);
        long transfers = store.db.queryForObject("SELECT COUNT(*) FROM ac_record WHERE tenant=? AND kind='handovers'"
                + " AND status IN " + OPEN_TRANSFER + " AND (owner_id=? OR id IN (SELECT source_id FROM ac_reference"
                + " WHERE tenant=? AND field_name='incomingEngineerId' AND target_value=?))",Long.class,tenant,id,tenant,id);
        return Map.of("fieldOrders",orders,"openHandovers",transfers);
    }
}
