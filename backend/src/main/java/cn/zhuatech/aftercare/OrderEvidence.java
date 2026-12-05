package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.*;

import java.util.*;

/**
 * 工单内文件证据快照，不接受外部URL或其他单据文件。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
final class OrderEvidence {
    private OrderEvidence() {}

    static List<Map<String, Object>> snapshot(Store s, User user, Item order, Object value) {
        check(value instanceof List<?>, "附件必须为列表");
        List<?> ids = (List<?>) value;
        check(ids.size() <= 5 && new HashSet<>(ids).size() == ids.size(), "最多关联5份不重复的本工单附件");
        List<Map<String, Object>> files = new ArrayList<>();
        for (Object raw : ids) {
            check(raw instanceof String && raw.toString().matches("[a-zA-Z0-9_-]{1,36}"), "附件编号无效");
            var rows =
                    s.db.queryForList(
                            "SELECT id,name,mime,size_bytes FROM ac_attachment WHERE tenant=? AND"
                                + " record_id=? AND id=?",
                            user.tenant(),
                            order.id(),
                            raw);
            check(rows.size() == 1, "附件不存在或不属于本工单");
            files.add(rows.getFirst());
        }
        return files;
    }
}
