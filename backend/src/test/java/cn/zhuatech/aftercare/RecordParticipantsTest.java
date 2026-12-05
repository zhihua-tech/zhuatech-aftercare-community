package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.*;
import java.util.*;

/** 详情经办人仅返回已有关联姓名和状态，不泄露通讯录/账户资料。知华科技 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:participants;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Participants-Test-402!"
        })
class RecordParticipantsTest {
    @Autowired Store s;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    record Actor(User user, String token) {}

    Actor actor(String tenant, String role, String supplier, String status) {
        String id = UUID.randomUUID().toString(), token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO"
                    + " ac_user(id,tenant,username,name,password_hash,role,supplier,status,profile)"
                    + " VALUES(?,?,?,?,?,?,?,?,?)",
                id,
                tenant,
                id,
                "经办人-" + role,
                "private-hash-not-returned",
                role,
                supplier,
                status,
                "{\"phone\":\"private-phone\"}");
        s.db.update(
                "INSERT INTO ac_session VALUES(?,?,?)",
                hash(token),
                id,
                System.currentTimeMillis() + 600000);
        return new Actor(new User(id, tenant, id, "经办人-" + role, role, supplier), token);
    }

    Item order(Actor owner, Map<String, Object> data) {
        return s.insert(
                owner.user(),
                "orders",
                "经办人展示测试",
                "IN_PROGRESS",
                owner.user().id(),
                owner.user().supplier(),
                data);
    }

    HttpResponse<String> detail(Actor actor, Item item) throws Exception {
        var builder =
                HttpRequest.newBuilder(
                        URI.create(
                                "http://127.0.0.1:" + port + "/api/entities/orders/" + item.id()));
        if (actor != null) builder.header("Authorization", "Bearer " + actor.token());
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void ownerAndKnownActorNamesAreResolvedWithoutAccountSecrets() throws Exception {
        String tenant = UUID.randomUUID().toString();
        Actor engineer = actor(tenant, "ENGINEER", "SUP", "ACTIVE"),
                creator = actor(tenant, "ADMIN", "", "DISABLED");
        Item order =
                order(
                        engineer,
                        Map.of(
                                "createdBy",
                                creator.user().id(),
                                "submittedBy",
                                engineer.user().id()));
        var response = detail(engineer, order);
        assertEquals(200, response.statusCode(), response.body());
        Map<?, ?> people = (Map<?, ?>) s.map(response.body()).get("participants");
        assertEquals(Set.of(engineer.user().id(), creator.user().id()), people.keySet());
        assertEquals(
                Map.of("name", "经办人-ADMIN", "status", "DISABLED"), people.get(creator.user().id()));
        assertFalse(response.body().contains("private-phone"));
        assertFalse(response.body().contains("private-hash-not-returned"));
        for (Object row : people.values())
            assertEquals(Set.of("name", "status"), ((Map<?, ?>) row).keySet());
    }

    @Test
    void unlistedFieldsAndForeignTenantActorsAreNotResolved() throws Exception {
        String tenant = UUID.randomUUID().toString();
        Actor owner = actor(tenant, "ENGINEER", "SUP", "ACTIVE"),
                hidden = actor(tenant, "FINANCE", "", "ACTIVE"),
                foreign = actor(UUID.randomUUID().toString(), "ADMIN", "", "ACTIVE");
        Item order =
                order(
                        owner,
                        Map.of(
                                "createdBy",
                                foreign.user().id(),
                                "arbitraryActor",
                                hidden.user().id(),
                                "payeeReference",
                                hidden.user().id()));
        var response = detail(owner, order);
        assertEquals(200, response.statusCode());
        assertEquals(
                Set.of(owner.user().id()),
                ((Map<?, ?>) s.map(response.body()).get("participants")).keySet());
    }

    @Test
    void detailMustPassExistingRecordPermissionsBeforeResolvingNames() throws Exception {
        String tenant = UUID.randomUUID().toString();
        Actor owner = actor(tenant, "ENGINEER", "SUP", "ACTIVE");
        Item order = order(owner, Map.of());
        assertEquals(401, detail(null, order).statusCode());
        for (Actor outsider :
                List.of(
                        actor(tenant, "ENGINEER", "SUP", "ACTIVE"),
                        actor(tenant, "SUPPLIER", "OTHER", "ACTIVE"),
                        actor(UUID.randomUUID().toString(), "ADMIN", "", "ACTIVE")))
            assertEquals(404, detail(outsider, order).statusCode());
        assertEquals(200, detail(actor(tenant, "SUPPLIER", "SUP", "ACTIVE"), order).statusCode());
    }

    @Test
    void missingHistoricalAccountIsNotInventedAndEmptyReferencesDoNotScanUsers() {
        String tenant = UUID.randomUUID().toString();
        Actor admin = actor(tenant, "ADMIN", "", "ACTIVE");
        Item item =
                s.insert(
                        admin.user(),
                        "projects",
                        "无经办账号的历史记录",
                        "ACTIVE",
                        "",
                        "",
                        Map.of("createdBy", UUID.randomUUID().toString()));
        assertEquals(Map.of(), RecordParticipants.describe(s, admin.user(), item));
        Item empty = s.insert(admin.user(), "projects", "无经办字段", "ACTIVE", "", "", Map.of());
        assertEquals(Map.of(), RecordParticipants.describe(s, admin.user(), empty));
    }
}
