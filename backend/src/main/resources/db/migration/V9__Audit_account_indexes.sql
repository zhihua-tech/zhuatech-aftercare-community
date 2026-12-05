-- 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
-- 支持审计时间/操作人筛选及注册审核分页，不删除历史记录。
CREATE INDEX ix_audit_time ON ac_audit(tenant,created_at,id);
CREATE INDEX ix_audit_action ON ac_audit(tenant,action,created_at);
CREATE INDEX ix_audit_actor ON ac_audit(tenant,actor_id,created_at);
CREATE INDEX ix_account_review ON ac_user(tenant,status,role,username);
