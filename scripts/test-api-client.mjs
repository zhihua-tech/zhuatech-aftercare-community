// 校验实际页面API封装的失败重试语义；无网络或真实账号。
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
import {readFileSync} from 'node:fs';
import {fileURLToPath} from 'node:url';
import vm from 'node:vm';
import test from 'node:test';
import assert from 'node:assert/strict';
const source=readFileSync(fileURLToPath(new URL('../frontend/src/main.jsx',import.meta.url)),'utf8');
const begin=source.indexOf('async function api('),end=source.indexOf('\nasync function download(',begin);
assert.ok(begin>0 && end>begin,'API实现位置改变时测试应明确失败，不能静默跳过');
function harness(replies,getToken=()=> 'fake-local-test-token'){
  const calls=[];let expired=0,sequence=0;
  const context=vm.createContext({
    pendingKeys:new Map(),crypto:{randomUUID:()=>`test-key-${++sequence}`},
    sessionStorage:{getItem:getToken},AbortSignal:{timeout:()=>undefined},
    expired:()=>{expired++;},
    fetch:async(url,options)=>{calls.push({url,...options});const reply=replies.shift();if(reply instanceof Error)throw reply;if(!reply)throw Error('未提供测试响应');return reply;},
  });
  vm.runInContext(source.slice(begin,end)+'\nglobalThis.callApi=api;',context);
  return {api:context.callApi,calls,expired:()=>expired};
}
const response=(status=200,body={ok:true})=>({ok:status>=200&&status<300,status,json:async()=>body});
const key=call=>call.headers['Idempotency-Key'];

