package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.http.*;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

/**
 * 服务商外部结费核对资料。仅交付已复核的原单明细，不对外发送，不生成付款或到账状态。
 * 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 */
@RestController
public class ChannelPacket {
    static final Set<String> ACTIONS=Set.of("PACK_PREPARE","PACK_APPROVE","PACK_RETURN","PACK_CANCEL");
    private final Store s;
    private final Accounts accounts;
    public ChannelPacket(Store s,Accounts accounts){this.s=s;this.accounts=accounts;}

    static boolean allowed(User u,Item bill,String action){
        if(!u.is("FINANCE","ADMIN") || !"CONFIRMED".equals(bill.status())) return false;
        String state=text(bill.data(),"channelPackState");
        boolean mine=u.id().equals(text(bill.data(),"channelPackMaker"));
        return switch(action){
            case "PACK_PREPARE" -> Set.of("","RETURNED","CANCELLED","INVALIDATED").contains(state);
            case "PACK_APPROVE","PACK_RETURN" -> state.equals("REVIEW") && !mine;
            case "PACK_CANCEL" -> state.equals("REVIEW") && mine;
            default -> false;
        };
    }

    static Item change(Store s,User u,Item bill,String action,Map<String,Object> body){
        allow(allowed(u,bill,action));
        var d=new LinkedHashMap<>(bill.data());
        String reason=required(body,"reason",1000);
        if(action.equals("PACK_PREPARE") || action.equals("PACK_APPROVE")){
            BillCorrection.requireUnsettled(s,u,bill);
            BillCorrection.validateFees(s,u,bill);
        }
        switch(action){
            case "PACK_PREPARE" -> {
                String packet=UUID.randomUUID().toString();
                d.put("channelPackId",packet);
                d.put("channelPackState","REVIEW");
                d.put("channelPackMaker",u.id());
                d.put("channelPackMadeAt",System.currentTimeMillis());
                d.put("channelPackDigest",hash(render(bill,packet)));
                d.remove("channelPackReviewer"); d.remove("channelPackReviewedAt");
            }
            case "PACK_APPROVE","PACK_RETURN" -> {
                if(action.equals("PACK_APPROVE")) verifyPacket(bill);
                d.put("channelPackState",action.equals("PACK_APPROVE")?"APPROVED":"RETURNED");
                d.put("channelPackReviewer",u.id()); d.put("channelPackReviewedAt",System.currentTimeMillis());
            }
            case "PACK_CANCEL" -> d.put("channelPackState","CANCELLED");
            default -> throw new IllegalArgumentException("资料包操作无效");
        }
        d.put("channelPackReason",reason); d.put("lastReason",reason);
        return s.save(u,bill,bill.status(),bill.owner(),d,action+"_bills");
    }

    static void invalidateOnCorrection(Map<String,Object> data) {
        if(Set.of("REVIEW","APPROVED").contains(text(data,"channelPackState"))) {
            data.put("channelPackState","INVALIDATED");
            data.put("channelPackReason","原账单发起更正，旧核对资料不再有效");
        }
    }

    static String verifyPacket(Item bill){
        String packet=required(bill.data(),"channelPackId",36);
        String body=render(bill,packet);
        check(hash(body).equals(text(bill.data(),"channelPackDigest")),"核对资料与编制时的内容不符，请核查原账单");
        return body;
    }

    private static String render(Item bill,String packet){
        StringBuilder b=new StringBuilder("\ufeff核对资料编号,账单编号,服务商编号,币种,行号,工单编号,原费用编号,工时,里程,非标费用,本行结费,单据用途\r\n");
        int index=0;
        for(Object value:(List<?>)bill.data().get("feeLines")){
            var line=(Map<?,?>)value;
            var fields=List.of(packet,bill.id(),bill.supplier(),"CNY",Integer.toString(++index),
                    line.get("orderId").toString(),line.get("feeId").toString(),
                    decimal(line,"hours"),decimal(line,"distance"),decimal(line,"extra"),decimal(line,"amount"),
                    "内部核对资料，非付款指令或渠道回执");
            b.append(String.join(",",fields.stream().map(Api::csv).toList())).append("\r\n");
        }
        return b.toString();
    }

    private static String decimal(Map<?,?> row,String key){
        return Business.amount(Map.of(key,Objects.toString(row.get(key),"")),key).setScale(2).toPlainString();
    }

    @GetMapping("/api/entities/bills/{id}/channel-packet/{packet}")
    @Transactional(isolation=Isolation.REPEATABLE_READ)
    public ResponseEntity<byte[]> download(HttpServletRequest request,@PathVariable String id,@PathVariable String packet){
        User user=accounts.auth(request); allow(user.is("ADMIN","FINANCE"));
        Item bill=s.find(user,id);
        check(bill.kind().equals("bills") && bill.status().equals("CONFIRMED")
                && text(bill.data(),"channelPackState").equals("APPROVED")
                && packet.matches("[a-f0-9-]{36}") && packet.equals(text(bill.data(),"channelPackId")),"资料包未核准、已失效或版本已替换");
        BillCorrection.requireNoExternalMarkers(bill.data());
        BillCorrection.validateFees(s,user,bill);
        String csv=verifyPacket(bill);
        s.audit(user,"DOWNLOAD_CHANNEL_PACKET",bill.id(),Map.of(),Map.of("packet",packet,"digest",hash(csv)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=channel-check-"+packet+".csv")
                .contentType(new MediaType("text","csv",StandardCharsets.UTF_8)).body(csv.getBytes(StandardCharsets.UTF_8));
    }
}
