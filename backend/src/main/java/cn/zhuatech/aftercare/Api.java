package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.*;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** 认证后访问业务与数据范围。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@RestController
@RequestMapping("/api")
public class Api {
    final Store s;
    final Accounts accounts;
    final Business business;
    final WorkflowView workflow;
    final Workbench workbench;
    final BusinessDocument documents;
    final ConfigurationStatus configurationStatus;

    public Api(
            Store s,
            Accounts accounts,
            Business business,
            WorkflowView workflow,
            Workbench workbench,
            BusinessDocument documents,
            ConfigurationStatus configurationStatus) {
        this.s = s;
        this.accounts = accounts;
        this.business = business;
        this.workflow = workflow;
        this.workbench = workbench;
        this.documents = documents;
        this.configurationStatus = configurationStatus;
    }

    @PostMapping("/login")
    ResponseEntity<?> login(@RequestBody Map<String, Object> b) {
        var result = accounts.login(b);
        return ResponseEntity.status(result.containsKey("error") ? 401 : 200).body(result);
    }

    @PostMapping("/register")
    Object register(@RequestBody Map<String, Object> b) {
        return accounts.create(null, b, true);
    }

    @GetMapping("/me")
    User me(HttpServletRequest req) {
        return accounts.auth(req);
    }

    @PostMapping("/logout")
    Object logout(HttpServletRequest req) {
        return accounts.write(
                req,
                u -> {
                    s.db.update(
                            "DELETE FROM ac_session WHERE token_hash=? AND user_id=?",
                            hash(req.getHeader("Authorization").substring(7)),
                            u.id());
                    return Map.of("ok", true);
                });
    }

    @PostMapping("/password")
    Object password(HttpServletRequest req, @RequestBody Map<String, Object> b) {
        return accounts.write(
                req,
                u -> {
                    String old =
                            s.db.queryForObject(
                                    "SELECT password_hash FROM ac_user WHERE id=?",
                                    String.class,
                                    u.id());
                    check(accounts.matchesPassword(required(b, "oldPassword", 64), old), "原密码不正确");
                    String next = required(b, "password", 64);
                    check(next.length() >= 12, "新密码至少 12 位");
                    s.db.update(
                            "UPDATE ac_user SET password_hash=? WHERE id=?",
                            accounts.encodePassword(next),
                            u.id());
                    s.db.update("DELETE FROM ac_session WHERE user_id=?", u.id());
                    s.audit(u, "PASSWORD_CHANGED", u.id(), Map.of(), Map.of());
                    return Map.of("ok", true);
                });
    }

    @GetMapping("/users")
    Object users(HttpServletRequest req) {
        User u = accounts.auth(req);
        allow(u.is("ADMIN"));
        check(
                s.db.queryForObject(
                                "SELECT COUNT(*) FROM ac_user WHERE tenant=?",
                                Long.class,
                                u.tenant())
                        <= 1000,
                "旧账号列表接口最多1000条，请使用 /api/users/search 分页查询");
        return s.db.queryForList(
                "SELECT id,username,name,role,supplier,status,version FROM ac_user WHERE tenant=?"
                        + " ORDER BY username LIMIT 1000",
                u.tenant());
    }

    @PostMapping("/users")
    Object users(HttpServletRequest req, @RequestBody Map<String, Object> b) {
        return accounts.write(req, u -> accounts.create(u, b, false));
    }

    @PostMapping("/users/{id}")
    Object users(
            HttpServletRequest req, @PathVariable String id, @RequestBody Map<String, Object> b) {
        return accounts.write(
                req,
                u -> {
                    accounts.change(u, id, b);
                    return Map.of("ok", true);
                });
    }

    @GetMapping("/profile")
    Object profile(HttpServletRequest req) {
        User u = accounts.auth(req);
        return s.map(
                s.db.queryForObject(
                        "SELECT profile FROM ac_user WHERE id=?", String.class, u.id()));
    }

