-- 服务报表与跨状态日期分页索引；保留全部既有业务记录。
-- 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
-- 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
CREATE INDEX ix_record_created_page ON ac_record(tenant,kind,created_at,id);
CREATE INDEX ix_external_record ON ac_external(record_id,source);
CREATE INDEX ix_audit_action_target ON ac_audit(tenant,action,target_id,created_at);
