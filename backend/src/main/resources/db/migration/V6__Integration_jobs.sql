-- 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
CREATE TABLE ac_integration_job (
 id VARCHAR(36) PRIMARY KEY, tenant VARCHAR(36) NOT NULL, source VARCHAR(80) NOT NULL,
 request_key VARCHAR(120) NOT NULL, payload_hash VARCHAR(64) NOT NULL, payload TEXT NOT NULL,
 status VARCHAR(20) NOT NULL, attempts INTEGER NOT NULL DEFAULT 0, version BIGINT NOT NULL DEFAULT 0,
 created_at BIGINT NOT NULL, updated_at BIGINT NOT NULL, lease_until BIGINT NOT NULL DEFAULT 0,
 error_text VARCHAR(1000) NOT NULL, result_json TEXT NOT NULL,
 UNIQUE (tenant,source,request_key)
);
CREATE INDEX ac_job_queue ON ac_integration_job(tenant,status,created_at);
CREATE TABLE ac_integration_attempt (
 id VARCHAR(36) PRIMARY KEY, job_id VARCHAR(36) NOT NULL, attempt_no INTEGER NOT NULL,
 actor_id VARCHAR(36) NOT NULL, started_at BIGINT NOT NULL, finished_at BIGINT NOT NULL DEFAULT 0,
 status VARCHAR(20) NOT NULL, error_text VARCHAR(1000) NOT NULL,
 UNIQUE (job_id,attempt_no)
);
