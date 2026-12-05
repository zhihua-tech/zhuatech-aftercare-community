package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** 一次性授权状态绑定当前登录会话；网关调用不占用写锁。知华科技 https://www.zhuatech.cn/ */
@RestController
@RequestMapping("/api/profile/wechat")
public class WechatBinding {
    final Store s;
    final Accounts accounts;
    final WechatOAuth oauth;
    final WechatIdentities identities;
    final TransactionTemplate tx;

    public WechatBinding(
            Store s,
            Accounts accounts,
            WechatOAuth oauth,
            WechatIdentities identities,
            PlatformTransactionManager tm) {
        this.s = s;
        this.accounts = accounts;
        this.oauth = oauth;
        this.identities = identities;
        tx = new TransactionTemplate(tm);
        tx.setIsolationLevel(
                org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /** 外部授权前后均检查当前会话；注销、停用或改角色不能继续绑定。 */
    void activeSession(User user, String session) {
        if (s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_session a JOIN ac_user u ON u.id=a.user_id WHERE"
                            + " a.token_hash=? AND a.user_id=? AND a.expires_at>? AND u.tenant=?"
                            + " AND u.status='ACTIVE' AND u.role='ENGINEER'",
                        Long.class,
                        session,
                        user.id(),
                        System.currentTimeMillis(),
                        user.tenant())
                != 1)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "登录会话已失效，请重新登录后绑定");
    }

    @GetMapping
    Object status(HttpServletRequest req) {
        return identities.status(accounts.auth(req));
    }

    @PostMapping("/start")
    Object start(HttpServletRequest req, @RequestBody Map<String, Object> input) {
        return start(accounts.auth(req), session(req), input);
    }

    String session(HttpServletRequest req) {
        return hash(req.getHeader("Authorization").substring(7));
    }

    Object start(User user, String session, Map<String, Object> input) {
        allow(user.is("ENGINEER"));
        oauth.base();
        String password = required(input, "password", 64);
        String state = "acw_" + UUID.randomUUID().toString().replace("-", "");
        long now = System.currentTimeMillis();
        boolean accepted =
                Boolean.TRUE.equals(
                        tx.execute(
                                t -> {
                                    s.lock();
                                    activeSession(user, session);
                                    check(
                                            identities.binding(user.tenant(), user.id()).isEmpty(),
                                            "此账号已绑定微信；变更须由管理员核实身份与未结款项后处理");
                                    check(
                                            s.db.queryForObject(
                                                            "SELECT COUNT(*) FROM ac_wechat_oauth"
                                                                + " WHERE tenant=? AND user_id=?"
                                                                + " AND created_at>?",
                                                            Long.class,
                                                            user.tenant(),
                                                            user.id(),
                                                            now - 600000)
                                                    < 5,
                                            "绑定尝试过于频繁，请10分钟后重试");
                                    String encoded =
                                            s.db.queryForObject(
                                                    "SELECT password_hash FROM ac_user WHERE"
                                                            + " tenant=? AND id=?",
                                                    String.class,
                                                    user.tenant(),
                                                    user.id());
                                    boolean valid = accounts.matchesPassword(password, encoded);
                                    s.db.update(
                                            "INSERT INTO ac_wechat_oauth VALUES (?,?,?,?,?,?,?,?)",
                                            hash(state),
                                            user.tenant(),
                                            user.id(),
                                            session,
                                            oauth.app(),
                                            valid ? "PENDING" : "REJECTED",
                                            now,
                                            now + 300000);
                                    s.audit(
                                            user,
                                            "WECHAT_BIND_START",
                                            user.id(),
                                            Map.of(),
                                            Map.of(
                                                    "result",
                                                    valid ? "PENDING" : "PASSWORD_REJECTED"));
                                    return valid;
                                }));
        check(accepted, "当前登录密码不正确");
        return Map.of("authorizationUrl", oauth.authorize(state), "expiresIn", 300);
    }

    @PostMapping("/finish")
    Object finish(HttpServletRequest req, @RequestBody Map<String, Object> input) {
        return finish(accounts.auth(req), session(req), input);
    }

