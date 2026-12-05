// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
import test from 'node:test';
import assert from 'node:assert/strict';
import {loadLatestDetail} from '../frontend/src/DetailRequest.mjs';
import {checkedJobDetail} from '../frontend/src/JobDetail.mjs';
test('批次操作要求匹配目标、版本和原文验核标记，读取失败不复用上一单',()=>{
  const value={item:{id:'batch-A',request_key:'external-A',source:'site',status:'FAILED',version:1,attempts:1},
    input:{},inputVerified:false,receiptIncomplete:false,exhaustedLease:false,records:[],attempts:[]};
  assert.equal(checkedJobDetail(value,'batch-A'),value);
  assert.throws(()=>checkedJobDetail(value,'batch-B'),/编号/);
  for(const key of ['inputVerified','exhaustedLease','records','attempts'])
    assert.throws(()=>checkedJobDetail({...value,[key]:null},'batch-A'));
  assert.throws(()=>checkedJobDetail({...value,item:{...value.item,version:-1}},'batch-A'));
});
import {readRoute,taskLink,taskActionLabel,orderHandoverLink} from '../frontend/src/RouteState.mjs';
test('工单交接优先打开当前交接单，历史列表不误开上次交接',()=>{
  assert.equal(orderHandoverLink({id:'order-1',data:{lastHandoverId:'old'}}),'#handovers?order=order-1');
  const hash=orderHandoverLink({id:'order-1',data:{lastHandoverId:'old',pendingHandoverId:'current'}});
  assert.equal(readRoute(hash).recordId,'current');
  assert.equal(taskActionLabel({kind:'handovers'}),'查看交接单');
});
test('提现待确认入口保留目标单号，入口本身只打开单据',()=>{
  const item={kind:'withdrawals',status:'WAIT_USER_CONFIRM',id:'withdrawal-37'};
  assert.deepEqual(readRoute(taskLink(item)),{route:'withdrawals',recordId:'withdrawal-37',templateId:''});
  assert.equal(taskActionLabel(item),'查看收款单');
  assert.equal(taskActionLabel({...item,status:'PAID'}),'办理');
});
test('配置待办与普通登录保留各自的导航语义',()=>{
  assert.deepEqual(readRoute(''),{route:'dashboard',recordId:'',templateId:''});
  assert.deepEqual(readRoute(taskLink({kind:'checklistTemplates',id:'template-1'})),
    {route:'config',recordId:'',templateId:'template-1'});
  assert.deepEqual(readRoute(taskLink({kind:'policies',id:'policy-1'})),
    {route:'config',recordId:'policy-1',templateId:''});
});
test('不是业务单据编号的路由值不传入接口路径',()=>{
  assert.equal(readRoute('#withdrawals?record=%2fpath&template=ok').recordId,'');
  assert.equal(readRoute('#config?template='+ 'x'.repeat(37)).templateId,'');
});
function deferred(){let resolve,reject;const promise=new Promise((a,b)=>{resolve=a;reject=b;});return {promise,resolve,reject};}
function harness(){const sequence={current:0},events=[];return {sequence,events,run:(target,request)=>loadLatestDetail({sequence,target,load:()=>request.promise,onStart:t=>events.push(['start',t]),onSuccess:(r,t)=>events.push(['success',r,t]),onFailure:(e,t)=>events.push(['error',e.message,t])})};}
test('开始读取即撤下旧详情，成功后提交实际结果',async()=>{const h=harness(),d=deferred();const p=h.run('A',d);assert.deepEqual(h.events,[['start','A']]);d.resolve({id:'A'});await p;assert.deepEqual(h.events.at(-1),['success',{id:'A'},'A']);});
test('读取失败保留目标和错误供重试，不恢复旧记录',async()=>{const h=harness(),d=deferred();const p=h.run('A',d);d.reject(Error('读取暂不可用'));await p;assert.deepEqual(h.events,[['start','A'],['error','读取暂不可用','A']]);});
test('连续打开两张单据时迟到成功不能覆盖后一个',async()=>{const h=harness(),a=deferred(),b=deferred();const pa=h.run('A',a),pb=h.run('B',b);b.resolve({id:'B'});await pb;a.resolve({id:'A'});await pa;assert.deepEqual(h.events.filter(e=>e[0]==='success'),[['success',{id:'B'},'B']]);});
test('前一次失败不能覆盖新一次成功',async()=>{const h=harness(),a=deferred(),b=deferred();const pa=h.run('A',a),pb=h.run('B',b);b.resolve({id:'B'});await pb;a.reject(Error('旧请求'));await pa;assert.equal(h.events.some(e=>e[0]==='error'),false);});
test('关闭后迟到成功不能重新打开抽屉',async()=>{const h=harness(),d=deferred();const p=h.run('A',d);h.sequence.current++;d.resolve({id:'A'});await p;assert.deepEqual(h.events,[['start','A']]);});
test('关闭后迟到错误不再显示',async()=>{const h=harness(),d=deferred();const p=h.run('A',d);h.sequence.current++;d.reject(Error('晚到错误'));await p;assert.deepEqual(h.events,[['start','A']]);});
test('重试保留来源路径且只展示新结果',async()=>{const h=harness(),target={id:'B',kind:'orders',trail:[{id:'A',kind:'assets'}]},a=deferred();const pa=h.run(target,a);a.reject(Error('503'));await pa;const b=deferred(),pb=h.run(target,b);b.resolve({id:'B',version:2});await pb;assert.deepEqual(h.events.at(-1),['success',{id:'B',version:2},target]);assert.equal(target.trail.length,1);});
