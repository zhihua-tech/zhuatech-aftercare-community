package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;
import java.util.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** 库存预占只来自已审核的未发余量，不含已交工程师的实物。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@RestController
public class StockReservations {
    private final Store store;
    private final Accounts accounts;
    private final Business business;
    public StockReservations(Store store, Accounts accounts, Business business) {
        this.store=store; this.accounts=accounts; this.business=business;
    }

    record Line(String id,String title,String orderId,String orderTitle,Long remaining) {}
    record Balance(Long onHand,Long reserved,Long allocatable) {}
    /** 列表与原物料详情共用账面数量；缺失的历史预占字段代表未记录预占，显式坏值不能当零。 */
    static Balance balance(Item stock) {
        Long hand=quantity(stock,"available"), held=quantity(stock,"reserved");
        Long free=null;
        if(hand!=null && held!=null && held<=hand)
            free=stock.status().equals("ACTIVE")?hand-held:0L;
        return new Balance(hand,held,free);
    }
    record Review(Long reserved,Long onHand,long expected,int anomalies,long total,List<Line> items) {
        String problem() {
            if (reserved==null || onHand==null || reserved>onHand) return "在库或预占数量异常，请核对库存流水";
            if (anomalies>0) return "存在数量异常的备件申请，请核对原始单据";
            return reserved==expected ? "" : "库存预占 "+reserved+" 件，申请未发合计 "+expected+" 件，请核对原申请和库存流水";
        }
        void requireMatched() { check(problem().isEmpty(),problem()); }
    }
    static Long quantity(Item stock,String key) {
        try {
            if(key.equals("reserved") && !stock.data().containsKey(key)) return 0L;
            return Business.integer(stock.data(),key,0,100000000);
        } catch(IllegalArgumentException | ResponseStatusException invalid) { return null; }
    }
    /** 只扫描此物料的在途申请。写入时由调用者持业务锁；page=0仅核对，不收集明细。 */
    static Review review(Store s,User user,Item stock,int page) {
        long[] totals={0,0}; int[] invalid={0};
        var lines=new ArrayList<Line>();
        s.db.query("SELECT p.*,o.id oid,o.title ot FROM ac_reference link JOIN ac_record p ON"
            +" p.tenant=link.tenant AND p.id=link.source_id LEFT JOIN ac_reference parent ON"
            +" parent.tenant=p.tenant AND parent.source_id=p.id AND parent.field_name='orderId'"
            +" LEFT JOIN ac_record o ON o.tenant=p.tenant AND o.id=parent.target_value AND o.kind='orders'"
            +" WHERE link.tenant=? AND link.field_name='stockId' AND link.target_value=? AND p.kind='parts'"
            +" AND p.status IN ('APPROVED','SHIPPED') ORDER BY p.created_at,p.id",(RowCallbackHandler) row->{
                Item part=s.row(row);
                Long remaining=null;
                try {
                    var b=OrderPartsClearance.checkedBalance(part);
                    remaining=b.requested()-b.shipped();
                    if(remaining==0)return;
                    totals[0]+=remaining;
                } catch(IllegalArgumentException | ResponseStatusException invalidQuantity) { invalid[0]++; }
                long index=totals[1]++;
                if(page>0 && index>=(page-1L)*20 && index<page*20L)
                    lines.add(new Line(part.id(),part.title(),row.getString("oid"),row.getString("ot"),remaining));
            },user.tenant(),stock.id());
        return new Review(quantity(stock,"reserved"),quantity(stock,"available"),totals[0],invalid[0],totals[1],lines);
    }
    @GetMapping("/api/stock/{id}/reservations")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> details(HttpServletRequest req,@PathVariable String id,
            @RequestParam(defaultValue="1") int page) {
        User u=accounts.auth(req);
        allow(u.is("ADMIN","WAREHOUSE"));
        check(page>=1 && page<=100000,"页码无效");
        var r=review(store,u,business.related(u,id,"stock"),page);
        return Map.of("items",r.items(),"total",r.total(),"page",page,"pageSize",20,"expected",r.expected(),
                "anomalies",r.anomalies(),"problem",r.problem());
    }
}