    Object finish(User user, String session, Map<String, Object> input) {
        allow(user.is("ENGINEER"));
        oauth.base();
        String state = required(input, "state", 80), code = required(input, "code", 256);
        check(
                state.matches("acw_[a-f0-9]{32}") && code.matches("[a-zA-Z0-9_-]{1,256}"),
                "微信回传参数无效");
        String digest = hash(state);
        tx.executeWithoutResult(
                t -> {
                    s.lock();
                    activeSession(user, session);
                    var rows =
                            s.db.queryForList(
                                    "SELECT * FROM ac_wechat_oauth WHERE state_hash=? AND tenant=?"
                                            + " AND user_id=? AND session_hash=?",
                                    digest,
                                    user.tenant(),
                                    user.id(),
                                    session);
                    check(rows.size() == 1, "授权会话不匹配，请从个人信息重新发起绑定");
                    var row = rows.getFirst();
                    check(
                            "PENDING".equals(row.get("status"))
                                    && ((Number) row.get("expires_at")).longValue()
                                            > System.currentTimeMillis()
                                    && oauth.app().equals(row.get("app_id")),
                            "授权已使用、过期或公众号已变化，请重新发起");
                    s.db.update(
                            "UPDATE ac_wechat_oauth SET status='CLAIMED' WHERE state_hash=?",
                            digest);
                });
        String openid;
        try {
            openid = oauth.exchange(code);
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            fail(user, digest);
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "微信授权结果未确认，请返回个人信息重新绑定；没有改变收款账号");
        }
        try {
            tx.executeWithoutResult(
                    t -> {
                        s.lock();
                        check(
                                identities.binding(user.tenant(), user.id()).isEmpty(),
                                "此账号已完成绑定，不能覆盖");
                        check(
                                s.db.queryForObject(
                                                "SELECT COUNT(*) FROM ac_session WHERE token_hash=?"
                                                        + " AND user_id=? AND expires_at>?",
                                                Long.class,
                                                session,
                                                user.id(),
                                                System.currentTimeMillis())
                                        == 1,
                                "登录会话已失效，未绑定收款账号");
                        check(
                                s.db.queryForObject(
                                                "SELECT COUNT(*) FROM ac_user WHERE tenant=? AND"
                                                        + " id=? AND status='ACTIVE' AND"
                                                        + " role='ENGINEER'",
                                                Long.class,
                                                user.tenant(),
                                                user.id())
                                        == 1,
                                "账号已停用，未绑定收款账号");
                        check(
                                s.db.queryForObject(
                                                "SELECT COUNT(*) FROM ac_wechat_identity WHERE"
                                                    + " tenant=? AND app_id=? AND openid_hash=?",
                                                Long.class,
                                                user.tenant(),
                                                oauth.app(),
                                                hash(openid))
                                        == 0,
                                "该微信已绑定其他工程师账号，请联系管理员核对");
                        s.db.update(
                                "INSERT INTO ac_wechat_identity VALUES (?,?,?,?,?,?)",
                                user.tenant(),
                                user.id(),
                                oauth.app(),
                                openid,
                                hash(openid),
                                System.currentTimeMillis());
                        s.db.update(
                                "UPDATE ac_wechat_oauth SET status='COMPLETE' WHERE state_hash=?",
                                digest);
                        s.audit(
                                user,
                                "WECHAT_BOUND",
                                user.id(),
                                Map.of(),
                                Map.of(
                                        "appId",
                                        oauth.app(),
                                        "maskedOpenid",
                                        WechatIdentities.masked(openid)));
                    });
        } catch (RuntimeException ex) {
            fail(user, digest);
            throw ex;
        }
        return identities.status(user);
    }

    void fail(User user, String digest) {
        tx.executeWithoutResult(
                t -> {
                    s.db.update(
                            "UPDATE ac_wechat_oauth SET status='FAILED' WHERE state_hash=? AND"
                                    + " status='CLAIMED'",
                            digest);
                    s.audit(
                            user,
                            "WECHAT_BIND_FAILED",
                            user.id(),
                            Map.of(),
                            Map.of("result", "FAILED"));
                });
    }
}
