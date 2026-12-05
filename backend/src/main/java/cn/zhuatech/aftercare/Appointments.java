package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

/** 上门预约采用北京时间，边界相接不冲突。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
public final class Appointments {
    private Appointments() {}

    public static long instant(String value) {
        return LocalDateTime.parse(value).toInstant(ZoneOffset.ofHours(8)).toEpochMilli();
    }

    private record Visit(String supplier, String owner, String status, Long start, Long end) {}

    /** 按整批预约筛选候选工程师。这里只读，最终派单或接收交接仍须在写事务中复核。 */
    static String candidateFilter(Store s, User user, String purpose, List<String> ids, List<Object> args) {
        String marks = String.join(",", Collections.nCopies(ids.size(), "?"));
        List<Object> params = new ArrayList<>(List.of(user.tenant()));
        params.addAll(ids);
        var visits = s.db.query("SELECT r.supplier,r.owner_id,r.status,t.start_at,t.end_at FROM ac_record r"
                        + " LEFT JOIN ac_schedule t ON t.tenant=r.tenant AND t.order_id=r.id"
                        + " WHERE r.tenant=? AND r.kind='orders' AND r.id IN ("+marks+") ORDER BY t.start_at",
                (r,i) -> new Visit(r.getString("supplier"),r.getString("owner_id"),r.getString("status"),
                        r.getObject("start_at",Long.class),r.getObject("end_at",Long.class)), params.toArray());
        if (visits.size()!=ids.size()) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.NOT_FOUND,"工单不存在或不可见");
        var first = visits.getFirst();
        long lastEnd = Long.MIN_VALUE;
        for (var v : visits) {
            check(first.supplier().equals(v.supplier()), "请选择同一服务商的工单");
            if (purpose.equals("batch") || purpose.equals("assign")) check(v.status().equals("NEW"),"工单已不在待派单状态，请刷新");
            if (v.start()!=null) {
                check(v.start()>=lastEnd, "所选工单预约时段重叠，不能派给同一工程师，请分批或调整预约");
                lastEnd=v.end();
            }
        }
        String filter=" AND supplier=?";
        args.add(first.supplier());
        if (purpose.equals("handover") || purpose.equals("reassign")) {
            filter+=" AND id<>?";
            args.add(first.owner());
        }
        if (lastEnd==Long.MIN_VALUE) return filter;
        args.addAll(ids);
        return filter+" AND NOT EXISTS (SELECT 1 FROM ac_schedule busy JOIN ac_schedule wanted"
                +" ON wanted.tenant=busy.tenant AND wanted.order_id<>busy.order_id"
                +" AND busy.start_at<wanted.end_at AND busy.end_at>wanted.start_at"
                +" WHERE busy.tenant=ac_user.tenant AND busy.engineer_id=ac_user.id"
                +" AND busy.status NOT IN ('CLOSED','CANCELLED') AND wanted.order_id IN ("+marks+"))";
    }

    static void checkSlot(Store s, User u, String order, String owner, Map<String, Object> body) {
        if (text(body, "appointmentStart").isBlank() || owner.isBlank()) return;
        long start = instant(text(body, "appointmentStart")),
                end = instant(text(body, "appointmentEnd"));
        long conflicts =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_schedule WHERE tenant=? AND engineer_id=? AND"
                            + " order_id<>? AND status NOT IN ('CLOSED','CANCELLED') AND start_at<?"
                            + " AND end_at>?",
                        Long.class,
                        u.tenant(),
                        owner,
                        order,
                        end,
                        start);
        check(conflicts == 0, "该工程师在此时间段已有预约，请调整时间或更换工程师");
    }
}
