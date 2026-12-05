// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
import test from 'node:test';
import assert from 'node:assert/strict';
import {primaryWorkflowAction,reportResubmissionDefaults,primaryTemplateAction,destructiveTemplateAction} from '../frontend/src/WorkflowActions.mjs';
import {partActionAvailable,warningWorkflowAction} from '../frontend/src/WorkflowActions.mjs';
import {actions as catalogActions} from '../frontend/src/catalog.js';
const actions=(...keys)=>keys.map(key=>({key}));
test('档案维护未覆盖补充入库且停用物料不显示补货入口',()=>{
  const active=catalogActions.stock.filter(a=>a.roles.includes('WAREHOUSE')&&a.states.includes('ACTIVE'));
  assert.equal(primaryWorkflowAction('stock',active),'RECEIVE');
  assert.ok(active.some(a=>a.key==='UPDATE'));
  assert.ok(!catalogActions.stock.find(a=>a.key==='RECEIVE').states.includes('DISABLED'));
});
test('待发、工程师持有、待检余额分别约束各自操作',()=>{
  const state={requested:3,shipped:3,used:1,returned:2,restocked:1,writtenOff:0};
  for(const key of ['SHIP','USE','RETURN','CANCEL_REMAINDER']) assert.equal(partActionAvailable(key,state),false);
  assert.equal(partActionAvailable('INSPECT',state),true);
  assert.equal(partActionAvailable('INSPECT',{...state,writtenOff:1}),false);
  assert.equal(partActionAvailable('SHIP',{...state,requested:4}),true);
});
test('新预占被停用状态阻断后只保留普通驳回和取消按钮',()=>{
  assert.equal(primaryWorkflowAction('parts',[{key:'APPROVE',disabled:true},...actions('REJECT','CANCEL_REMAINDER')]),undefined);
  assert.ok(warningWorkflowAction('CANCEL_REMAINDER'));
});
test('处理中主操作是提交复核，不把等待备件当成主操作',()=>{
  assert.equal(primaryWorkflowAction('orders',actions('WAIT_PARTS','SUBMIT','SCHEDULE')), 'SUBMIT');
});
test('待办阻断时不突出不可办理的提交或关单',()=>{
  assert.equal(primaryWorkflowAction('orders',[{key:'WAIT_PARTS'},{key:'SUBMIT',disabled:true}]),undefined);
  assert.equal(primaryWorkflowAction('orders',[{key:'RETURN'},{key:'CLOSE',disabled:true}]),undefined);
});
test('未准备预约不突出开工，其他阻断不影响可办理的接单',()=>{
  assert.equal(primaryWorkflowAction('orders',[{key:'START',disabled:true}]),undefined);
  assert.equal(primaryWorkflowAction('orders',[{key:'ACCEPT'},{key:'START',disabled:true}]),'ACCEPT');
});
test('未接入的外部结费不呈现可提交的按钮',()=>{
  assert.ok(!catalogActions.bills.some(a=>a.key==='SUBMIT_EXTERNAL'));
});
test('复核员突出关闭而非退回重办',()=>{
  assert.equal(primaryWorkflowAction('orders',actions('RETURN','CLOSE')), 'CLOSE');
});
test('派单接单开工恢复选择实际可用的主流程',()=>{
  for(const key of ['ASSIGN','ACCEPT','START','RESUME'])assert.equal(primaryWorkflowAction('orders',actions('SCHEDULE',key,'CANCEL')),key);
});
test('只读和只有辅助操作时没有虚构的主按钮',()=>{
  assert.equal(primaryWorkflowAction('orders',[]),undefined);
  assert.equal(primaryWorkflowAction('orders',actions('SCHEDULE','REASSIGN','CANCEL')),undefined);
});
test('其他业务优先正常动作而不是破坏性操作',()=>{
  assert.equal(primaryWorkflowAction('parts',actions('REJECT','APPROVE')), 'APPROVE');
  assert.equal(primaryWorkflowAction('bills',actions('VOID')),undefined);
});
test('档案停用撤销删除不作为默认主操作',()=>{
  for(const key of ['DISABLE','REVOKE','DELETE']) {
    assert.equal(primaryWorkflowAction('projects',actions(key)),undefined);
    assert.equal(primaryWorkflowAction('projects',actions(key,'EDIT')),'EDIT');
  }
});
test('退回重办回填旧报告且保留零里程，不带入旧操作说明',()=>{
  const item={data:{report:'原报告',hours:1.5,distance:0,lastReason:'旧说明'}};
  assert.deepEqual(reportResubmissionDefaults(item),{report:'原报告',hours:1.5,distance:0});
  assert.equal(item.data.lastReason,'旧说明');
});
test('首次提交保持空值，不虚构完成报告和工时',()=>{
  assert.deepEqual(reportResubmissionDefaults({data:{}}),{report:'',hours:'',distance:''});
});
test('生效模板只突出修订而不是停用',()=>{
  assert.equal(primaryTemplateAction(['DISABLE','REVISE']),'REVISE');
  assert.equal(destructiveTemplateAction('DISABLE'),true);
  assert.equal(destructiveTemplateAction('REVISE'),false);
});
test('草稿和审核模板突出提交与批准，拒绝和撤销仍为警示',()=>{
  assert.equal(primaryTemplateAction(['EDIT','SUBMIT','CANCEL']),'SUBMIT');
  assert.equal(primaryTemplateAction(['REJECT','APPROVE']),'APPROVE');
  assert.equal(destructiveTemplateAction('REJECT'),true);
  assert.equal(destructiveTemplateAction('CANCEL'),true);
});
test('只读或只有危险动作的模板不虚构主操作',()=>{
  assert.equal(primaryTemplateAction([]),undefined);
  assert.equal(primaryTemplateAction(['DISABLE']),undefined);
  assert.equal(primaryTemplateAction(['CANCEL']),undefined);
});
