package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;
import cn.zhuatech.aftercare.domain.SpareBalance;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

/** 退返批次使用原备件单当前归属及既有库存事务，退返本身不入可用库。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@RestController
public class PartReturns {
    private static final String LEGACY="legacy";
    static final String MISMATCH="退返批次与备件累计数量不符，请先核对原申请";
    private final Store s;
    private final Business business;
    private final Accounts accounts;
    public PartReturns(Store s,Business business,Accounts accounts){
        this.s=s; this.business=business; this.accounts=accounts;
    }

    private record Totals(long count,long received,long accepted,long rejected) {}
    private static Totals totals(Store s,User u,Item part){
        return s.db.queryForObject("SELECT COUNT(*),COALESCE(SUM(received),0),COALESCE(SUM(accepted),0),COALESCE(SUM(rejected),0)"
                +" FROM ac_part_return_lot WHERE tenant=? AND part_id=?",
                (r,n)->new Totals(r.getLong(1),r.getLong(2),r.getLong(3),r.getLong(4)),u.tenant(),part.id());
    }

    static boolean matches(Store s,User u,Item part,SpareBalance balance){
        var t=totals(s,u,part);
        return matches(part,balance,t);
    }
    private static boolean matches(Item part,SpareBalance b,Totals t){
        if(!Boolean.TRUE.equals(part.data().get("returnLotsTracked"))) return t.count()==0;
        return t.received()==b.returned() && t.accepted()==b.restocked() && t.rejected()==b.writtenOff();
    }
    /** 一次读取该工单各申请的批次合计。无批次的旧单仍按原数量守恒规则办理。 */
    static Set<String> mismatched(Store s,User u,String orderId,List<Item> parts){
        if(parts.isEmpty()) return Set.of();
        Map<String,Totals> sums=new HashMap<>();
        s.db.query("SELECT l.part_id,COUNT(*),SUM(l.received),SUM(l.accepted),SUM(l.rejected) FROM ac_part_return_lot l"
                        +" JOIN ac_reference r ON r.tenant=l.tenant AND r.source_id=l.part_id AND r.field_name='orderId'"
                        +" WHERE l.tenant=? AND r.target_value=? GROUP BY l.part_id",
                (org.springframework.jdbc.core.RowCallbackHandler)r->sums.put(r.getString(1),new Totals(r.getLong(2),r.getLong(3),r.getLong(4),r.getLong(5))),u.tenant(),orderId);
        Set<String> ids=new HashSet<>();
        for(var p:parts){
            if(!sums.containsKey(p.id()) && !Boolean.TRUE.equals(p.data().get("returnLotsTracked"))) continue;
            try{
                if(!matches(p,Business.balance(p),sums.getOrDefault(p.id(),new Totals(0,0,0,0)))) ids.add(p.id());
            }catch(IllegalArgumentException|org.springframework.web.server.ResponseStatusException bad){ids.add(p.id());}
        }
        return ids;
    }
    private static void begin(Store s, User u, Item part, SpareBalance b, Map<String,Object> data){
        check(matches(s,u,part,b), MISMATCH);
        if(!Boolean.TRUE.equals(part.data().get("returnLotsTracked")) && b.returned()>0){
            s.db.update("INSERT INTO ac_part_return_lot(tenant,part_id,lot_id,received,accepted,rejected) VALUES (?,?,?,?,?,?)",
                    u.tenant(),part.id(),LEGACY,b.returned(),b.restocked(),b.writtenOff());
        }
        data.put("returnLotsTracked",true);
    }

    static void receive(Store s,User u,Item part,SpareBalance before,Map<String,Object> data,long quantity,String reason){
        begin(s,u,part,before,data);
        String id=UUID.randomUUID().toString();
        s.db.update("INSERT INTO ac_part_return_lot(tenant,part_id,lot_id,received,accepted,rejected,returned_at,returned_by,return_reason)"
                +" VALUES (?,?,?,?,0,0,?,?,?)",u.tenant(),part.id(),id,quantity,System.currentTimeMillis(),u.id(),reason);
        data.put("lastReturnLotId",id);
    }
    static void inspect(Store s,User u,Item part,SpareBalance before,Map<String,Object> data,String id,long accepted,long rejected){
        begin(s,u,part,before,data);
        if(id.isBlank()){
            var pending=s.db.queryForList("SELECT lot_id FROM ac_part_return_lot WHERE tenant=? AND part_id=? AND received>accepted+rejected LIMIT 2",
                    String.class,u.tenant(),part.id());
            check(pending.size()==1,"请指定本申请的一笔待检退返批次，不跨批次分摊质检结果");
            id=pending.getFirst();
        }
        check(id.length()<=36 && s.db.update("UPDATE ac_part_return_lot SET accepted=accepted+?,rejected=rejected+?"
                +" WHERE tenant=? AND part_id=? AND lot_id=? AND received-accepted-rejected>=?",
                accepted,rejected,u.tenant(),part.id(),id,accepted+rejected)==1,"退返批次不存在或本批待检数量不足");
        data.put("lastInspectionLotId",id);
    }
    public record Lot(String id,long received,long accepted,long rejected,long pending,Long returnedAt,String actor,String reason){}
    @GetMapping("/api/parts/{id}/return-lots")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> list(HttpServletRequest req,@PathVariable String id,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="false") boolean pendingOnly){
        var u=accounts.auth(req);
        business.read(u,"parts");
        var part=business.related(u,id,"parts");
        check(page>=1 && page<=100000,"页码无效");
        var b=OrderPartsClearance.checkedBalance(part);
        var t=totals(s,u,part);
        boolean matched=matches(part,b,t);
        if(!Boolean.TRUE.equals(part.data().get("returnLotsTracked")) && t.count()==0){
            var old=new Lot(LEGACY,b.returned(),b.restocked(),b.writtenOff(),b.pendingInspection(),null,"","");
            boolean exists=b.returned()>0 && (!pendingOnly||old.pending()>0);
            return Map.of("items",exists&&page==1?List.of(old):List.of(),"total",exists?1:0,"page",page,"pageSize",20,"matched",matched);
        }
        String where=" WHERE l.tenant=? AND l.part_id=?"+(pendingOnly?" AND l.received>l.accepted+l.rejected":"");
        long count=pendingOnly?s.db.queryForObject("SELECT COUNT(*) FROM ac_part_return_lot l"+where,Long.class,u.tenant(),id):t.count();
        var rows=s.db.query("SELECT l.*,COALESCE(a.name,l.returned_by,'') actor FROM ac_part_return_lot l LEFT JOIN ac_user a"
                        +" ON a.tenant=l.tenant AND a.id=l.returned_by"+where+" ORDER BY l.returned_at DESC,l.lot_id LIMIT 20 OFFSET ?",
                (r,n)->new Lot(r.getString("lot_id"),r.getLong("received"),r.getLong("accepted"),r.getLong("rejected"),
                        r.getLong("received")-r.getLong("accepted")-r.getLong("rejected"),r.getObject("returned_at",Long.class),
                        r.getString("actor"),Objects.toString(r.getString("return_reason"),"")),u.tenant(),id,(page-1)*20);
        return Map.of("items",rows,"total",count,"page",page,"pageSize",20,"matched",matched);
    }
}
