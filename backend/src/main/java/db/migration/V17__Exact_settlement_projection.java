package db.migration;

import cn.zhuatech.aftercare.RecordProjection;
import java.math.BigDecimal;
import java.util.Map;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 只校正同租户原始单据已有的财务投影，既不改业务金额，也不补建缺失的归集关系。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
public class V17__Exact_settlement_projection extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        var db=context.getConnection();
        var mapper=JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
        try(var read=db.prepareStatement("SELECT r.id,r.tenant,r.body,p.amount_value FROM ac_record r "
                +"JOIN ac_projection p ON p.record_id=r.id AND p.tenant=r.tenant WHERE r.kind IN ('fees','bills','withdrawals') "
                +"AND r.id>? ORDER BY r.id LIMIT 100");
            var update=db.prepareStatement("UPDATE ac_projection SET amount_value=? WHERE record_id=? AND tenant=?")) {
            String cursor="";
            while(true) {
                read.setString(1,cursor);
                int readCount=0,changed=0;
                try(var rows=read.executeQuery()) {
                    while(rows.next()) {
                        cursor=rows.getString("id");readCount++;
                        BigDecimal before=rows.getBigDecimal("amount_value"), intended=null;
                        try {
                            Map<?,?> data=mapper.readValue(rows.getString("body"),Map.class);
                            if(data!=null) intended=RecordProjection.monetaryValue(data.get("amount"));
                        } catch(JacksonException unreadable) { /* 保留原始异常，不推测金额。 */ }
                        if(before==null?intended==null:intended!=null&&before.compareTo(intended)==0)continue;
                        update.setBigDecimal(1,intended);update.setString(2,cursor);update.setString(3,rows.getString("tenant"));
                        update.addBatch();changed++;
                    }
                }
                if(changed>0){update.executeBatch();update.clearBatch();}
                if(readCount<100)break;
            }
        }
    }
}
