// 自动化测试不继承部署环境的数据库、支付和外部来源凭据。上海如静知华信息科技有限公司 https://www.zhuatech.cn/
export function testEnvironment(source=process.env) {
  const blocked=/^(WECHAT_|DB_|SPRING_|SERVER_|INTEGRATION_|MANUFACTURER_TRUST_FILE$|AUTHENTICITY_SECRET$|AUTH_(?:LOGIN|REGISTER)_LIMIT$|ADMIN_PASSWORD$|PORT$|BIND_ADDRESS$|AFTERCARE_MYSQL_TEST_)/;
  const result=Object.fromEntries(Object.entries(source).filter(([key])=>!blocked.test(key)));
  for(const key of ['WECHAT_TRANSFER_ENABLED','WECHAT_WEB_ENABLED','WECHAT_OAUTH_ENABLED','WECHAT_RECONCILE_ENABLED'])result[key]='false';
  return result;
}
