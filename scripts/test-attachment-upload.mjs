// 附件客户端回归；全部响应隔离模拟，不使用真实网络。
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
import test from 'node:test';
import assert from 'node:assert/strict';
import {createAttachmentUploader} from '../frontend/src/AttachmentUpload.mjs';
const file=(name='proof.pdf',contents='%PDF-1.4',lastModified=100)=>new File([contents],name,{type:'application/pdf',lastModified});
const response=(status=200,data={id:'test-attachment'})=>({ok:status>=200&&status<300,status,json:async()=>data});
function setup(replies){let expired=0;const calls=[];const upload=createAttachmentUploader({token:()=> 'fake-test-session',onUnauthorized:()=>expired++,fetcher:async(url,options)=>{calls.push({url,...options});const reply=replies.shift();if(reply instanceof Error)throw reply;return reply;}});return {upload,calls,expired:()=>expired};}
const key=call=>call.headers['Idempotency-Key'];
test('回执原件、资料版本和对应账单一起提交；重试使用原标识',async()=>{
  const fields={version:2,packetId:'packet-A',channel:'测试渠道',reference:'T-1',outcome:'RETURNED',receiptDate:'2026-01-01',reason:'合成测试'};
  const reply=response(200,{id:'receipt-A',kind:'channelReceipts',data:{receiptBillId:'bill-A',packetId:'packet-A'}});
  const h=setup([new Error('offline'),reply]);
  await assert.rejects(h.upload('bill-A',file(),fields));await h.upload('bill-A',file(),fields);
  assert.equal(key(h.calls[0]),key(h.calls[1]));
  assert.equal(h.calls[1].url,'/api/entities/bills/bill-A/channel-receipts');assert.equal(h.calls[1].body.get('version'),'2');
  assert.equal(h.calls[1].body.get('reference'),'T-1');
});
test('收到非本账单回执不可视为登记成功',async()=>{
  const h=setup([response(200,{id:'receipt-A',kind:'channelReceipts',data:{receiptBillId:'other',packetId:'P'}})]);
  await assert.rejects(h.upload('bill-A',file(),{packetId:'P'}),/不符/);
});
test('同一文件网络失败后重选保留幂等标识',async()=>{const h=setup([new Error('offline'),response()]);await assert.rejects(h.upload('order',file()),/结果尚未确认/);await h.upload('order',file());assert.equal(key(h.calls[0]),key(h.calls[1]));assert.equal(h.calls[0].body.get('file').name,'proof.pdf');});
test('成功后再次主动上传是新的操作',async()=>{const h=setup([response(),response()]);await h.upload('order',file());await h.upload('order',file());assert.notEqual(key(h.calls[0]),key(h.calls[1]));});
test('200损坏JSON保留未确认状态和重试标识',async()=>{const h=setup([{ok:true,status:200,json:async()=>{throw Error('broken');}},response()]);await assert.rejects(h.upload('order',file()),/响应格式异常/);await h.upload('order',file());assert.equal(key(h.calls[0]),key(h.calls[1]));});
test('200没有附件编号不能伪报成功',async()=>{const h=setup([response(200,{ok:true}),response()]);await assert.rejects(h.upload('order',file()),/未收到有效/);await h.upload('order',file());assert.equal(key(h.calls[0]),key(h.calls[1]));});
test('500保留相同幂等标识供查询重试',async()=>{const h=setup([response(500,{error:'服务暂不可用'}),response()]);await assert.rejects(h.upload('order',file()),/暂不可用/);await h.upload('order',file());assert.equal(key(h.calls[0]),key(h.calls[1]));});
test('明确400拒绝后新请求重新生成标识',async()=>{const h=setup([response(400,{error:'文件格式错误'}),response()]);await assert.rejects(h.upload('order',file()),/格式错误/);await h.upload('order',file());assert.notEqual(key(h.calls[0]),key(h.calls[1]));});
test('401撤销页面登录态',async()=>{const h=setup([response(401,{error:'登录失效'})]);await assert.rejects(h.upload('order',file()),/登录失效/);assert.equal(h.expired(),1);});
test('不同单据不共享未确认标识',async()=>{const h=setup([new Error('offline'),response()]);await assert.rejects(h.upload('first',file()));await h.upload('second',file());assert.notEqual(key(h.calls[0]),key(h.calls[1]));});
test('切换登录会话不继承另一个身份的上传标识',async()=>{let session='first';const calls=[];const upload=createAttachmentUploader({token:()=>session,onUnauthorized:()=>{},fetcher:async(url,options)=>{calls.push(options);if(calls.length===1)throw Error('offline');return response();}});await assert.rejects(upload('order',file()));session='second';await upload('order',file());assert.notEqual(key(calls[0]),key(calls[1]));assert.equal(calls[1].headers.Authorization,'Bearer second');});
test('不同文件修改时间不共享标识',async()=>{const h=setup([new Error('offline'),response()]);await assert.rejects(h.upload('order',file()));await h.upload('order',file('proof.pdf','%PDF-1.4',101));assert.notEqual(key(h.calls[0]),key(h.calls[1]));});
test('空文件、超限和扩展名错误在发送前拒绝',async()=>{const h=setup([]);await assert.rejects(h.upload('order',file('proof.pdf','')),/非空/);await assert.rejects(h.upload('order',file('bad.exe')),/PDF/);await assert.rejects(h.upload('order',new File([new Uint8Array(4*1024*1024+1)],'large.pdf')),/4 MB/);assert.equal(h.calls.length,0);});
test('请求有60秒超时且不手工伪造multipart边界',async()=>{const h=setup([response()]);let timeout;const original=AbortSignal.timeout;try{AbortSignal.timeout=ms=>{timeout=ms;return new AbortController().signal;};await h.upload('order/id',file());}finally{AbortSignal.timeout=original;}assert.equal(timeout,60000);assert.ok(h.calls[0].signal);assert.equal(h.calls[0].headers['Content-Type'],undefined);assert.equal(h.calls[0].url,'/api/attachments/order%2Fid');});
test('同文件元信息但正文改变时后端拒绝后可生成新标识',async()=>{const h=setup([new Error('offline'),response(400,{error:'上传标识已用于其他文件'}),response()]);await assert.rejects(h.upload('order',file('proof.pdf','%PDF-1.4 A')));await assert.rejects(h.upload('order',file('proof.pdf','%PDF-1.4 B')),/其他文件/);await h.upload('order',file('proof.pdf','%PDF-1.4 B'));assert.equal(key(h.calls[0]),key(h.calls[1]));assert.notEqual(key(h.calls[1]),key(h.calls[2]));});
test('未确认上传数量有界，不自动丢弃旧标识再盲目上传',async()=>{const h=setup(Array.from({length:128},()=>new Error('offline')));for(let i=0;i<128;i++)await assert.rejects(h.upload('order',file(`file${i}.pdf`)));await assert.rejects(h.upload('order',file('next.pdf')),/未确认上传过多/);assert.equal(h.calls.length,128);});
test('代理返回HTML的401仍清理登录态',async()=>{const h=setup([{ok:false,status:401,json:async()=>{throw Error('html');}}]);await assert.rejects(h.upload('order',file()),/登录已失效/);assert.equal(h.expired(),1);});
test('代理返回HTML的413给出体积提示并释放失败标识',async()=>{const h=setup([{ok:false,status:413,json:async()=>{throw Error('html');}},response()]);await assert.rejects(h.upload('order',file()),/大小/);await h.upload('order',file());assert.notEqual(key(h.calls[0]),key(h.calls[1]));});
test('代理返回HTML的502保留未确认上传标识',async()=>{const h=setup([{ok:false,status:502,json:async()=>{throw Error('html');}},response()]);await assert.rejects(h.upload('order',file()),/结果尚未确认/);await h.upload('order',file());assert.equal(key(h.calls[0]),key(h.calls[1]));});
