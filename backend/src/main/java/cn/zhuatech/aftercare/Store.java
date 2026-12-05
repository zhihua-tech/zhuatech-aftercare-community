package cn.zhuatech.aftercare;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** 数据访问与审计；上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@Component
public class Store {
    final JdbcTemplate db;
    final ObjectMapper mapper = new ObjectMapper();

    public Store(JdbcTemplate db) {
        this.db = db;
    }

    public record User(
            String id, String tenant, String username, String name, String role, String supplier) {
        boolean is(String... roles) {
            return Arrays.asList(roles).contains(role);
        }
    }

    public record Item(
            String id,
            String kind,
            String title,
            String status,
            String owner,
            String supplier,
            long version,
            long createdAt,
            long updatedAt,
            Map<String, Object> data) {}

    String json(Object v) {
        return mapper.writeValueAsString(v);
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> map(String s) {
        return mapper.readValue(s, Map.class);
    }

    static String text(Map<String, Object> v, String k) {
        return Objects.toString(v.get(k), "").strip();
    }

    static String required(Map<String, Object> v, String k, int max) {
        String s = text(v, k);
        check(!s.isBlank() && s.length() <= max, "请填写有效的 " + k);
        return s;
    }

    static void check(boolean ok, String reason) {
        if (!ok) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
        }
    }