    @PostMapping("/profile")
    Object profile(HttpServletRequest req, @RequestBody Map<String, Object> b) {
        return accounts.write(
                req,
                u -> {
                    var profile = Business.copy(b, "phone", "skills", "serviceArea");
                    for (Object v : profile.values()) {
                        check(v instanceof String && v.toString().length() <= 500, "资料格式不正确");
                    }
                    String old =
                            s.db.queryForObject(
                                    "SELECT profile FROM ac_user WHERE id=?", String.class, u.id());
                    s.db.update("UPDATE ac_user SET profile=? WHERE id=?", s.json(profile), u.id());
                    s.audit(u, "PROFILE_CHANGED", u.id(), s.map(old), profile);
                    return profile;
                });
    }

    @GetMapping("/entities/{kind}")
    Object list(
            HttpServletRequest req,
            @PathVariable String kind,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "") String status,
            @RequestParam(defaultValue = "false") boolean summary) {
        var result = business.list(accounts.auth(req), kind, page, q, status);
        return summary ? RecordListView.compact(result) : result;
    }

    @GetMapping("/entities/{kind}/{id}")
    Object detail(HttpServletRequest req, @PathVariable String kind, @PathVariable String id) {
        User u = accounts.auth(req);
        business.read(u, kind);
        Item item = business.related(u, id, kind);
        var history =
                s.db.queryForList(
                        "SELECT a.action,a.created_at,a.actor_id,COALESCE(u.name,a.actor_id) AS"
                            + " actor_name FROM ac_audit a LEFT JOIN ac_user u ON u.id=a.actor_id"
                            + " AND u.tenant=a.tenant WHERE a.tenant=? AND a.target_id=? ORDER BY"
                            + " a.created_at DESC LIMIT 100",
                        u.tenant(),
                        id);
        return Map.of(
                "item",
                AssetLabels.visible(item,u.is("ADMIN","DISPATCHER")),
                "history",
                history,
                "attachments",
                attachments(u, id),
                "canUploadAttachment",
                attachmentWritable(u, item),
                "workflow",
                workflow.describe(u, item),
                "participants",
                RecordParticipants.describe(s, u, item));
    }

    @GetMapping("/entities/{kind}/{id}/document")
    Object document(HttpServletRequest req, @PathVariable String kind, @PathVariable String id) {
        return documents.generate(accounts.auth(req), kind, id);
    }

    @PostMapping("/entities/{kind}")
    Object create(
            HttpServletRequest req,
            @PathVariable String kind,
            @RequestHeader("Idempotency-Key") String key,
            @RequestBody Map<String, Object> b) {
        return accounts.write(req, u -> business.mutate(u, key, kind, null, "CREATE", b));
    }

    @PostMapping("/entities/{kind}/{id}/actions/{action}")
    Object action(
            HttpServletRequest req,
            @PathVariable String kind,
            @PathVariable String id,
            @PathVariable String action,
            @RequestHeader("Idempotency-Key") String key,
            @RequestBody Map<String, Object> b) {
        return accounts.write(req, u -> business.mutate(u, key, kind, id, action, b));
    }

    @GetMapping("/options")
    Object options(HttpServletRequest req) {
        User u = accounts.auth(req);
        Map<String, Object> result = new LinkedHashMap<>();
        for (String kind : Business.KINDS) {
            if (!business.readable(u, kind)
                    && !(kind.equals("stock") && u.is("ENGINEER", "DISPATCHER"))) {
                continue;
            }
            if (u.is("ENGINEER", "SUPPLIER") && !Set.of("orders", "fees", "stock").contains(kind)) {
                continue;
            }
            if (u.is("SUPPLIER") && kind.equals("stock")) {
                continue;
            }
            User scoped = u.is("ENGINEER") && kind.equals("stock") ? s.internal(u) : u;
            var countArgs = new ArrayList<Object>(List.of(scoped.tenant(), kind));
            String countWhere = " WHERE tenant=? AND kind=?" + s.scope(scoped, kind, countArgs);
            check(
                    s.db.queryForObject(
                                    "SELECT COUNT(*) FROM ac_record" + countWhere,
                                    Long.class,
                                    countArgs.toArray())
                            <= 5000,
                    "旧选项接口超过5000条，请使用 /api/options/" + kind + " 分页查询，不能返回不完整选项");
            List<Item> rows =
                    s.all(u.is("ENGINEER") && kind.equals("stock") ? s.internal(u) : u, kind);
            result.put(
                    kind,
                    rows.stream()
                            .filter(x -> !Set.of("DISABLED", "REJECTED").contains(x.status()))
                            .map(
                                    x ->
                                            Map.of(
                                                    "value",
                                                    x.id(),
                                                    "label",
                                                    x.title() + " / " + x.status(),
                                                    "supplier",
                                                    x.supplier(),
                                                    "status",
                                                    x.status(),
                                                    "payeeType",
                                                    text(x.data(), "payeeType"),
                                                    "allocationId",
                                                    text(x.data(), "allocationId")))
                            .toList());
        }
        if (u.is("ADMIN", "DISPATCHER")) {
            result.put(
                    "engineers",
                    s.db.query(
                            "SELECT id,name,supplier FROM ac_user WHERE tenant=? AND"
                                    + " role='ENGINEER' AND status='ACTIVE'",
                            (r, n) ->
                                    Map.of(
                                            "value",
                                            r.getString("id"),
                                            "label",
                                            r.getString("name"),
                                            "supplier",
                                            r.getString("supplier")),
                            u.tenant()));
        }
        return result;
    }

    @PostMapping("/verify")
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    Object verify(HttpServletRequest req, @RequestBody Map<String, Object> b) {
        User u = accounts.auth(req);
        allow(u.is("ADMIN", "DISPATCHER", "REVIEWER"));
        Item item = business.related(u, required(b, "assetId", 36), "assets");
        String code = text(b, "code");
        var result = business.entitlement(u, item, code);
        s.audit(u, "VERIFY_ENTITLEMENT", item.id(), Map.of(), result);
        return result;
    }

    @GetMapping("/reports")
    Object reports(HttpServletRequest req) {
        return workbench.reports(accounts.auth(req));
    }

    @GetMapping("/workbench")
    Object workbench(
            HttpServletRequest req,
            @RequestParam(defaultValue = "") String queue,
            @RequestParam(defaultValue = "1") int page) {
        return workbench.tasks(accounts.auth(req), queue, page);
    }

    @GetMapping("/entities/{kind}/{id}/movements")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Object movements(
            HttpServletRequest req,
            @PathVariable String kind,
            @PathVariable String id,
            @RequestParam(defaultValue = "1") int page) {
        User u = accounts.auth(req);
        business.read(u, kind);
        Item target=business.related(u, id, kind);
        check(Set.of("parts", "stock").contains(kind), "仅支持备件和库存流水");
        check(page > 0 && page <= 100000, "页码无效");
        var result=MovementLedger.page(s,u,target,page);
        long total =
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE tenant=? AND target_id=?",
                        Long.class,
                        u.tenant(),
                        id);
        return Map.of("items", result, "total", total, "page", page, "pageSize", 20);
    }

    @GetMapping("/config")
    Object config(HttpServletRequest req) {
        User u = accounts.auth(req);
        allow(u.is("ADMIN"));
        return configurationStatus.status();
    }

    static String csv(String value) {
        String leading = value.stripLeading();
        boolean formula = !leading.isEmpty() && "=+@-".indexOf(leading.charAt(0)) >= 0;
        boolean control = !value.isEmpty() && "\t\r\n".indexOf(value.charAt(0)) >= 0;
        String safe = formula || control ? "'" + value : value;
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }

    List<Map<String, Object>> attachments(User u, String id) {
        return s.db.queryForList(
                "SELECT id,name,mime,size_bytes,created_at FROM ac_attachment WHERE tenant=? AND"
                        + " record_id=? ORDER BY created_at",
                u.tenant(),
                id);
    }

    /** 附件遵循单据冻结边界，不能在交接或报告复核后悄悄补换证据。 */
    boolean attachmentWritable(User user, Item item) {
        if (user.is("SUPPLIER")
                || Set.of(
                                "CLOSED",
                                "CONFIRMED",
                                "REJECTED",
                                "CANCELLED",
                                "VOID",
                                "CORRECTED",
                                "PAID",
                                "COMPLETE")
                        .contains(item.status())) return false;
        Item order =
                item.kind().equals("orders")
                        ? item
                        : item.kind().equals("parts")
                                ? business.related(user, text(item.data(), "orderId"), "orders")
                                : null;
        return order == null
                || (text(order.data(), "pendingHandoverId").isBlank()
                        && !Set.of("PENDING_REVIEW", "CLOSED", "CANCELLED")
                                .contains(order.status()));
    }

    @PostMapping("/attachments/{id}")
    Object upload(
            HttpServletRequest req,
            @PathVariable String id,
            @RequestParam("file") MultipartFile file)
            throws java.io.IOException {
        User u = accounts.auth(req);
        Item x = s.find(u, id);
        business.read(u, x.kind());
        allow(!u.is("SUPPLIER"));
        String key = req.getHeader("Idempotency-Key");
        if (key != null) ServiceChecklist.validateKey(key);
        var verifiedFile=VerifiedFile.read(file);
        byte[] bytes=verifiedFile.bytes();
        String name=verifiedFile.name(), mime=verifiedFile.mime();
        String digest = hash("attachment/" + id + "/" + name + "/" + mime + "/" + hashBytes(bytes));
        return accounts.write(
                req,
                currentUser -> {
                    allow(!currentUser.is("SUPPLIER"));
                    Item current = s.find(currentUser, id);
                    business.read(currentUser, current.kind());
                    if (key != null) {
                        var prior =
                                s.db.queryForList(
                                        "SELECT request_hash,response_json FROM ac_receipt WHERE"
                                                + " actor_id=? AND request_key=?",
                                        currentUser.id(),
                                        key);
                        if (!prior.isEmpty()) {
                            check(
                                    digest.equals(prior.getFirst().get("request_hash")),
                                    "上传标识已用于其他文件或单据，请重新选择文件后重试");
                            return s.map(prior.getFirst().get("response_json").toString());
                        }
                    }
                    check(attachments(currentUser, id).size() < 20, "每条记录最多 20 个附件");
                    check(
                            attachmentWritable(currentUser, current),
                            "当前单据已冻结或不可新增附件；工单复核退回或交接结束后再补充");
                    check(
                            !Set.of(
                                            "CLOSED",
                                            "CONFIRMED",
                                            "REJECTED",
                                            "CANCELLED",
                                            "VOID",
                                            "CORRECTED",
                                            "PAID",
                                            "COMPLETE")
                                    .contains(current.status()),
                            "终态单据不可新增附件");
                    String fileId = UUID.randomUUID().toString();
                    s.db.update(
                            "INSERT INTO ac_attachment VALUES (?,?,?,?,?,?,?,?,?)",
                            fileId,
                            id,
                            currentUser.tenant(),
                            name,
                            mime,
                            bytes.length,
                            bytes,
                            currentUser.id(),
                            System.currentTimeMillis());
                    s.audit(
                            currentUser,
                            "ATTACHMENT_UPLOAD",
                            id,
                            Map.of(),
                            Map.of("file", name, "size", bytes.length));
                    var response = Map.of("id", fileId);
                    if (key != null)
                        s.db.update(
                                "INSERT INTO ac_receipt VALUES(?,?,?,?,?)",
                                key,
                                currentUser.id(),
                                digest,
                                s.json(response),
                                System.currentTimeMillis());
                    return response;
                });
    }

    @GetMapping("/attachments/{id}")
    ResponseEntity<byte[]> download(HttpServletRequest req, @PathVariable String id) {
        User u = accounts.auth(req);
        var rows =
                s.db.queryForList(
                        "SELECT record_id,name,mime FROM ac_attachment WHERE tenant=? AND"
                                + " id=?",
                        u.tenant(),
                        id);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        var r = rows.getFirst();
        Item x = s.find(u, r.get("record_id").toString());
        business.read(u, x.kind());
        byte[] content =
                s.db.queryForObject(
                        "SELECT content FROM ac_attachment WHERE tenant=? AND id=? AND record_id=?",
                        byte[].class,
                        u.tenant(),
                        id,
                        x.id());
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(
                        "Content-Disposition",
                        ContentDisposition.attachment()
                                .filename(r.get("name").toString(), StandardCharsets.UTF_8)
                                .build()
                                .toString())
                .body(content);
    }
}
