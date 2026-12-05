package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** 已核准账单渠道回执登记。人工核对收件/退回，不记付款。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
@RestController
@RequestMapping("/api/entities/bills/{billId}/channel-receipts")
public class ChannelReceipts {
    static final String KIND="channelReceipts";
    final Store s;
    final Accounts accounts;
    public ChannelReceipts(Store s,Accounts accounts){this.s=s;this.accounts=accounts;}
    Item bill(User u,String id){
        allow(u.is("ADMIN","FINANCE"));
        Item b=s.find(u,id);check("bills".equals(b.kind()),"请选择服务商账单");
        return b;
    }
    private Item receipt(User u,Item bill,String id){
        Item row=s.find(u,id);
        check(KIND.equals(row.kind()) && bill.id().equals(text(row.data(),"receiptBillId")) && bill.supplier().equals(row.supplier()),
                "该回执不属于本账单");
        return row;
    }
    @GetMapping
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object list(HttpServletRequest req,@PathVariable String billId,@RequestParam(defaultValue="1") int page){
        var u=accounts.auth(req);var b=bill(u,billId);
        check(page>0 && page<=100000,"页码无效");
        var rows=s.db.query("SELECT r.* FROM ac_record r JOIN ac_reference f ON f.source_id=r.id AND f.tenant=r.tenant"
                +" WHERE r.tenant=? AND r.kind=? AND r.supplier=? AND f.field_name='receiptBillId' AND f.target_value=?"
                +" ORDER BY r.created_at DESC,r.id LIMIT 20 OFFSET ?",(r,n)->s.row(r),u.tenant(),KIND,b.supplier(),b.id(),(page-1)*20);
        boolean canSubmit=b.status().equals("CONFIRMED") && "APPROVED".equals(text(b.data(),"channelPackState")) && ledgerAllowsEntry(u,b);
        return Map.of("items",rows,"total",s.referenceCount(u,KIND,"receiptBillId",b.id(),""),"page",page,"pageSize",20,"canSubmit",canSubmit);
    }
    /** 主表标记和回执台账必须同时允许补录，历史关联丢失时不允许视为未对外发送。 */
    private boolean ledgerAllowsEntry(User u,Item b){
        String state=text(b.data(),"channelReceiptState"),last=text(b.data(),"channelConfirmedReceiptId");
        if(!Set.of("","VERIFIED","REJECTED").contains(state))return false;
        String sql="SELECT COUNT(*) FROM ac_reference f JOIN ac_record r ON r.id=f.source_id AND r.tenant=f.tenant"
                +" WHERE f.tenant=? AND f.field_name='receiptBillId' AND f.target_value=? AND r.kind=? AND ";
        if(s.db.queryForObject(sql+"(r.status NOT IN ('VERIFIED','REJECTED') OR r.supplier<>?)",Long.class,u.tenant(),b.id(),KIND,b.supplier())!=0)return false;
        if(last.isEmpty())return !state.equals("VERIFIED") && s.referenceCount(u,KIND,"receiptBillId",b.id(),"REJECTED")==0;
        if(!"RETURNED".equals(text(b.data(),"channelConfirmedOutcome")))return false;
        // 不能只看表头所指的退回单：同一渠道已核实收件后，恢复旧表头也不得再次发起。
        return Boolean.TRUE.equals(s.db.query("SELECT r.id,r.body FROM ac_reference f JOIN ac_record r ON r.id=f.source_id AND r.tenant=f.tenant"
                +" WHERE f.tenant=? AND f.field_name='receiptBillId' AND f.target_value=? AND r.kind=? AND r.status='VERIFIED'",
                (org.springframework.jdbc.core.ResultSetExtractor<Boolean>)rs->{
                    boolean found=false;
                    while(rs.next()){
                        var d=s.map(rs.getString("body"));
                        if(!b.id().equals(text(d,"receiptBillId")) || !"RETURNED".equals(text(d,"outcome"))
                                || !text(b.data(),"channelPackId").equals(text(d,"packetId"))
                                || !text(b.data(),"channelPackDigest").equals(text(d,"packetDigest")))return false;
                        if(rs.getString("id").equals(last))found=true;
                    }return found;
                },u.tenant(),b.id(),KIND));
    }
    @PostMapping(consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public Object submit(HttpServletRequest req,@PathVariable String billId,@RequestHeader("Idempotency-Key") String key,
            @RequestParam long version,@RequestParam String packetId,@RequestParam String channel,@RequestParam String reference,
            @RequestParam String outcome,@RequestParam String receiptDate,@RequestParam String reason,
            @RequestParam MultipartFile file) throws IOException {
        bill(accounts.auth(req),billId);
        var document=VerifiedFile.read(file);
        var fields=Map.<String,Object>of("packetId",packetId,"channel",channel,"reference",reference,"outcome",outcome,
                "receiptDate",receiptDate,"reason",reason);
        return accounts.write(req,u->register(u,billId,key,version,fields,document));
    }
    Item register(User u,String billId,String key,long version,Map<String,Object> fields,VerifiedFile file){
        Item b=bill(u,billId);
        ServiceChecklist.validateKey(key);
        String digest=hash(s.json(List.of("channel-receipt:v1",billId,version,new TreeMap<>(fields),file.name(),file.mime(),hashBytes(file.bytes()))));
        var prior=s.db.queryForList("SELECT request_hash,response_json FROM ac_receipt WHERE actor_id=? AND request_key=?",u.id(),key);
        if(!prior.isEmpty()){
            check(digest.equals(prior.getFirst().get("request_hash")),"提交标识已用于另一份回执");
            var saved=s.map(prior.getFirst().get("response_json").toString());
            return receipt(u,b,text(saved,"id"));
        }
        checkVersion(b,version);
        check("CONFIRMED".equals(b.status()) && "APPROVED".equals(text(b.data(),"channelPackState")),"仅能登记已确认账单的已核准资料回执");
        String packet=required(fields,"packetId",36);
        check(packet.equals(text(b.data(),"channelPackId")),"原资料版本已变化，请重新核对");
        BillCorrection.requireNoExternalMarkers(b.data());BillCorrection.validateFees(s,u,b);ChannelPacket.verifyPacket(b);
        check(ledgerAllowsEntry(u,b),"已有待核对或已收件回执，或账单与回执台账不一致，不能补录");
        String channel=required(fields,"channel",100), ref=required(fields,"reference",160);
        String outcome=required(fields,"outcome",30), reason=required(fields,"reason",1000);
        check(Set.of("RECEIVED","RETURNED").contains(outcome),"回执结果只能为渠道收件或退回，不得登记付款结果");
        LocalDate date=LocalDate.parse(required(fields,"receiptDate",10));
        Object approved=b.data().get("channelPackReviewedAt");
        check(approved instanceof Number && !date.isBefore(Instant.ofEpochMilli(((Number)approved).longValue())
                .atZone(SettlementReports.ZONE).toLocalDate()) && !date.isAfter(LocalDate.now(SettlementReports.ZONE)),
                "回执日期须在资料核准之日至今天之间");
        String last=text(b.data(),"channelConfirmedReceiptId");
        if(!last.isEmpty()){
            var old=receipt(u,b,last);
            check(old.status().equals("VERIFIED") && "RETURNED".equals(text(old.data(),"outcome"))
                    && packet.equals(text(old.data(),"packetId")) && channel.equals(text(old.data(),"channel"))
                    && !date.isBefore(LocalDate.parse(text(old.data(),"receiptDate"))),"不能覆盖已确认收件或更换原回执渠道/日期顺序");
        }
        String refKey=hash(RecordReferences.channelCodeKey(channel)+":"+RecordReferences.channelCodeKey(ref));
        check(s.referenceCount(u,KIND,"receiptReferenceKey",refKey,"REJECTED")==0,"本渠道回执编号已登记");
        String attachment=UUID.randomUUID().toString();
        var d=new LinkedHashMap<String,Object>();d.put("receiptBillId",b.id());d.put("packetId",packet);
        d.put("packetDigest",text(b.data(),"channelPackDigest"));d.put("receiptReferenceKey",refKey);
        d.put("channel",channel);d.put("reference",ref);d.put("outcome",outcome);d.put("receiptDate",date.toString());
        d.put("reason",reason);d.put("makerName",u.name());d.put("attachmentId",attachment);
        d.put("attachmentName",file.name());d.put("contentDigest",hashBytes(file.bytes()));
        var result=s.insert(u,KIND,ref,"REVIEW",u.id(),b.supplier(),d);
        s.db.update("INSERT INTO ac_attachment VALUES (?,?,?,?,?,?,?,?,?)",attachment,result.id(),u.tenant(),file.name(),
                file.mime(),file.bytes().length,file.bytes(),u.id(),System.currentTimeMillis());
        var parent=new LinkedHashMap<>(b.data());parent.put("channelReceiptId",result.id());
        parent.put("channelReceiptMaker",u.id());parent.put("channelReceiptState","REVIEW");parent.put("lastReason",reason);
        s.save(u,b,b.status(),b.owner(),parent,"CHANNEL_RECEIPT_SUBMIT_bills");
        s.db.update("INSERT INTO ac_receipt VALUES (?,?,?,?,?)",key,u.id(),digest,s.json(Map.of("id",result.id())),System.currentTimeMillis());
        return result;
    }
    private static void checkVersion(Item b,long version){
        if(b.version()!=version)throw new org.springframework.web.server.ResponseStatusException(HttpStatus.CONFLICT,"账单已更新，请重新读取");
    }
    @PostMapping("/{id}/review")
    public Object review(HttpServletRequest req,@PathVariable String billId,@PathVariable String id,@RequestBody Map<String,Object> input){
        return accounts.write(req,u->review(u,billId,id,input));
    }
    Item review(User u,String billId,String id,Map<String,Object> input){
        Item b=bill(u,billId),row=receipt(u,b,id);
        checkVersion(b,Business.integer(input,"version",0,Long.MAX_VALUE));
        allow(!row.owner().equals(u.id()));
        check(b.status().equals("CONFIRMED") && "REVIEW".equals(text(b.data(),"channelReceiptState"))
                && id.equals(text(b.data(),"channelReceiptId")) && row.status().equals("REVIEW"),"不是当前待核对回执");
        String decision=required(input,"decision",16),reason=required(input,"reason",1000);
        check(Set.of("VERIFY","REJECT").contains(decision),"核对结果无效");
        var parent=new LinkedHashMap<>(b.data());var proof=new LinkedHashMap<>(row.data());
        boolean verified=decision.equals("VERIFY");
        if(verified){
            check(Set.of("RECEIVED","RETURNED").contains(text(proof,"outcome")) && !text(proof,"reference").isBlank()
                    && !text(proof,"channel").isBlank(),"渠道回执结果或编号不完整");
            check("APPROVED".equals(text(parent,"channelPackState")) && text(proof,"packetId").equals(text(parent,"channelPackId"))
                    && text(proof,"packetDigest").equals(text(parent,"channelPackDigest")),"回执所指原资料已失效");
            BillCorrection.requireNoExternalMarkers(parent);BillCorrection.validateFees(s,u,b);ChannelPacket.verifyPacket(b);
            bytes(u,row);parent.put("channelConfirmedReceiptId",id);parent.put("channelConfirmedOutcome",text(proof,"outcome"));
        }else check(Boolean.TRUE.equals(input.get("wrongEvidenceConfirmed")),"驳回仅用于错录或无有效证据，不能当作渠道退回或撤销已发出的单据");
        String status=verified?"VERIFIED":"REJECTED";
        parent.put("channelReceiptState",status);parent.put("lastReason",reason);
        proof.put("reviewerName",u.name());proof.put("reviewerId",u.id());proof.put("reviewReason",reason);proof.put("reviewedAt",System.currentTimeMillis());
        s.save(u,row,status,row.owner(),proof,"CHANNEL_RECEIPT_"+decision);
        return s.save(u,b,b.status(),b.owner(),parent,"CHANNEL_RECEIPT_"+decision+"_bills");
    }
    private byte[] bytes(User u,Item row){
        var files=s.db.query("SELECT content FROM ac_attachment WHERE tenant=? AND id=? AND record_id=?",
                (r,n)->r.getBytes(1),u.tenant(),text(row.data(),"attachmentId"),row.id());
        check(files.size()==1 && files.getFirst()!=null && hashBytes(files.getFirst()).equals(text(row.data(),"contentDigest")),"回执原件缺失或与登记摘要不符");
        return files.getFirst();
    }
    @GetMapping("/{id}/original")
    public ResponseEntity<byte[]> original(HttpServletRequest req,@PathVariable String billId,@PathVariable String id){
        var u=accounts.auth(req);var row=receipt(u,bill(u,billId),id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment()
                        .filename(text(row.data(),"attachmentName"),StandardCharsets.UTF_8).build().toString()).body(bytes(u,row));
    }
}
