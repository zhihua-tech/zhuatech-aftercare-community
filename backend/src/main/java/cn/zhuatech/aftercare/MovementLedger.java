package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;
import java.math.BigDecimal;
import java.util.*;

/** 仅读原单审计；按页批量核实来源，不能因一笔历史数量缺失而伪造流水或阻断整页。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
final class MovementLedger {
    private MovementLedger(){}
    private static final Set<String> STOCK_ACTIONS=Set.of("STOCK_APPROVE","STOCK_SHIP","STOCK_CANCEL_REMAINDER","STOCK_INSPECT");

    private record Snapshot(Map<String,Object> values,boolean full,boolean valid){}
    @SuppressWarnings("unchecked")
    private static Snapshot snapshot(Store s,Object raw) {
        try {
            var object=s.map(Objects.toString(raw,""));
            if(object==null) return new Snapshot(Map.of(),false,false);
            if(!object.containsKey("data")) return new Snapshot(Map.of(),false,true);
            if(object.get("data") instanceof Map<?,?> m) return new Snapshot((Map<String,Object>)m,true,true);
        } catch(tools.jackson.core.JacksonException ignored) { /* 不展示原始异常内容。 */ }
        return new Snapshot(Map.of(),false,false);
    }
    private static Long quantity(Map<String,Object> data,String field,boolean implicitZero) {
        if(!data.containsKey(field)) return implicitZero?0L:null;
        try {
            String value=Objects.toString(data.get(field),"");
            if(value.length()>24||!value.matches("[0-9]{1,9}(?:\\.0{1,10})?")) return null;
            long n=new BigDecimal(value).longValueExact();
            return n<=100000000?n:null;
        } catch(ArithmeticException|NumberFormatException ex){return null;}
    }
    private static Map<String,Item> visible(Store s,User u,String kind,Set<String> candidates) {
        if(candidates.isEmpty()) return Map.of();
        var args=new ArrayList<Object>(List.of(u.tenant(),kind));args.addAll(candidates);
        String marks=String.join(",",Collections.nCopies(candidates.size(),"?"));
        var items=s.db.query("SELECT * FROM ac_record WHERE tenant=? AND kind=? AND id IN ("+marks+")"+s.scope(u,kind,args),
                (r,n)->s.row(r),args.toArray());
        Map<String,Item> result=new HashMap<>();
        for(var item:items)result.put(item.id(),item);
        return result;
    }
    private record Source(String order,String part){}
    static List<Map<String,Object>> page(Store s,User u,Item target,int page){
        boolean stock=target.kind().equals("stock");
        var rows=s.db.queryForList("SELECT a.id,a.action,a.before_json,a.after_json,a.created_at,COALESCE(u.name,a.actor_id) actor_name"
                +" FROM ac_audit a LEFT JOIN ac_user u ON u.id=a.actor_id AND u.tenant=a.tenant WHERE a.tenant=? AND a.target_id=?"
                +" ORDER BY a.created_at DESC,a.id LIMIT 20 OFFSET ?",u.tenant(),target.id(),(page-1)*20);
        List<Map<String,Object>> result=new ArrayList<>();List<Source> links=new ArrayList<>();
        var orders=new HashSet<String>(); var parts=new HashSet<String>();
        for(var row:rows){
            var before=snapshot(s,row.get("before_json"));var after=snapshot(s,row.get("after_json"));
            var now=after.values();String action=row.get("action").toString();
            boolean created=action.equals("CREATE_"+target.kind()), fromStock=stock&&STOCK_ACTIONS.contains(action);
            var out=new LinkedHashMap<String,Object>();result.add(out);
            out.put("id",row.get("id"));out.put("action",action);out.put("actor",row.get("actor_name"));out.put("time",row.get("created_at"));
            var changes=new LinkedHashMap<String,Long>();var quantities=new LinkedHashMap<String,Object>();
            var uncertain=new ArrayList<String>();
            boolean missing=!before.valid() || !after.valid()
                    || (created || fromStock || action.endsWith("_"+target.kind())) && (!after.full() || !created && !before.full());
            if(after.full() && (created || before.full()) && !missing) {
                for(String key:stock?List.of("available","reserved"):List.of("requested","shipped","used","returned","restocked","writtenOff")){
                    boolean optional=!(key.equals("available")||key.equals("requested"));
                    Long previous=quantity(before.values(),key,created||optional),current=quantity(now,key,optional);
                    if(previous==null||current==null) uncertain.add(key);
                    else if(!previous.equals(current)){
                        changes.put(key,current-previous);
                        quantities.put(key,Map.of("before",previous,"after",current));
                    }
                }
            }
            out.put("changes",changes);out.put("quantities",quantities);out.put("uncertainFields",uncertain);out.put("snapshotIncomplete",missing);
            out.put("returnLotId",action.equals("RETURN_parts")?text(now,"lastReturnLotId"):
                    Set.of("INSPECT_parts","STOCK_INSPECT").contains(action)?text(now,"lastInspectionLotId"):"");
            out.put("tracking",action.equals("SHIP_parts")?text(now,"tracking"):"");
            out.put("reason",created?text(now,"reason"):!action.equals("HANDOVER_parts")&&(fromStock||action.endsWith("_"+target.kind()))?text(now,"lastReason"):"");
            String oid=fromStock?text(now,"lastOrderId"):!stock&&text(target.data(),"orderId").equals(text(now,"orderId"))?text(now,"orderId"):"";
            String pid=fromStock?text(now,"lastPartId"):"";
            links.add(new Source(oid,pid));
            if(!oid.isEmpty())orders.add(oid); if(!pid.isEmpty())parts.add(pid);
        }
        var visibleOrders=visible(s,u,"orders",orders);var visibleParts=visible(s,u,"parts",parts);
        for(int i=0;i<result.size();i++){
            var source=links.get(i);var row=result.get(i);
            var part=visibleParts.get(source.part());
            boolean matched=source.part().isEmpty() || part!=null && text(part.data(),"stockId").equals(target.id())
                    && text(part.data(),"orderId").equals(source.order());
            row.put("orderId",matched&&visibleOrders.containsKey(source.order())?source.order():"");
            row.put("partId",matched&&part!=null&&visibleOrders.containsKey(source.order())?part.id():"");
        }
        return result;
    }
}
