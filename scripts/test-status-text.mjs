// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
import test from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import StatusText, { statusTone } from '../frontend/src/StatusText.mjs';
const require = createRequire(new URL('../frontend/package.json', import.meta.url));
const React = require('react');
const { renderToStaticMarkup } = require('react-dom/server');
const render = props => renderToStaticMarkup(React.createElement(StatusText, props));

test('只读状态没有按钮、焦点或点击语义', () => {
  const html = render({value:'ACTIVE',onClick:()=>{},tabIndex:0,role:'button'});
  assert.match(html, /record-status--success/);
  assert.match(html, /生效/);
  assert.doesNotMatch(html, /<button|tabindex|role=|onclick|next-tag/i);
  assert.match(html, /aria-hidden="true"/);
});
test('状态变化使用同一组件，失效状态为中性而不是成功', () => {
  for (const value of ['DISABLED','CANCELLED','VOID','DRAFT','SUPERSEDED','CORRECTED','REVOKED']) {
    assert.equal(statusTone(value),'neutral');
  }
});
test('处理、待确认和失败状态不混用成功颜色', () => {
  for(const value of ['APPROVED_NOT_CONFIGURED','PAYMENT_UNKNOWN','WAIT_USER_CONFIRM','EXPIRED','DISPUTED']) assert.equal(statusTone(value),'warning');
  assert.equal(statusTone('PAYMENT_PENDING'),'processing');
  assert.equal(statusTone('PAYMENT_FAILED'),'error');
  assert.equal(statusTone('PAID'),'success');
});
test('保留各模块的状态业务文案，账号开通不改成档案生效', () => {
  assert.match(render({value:'ACTIVE',label:'已开通'}),/已开通/);
  assert.doesNotMatch(render({value:'ACTIVE',label:'已开通'}),/生效/);
  assert.match(render({value:'REQUESTED',label:'待原工程师移交'}),/待原工程师移交/);
});
test('未知和空状态安全回退，不暗示完成', () => {
  assert.match(render({value:'FUTURE_STATE'}),/record-status--neutral/);
  assert.match(render({value:'FUTURE_STATE'}),/FUTURE_STATE/);
  assert.match(render({value:null}),/—/);
});
test('业务文案作为文本输出，不能注入HTML', () => {
  const html=render({value:'ACTIVE',label:'<img src=x onerror=alert(1)>'});
  assert.doesNotMatch(html,/<img/);
  assert.match(html,/&lt;img/);
});
import {checkQueuePage,withdrawalSource} from '../frontend/src/PaymentQueue.mjs';
import {test as queueTest} from 'node:test';
import queueAssert from 'node:assert/strict';
queueTest('核对历史不把日志编号、孤立单号或错接来源当提现链接',()=>{
  queueAssert.equal(withdrawalSource({id:'audit',withdrawal_id:'bill',source_id:null},'history'),null);
  queueAssert.equal(withdrawalSource({id:'audit',withdrawal_id:'bill',source_id:'other'},'history'),null);
  queueAssert.equal(withdrawalSource({id:'audit',withdrawal_id:'bill',source_id:'bill'},'history'),'bill');
  queueAssert.equal(withdrawalSource({id:'bill'},'pending'),'bill');
});
queueTest('异常或延迟的付款核对结果不作空队列',()=>{
  const d={view:'pending',page:1,pending:0,total:0,enabled:false,configured:false,items:[]};
  queueAssert.deepEqual(checkQueuePage(d,'pending',1),d);
  for(const diff of [{page:2},{view:'history'},{total:'0'},{items:[{}]},{configured:undefined}]){
    queueAssert.throws(()=>checkQueuePage({...d,...diff},'pending',1),/不完整/);
  }
});
