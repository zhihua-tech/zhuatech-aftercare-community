-- 微信身份绑定与一次性会话状态；上海如静知华信息科技有限公司 https://www.zhuatech.cn/
CREATE TABLE ac_wechat_identity (
 tenant VARCHAR(36) NOT NULL,
 user_id VARCHAR(36) NOT NULL,
 app_id VARCHAR(64) NOT NULL,
 openid VARCHAR(150) NOT NULL,
 openid_hash VARCHAR(64) NOT NULL,
 bound_at BIGINT NOT NULL,
 PRIMARY KEY(tenant,user_id),
 UNIQUE(tenant,app_id,openid_hash)
);
CREATE TABLE ac_wechat_oauth (
 state_hash VARCHAR(64) PRIMARY KEY,
 tenant VARCHAR(36) NOT NULL,
 user_id VARCHAR(36) NOT NULL,
 session_hash VARCHAR(64) NOT NULL,
 app_id VARCHAR(64) NOT NULL,
 status VARCHAR(20) NOT NULL,
 created_at BIGINT NOT NULL,
 expires_at BIGINT NOT NULL
);
CREATE INDEX ac_wechat_oauth_user ON ac_wechat_oauth(tenant,user_id,created_at);
