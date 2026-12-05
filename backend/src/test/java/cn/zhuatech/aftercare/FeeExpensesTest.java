package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;

/** 费用明细、凭证归属、独立审核、归集快照与并发回归。知华科技 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:fee_expenses;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Fee-Expenses-Test-402!"
        })
class FeeExpensesTest {
    @Autowired Store s;
    @Autowired Business b;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    record Identity(User user, String token) {}

    record Fixture(
            Identity admin, Identity finance, Identity supplier, Identity engineer, Item fee) {}

    Identity identity(String tenant, String role, String supplier) {
        String id = UUID.randomUUID().toString(), token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO"
                    + " ac_user(id,tenant,username,name,password_hash,role,supplier,status,profile)"
                    + " VALUES(?,?,?,?,?,?,?,?,?)",
                id,
                tenant,
                id,
                "费用验收",
                "unused",
                role,
                supplier,
                "ACTIVE",
                "{}");
        s.db.update(
                "INSERT INTO ac_session VALUES(?,?,?)",
                hash(token),
                id,
                System.currentTimeMillis() + 600000);
        return new Identity(new User(id, tenant, id, "费用验收", role, supplier), token);
    }

    Fixture fixture() {
        String tenant = UUID.randomUUID().toString();
        Identity admin = identity(tenant, "ADMIN", ""),
                finance = identity(tenant, "FINANCE", ""),
                supplier = identity(tenant, "SUPPLIER", "EXP-SUP"),
                engineer = identity(tenant, "ENGINEER", "EXP-SUP");
        Item rule =
                s.insert(
                        admin.user(),
                        "formulas",
                        "费用规则",
                        "ACTIVE",
                        "",
                        "",
                        Map.of("base", "100", "hourRate", "25", "kmRate", "2"));
        Item order =
                s.insert(
                        admin.user(),
                        "orders",
                        "费用工单",
                        "CLOSED",
                        engineer.user().id(),
                        "EXP-SUP",
                        Map.of("hours", 2, "distance", 10));
        Item fee =
                (Item)
                        b.mutate(
                                admin.user(),
                                UUID.randomUUID().toString(),
                                "fees",
                                null,
                                "CREATE",
                                Map.of(
                                        "title",
                                        "费用测试",
                                        "orderId",
                                        order.id(),
                                        "formulaId",
                                        rule.id(),
                                        "extra",
                                        0,
                                        "payeeType",
                                        "SUPPLIER"));
        return new Fixture(admin, finance, supplier, engineer, fee);
    }

    HttpResponse<String> send(Identity user, String path, Object body, String key)
            throws Exception {
        var r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path));
        if (user != null) r.header("Authorization", "Bearer " + user.token());
        if (body != null)
            r.header("Content-Type", "application/json")
                    .header("Idempotency-Key", key)
                    .POST(HttpRequest.BodyPublishers.ofString(s.json(body)));
        return http.send(r.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> action(
            Identity user, Item fee, String action, Map<String, Object> fields, String key)
            throws Exception {
        var data = new LinkedHashMap<>(fields);
        data.put("version", fee.version());
        data.put("reason", "费用验收修改说明");
        return send(user, "/entities/fees/" + fee.id() + "/actions/" + action, data, key);
    }

    Item item(HttpResponse<String> r, int status) {
        assertEquals(status, r.statusCode(), r.body());
        return s.mapper.readValue(r.body(), Item.class);
    }

    Item edit(Fixture f, List<?> lines) throws Exception {
        return item(
                action(
                        f.admin(),
                        f.fee(),
                        "EDIT_EXPENSE_LINES",
                        Map.of("lines", lines),
                        UUID.randomUUID().toString()),
                200);
    }

    Map<String, Object> line(String quantity, String price) {
        return Map.of(
                "category",
                "TRANSPORT",
                "description",
                "现场交通费用",
                "quantity",
                quantity,
                "unitPrice",
                price,
                "attachmentIds",
                List.of(),
                "evidenceNote",
                "无发票，依据现场行程记录申请，待独立审核");
    }

    void amount(String expected, Object actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(actual.toString())));
    }

    long audits(Item fee) {
        return s.db.queryForObject(
                "SELECT COUNT(*) FROM ac_audit WHERE target_id=? AND"
                        + " action='EDIT_EXPENSE_LINES_fees'",
                Long.class,
                fee.id());
    }

    String attachment(Fixture f, Item record, String tenant) {
        String id = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO ac_attachment VALUES(?,?,?,?,?,?,?,?,?)",
                id,
                record.id(),
                tenant,
                "测试凭证.png",
                "image/png",
                8,
                new byte[] {(byte) 137, 80, 78, 71, 13, 10, 26, 10},
                f.admin().user().id(),
                System.currentTimeMillis());
        return id;
    }

    @Test
    void decimalsIndependentApprovalAndBillSnapshotRemainConnected() throws Exception {
        Fixture f = fixture();
        String proof = attachment(f, f.fee(), f.admin().user().tenant());
        var first = new LinkedHashMap<>(line("2", "12.30"));
        first.put("attachmentIds", List.of(proof));
        first.put("evidenceNote", "");
        Item edited = edit(f, List.of(first, line("0.15", "0.10")));
        amount("24.62", edited.data().get("extra"));
        amount("194.62", edited.data().get("amount"));
        assertEquals(2, ((List<?>) edited.data().get("expenseLines")).size());
        assertEquals(1, audits(edited));
        assertEquals(
                403,
                action(f.admin(), edited, "APPROVE", Map.of(), UUID.randomUUID().toString())
                        .statusCode());
        Item approved =
                item(
                        action(
                                f.finance(),
                                edited,
                                "APPROVE",
                                Map.of(),
                                UUID.randomUUID().toString()),
                        200);
        Item confirmed =
                item(
                        action(
                                f.supplier(),
                                approved,
                                "CONFIRM",
                                Map.of(),
                                UUID.randomUUID().toString()),
                        200);
        var bill =
                send(
                        f.finance(),
                        "/entities/bills",
                        Map.of("title", "明细归集账单", "feeIds", confirmed.id()),
                        UUID.randomUUID().toString());
        Item grouped = item(bill, 200);
        amount("194.62", grouped.data().get("amount"));
        Map<?, ?> snapshot = (Map<?, ?>) ((List<?>) grouped.data().get("feeLines")).getFirst();
        assertEquals(2, ((List<?>) snapshot.get("expenseLines")).size());
        assertEquals(
                409,
                action(
                                f.admin(),
                                confirmed,
                                "EDIT_EXPENSE_LINES",
                                Map.of("lines", List.of()),
                                UUID.randomUUID().toString())
                        .statusCode());
        var printed =
                send(f.finance(), "/entities/bills/" + grouped.id() + "/document", null, "unused");
        assertEquals(200, printed.statusCode());
        assertTrue(printed.body().contains("现场交通费用"));
        assertEquals(
                400,
                action(
                                f.admin(),
                                s.find(f.admin().user(), confirmed.id()),
                                "EDIT_EXPENSE_LINES",
                                Map.of("lines", List.of()),
                                UUID.randomUUID().toString())
                        .statusCode());
    }

    @Test
    void attachmentsMustBelongToSameFeeAndTenantAndFailuresRollback() throws Exception {
        Fixture f = fixture(), other = fixture();
        String foreign = attachment(other, other.fee(), other.admin().user().tenant());
        var invalid = new LinkedHashMap<>(line("1", "1"));
        invalid.put("attachmentIds", List.of(foreign));
        assertEquals(
                400,
                action(
                                f.admin(),
                                f.fee(),
                                "EDIT_EXPENSE_LINES",
                                Map.of("lines", List.of(line("1", "20"), invalid)),
                                UUID.randomUUID().toString())
                        .statusCode());
        assertEquals(f.fee().version(), s.find(f.admin().user(), f.fee().id()).version());
        assertEquals(0, audits(f.fee()));
        Item otherRecord = s.insert(f.admin().user(), "fees", "另一费用", "DRAFT", "", "", Map.of());
        invalid.put(
                "attachmentIds", List.of(attachment(f, otherRecord, f.admin().user().tenant())));
        assertEquals(
                400,
                action(
                                f.admin(),
                                f.fee(),
                                "EDIT_EXPENSE_LINES",
                                Map.of("lines", List.of(invalid)),
                                UUID.randomUUID().toString())
                        .statusCode());
        assertEquals(
                404, send(f.supplier(), "/attachments/" + foreign, null, "unused").statusCode());
    }

    @Test
    void malformedLinesAndNonPositiveValuesNeverChangeAmount() throws Exception {
        Fixture f = fixture();
        var invalid = new ArrayList<List<?>>();
        invalid.add(Collections.nCopies(31, line("1", "1")));
        invalid.add(List.of("not-object"));
        for (var amounts :
                List.of(
                        new String[] {"0", "10"},
                        new String[] {"-1", "10"},
                        new String[] {"1", "0"},
                        new String[] {"1.001", "10"},
                        new String[] {"1000001", "10"},
                        new String[] {"1000000", "100000000"}))
            invalid.add(List.of(line(amounts[0], amounts[1])));
        for (var change :
                List.of(
                        Map.of("category", "UNKNOWN"),
                        Map.of("description", ""),
                        Map.of("evidenceNote", ""),
                        Map.of("amount", "1"),
                        Map.of("attachmentIds", List.of("x", "x")))) {
            var v = new LinkedHashMap<>(line("1", "1"));
            v.putAll(change);
            invalid.add(List.of(v));
        }
        for (var values : invalid)
            assertEquals(
                    400,
                    action(
                                    f.admin(),
                                    f.fee(),
                                    "EDIT_EXPENSE_LINES",
                                    Map.of("lines", values),
                                    UUID.randomUUID().toString())
                            .statusCode());
        amount("170", s.find(f.admin().user(), f.fee().id()).data().get("amount"));
        assertEquals(0, audits(f.fee()));
    }

    @Test
    void clearingLinesRecalculatesAndLegacyAggregateCannotOverwriteDetails() throws Exception {
        Fixture f = fixture();
        Item edited = edit(f, List.of(line("1", "20")));
        assertEquals(
                400,
                action(
                                f.admin(),
                                edited,
                                "EDIT_EXTRA",
                                Map.of("extra", 999, "extraReason", "不能覆盖"),
                                UUID.randomUUID().toString())
                        .statusCode());
        Item cleared =
                item(
                        action(
                                f.admin(),
                                edited,
                                "EDIT_EXPENSE_LINES",
                                Map.of("lines", List.of()),
                                UUID.randomUUID().toString()),
                        200);
        amount("0", cleared.data().get("extra"));
        amount("170", cleared.data().get("amount"));
        assertEquals(List.of(), cleared.data().get("expenseLines"));
    }

    @Test
    void concurrentEditsHaveOneWinnerAndReplayDoesNotDuplicateAudit() throws Exception {
        Fixture f = fixture();
        String first = UUID.randomUUID().toString(), second = UUID.randomUUID().toString();
        var gate = new CountDownLatch(1);
        var run1 =
                CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                gate.await();
                                return action(
                                        f.admin(),
                                        f.fee(),
                                        "EDIT_EXPENSE_LINES",
                                        Map.of("lines", List.of(line("1", "20"))),
                                        first);
                            } catch (Exception e) {
                                throw new CompletionException(e);
                            }
                        });
        var run2 =
                CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                gate.await();
                                return action(
                                        f.admin(),
                                        f.fee(),
                                        "EDIT_EXPENSE_LINES",
                                        Map.of("lines", List.of(line("1", "30"))),
                                        second);
                            } catch (Exception e) {
                                throw new CompletionException(e);
                            }
                        });
        gate.countDown();
        var a = run1.get(20, TimeUnit.SECONDS);
        var b = run2.get(20, TimeUnit.SECONDS);
        assertEquals(
                List.of(200, 409),
                java.util.stream.Stream.of(a.statusCode(), b.statusCode()).sorted().toList());
        assertEquals(1, audits(f.fee()));
        var replay =
                action(
                        f.admin(),
                        f.fee(),
                        "EDIT_EXPENSE_LINES",
                        Map.of("lines", List.of(line("1", a.statusCode() == 200 ? "20" : "30"))),
                        a.statusCode() == 200 ? first : second);
        assertEquals(200, replay.statusCode());
        assertEquals(1, audits(f.fee()));
        assertEquals(f.fee().version() + 1, s.find(f.admin().user(), f.fee().id()).version());
    }

    @Test
    void roleTenantAndAuthenticationAreEnforcedByBackend() throws Exception {
        Fixture f = fixture(), other = fixture();
        var fields = Map.<String, Object>of("lines", List.of(line("1", "1")));
        assertEquals(
                401,
                action(null, f.fee(), "EDIT_EXPENSE_LINES", fields, UUID.randomUUID().toString())
                        .statusCode());
        assertEquals(
                404,
                action(
                                f.engineer(),
                                f.fee(),
                                "EDIT_EXPENSE_LINES",
                                fields,
                                UUID.randomUUID().toString())
                        .statusCode());
        assertEquals(
                403,
                action(
                                f.supplier(),
                                f.fee(),
                                "EDIT_EXPENSE_LINES",
                                fields,
                                UUID.randomUUID().toString())
                        .statusCode());
        assertEquals(
                404,
                action(
                                other.admin(),
                                f.fee(),
                                "EDIT_EXPENSE_LINES",
                                fields,
                                UUID.randomUUID().toString())
                        .statusCode());
    }

    @Test
    void zeroFeeAfterRemovingExpensesIsRejectedWithoutPartialWrite() throws Exception {
        Fixture f = fixture();
        var data = new LinkedHashMap<>(f.fee().data());
        data.put("formulaSnapshot", Map.of("base", 0, "hourRate", 0, "kmRate", 0));
        data.put("amount", 10);
        data.put("extra", 10);
        Item onlyExtra =
                s.save(f.admin().user(), f.fee(), "DRAFT", f.fee().owner(), data, "TEST_SETUP");
        assertEquals(
                400,
                action(
                                f.admin(),
                                onlyExtra,
                                "EDIT_EXPENSE_LINES",
                                Map.of("lines", List.of()),
                                UUID.randomUUID().toString())
                        .statusCode());
        amount("10", s.find(f.admin().user(), onlyExtra.id()).data().get("amount"));
        assertEquals(0, audits(onlyExtra));
    }

    @Test
    void rejectedFeeReturnsToDraftThenRequiresIndependentApprovalAgain() throws Exception {
        Fixture f = fixture();
        Item rejected =
                item(
                        action(
                                f.finance(),
                                f.fee(),
                                "REJECT",
                                Map.of(),
                                UUID.randomUUID().toString()),
                        200);
        var queue = send(f.admin(), "/workbench?queue=feeRevise&page=1", null, "unused");
        assertEquals(200, queue.statusCode());
        assertTrue(queue.body().contains(rejected.id()));
        Item draft =
                item(
                        action(
                                f.admin(),
                                rejected,
                                "REVISE_REJECTED",
                                Map.of(),
                                UUID.randomUUID().toString()),
                        200);
        assertEquals("DRAFT", draft.status());
        assertEquals(
                403,
                action(f.admin(), draft, "APPROVE", Map.of(), UUID.randomUUID().toString())
                        .statusCode());
        Item updated =
                item(
                        action(
                                f.admin(),
                                draft,
                                "EDIT_EXPENSE_LINES",
                                Map.of("lines", List.of(line("1", "15"))),
                                UUID.randomUUID().toString()),
                        200);
        Item approved =
                item(
                        action(
                                f.finance(),
                                updated,
                                "APPROVE",
                                Map.of(),
                                UUID.randomUUID().toString()),
                        200);
        assertEquals("APPROVED", approved.status());
        amount("185", approved.data().get("amount"));
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE target_id=? AND action='REJECT_fees'",
                        Integer.class,
                        approved.id()));
    }

    @Test
    void replacementFeePreventsRevivingRejectedOriginal() throws Exception {
        Fixture f = fixture();
        Item rejected =
                item(
                        action(
                                f.finance(),
                                f.fee(),
                                "REJECT",
                                Map.of(),
                                UUID.randomUUID().toString()),
                        200);
        Item replacement =
                (Item)
                        b.mutate(
                                f.admin().user(),
                                UUID.randomUUID().toString(),
                                "fees",
                                null,
                                "CREATE",
                                Map.of(
                                        "title",
                                        "替代费用",
                                        "orderId",
                                        rejected.data().get("orderId"),
                                        "formulaId",
                                        rejected.data().get("formulaId"),
                                        "extra",
                                        0,
                                        "payeeType",
                                        "SUPPLIER"));
        assertEquals(
                400,
                action(
                                f.admin(),
                                rejected,
                                "REVISE_REJECTED",
                                Map.of(),
                                UUID.randomUUID().toString())
                        .statusCode());
        var queue = send(f.admin(), "/workbench?queue=feeRevise&page=1", null, "unused");
        assertEquals(200, queue.statusCode());
        assertFalse(queue.body().contains(rejected.id()));
        assertEquals("DRAFT", s.find(f.admin().user(), replacement.id()).status());
        assertEquals("REJECTED", s.find(f.admin().user(), rejected.id()).status());
    }
}
