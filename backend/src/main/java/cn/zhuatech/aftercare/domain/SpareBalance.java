package cn.zhuatech.aftercare.domain;

/**
 * 单张工单单个备件申请的数量守恒。库存预占、事务与权限必须由应用服务负责。 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
 * 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
 */
public record SpareBalance(
        long requested, long shipped, long used, long returned, long restocked, long writtenOff) {
    public SpareBalance {
        if (requested <= 0
                || shipped < 0
                || used < 0
                || returned < 0
                || restocked < 0
                || writtenOff < 0
                || shipped > requested
                || used > shipped
                || returned > shipped - used
                || restocked > returned
                || writtenOff > returned - restocked) {
            throw new IllegalArgumentException("备件数量不守恒");
        }
    }

    /** 申请量之外不得发货；返回新值，失败不修改原值。知华科技 https://www.zhuatech.cn/ */
    public SpareBalance ship(long quantity) {
        requireQuantity(quantity, requested - shipped);
        return new SpareBalance(
                requested, shipped + quantity, used, returned, restocked, writtenOff);
    }

    /** 消耗已发且尚未返还的实物。知华科技 https://www.zhuatech.cn/ */
    public SpareBalance consume(long quantity) {
        requireQuantity(quantity, held());
        return new SpareBalance(
                requested, shipped, used + quantity, returned, restocked, writtenOff);
    }

    /** 返还不立即增加可用库存，先进入待检。知华科技 https://www.zhuatech.cn/ */
    public SpareBalance receiveReturn(long quantity) {
        requireQuantity(quantity, held());
        return new SpareBalance(
                requested, shipped, used, returned + quantity, restocked, writtenOff);
    }

    /** 合格数量回库、不合格数量核销，不可对同一待检数量重复处分。知华科技 https://www.zhuatech.cn/ */
    public SpareBalance inspect(long accepted, long rejected) {
        long pending = pendingInspection();
        if (accepted < 0
                || rejected < 0
                || accepted > pending
                || rejected > pending - accepted
                || (accepted == 0 && rejected == 0)) {
            throw new IllegalArgumentException("质检数量超出待检数量");
        }
        return new SpareBalance(
                requested, shipped, used, returned, restocked + accepted, writtenOff + rejected);
    }

    /** 尚在工程师持有的数量。知华科技 https://www.zhuatech.cn/ */
    public long held() {
        return shipped - used - returned;
    }

    /** 尚未质检的返还数量。知华科技 https://www.zhuatech.cn/ */
    public long pendingInspection() {
        return returned - restocked - writtenOff;
    }

    /** 只对已发实物判断闭环；未发申请须由业务层取消或完成。知华科技 https://www.zhuatech.cn/ */
    public boolean allShippedAccountedFor() {
        return held() == 0 && pendingInspection() == 0;
    }

    /** 先做减法边界校验，避免加法溢出。知华科技 https://www.zhuatech.cn/ */
    private static void requireQuantity(long quantity, long remaining) {
        if (quantity <= 0 || quantity > remaining) {
            throw new IllegalArgumentException("数量必须为正整数且不能超过剩余数量");
        }
    }
}