    static void allow(boolean ok) {
        if (!ok) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "没有此操作或数据权限");
        }
    }

    static String hash(String s) {
        return hashBytes(s.getBytes(StandardCharsets.UTF_8));
    }

    static String hashBytes(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception ex) {
            throw new IllegalStateException("摘要算法不可用", ex);
        }
    }

    void lock() {
        db.queryForObject("SELECT id FROM ac_lock WHERE id=1 FOR UPDATE", Integer.class);
    }

    void audit(User u, String action, String target, Object before, Object after) {
        db.update(
                "INSERT INTO ac_audit VALUES (?,?,?,?,?,?,?,?)",
                UUID.randomUUID().toString(),
                u.id(),
                u.tenant(),
                action,
                target,
                json(auditImage(before)),
                json(auditImage(after)),
                System.currentTimeMillis());
    }
    private static Object auditImage(Object value) {
        if(!(value instanceof Item i))return value;
        if(i.kind().equals("assets"))return AssetLabels.visible(i,false);
        if(i.kind().equals(AssetEvidence.KIND) && i.data().containsKey("signedStatement")){
            var d=new LinkedHashMap<>(i.data());d.put("signedOriginalSha256",hash(text(d,"signedStatement")));d.remove("signedStatement");
            return new Item(i.id(),i.kind(),i.title(),i.status(),i.owner(),i.supplier(),i.version(),i.createdAt(),i.updatedAt(),d);
        }
        return i;
    }

    Item row(java.sql.ResultSet r) throws java.sql.SQLException {
        return new Item(
                r.getString("id"),
                r.getString("kind"),
                r.getString("title"),
                r.getString("status"),
                r.getString("owner_id"),
                r.getString("supplier"),
                r.getLong("version"),
                r.getLong("created_at"),
                r.getLong("updated_at"),
                map(r.getString("body")));
    }

    Item find(User u, String id) {
        var rows =
                db.query(
                        "SELECT * FROM ac_record WHERE id=? AND tenant=?",
                        (r, n) -> row(r),
                        id,
                        u.tenant());
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在");
        }
        Item it = rows.getFirst();
        boolean restricted =
                Set.of("orders", "parts", "fees", "bills", "withdrawals").contains(it.kind());
        if (restricted && u.is("ENGINEER") && (!it.owner().equals(u.id())
                        || it.kind().equals("fees") && !"PERSON".equals(text(it.data(),"payeeType")))
                || restricted && u.is("SUPPLIER") && (!it.supplier().equals(u.supplier())
                        || it.kind().equals("fees") && !text(it.data(), "payeeType").equals("SUPPLIER"))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在");
        }
        return it;
    }

    Item insert(
            User u,
            String kind,
            String title,
            String status,
            String owner,
            String supplier,
            Map<String, Object> data) {
        return insertWithId(u,UUID.randomUUID().toString(),kind,title,status,owner,supplier,data);
    }

    Item insertWithId(User u,String id,String kind,String title,String status,String owner,String supplier,
            Map<String,Object> data) {
        long now = System.currentTimeMillis();
        db.update(
                "INSERT INTO ac_record VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                id,
                u.tenant(),
                kind,
                title,
                status,
                owner,
                supplier,
                0,
                now,
                now,
                json(data));
        index(u, id, kind, data);
        Item i = find(u, id);
        audit(u, "CREATE_" + kind, id, Map.of(), i);
        return i;
    }

    Item save(
            User u,
            Item old,
            String status,
            String owner,
            Map<String, Object> body,
            String action) {
        return saveNamed(u, old, old.title(), status, owner, body, action);
    }

    Item saveNamed(
            User u,
            Item old,
            String title,
            String status,
            String owner,
            Map<String, Object> body,
            String action) {
        int count =
                db.update(
                        "UPDATE ac_record SET"
                            + " title=?,status=?,owner_id=?,body=?,version=version+1,updated_at=?"
                            + " WHERE id=? AND tenant=? AND version=?",
                        title,
                        status,
                        owner,
                        json(body),
                        System.currentTimeMillis(),
                        old.id(),
                        u.tenant(),
                        old.version());
        if (count != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "记录已更新，请刷新");
        }
        index(u, old.id(), old.kind(), body);
        Item after =
                new Item(
                        old.id(),
                        old.kind(),
                        title,
                        status,
                        owner,
                        old.supplier(),
                        old.version() + 1,
                        old.createdAt(),
                        System.currentTimeMillis(),
                        body);
        audit(u, action, old.id(), old, after);
        return after;
    }

    User internal(User u) {
        return new User(u.id(), u.tenant(), u.username(), u.name(), "ADMIN", u.supplier());
    }

    void index(User u, String id, String kind, Map<String, Object> body) {
        if (EntitlementLookup.relevant(kind)) {
            db.update("DELETE FROM ac_coverage_lookup WHERE tenant=? AND record_id=?", u.tenant(), id);
            db.update(EntitlementLookup.INSERT, EntitlementLookup.values(u.tenant(), id, kind, body));
        }
        db.update("DELETE FROM ac_schedule WHERE tenant=? AND order_id=?", u.tenant(), id);
        if (!text(body, "appointmentStart").isBlank()) {
            db.update(
                    "INSERT INTO ac_schedule SELECT id,tenant,owner_id,?,?,status FROM ac_record"
                            + " WHERE id=? AND tenant=?",
                    Appointments.instant(text(body, "appointmentStart")),
                    Appointments.instant(text(body, "appointmentEnd")),
                    id,
                    u.tenant());
        }
        db.update("DELETE FROM ac_projection WHERE tenant=? AND record_id=?", u.tenant(), id);
        db.update(
                "INSERT INTO ac_projection VALUES (?,?,?,?,?,?,?,?,?)",
                RecordProjection.values(u.tenant(), id, body));
        db.update("DELETE FROM ac_reference WHERE source_id=? AND tenant=?", id, u.tenant());
        RecordReferences.values(body)
                .forEach(
                        (field, values) ->
                                values.forEach(
                                        value ->
                                                db.update(
                                                        "INSERT INTO ac_reference VALUES (?,?,?,?)",
                                                        u.tenant(),
                                                        id,
                                                        field,
                                                        value)));
    }

    List<Item> referencing(User u, String kind, String field, String target) {
        List<Object> args = new ArrayList<>(List.of(u.tenant(), kind, u.tenant(), field, target));
        return db.query(
                "SELECT * FROM ac_record WHERE tenant=? AND kind=? AND id IN (SELECT source_id FROM"
                        + " ac_reference WHERE tenant=? AND field_name=? AND target_value=?)"
                        + scope(u, kind, args)
                        + " ORDER BY created_at,id",
                (r, n) -> row(r),
                args.toArray());
    }

    long referenceCount(User u, String kind, String field, String target, String excludedStatus) {
        return db.queryForObject(
                "SELECT COUNT(*) FROM ac_record r JOIN ac_reference l ON l.source_id=r.id WHERE"
                        + " r.tenant=? AND l.tenant=? AND r.kind=? AND l.field_name=? AND"
                        + " l.target_value=? AND r.status<>?",
                Long.class,
                u.tenant(),
                u.tenant(),
                kind,
                field,
                target,
                excludedStatus);
    }

    String scope(User u, String kind, List<Object> args) {
        if (Set.of("orders", "parts", "fees", "bills", "withdrawals").contains(kind)) {
            if (u.is("ENGINEER")) {
                args.add(u.id());
                if(kind.equals("fees")){
                    args.add(u.tenant());
                    return " AND owner_id=? AND id IN (SELECT record_id FROM ac_projection WHERE tenant=? AND payee_type='PERSON')";
                }
                return " AND owner_id=?";
            }
            if (u.is("SUPPLIER")) {
                args.add(u.supplier());
                // 不能仅相信历史服务商归属字段：个人结费不进入服务商列表、报表或关联单据。
                if (kind.equals("fees")) {
                    args.add(u.tenant());
                    return " AND supplier=? AND id IN (SELECT record_id FROM ac_projection"
                            + " WHERE tenant=? AND payee_type='SUPPLIER')";
                }
                return " AND supplier=?";
            }
        }
        return "";
    }

    List<Item> all(User u, String kind) {
        List<Object> args = new ArrayList<>(List.of(u.tenant(), kind));
        return db.query(
                "SELECT * FROM ac_record WHERE tenant=? AND kind=?"
                        + scope(u, kind, args)
                        + " ORDER BY created_at DESC LIMIT 5000",
                (r, n) -> row(r),
                args.toArray());
    }
}