test('网络中断重试同一工单记录复用标识，成功后新提交换标识',async()=>{
  const h=harness([new Error('disconnect'),response(),response()]);
  await assert.rejects(h.api('/orders/test/notes',{orderVersion:1,note:'记录'}),/网络中断/);
  await h.api('/orders/test/notes',{orderVersion:1,note:'记录'});await h.api('/orders/test/notes',{orderVersion:1,note:'记录'});
  assert.equal(key(h.calls[0]),key(h.calls[1]));assert.notEqual(key(h.calls[1]),key(h.calls[2]));
});
test('200但正文损坏不能被当成保存成功，重试保留原标识',async()=>{
  const h=harness([{ok:true,status:200,json:async()=>{throw Error('invalid JSON');}},response()]);
  await assert.rejects(h.api('/checklist-templates',{title:'模板'}),/结果尚未确认/);
  await h.api('/checklist-templates',{title:'模板'});assert.equal(key(h.calls[0]),key(h.calls[1]));
});
test('服务器500结果未确定时重试复用标识',async()=>{
  const h=harness([response(500,{error:'处理暂不可用'}),response()]);
  await assert.rejects(h.api('/orders/test/checklist',{orderVersion:2}),/暂不可用/);
  await h.api('/orders/test/checklist',{orderVersion:2});assert.equal(key(h.calls[0]),key(h.calls[1]));
});
test('明确业务拒绝释放标识，修正后可重新提交',async()=>{
  const h=harness([response(400,{error:'检查未完成'}),response()]);
  await assert.rejects(h.api('/entities/orders/test/actions/SUBMIT',{version:1}),/检查未完成/);
  await h.api('/entities/orders/test/actions/SUBMIT',{version:1});assert.notEqual(key(h.calls[0]),key(h.calls[1]));
});
test('版本冲突不静默重放，也不自动覆盖新版本',async()=>{
  const h=harness([response(409,{error:'版本已变化'}),response()]);
  await assert.rejects(h.api('/checklist-templates/test/APPROVE',{version:1}),/版本已变化/);
  await h.api('/checklist-templates/test/APPROVE',{version:2});assert.notEqual(key(h.calls[0]),key(h.calls[1]));
  assert.equal(h.calls.length,2);
});
test('认证失效退出本地登录态，登录失败不重复触发退出',async()=>{
  const h=harness([response(401,{error:'会话失效'}),response(401,{error:'账号密码错误'})]);
  await assert.rejects(h.api('/me'),/会话失效/);assert.equal(h.expired(),1);
  await assert.rejects(h.api('/login',{username:'test',password:'not-real'}),/账号密码错误/);assert.equal(h.expired(),1);
});
test('读取请求不包含写入标识或请求正文',async()=>{
  const h=harness([response()]);await h.api('/checklist-templates');assert.equal(h.calls[0].method,'GET');assert.equal(key(h.calls[0]),undefined);assert.equal(h.calls[0].body,undefined);
});
test('七类实际业务入口均保持失败重试保护',async()=>{
  for(const path of ['/entities/projects','/config/policies','/orders/batch-assign','/orders/x/checklist/y/COMPLETE','/parts/x/shipments/y/correct','/handovers','/checklist-templates/x/apply-to-order/y']){
    const h=harness([new Error('disconnect'),response()]);await assert.rejects(h.api(path,{version:1}));await h.api(path,{version:1});assert.equal(key(h.calls[0]),key(h.calls[1]),path);
  }
});
test('同路径不同内容不复用失败提交的标识',async()=>{
  const h=harness([new Error('disconnect'),response()]);await assert.rejects(h.api('/orders/x/notes',{note:'原内容'}));await h.api('/orders/x/notes',{note:'修改内容'});assert.notEqual(key(h.calls[0]),key(h.calls[1]));
});
test('未确认请求后切换路径不会错误复用标识',async()=>{
  const h=harness([new Error('disconnect'),response()]);await assert.rejects(h.api('/handovers/a/RELEASE',{version:1}));await h.api('/handovers/b/RELEASE',{version:1});assert.notEqual(key(h.calls[0]),key(h.calls[1]));
});
test('登录会话变化不复用另一身份的标识',async()=>{
  let token='first-session';const h=harness([new Error('disconnect'),response()],()=>token);
  await assert.rejects(h.api('/orders/x/notes',{note:'相同内容'}));token='second-session';await h.api('/orders/x/notes',{note:'相同内容'});
  assert.notEqual(key(h.calls[0]),key(h.calls[1]));assert.equal(h.calls[1].headers.Authorization,'Bearer second-session');
});
test('未确认缓存有界但不影响已有请求继续重试',async()=>{
  const h=harness([...Array.from({length:128},()=>new Error('disconnect')),response()]);
  for(let i=0;i<128;i++)await assert.rejects(h.api('/orders/x/notes',{note:String(i)}));
  await assert.rejects(h.api('/orders/x/notes',{note:'new'}),/未确认提交过多/);assert.equal(h.calls.length,128);
  await h.api('/orders/x/notes',{note:'0'});assert.equal(key(h.calls[0]),key(h.calls[128]));
});
test('成功状态但null或标量或数组正文不能确认为业务保存成功',async()=>{
  for(const value of [null,'unexpected',42,[]]){
    const h=harness([response(200,value),response()]);
    await assert.rejects(h.api('/entities/projects',{title:'同一提交'}),/结果尚未确认/);
    await h.api('/entities/projects',{title:'同一提交'});assert.equal(key(h.calls[0]),key(h.calls[1]));
  }
});
test('读取旧账号列表仍允许数组响应',async()=>{
  const h=harness([response(200,[])]);assert.ok(Array.isArray(await h.api('/users')));
});
test('网关HTML的401和413按HTTP拒绝处理，不伪报保存成功',async()=>{
  const html=status=>({ok:false,status,json:async()=>{throw Error('html');}});
  const h=harness([html(401),html(413),response()]);
  await assert.rejects(h.api('/entities/projects',{title:'测试'}),/登录已失效/);assert.equal(h.expired(),1);
  await assert.rejects(h.api('/entities/projects',{title:'测试'}),/大小/);
  await h.api('/entities/projects',{title:'测试'});assert.notEqual(key(h.calls[1]),key(h.calls[2]));
});
test('网关HTML的502保留原业务提交标识',async()=>{
  const h=harness([{ok:false,status:502,json:async()=>{throw Error('html');}},response()]);
  await assert.rejects(h.api('/entities/projects',{title:'测试'}),/结果尚未确认/);
  await h.api('/entities/projects',{title:'测试'});assert.equal(key(h.calls[0]),key(h.calls[1]));
});
test('429提示服务端等待秒数但不误退出当前登录',async()=>{
  const r=response(429,{error:'账号操作过于频繁'});r.headers={get:()=> '45'};const h=harness([r]);
  await assert.rejects(h.api('/login',{username:'test',password:'not-real'}),/45 秒后重试/);
  assert.equal(h.expired(),0);assert.equal(h.calls.length,1);
});
test('网关HTML限频仍显示等待时间，不伪报业务已保存',async()=>{
  const h=harness([{ok:false,status:429,headers:{get:()=> '12'},json:async()=>{throw Error('html');}}]);
  await assert.rejects(h.api('/register',{username:'test'}),/12 秒后重试/);assert.equal(h.expired(),0);
});
test('无效限频等待值只给普通提示，不显示NaN或负数',async()=>{
  for(const value of ['bad','-5','999999','0']){const r=response(429,{});r.headers={get:()=>value};const h=harness([r]);await assert.rejects(h.api('/login',{}),/^Error: 操作过于频繁，请稍后重试。$/);}
});
