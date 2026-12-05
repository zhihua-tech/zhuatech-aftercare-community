-- 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
CREATE TABLE ac_lock (id INTEGER PRIMARY KEY);
INSERT INTO ac_lock (id) VALUES (1);
CREATE TABLE ac_user (
 id VARCHAR(36) PRIMARY KEY, tenant VARCHAR(36) NOT NULL, username VARCHAR(80) NOT NULL UNIQUE,
 name VARCHAR(120) NOT NULL, password_hash VARCHAR(100) NOT NULL, role VARCHAR(24) NOT NULL,
 supplier VARCHAR(120) NOT NULL, status VARCHAR(20) NOT NULL, failures INTEGER NOT NULL DEFAULT 0,
 locked_until BIGINT NOT NULL DEFAULT 0, version BIGINT NOT NULL DEFAULT 0, profile TEXT NOT NULL
);
CREATE TABLE ac_session (token_hash VARCHAR(64) PRIMARY KEY, user_id VARCHAR(36) NOT NULL, expires_at BIGINT NOT NULL);
CREATE INDEX ac_session_user ON ac_session(user_id);
CREATE TABLE ac_record (
 id VARCHAR(36) PRIMARY KEY, tenant VARCHAR(36) NOT NULL, kind VARCHAR(30) NOT NULL,
 title VARCHAR(200) NOT NULL, status VARCHAR(30) NOT NULL, owner_id VARCHAR(36) NOT NULL,
 supplier VARCHAR(120) NOT NULL, version BIGINT NOT NULL, created_at BIGINT NOT NULL, updated_at BIGINT NOT NULL,
 body TEXT NOT NULL
);
CREATE INDEX ac_record_query ON ac_record(tenant,kind,status,created_at);
CREATE INDEX ac_record_owner ON ac_record(tenant,kind,owner_id);
CREATE TABLE ac_receipt (request_key VARCHAR(80) NOT NULL, actor_id VARCHAR(36) NOT NULL, request_hash VARCHAR(64) NOT NULL,
 response_json TEXT NOT NULL, created_at BIGINT NOT NULL, PRIMARY KEY(actor_id,request_key));
CREATE TABLE ac_audit (id VARCHAR(36) PRIMARY KEY, actor_id VARCHAR(36) NOT NULL, tenant VARCHAR(36) NOT NULL,
 action VARCHAR(80) NOT NULL, target_id VARCHAR(80) NOT NULL, before_json TEXT NOT NULL, after_json TEXT NOT NULL, created_at BIGINT NOT NULL);
CREATE INDEX ac_audit_target ON ac_audit(tenant,target_id,created_at);
CREATE TABLE ac_external (source VARCHAR(80) NOT NULL, external_id VARCHAR(120) NOT NULL, record_id VARCHAR(36) NOT NULL,
 digest VARCHAR(64) NOT NULL, PRIMARY KEY(source,external_id));
