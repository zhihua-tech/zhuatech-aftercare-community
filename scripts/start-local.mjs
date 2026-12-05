// 本地启动器；上海如静知华信息科技有限公司 https://www.zhuatech.cn/
import {mkdirSync,existsSync,readFileSync,writeFileSync,copyFileSync} from 'node:fs';
import {randomBytes} from 'node:crypto';
import {spawn} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {resolve,dirname,join} from 'node:path';
const root=resolve(dirname(fileURLToPath(import.meta.url)),'..');
const runtime=join(root,'var');mkdirSync(runtime,{recursive:true,mode:0o700});
const credentials=join(runtime,'local-credentials.json');
let config;
if(existsSync(credentials)){config=JSON.parse(readFileSync(credentials,'utf8'));}
else{config={username:'admin',password:randomBytes(18).toString('base64url'),authenticitySecret:randomBytes(32).toString('hex'),integrationSecret:randomBytes(32).toString('hex')};writeFileSync(credentials,JSON.stringify(config,null,2),{mode:0o600});}
const java=process.env.JAVA_HOME?join(process.env.JAVA_HOME,'bin','java'):'java';
const jar=join(root,'backend','target','aftercare.jar');
if(!existsSync(jar)){throw Error('请先构建前端，再执行后端 mvn clean package');}
console.log('本地地址：http://127.0.0.1:'+(process.env.PORT||18960));
console.log('管理员凭据保存在 '+credentials+'，不会自动写入源码或日志。');
// 每次运行独立副本，防止再次 mvn package 覆盖运行中的 JAR，导致延迟加载类失败。
const runtimeJar=join(runtime,`runtime-${Date.now()}-${process.pid}.jar`);
copyFileSync(jar,runtimeJar);
const child=spawn(java,['-jar',runtimeJar],{cwd:root,stdio:'inherit',env:{...process.env,ADMIN_PASSWORD:process.env.ADMIN_PASSWORD||config.password,AUTHENTICITY_SECRET:process.env.AUTHENTICITY_SECRET||config.authenticitySecret,INTEGRATION_SECRET:process.env.INTEGRATION_SECRET||config.integrationSecret}});
child.on('error',err=>{console.error(err.message);process.exitCode=1;});
child.on('exit',code=>{process.exitCode=code||0;});
process.on('SIGINT',()=>child.kill('SIGINT'));process.on('SIGTERM',()=>child.kill('SIGTERM'));
