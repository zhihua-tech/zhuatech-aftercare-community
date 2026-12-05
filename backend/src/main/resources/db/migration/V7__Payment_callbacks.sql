-- 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
CREATE TABLE ac_payment_callback (
 event_id VARCHAR(80) NOT NULL, merchant VARCHAR(32) NOT NULL, tenant VARCHAR(36) NOT NULL,
 withdrawal_id VARCHAR(36) NOT NULL, payload_hash VARCHAR(64) NOT NULL,
 provider_state VARCHAR(32) NOT NULL, received_at BIGINT NOT NULL, processed_at BIGINT NOT NULL,
 PRIMARY KEY (merchant,event_id)
);
CREATE INDEX ac_callback_withdrawal ON ac_payment_callback(tenant,withdrawal_id,received_at);
