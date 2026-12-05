package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;
import static cn.zhuatech.aftercare.Business.integer;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;

/** 分批发货与物流更正仅改变物流文字，校验数据范围、回滚和历史。知华科技 https://www.zhuatech.cn/ */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:shipment_batches;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "app.admin-password=Shipment-Batch-Test-402!"
        })
class ShipmentBatchesTest {
    @Autowired Store s;
    @Autowired Business b;
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    record Identity(User user, String token) {}

    record Fixture(
            Identity admin,
            Identity warehouse,
            Identity engineer,
            Identity supplier,
            Item stock,
            Item part) {}

    Identity identity(String tenant, String role, String supplier) {
        String id = UUID.randomUUID().toString(), token = UUID.randomUUID().toString();
        s.db.update(
                "INSERT INTO"
                    + " ac_user(id,tenant,username,name,password_hash,role,supplier,status,profile)"
                    + " VALUES(?,?,?,?,?,?,?,?,?)",
                id,
                tenant,
                id,
                "发货批次验收",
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
        return new Identity(new User(id, tenant, id, "发货批次验收", role, supplier), token);
    }

    Item create(Identity user, String kind, Map<String, Object> data) {
        return (Item)
                b.mutate(user.user(), UUID.randomUUID().toString(), kind, null, "CREATE", data);
    }

    Fixture fixture() {
        String tenant = UUID.randomUUID().toString();
        var admin = identity(tenant, "ADMIN", "");
        var warehouse = identity(tenant, "WAREHOUSE", "");
        var engineer = identity(tenant, "ENGINEER", "SHIP-SUP");
        var supplier = identity(tenant, "SUPPLIER", "SHIP-SUP");
        Item order =
                s.insert(
                        admin.user(),
                        "orders",
                        "发货批次工单",
                        "IN_PROGRESS",
                        engineer.user().id(),
                        "SHIP-SUP",
                        Map.of());
        Item stock =
                create(
                        admin,
                        "stock",
                        Map.of(
                                "title",
                                "批次库存",
                                "sku",
                                UUID.randomUUID().toString(),
                                "warehouse",
                                "测试仓库",
                                "quantity",
                                30));
        Item part =
                create(
                        engineer,
                        "parts",
                        Map.of(
                                "title",
                                "批次备件",
                                "orderId",
                                order.id(),
                                "stockId",
                                stock.id(),
                                "quantity",
                                25,
                                "reason",
                                "批次测试"));
        part =
                (Item)
                        b.mutate(
                                admin.user(),
                                UUID.randomUUID().toString(),
                                "parts",
                                part.id(),
                                "APPROVE",
                                Map.of("version", part.version(), "reason", "批准备件"));
        return new Fixture(admin, warehouse, engineer, supplier, stock, part);
    }

    Item ship(Fixture f, int q, String tracking) {
        Item part = s.find(f.admin().user(), f.part().id());
        return (Item)
                b.mutate(
                        f.warehouse().user(),
                        UUID.randomUUID().toString(),
                        "parts",
                        part.id(),
                        "SHIP",
                        Map.of(
                                "version",
                                part.version(),
                                "reason",
                                "按实际数量发货",
                                "quantity",
                                q,
                                "carrier",
                                "测试物流",
                                "tracking",
                                tracking));
    }

    List<Item> batches(Fixture f) {
        return s.referencing(f.admin().user(), "shipments", "partId", f.part().id());
    }

    @Test
    void movementLinksIdentifyTheActualPartAndDoNotCrossStocksOrLoseThePageToBadHistory() throws Exception {
        var f=fixture();ship(f,2,"track-ledger");
        var u=f.warehouse.user();var stock=s.find(u,f.stock.id());
        var other=fixture();
        var original=stock.data();
        var drift=new LinkedHashMap<>(original);
        drift.put("lastPartId",other.part.id());
        drift.put("available","未知");
        s.audit(u,"STOCK_SHIP",stock.id(),Map.of("data",original),Map.of("data",drift));
        s.audit(u,"ATTACHMENT_UPLOAD",stock.id(),Map.of(),Map.of("name","附件"));
        String badId=UUID.randomUUID().toString();
        s.db.update("INSERT INTO ac_audit VALUES(?,?,?,?,?,?,?,?)",badId,u.id(),u.tenant(),"STOCK_INSPECT",
                stock.id(),"{}","{",System.currentTimeMillis());
        var http=request(f.warehouse,"/entities/stock/"+stock.id()+"/movements",null,null);
        assertEquals(200,http.statusCode());
        List<Map<String,Object>> items=(List<Map<String,Object>>)s.map(http.body()).get("items");
        assertTrue(items.stream().anyMatch(r->"STOCK_SHIP".equals(r.get("action")) && f.part.id().equals(r.get("partId"))
                && text(f.part.data(),"orderId").equals(r.get("orderId"))));
        var partial=items.stream().filter(r->((List<?>)r.get("uncertainFields")).contains("available")).findFirst().orElseThrow();
        assertFalse(((Map<?,?>)partial.get("changes")).containsKey("available"));
        assertEquals("",partial.get("orderId"));assertEquals("",partial.get("partId"));
        assertFalse(http.body().contains(other.part.id()));
        assertTrue(items.stream().anyMatch(r->badId.equals(r.get("id")) && Boolean.TRUE.equals(r.get("snapshotIncomplete"))));
        var upload=items.stream().filter(r->"ATTACHMENT_UPLOAD".equals(r.get("action"))).findFirst().orElseThrow();
        assertEquals("",upload.get("partId"));assertEquals(Map.of(),upload.get("changes"));assertEquals("",upload.get("reason"));
    }

    HttpResponse<String> request(Identity actor, String path, Object body, String key)
            throws Exception {
        var r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path));
        if (actor != null) r.header("Authorization", "Bearer " + actor.token());
        if (body != null)
            r.header("Content-Type", "application/json")
                    .header("Idempotency-Key", key)
                    .POST(HttpRequest.BodyPublishers.ofString(s.json(body)));
        return http.send(r.build(), HttpResponse.BodyHandlers.ofString());
    }

    String base(Fixture f) {
        return "/parts/" + f.part().id() + "/shipments";
    }

    Item changePart(Identity actor,Item part,String action,Map<String,Object> patch){
        var input=new HashMap<>(patch);
        input.put("version",part.version());input.put("reason","验收 "+action);
        return (Item)b.mutate(actor.user(),UUID.randomUUID().toString(),"parts",part.id(),action,input);
    }
    @Test
    void returnsAreInspectedByBatchAndNeverAcrossClaims() throws Exception {
        var f=fixture();
        var sent=ship(f,5,"lot-return");
        var first=changePart(f.engineer(),sent,"RETURN",Map.of("quantity",2));
        var second=changePart(f.engineer(),first,"RETURN",Map.of("quantity",3));
        var url="/parts/"+sent.id()+"/return-lots?pendingOnly=true";
        String one=text(first.data(),"lastReturnLotId"),two=text(second.data(),"lastReturnLotId");
        assertNotEquals(one,two);
        assertEquals(2,s.map(request(f.engineer(),url,null,null).body()).get("total"));
        assertEquals(401,request(null,url,null,null).statusCode());
        assertEquals(404,request(identity(f.admin().user().tenant(),"SUPPLIER","other"),url,null,null).statusCode());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->changePart(f.warehouse(),second,"INSPECT",Map.of("accepted",1,"rejected",0)));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->changePart(f.warehouse(),second,"INSPECT",Map.of("returnLotId",one,"accepted",2,"rejected",1)));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->changePart(f.engineer(),second,"INSPECT",Map.of("returnLotId",one,"accepted",1,"rejected",0)));
        assertEquals(25,integer(s.find(f.admin().user(),f.stock().id()).data(),"available",0,100));
        var inspected=changePart(f.warehouse(),second,"INSPECT",Map.of("returnLotId",two,"accepted",1,"rejected",2));
        assertEquals(two,text(inspected.data(),"lastInspectionLotId"));
        assertEquals(1,s.map(request(f.warehouse(),url,null,null).body()).get("total"));
        var done=changePart(f.warehouse(),inspected,"INSPECT",Map.of("accepted",2,"rejected",0));
        assertEquals(one,text(done.data(),"lastInspectionLotId"));
        assertEquals(28,integer(s.find(f.admin().user(),f.stock().id()).data(),"available",0,100));
        assertEquals(0,s.map(request(f.warehouse(),url,null,null).body()).get("total"));
        assertEquals(2,integer(done.data(),"writtenOff",0,100));
    }
    @Test
    void legacyReturnsKeepUnknownProvenanceAndDriftFailsClosed() throws Exception {
        var f=fixture();var sent=ship(f,4,"legacy");
        var old=new HashMap<>(sent.data());old.put("returned",2);old.put("restocked",1);
        var historical=s.save(f.admin().user(),sent,"SHIPPED",sent.owner(),old,"TEST_LEGACY");
        String url="/parts/"+sent.id()+"/return-lots";
        var before=s.map(request(f.engineer(),url,null,null).body());
        assertEquals(1,before.get("total"));assertTrue(before.get("items").toString().contains("returnedAt=null"));
        var updated=changePart(f.engineer(),historical,"RETURN",Map.of("quantity",1));
        var accepted=changePart(f.warehouse(),updated,"INSPECT",Map.of("returnLotId","legacy","accepted",1,"rejected",0));
        s.db.update("UPDATE ac_part_return_lot SET accepted=0 WHERE tenant=? AND part_id=? AND lot_id='legacy'",
                f.admin().user().tenant(),sent.id());
        assertEquals(false,s.map(request(f.engineer(),url,null,null).body()).get("matched"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->changePart(f.warehouse(),accepted,"INSPECT",
                Map.of("accepted",0,"rejected",1,"returnLotId",text(updated.data(),"lastReturnLotId"))));
        var orderId=text(sent.data(),"orderId");
        assertTrue(PartReturns.mismatched(s,f.admin().user(),orderId,List.of(accepted)).contains(sent.id()));
    }

    @Test
    void receiptFromAnotherPartCannotBeInspectedAndFailedRestockRollsBackLot() {
        var f=fixture();var other=fixture();
        var a=changePart(f.engineer(),ship(f,2,"return-a"),"RETURN",Map.of("quantity",2));
        var bLot=changePart(other.engineer(),ship(other,2,"return-b"),"RETURN",Map.of("quantity",2));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->changePart(f.warehouse(),a,"INSPECT",
                Map.of("accepted",1,"rejected",0,"returnLotId",text(bLot.data(),"lastReturnLotId"))));
        var stock=s.find(f.admin().user(),f.stock().id());var inventory=new LinkedHashMap<>(stock.data());
        inventory.put("available",100000000);
        s.save(f.admin().user(),stock,stock.status(),stock.owner(),inventory,"TEST_LIMIT");
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->changePart(f.warehouse(),a,"INSPECT",
                Map.of("accepted",1,"rejected",1,"returnLotId",text(a.data(),"lastReturnLotId"))));
        assertEquals(0,s.db.queryForObject("SELECT accepted+rejected FROM ac_part_return_lot WHERE tenant=? AND part_id=?",
                Integer.class,f.admin().user().tenant(),a.id()));
        assertEquals(a.version(),s.find(f.admin().user(),a.id()).version());
    }

    Map<String, Object> correction(Item batch, String tracking) {
        return Map.of(
                "version",
                batch.version(),
                "reason",
                "原运单号录入错误，核实后更正",
                "carrier",
                "更正后物流",
                "tracking",
                tracking);
    }

    void status(int code, HttpResponse<String> r) {
        assertEquals(code, r.statusCode(), r.body());
    }

    @Test
    void reservationDetailTracksUnshippedOnlyAndLinksToActualOrder() throws Exception {
        var f=fixture();
        String path="/stock/"+f.stock().id()+"/reservations";
        var part=ship(f,5,"RES-5");
        var http=request(f.warehouse(),path,null,"");status(200,http);
        var data=s.map(http.body());assertEquals(20,((Number)data.get("expected")).intValue());
        assertEquals("",data.get("problem"));
        var line=(Map<?,?>)((List<?>)data.get("items")).getFirst();
        assertEquals(part.id(),line.get("id"));
        assertEquals(part.data().get("orderId"),line.get("orderId"));
        assertEquals(20,((Number)line.get("remaining")).intValue());
        b.mutate(f.warehouse().user(),UUID.randomUUID().toString(),"parts",part.id(),"CANCEL_REMAINDER",Map.of("version",part.version(),"reason","不再发剩余数量"));
        data=s.map(request(f.warehouse(),path,null,"").body());
        assertEquals(0,((Number)data.get("total")).intValue());
        assertEquals("",data.get("problem")); // 工程师仍持有5件，不属于仓库预占
        assertEquals(5,Business.balance(s.find(f.admin().user(),part.id())).held());
    }

    @Test
    void mismatchedReservationsBlockShipmentAndReleaseButNotPhysicalReturns() throws Exception {
        var f=fixture();
        Item part=ship(f,5,"BEFORE-DRIFT");
        User admin=f.admin().user(), warehouse=f.warehouse().user();
        Item stock=s.find(admin,f.stock().id());
        var data=new LinkedHashMap<>(stock.data());data.put("reserved",19);
        Item drift=s.save(admin,stock,"ACTIVE","",data,"TEST_DRIFT");
        String before=String.valueOf(batches(f).size());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->ship(f,1,"NOT-SENT"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->b.mutate(warehouse,UUID.randomUUID().toString(),"parts",part.id(),
                "CANCEL_REMAINDER",Map.of("version",part.version(),"reason","取消余量")));
        assertEquals(drift.version(),s.find(admin,stock.id()).version());
        assertEquals(before,String.valueOf(batches(f).size()));
        Item other=create(f.engineer(),"parts",Map.of("title","另一份申请","orderId",part.data().get("orderId"),"stockId",stock.id(),"quantity",1,"reason","测试"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->b.mutate(warehouse,UUID.randomUUID().toString(),"parts",other.id(),
                "APPROVE",Map.of("version",other.version(),"reason","审核")));
        Item returned=(Item)b.mutate(f.engineer().user(),UUID.randomUUID().toString(),"parts",part.id(),"RETURN",
                Map.of("version",part.version(),"quantity",1,"reason","退回一件"));
        assertEquals(1,Business.balance(returned).pendingInspection());
        var result=s.map(request(f.warehouse(),"/stock/"+stock.id()+"/reservations",null,"").body());
        assertTrue(result.get("problem").toString().contains("申请未发合计 20 件"));
    }

    @Test
    void reservationsArePagedAcrossOrdersAndRestrictedToWarehouseTenant() throws Exception {
        var f=fixture();
        for(int i=0;i<20;i++) s.insert(f.admin().user(),"parts","另一笔申请"+i,"APPROVED",f.engineer().user().id(),"SHIP-SUP",
                Map.of("orderId",f.part().data().get("orderId"),"stockId",f.stock().id(),"requested",1));
        String path="/stock/"+f.stock().id()+"/reservations";
        var page=s.map(request(f.admin(),path+"?page=2",null,"").body());
        assertEquals(21,((Number)page.get("total")).intValue());
        assertEquals(1,((List<?>)page.get("items")).size());
        status(400,request(f.admin(),path+"?page=0",null,""));
        status(401,request(null,path,null,""));status(403,request(f.engineer(),path,null,""));
        status(403,request(f.supplier(),path,null,""));
        status(404,request(identity(UUID.randomUUID().toString(),"WAREHOUSE",""),path,null,""));
    }

    @Test
    void partialShipmentsCorrectionHistoryAndStockRemainConnected() throws Exception {
        var f = fixture();
        ship(f, 2, "TRACK-01");
        ship(f, 3, "TRACK-02");
        var list = batches(f);
        assertEquals(2, list.size());
        assertEquals(
                5,
                list.stream()
                        .mapToLong(x -> ((Number) x.data().get("quantity")).longValue())
                        .sum());
        Item stockBefore = s.find(f.admin().user(), f.stock().id()),
                partBefore = s.find(f.admin().user(), f.part().id());
        Item batch = list.getFirst();
        String key = UUID.randomUUID().toString();
        status(
                200,
                request(
                        f.warehouse(),
                        base(f) + "/" + batch.id() + "/correct",
                        correction(batch, "TRACK-CORRECT"),
                        key));
        status(
                200,
                request(
                        f.warehouse(),
                        base(f) + "/" + batch.id() + "/correct",
                        correction(batch, "TRACK-CORRECT"),
                        key));
        assertEquals(stockBefore, s.find(f.admin().user(), f.stock().id()));
        assertEquals(partBefore, s.find(f.admin().user(), f.part().id()));
        var current = s.find(f.admin().user(), batch.id());
        assertEquals(batch.data().get("quantity"), current.data().get("quantity"));
        assertEquals(batch.data().get("shippedAt"), current.data().get("shippedAt"));
        var history =
                request(f.engineer(), base(f) + "/" + batch.id() + "/history", null, "unused");
        status(200, history);
        assertEquals(2, ((Number) s.map(history.body()).get("total")).intValue());
        assertTrue(history.body().contains("TRACK-CORRECT"));
        assertTrue(history.body().contains(batch.data().get("tracking").toString()));
        status(200, request(f.supplier(), base(f), null, "unused"));
    }

    @Test
    void orderShipmentsFollowVisiblePartAndShowCorrectedTrackingAcrossPages() throws Exception {
        var f=fixture();
        String order=text(f.part().data(),"orderId"), path="/orders/"+order+"/shipments";
        status(401,request(null,path,null,""));
        status(403,request(identity(f.admin().user().tenant(),"FINANCE",""),path,null,""));
        status(404,request(identity(f.admin().user().tenant(),"ENGINEER","SHIP-SUP"),path,null,""));
        status(404,request(identity(f.admin().user().tenant(),"SUPPLIER","OTHER"),path,null,""));
        status(404,request(fixture().admin(),path,null,""));
        for(int i=0;i<20;i++)ship(f,1,"LEG-"+i);
        var other=create(f.engineer(),"parts",Map.of("title","第二张申请","orderId",order,
                "stockId",f.stock().id(),"quantity",2,"reason","同一工单分次申领"));
        var second=new Fixture(f.admin(),f.warehouse(),f.engineer(),f.supplier(),f.stock(),other);
        b.mutate(f.admin().user(),UUID.randomUUID().toString(),"parts",other.id(),"APPROVE",
                Map.of("version",other.version(),"reason","审核"));
        ship(second,2,"ORIGINAL-TRACK");
        var last=batches(second).getFirst();
        status(200,request(f.warehouse(),base(second)+"/"+last.id()+"/correct",
                correction(last,"UPDATED-TRACK"),UUID.randomUUID().toString()));
        var first=request(f.engineer(),path,null,"");
        status(200,first);
        assertEquals(21,((Number)s.map(first.body()).get("total")).intValue());
        assertEquals(20,((List<?>)s.map(first.body()).get("items")).size());
        assertTrue(first.body().contains(other.id()) && first.body().contains("UPDATED-TRACK"));
        assertFalse(first.body().contains("ORIGINAL-TRACK") || first.body().contains("shippedBy"));
        var page2=request(f.supplier(),path+"?page=2",null,"");
        assertEquals(1,((List<?>)s.map(page2.body()).get("items")).size());
        assertTrue(page2.body().contains(f.part().id()));
        // 历史异常归属：即使可看父工单，也不能看归属其他工程师的备件批次。
        s.save(f.admin().user(),s.find(f.admin().user(),other.id()),"SHIPPED","other-engineer",
                s.find(f.admin().user(),other.id()).data(),"TEST_OWNER_CHANGE");
        var filtered=request(f.engineer(),path,null,"");
        assertFalse(filtered.body().contains("UPDATED-TRACK"));
        assertEquals(20,((Number)s.map(filtered.body()).get("total")).intValue());
        status(400,request(f.admin(),path+"?page=0",null,""));
    }

    @Test
    void quantityFailureRollsBackInsertedBatchAndAudit() {
        var f = fixture();
        // 仅本测试库注入账实不一致，验证SHIP末尾库存校验会回滚先建立的发货批次。
        Item stock = s.find(f.admin().user(), f.stock().id());
        var data = new LinkedHashMap<>(stock.data());
        data.put("available", 0);
        s.save(
                f.admin().user(),
                stock,
                stock.status(),
                stock.owner(),
                data,
                "TEST_CORRUPT_BALANCE");
        assertThrows(RuntimeException.class, () -> ship(f, 1, "MUST-ROLLBACK"));
        assertEquals(0, batches(f).size());
        assertEquals(
                0,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE tenant=? AND"
                            + " action='CREATE_shipments'",
                        Long.class,
                        f.admin().user().tenant()));
        assertEquals(f.part().version(), s.find(f.admin().user(), f.part().id()).version());
    }

    @Test
    void parentScopeCannotBeBypassedByKnowingBatchId() throws Exception {
        var f = fixture();
        ship(f, 1, "SCOPE-01");
        var batch = batches(f).getFirst();
        var other = fixture();
        for (Identity actor :
                List.of(
                        identity(f.admin().user().tenant(), "ENGINEER", "SHIP-SUP"),
                        identity(f.admin().user().tenant(), "SUPPLIER", "OTHER"),
                        other.admin())) {
            status(404, request(actor, base(f), null, "unused"));
            status(404, request(actor, base(f) + "/" + batch.id() + "/history", null, "unused"));
        }
        status(
                404,
                request(f.admin(), base(f) + "/" + other.part().id() + "/history", null, "unused"));
        status(401, request(null, base(f), null, "unused"));
        status(
                403,
                request(
                        identity(f.admin().user().tenant(), "FINANCE", ""),
                        base(f),
                        null,
                        "unused"));
        for (Identity actor :
                List.of(
                        f.engineer(),
                        f.supplier(),
                        identity(f.admin().user().tenant(), "DISPATCHER", ""),
                        identity(f.admin().user().tenant(), "REVIEWER", "")))
            status(
                    403,
                    request(
                            actor,
                            base(f) + "/" + batch.id() + "/correct",
                            correction(batch, "FORBIDDEN"),
                            UUID.randomUUID().toString()));
    }

    @Test
    void historyAndListPaginateWithoutLosingPartialShipments() throws Exception {
        var f = fixture();
        for (int i = 0; i < 21; i++) ship(f, 1, "PAGE-" + i);
        var first = request(f.engineer(), base(f) + "?page=1", null, "unused");
        var second = request(f.engineer(), base(f) + "?page=2", null, "unused");
        status(200, first);
        status(200, second);
        assertEquals(21, ((Number) s.map(first.body()).get("total")).intValue());
        assertEquals(20, ((List<?>) s.map(first.body()).get("items")).size());
        assertEquals(1, ((List<?>) s.map(second.body()).get("items")).size());
        status(400, request(f.engineer(), base(f) + "?page=0", null, "unused"));
        Item batch = batches(f).getFirst();
        for (int i = 0; i < 21; i++) {
            status(
                    200,
                    request(
                            f.warehouse(),
                            base(f) + "/" + batch.id() + "/correct",
                            correction(batch, "HISTORY-" + i),
                            UUID.randomUUID().toString()));
            batch = s.find(f.admin().user(), batch.id());
        }
        var page2 =
                request(
                        f.engineer(),
                        base(f) + "/" + batch.id() + "/history?page=2",
                        null,
                        "unused");
        status(200, page2);
        assertEquals(2, ((List<?>) s.map(page2.body()).get("items")).size());
    }

    @Test
    void ownershipTransferUsesCurrentPartOwnerNotOriginalBatchOwner() throws Exception {
        var f = fixture();
        ship(f, 2, "OWNER-01");
        var batch = batches(f).getFirst();
        var next = identity(f.admin().user().tenant(), "ENGINEER", "SHIP-SUP");
        Item part = s.find(f.admin().user(), f.part().id());
        s.save(
                f.admin().user(),
                part,
                part.status(),
                next.user().id(),
                part.data(),
                "TEST_HANDOVER");
        status(404, request(f.engineer(), base(f), null, "unused"));
        status(200, request(next, base(f), null, "unused"));
        status(200, request(next, base(f) + "/" + batch.id() + "/history", null, "unused"));
    }

    @Test
    void strictFieldsAndVersionPreventQuantityOrAssociationChanges() throws Exception {
        var f = fixture();
        ship(f, 1, "STRICT-01");
        var batch = batches(f).getFirst();
        for (String field : List.of("quantity", "partId", "orderId", "supplier", "shippedAt")) {
            var wrong = new LinkedHashMap<>(correction(batch, "NEW"));
            wrong.put(field, "1");
            status(
                    400,
                    request(
                            f.admin(),
                            base(f) + "/" + batch.id() + "/correct",
                            wrong,
                            UUID.randomUUID().toString()));
        }
        var old = new LinkedHashMap<>(correction(batch, "NEW"));
        old.put("version", 99);
        status(
                409,
                request(
                        f.admin(),
                        base(f) + "/" + batch.id() + "/correct",
                        old,
                        UUID.randomUUID().toString()));
        var missing = new LinkedHashMap<>(correction(batch, "NEW"));
        missing.put("reason", "");
        status(
                400,
                request(
                        f.admin(),
                        base(f) + "/" + batch.id() + "/correct",
                        missing,
                        UUID.randomUUID().toString()));
        assertEquals(batch, s.find(f.admin().user(), batch.id()));
    }

    @Test
    void concurrentCorrectionsAndOldClientShippingRemainSafe() throws Exception {
        var f = fixture();
        b.mutate(
                f.warehouse().user(),
                UUID.randomUUID().toString(),
                "parts",
                f.part().id(),
                "SHIP",
                Map.of(
                        "version",
                        f.part().version(),
                        "reason",
                        "旧客户端兼容",
                        "quantity",
                        1,
                        "tracking",
                        "LEGACY-CLIENT"));
        var batch = batches(f).getFirst();
        assertEquals("", batch.data().get("carrier"));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var a =
                    pool.submit(
                            () -> {
                                start.await();
                                return request(
                                        f.admin(),
                                        base(f) + "/" + batch.id() + "/correct",
                                        correction(batch, "CONCURRENT-A"),
                                        UUID.randomUUID().toString());
                            });
            var b =
                    pool.submit(
                            () -> {
                                start.await();
                                return request(
                                        f.warehouse(),
                                        base(f) + "/" + batch.id() + "/correct",
                                        correction(batch, "CONCURRENT-B"),
                                        UUID.randomUUID().toString());
                            });
            start.countDown();
            var codes =
                    new ArrayList<>(
                            List.of(
                                    a.get(20, TimeUnit.SECONDS).statusCode(),
                                    b.get(20, TimeUnit.SECONDS).statusCode()));
            Collections.sort(codes);
            assertEquals(List.of(200, 409), codes);
        }
        assertEquals(
                1,
                s.db.queryForObject(
                        "SELECT COUNT(*) FROM ac_audit WHERE target_id=? AND"
                            + " action='SHIPMENT_CORRECT'",
                        Long.class,
                        batch.id()));
    }
}
