-- 退返与质检按原申请的实物批次登记。旧申请不反推批次和操作人。
-- 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
CREATE TABLE ac_part_return_lot (
 tenant VARCHAR(36) NOT NULL, part_id VARCHAR(36) NOT NULL, lot_id VARCHAR(36) NOT NULL,
 received BIGINT NOT NULL, accepted BIGINT NOT NULL, rejected BIGINT NOT NULL,
 returned_at BIGINT, returned_by VARCHAR(36), return_reason VARCHAR(1000),
 PRIMARY KEY(tenant,part_id,lot_id),
 CHECK(received>0 AND accepted>=0 AND rejected>=0 AND accepted+rejected<=received)
);
CREATE INDEX ix_return_part_date ON ac_part_return_lot(tenant,part_id,returned_at,lot_id);
