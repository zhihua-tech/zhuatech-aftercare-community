package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.function.Function;

/** 服务端账号、会话与审核。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@Service
public class Accounts {
    final Store s;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);
    private final String invalidPasswordHash = encoder.encode("invalid-login-padding");
    final String initial;

    public Accounts(Store s, @Value("${app.admin-password}") String initial) {
        this.s = s;
        this.initial = initial;
    }

    public boolean matchesPassword(String plain, String encoded) {
        return encodablePassword(plain) && encoder.matches(plain, encoded);
    }

    public String encodePassword(String plain) {
        check(plain != null && plain.length() >= 12 && plain.length() <= 64, "密码需12—64个字符");
        check(encodablePassword(plain), "密码UTF-8编码不能超过72字节，请缩短中文或特殊字符密码");
        return encoder.encode(plain);
    }

    /** BCrypt按UTF-8字节限制口令，不能只按网页字符数检查，也不允许静默截断。知华科技 https://www.zhuatech.cn/ */
    private static boolean encodablePassword(String plain) {
        return plain != null
                && StandardCharsets.UTF_8.newEncoder().canEncode(plain)
                && plain.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    @PostConstruct
    void initialize() {
        if (s.db.queryForObject("SELECT COUNT(*) FROM ac_user", Integer.class) == 0) {
            check(
                    initial.length() >= 14 && initial.length() <= 64,
                    "首次启动需 ADMIN_PASSWORD（14—64 位）");
            add("admin", "系统管理员", initial, "ADMIN", "", "ACTIVE");
        }
    }

    String add(
            String username,
            String name,
            String password,
            String role,
            String supplier,
            String status) {
        check(username.matches("[a-zA-Z0-9_.-]{3,60}"), "账号需 3—60 位字母数字");
        check(password.length() >= 12 && password.length() <= 64, "密码需 12—64 位");
        String id = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO ac_user"
                    + " (id,tenant,username,name,password_hash,role,supplier,status,profile) VALUES"
                    + " (?,?,?,?,?,?,?,?,?)",
                id,
                "default",
                username,
                name,
                encodePassword(password),
                role,
                supplier,
                status,
                "{}");
        return id;
    }

    User user(Map<String, Object> row) {
        return new User(
                row.get("id").toString(),
                row.get("tenant").toString(),
                row.get("username").toString(),
                row.get("name").toString(),
                row.get("role").toString(),
                row.get("supplier").toString());
    }

    User auth(HttpServletRequest req) {
        String header = Objects.toString(req.getHeader("Authorization"), "");
        if (!header.startsWith("Bearer ")) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请登录");
        }
        var rows =
                s.db.queryForList(
                        "SELECT u.* FROM ac_user u JOIN ac_session t ON u.id=t.user_id WHERE"
                                + " t.token_hash=? AND t.expires_at>? AND u.status='ACTIVE'",
                        hash(header.substring(7)),
                        System.currentTimeMillis());
        if (rows.size() != 1) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "登录已过期");
        }
        return user(rows.getFirst());
    }

    /** HTTP写入在获得业务锁后重新核验会话与当前身份；禁止用排队前的身份继续写入。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public <T> T write(HttpServletRequest request, Function<User, T> operation) {
        auth(request);
        s.lock();
        return operation.apply(auth(request));
    }

    @Transactional
    public Map<String, Object> login(Map<String, Object> input) {
        s.lock();
        String name = required(input, "username", 60), pw = required(input, "password", 64);
        var rows = s.db.queryForList("SELECT * FROM ac_user WHERE username=?", name);
        if (rows.isEmpty()) {
            matchesPassword(pw, invalidPasswordHash);
            return Map.of("error", "账号或密码错误");
        }
        var r = rows.getFirst();
        String id = r.get("id").toString();
        long now = System.currentTimeMillis();
        if (((Number) r.get("locked_until")).longValue() > now) {
            return Map.of("error", "暂时锁定，请 15 分钟后重试");
        }
        if (!matchesPassword(pw, r.get("password_hash").toString())
                || !"ACTIVE".equals(r.get("status"))) {
            int f = ((Number) r.get("failures")).intValue() + 1;
            s.db.update(
                    "UPDATE ac_user SET failures=?,locked_until=? WHERE id=?",
                    f >= 5 ? 0 : f,
                    f >= 5 ? now + Duration.ofMinutes(15).toMillis() : 0,
                    id);
            return Map.of("error", "账号或密码错误，或账号尚未审批");
        }
        String token = UUID.randomUUID() + "." + UUID.randomUUID();
        s.db.update("UPDATE ac_user SET failures=0,locked_until=0 WHERE id=?", id);
        s.db.update(
                "INSERT INTO ac_session VALUES (?,?,?)",
                hash(token),
                id,
                now + Duration.ofHours(8).toMillis());
        s.audit(user(r), "LOGIN", id, Map.of(), Map.of("result", "success"));
        return Map.of("token", token, "user", user(r));
    }

    @Transactional
    public Map<String, Object> create(User actor, Map<String, Object> b, boolean registration) {
        s.lock();
        String role = registration ? "ENGINEER" : required(b, "role", 24);
        if (registration)
            check(
                    Boolean.TRUE.equals(
                            BusinessPolicy.current(s, "default").get("registrationEnabled")),
                    "当前暂停工程师自主注册，请联系管理员");
        if (!registration) {
            allow(actor.is("ADMIN"));
        }
        check(
                Set.of(
                                "ADMIN",
                                "DISPATCHER",
                                "ENGINEER",
                                "REVIEWER",
                                "WAREHOUSE",
                                "FINANCE",
                                "SUPPLIER")
                        .contains(role),
                "角色无效");
        String supplier = text(b, "supplier");
        check(
                supplier.length() <= 120 && (!role.equals("SUPPLIER") || !supplier.isBlank()),
                "供应商账号需供应商编号");
        String id =
                add(
                        required(b, "username", 60),
                        required(b, "name", 120),
                        required(b, "password", 64),
                        role,
                        supplier,
                        registration ? "PENDING" : "ACTIVE");
        var profile = Business.copy(b, "phone", "skills", "serviceArea");
        for (var value : profile.values())
            check(value instanceof String && value.toString().length() <= 500, "注册资料格式无效");
        s.db.update("UPDATE ac_user SET profile=? WHERE id=?", s.json(profile), id);
        s.audit(
                registration ? new User(id, "default", "", "", "ENGINEER", "") : actor,
                "ACCOUNT_CREATE",
                id,
                Map.of(),
                Map.of(
                        "name",
                        text(b, "name"),
                        "role",
                        role,
                        "status",
                        registration ? "PENDING" : "ACTIVE",
                        "supplier",
                        supplier,
                        "profile",
                        profile));
        return Map.of("id", id, "status", registration ? "PENDING" : "ACTIVE");
    }

    @Transactional
    public void change(User actor, String id, Map<String, Object> b) {
        s.lock();
        allow(actor.is("ADMIN"));
        allow(!actor.id().equals(id));
        String status = required(b, "status", 20);
        check(Set.of("ACTIVE", "REJECTED", "DISABLED").contains(status), "状态无效");
        String reason = required(b, "reason", 500);
        var rows =
                s.db.queryForList(
                        "SELECT id,username,name,role,supplier,status,version FROM ac_user WHERE"
                                + " tenant=? AND id=?",
                        actor.tenant(),
                        id);
        check(rows.size() == 1, "账号不存在");
        var old = rows.getFirst();
        String previous = old.get("status").toString();
        check(!previous.equals(status), "账号状态没有变化");
        check(!status.equals("REJECTED") || previous.equals("PENDING"), "仅待审核注册申请可以驳回；已开通账号请停用");
        if (old.get("role").equals("ADMIN")
                && previous.equals("ACTIVE")
                && !status.equals("ACTIVE")) {
            check(
                    s.db.queryForObject(
                                    "SELECT COUNT(*) FROM ac_user WHERE tenant=? AND role='ADMIN'"
                                            + " AND status='ACTIVE'",
                                    Long.class,
                                    actor.tenant())
                            > 1,
                    "至少保留一名有效管理员，不能停用最后一名管理员");
        }
        String supplier = old.get("supplier").toString();
        if (b.containsKey("supplier") && !text(b, "supplier").equals(supplier)) {
            check(
                    previous.equals("PENDING") && old.get("role").equals("ENGINEER"),
                    "仅首次审核时可更正工程师服务商归属");
            supplier = text(b, "supplier");
            check(supplier.length() <= 120, "服务商编号过长");
        }
        int c =
                s.db.update(
                        "UPDATE ac_user SET status=?,supplier=?,version=version+1 WHERE tenant=?"
                                + " AND id=? AND version=?",
                        status,
                        supplier,
                        actor.tenant(),
                        id,
                        b.get("version"));
        if (c != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "账号版本已变化");
        }
        s.db.update("DELETE FROM ac_session WHERE user_id=?", id);
        s.audit(
                actor,
                "ACCOUNT_" + status,
                id,
                old,
                Map.of(
                        "status",
                        status,
                        "supplier",
                        supplier,
                        "reason",
                        reason,
                        "version",
                        ((Number) old.get("version")).longValue() + 1));
    }
}
