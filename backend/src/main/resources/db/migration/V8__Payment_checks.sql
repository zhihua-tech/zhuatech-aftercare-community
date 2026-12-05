-- 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
CREATE TABLE ac_payment_check (
 id VARCHAR(36) PRIMARY KEY, tenant VARCHAR(36) NOT NULL, withdrawal_id VARCHAR(36) NOT NULL,
 before_status VARCHAR(32) NOT NULL, after_status VARCHAR(32) NOT NULL,
 outcome VARCHAR(24) NOT NULL, message VARCHAR(1000) NOT NULL,
 started_at BIGINT NOT NULL, finished_at BIGINT NOT NULL
);
CREATE INDEX ac_payment_check_time ON ac_payment_check(tenant,started_at);
CREATE INDEX ac_payment_check_record ON ac_payment_check(tenant,withdrawal_id,started_at);
