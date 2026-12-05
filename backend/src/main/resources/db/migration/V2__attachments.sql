-- 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
CREATE TABLE ac_attachment (
 id VARCHAR(36) PRIMARY KEY,
 record_id VARCHAR(36) NOT NULL,
 tenant VARCHAR(36) NOT NULL,
 name VARCHAR(180) NOT NULL,
 mime VARCHAR(80) NOT NULL,
 size_bytes BIGINT NOT NULL,
 content MEDIUMBLOB NOT NULL,
 uploaded_by VARCHAR(36) NOT NULL,
 created_at BIGINT NOT NULL
);
CREATE INDEX idx_attachment_record ON ac_attachment(tenant,record_id);
