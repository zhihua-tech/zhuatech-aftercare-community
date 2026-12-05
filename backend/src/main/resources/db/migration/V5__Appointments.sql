-- 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
CREATE TABLE ac_schedule (
  order_id VARCHAR(36) PRIMARY KEY, tenant VARCHAR(36) NOT NULL,
  engineer_id VARCHAR(36) NOT NULL, start_at BIGINT NOT NULL,
  end_at BIGINT NOT NULL, status VARCHAR(30) NOT NULL
);
CREATE INDEX ix_schedule_engineer ON ac_schedule(tenant,engineer_id,start_at,end_at);
CREATE INDEX ix_schedule_due ON ac_schedule(tenant,status,end_at);
ALTER TABLE ac_record MODIFY COLUMN body MEDIUMTEXT NOT NULL;
ALTER TABLE ac_audit MODIFY COLUMN before_json MEDIUMTEXT NOT NULL;
ALTER TABLE ac_audit MODIFY COLUMN after_json MEDIUMTEXT NOT NULL;
ALTER TABLE ac_receipt MODIFY COLUMN response_json MEDIUMTEXT NOT NULL;
