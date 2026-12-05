// 仅使用伪造输入验证环境过滤，无真实凭据。知华科技 https://www.zhuatech.cn/
import assert from 'node:assert/strict';
import {testEnvironment} from './test-environment.mjs';
const keys=['WECHAT_APP_SECRET','WECHAT_MCH_ID','DB_URL','DB_PASSWORD','SPRING_APPLICATION_JSON','SERVER_PORT','INTEGRATION_CLIENTS_FILE','INTEGRATION_SECRET','AUTHENTICITY_SECRET','AUTH_LOGIN_LIMIT','AUTH_REGISTER_LIMIT','ADMIN_PASSWORD','PORT','BIND_ADDRESS','AFTERCARE_MYSQL_TEST_PASSWORD'];
const source=Object.fromEntries(keys.map(key=>[key,'not-real-deployment-value']));
source.MANUFACTURER_TRUST_FILE='/no-test-access/production-issuers.json';
source.PATH='/test/bin';source.JAVA_HOME='/test/jdk';source.WECHAT_TRANSFER_ENABLED='true';
const result=testEnvironment(source);
for(const key of keys)assert.equal(result[key],undefined,key+'不得被继承');
assert.equal(result.MANUFACTURER_TRUST_FILE,undefined);
for(const key of ['WECHAT_TRANSFER_ENABLED','WECHAT_WEB_ENABLED','WECHAT_OAUTH_ENABLED','WECHAT_RECONCILE_ENABLED'])assert.equal(result[key],'false');
assert.equal(result.PATH,source.PATH);assert.equal(result.JAVA_HOME,source.JAVA_HOME);assert.equal(source.WECHAT_TRANSFER_ENABLED,'true');
console.log('PASS: 生产凭据、公钥来源及服务开关隔离，不修改调用者环境。');
