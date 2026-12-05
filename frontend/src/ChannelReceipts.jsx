import React,{useEffect,useRef,useState} from 'react';
import {Button,Checkbox,DatePicker,Dialog,Form,Input,Message,Pagination,Select,Table} from '@alifd/next';
import StatusText from './StatusText.mjs';
// 渠道回执只记录核对，不修改应付金额或付款结果。上海如静知华信息科技有限公司 https://www.zhuatech.cn/
const state={REVIEW:'待核对',VERIFIED:'已核实',REJECTED:'已驳回登记'};
const outcome={RECEIVED:'渠道已收件',RETURNED:'渠道退回资料'};
export default function ChannelReceipts({bill,user,api,upload,download,refresh,onDialogChange,blocked}){
  const [page,setPage]=useState(1),[tick,setTick]=useState(0),[result,setResult]=useState(null),[error,setError]=useState('');
  const [edit,setEdit]=useState(null),[form,setForm]=useState({}),[file,setFile]=useState(null),[issue,setIssue]=useState(''),[busy,setBusy]=useState(false);
  const lock=useRef(false),pick=useRef(null);
  const path='/entities/bills/'+bill.id+'/channel-receipts';
  useEffect(()=>{onDialogChange(!!edit);return ()=>onDialogChange(false);},[!!edit,onDialogChange]);
  useEffect(()=>{let active=true;setResult(null);setError('');
    api(path+'?page='+page).then(v=>{
      if(!Array.isArray(v?.items)||typeof v.canSubmit!=='boolean'||!Number.isSafeInteger(v.total)||v.total<0||!v.items.every(x=>x?.data?.receiptBillId===bill.id))
        throw Error('回执列表不完整，请重试');
      if(active)setResult(v);
    }).catch(e=>active&&setError(e.message));return ()=>{active=false;};
  },[bill.id,bill.version,page,tick]);
  const start=(mode,item=null)=>{setForm({outcome:'RECEIVED',reason:''});setFile(null);setIssue('');setEdit({mode,item});};
  const set=(key,value)=>setForm(p=>({...p,[key]:value}));
  const close=()=>{if(!lock.current)setEdit(null);};
  async function save(){
    if(lock.current||!edit)return;
    const create=edit.mode==='create';
    if(!form.reason?.trim() || create&&(!form.channel?.trim()||!form.reference?.trim()||!form.receiptDate||!file)
        ||edit.mode==='REJECT'&&!form.wrongEvidenceConfirmed){setIssue('请填写必填项并确认凭证。');return;}
    lock.current=true;setBusy(true);setIssue('');
    try{
      if(create)await upload(bill.id,file,{...form,packetId:bill.data.channelPackId,version:bill.version});
      else await api(path+'/'+edit.item.id+'/review',{decision:edit.mode,version:bill.version,reason:form.reason,wrongEvidenceConfirmed:!!form.wrongEvidenceConfirmed});
      setEdit(null);setPage(1);setTick(v=>v+1);Message.success(create?'回执已登记，待独立核对':'核对结果已保存');
      await refresh(bill.id);
    }catch(e){setIssue(e.message);}finally{lock.current=false;setBusy(false);}
  }
  const eligible=result?.canSubmit===true;
  const actions=row=><div className="row-actions">
    <Button text type="primary" onClick={()=>start('view',row)}>查看原始登记</Button>
    {row.status==='REVIEW'&&row.id===bill.data.channelReceiptId&&row.owner!==user.id&&<>
      <Button text type="primary" disabled={blocked} onClick={()=>start('VERIFY',row)}>核对通过</Button>
      <Button text onClick={()=>start('REJECT',row)}>驳回登记</Button></>}
  </div>;
  return <section className="detail-section" aria-label="渠道回执">
    <div className="page-heading"><h3>渠道回执</h3>{eligible&&<Button disabled={blocked||!result} onClick={()=>start('create')}>登记渠道回执</Button>}</div>
    {error?<Message type="error">{error} <Button text onClick={()=>setTick(v=>v+1)}>重试</Button></Message>:
    !result?<p role="status">正在读取回执…</p>:
    result.total===0?<p className="muted">尚未登记渠道回执。</p>:<>
      <Table className="scroll-table desktop-record-table" primaryKey="id" dataSource={result.items} hasBorder={false}>
        <Table.Column title="渠道 / 回执编号" cell={(_,i,r)=><>{r.data.channel}<small className="code-line">{r.data.reference}</small></>}/>
        <Table.Column title="回执日期" cell={(_,i,r)=>r.data.receiptDate}/>
        <Table.Column title="渠道记载" cell={(_,i,r)=>outcome[r.data.outcome]||'待核对'}/>
        <Table.Column title="财务核对" cell={(_,i,r)=><StatusText value={r.status} label={state[r.status]}/>}/>
        <Table.Column title="操作" width={210} cell={(_,i,r)=>actions(r)}/>
      </Table>
      <div className="mobile-record-list">{result.items.map(r=><article key={r.id}>
        <div className="mobile-record-heading">{r.data.reference}<StatusText value={r.status} label={state[r.status]}/></div>
        <p>{r.data.channel} · {r.data.receiptDate} · {outcome[r.data.outcome]}</p>{actions(r)}</article>)}</div>
      {result.total>20&&<Pagination pageSize={20} total={result.total} current={page} onChange={setPage}/>}
    </>}
    {edit&&<Dialog visible className="editor" title={{create:'登记渠道回执',view:'原始回执',VERIFY:'核对渠道回执',REJECT:'驳回错误登记'}[edit.mode]}
      style={{width:'min(580px, 95vw)'}} closeMode={busy?[]:['close','esc','mask']} onClose={close}
      footer={<><Button disabled={busy} onClick={close}>{edit.mode==='view'?'关闭':'取消'}</Button>{edit.mode!=='view'&&<Button type="primary" loading={busy} onClick={save}>
        {edit.mode==='create'?'提交独立核对':edit.mode==='REJECT'?'驳回登记':'确认核对'}</Button>}</>}>
      {issue&&<Message type="error">{issue}</Message>}
      {edit.item&&<dl className="settings-grid">
        <dt>渠道 / 回执编号</dt><dd>{edit.item.data.channel} / {edit.item.data.reference}</dd>
        <dt>对应资料编号</dt><dd className="identifier">{edit.item.data.packetId}</dd>
        <dt>渠道记载</dt><dd>{outcome[edit.item.data.outcome]} · {edit.item.data.receiptDate}</dd>
        <dt>回执原件</dt><dd><Button text type="primary" onClick={()=>download(path+'/'+edit.item.id+'/original',edit.item.data.attachmentName)}>{edit.item.data.attachmentName}</Button></dd>
        <dt>登记人 / 说明</dt><dd>{edit.item.data.makerName} · {edit.item.data.reason}</dd>
        {edit.item.data.reviewerName&&<><dt>核对人 / 意见</dt><dd>{edit.item.data.reviewerName} · {edit.item.data.reviewReason}</dd></>}
      </dl>}
      {edit.mode!=='view'&&<Form component="div" field={false} labelAlign="top">
        {edit.mode==='create'&&<>
          <Form.Item label="渠道名称" asterisk><Input aria-label="渠道名称" maxLength={100} value={form.channel||''} disabled={busy} onChange={v=>set('channel',v)}/></Form.Item>
          <Form.Item label="渠道回执编号" asterisk><Input aria-label="渠道回执编号" maxLength={160} value={form.reference||''} disabled={busy} onChange={v=>set('reference',v)}/></Form.Item>
          <Form.Item label="回执日期" asterisk><DatePicker aria-label="回执日期" value={form.receiptDate||null} format="YYYY-MM-DD" disabled={busy} onChange={v=>set('receiptDate',v?v.format('YYYY-MM-DD'):'')}/></Form.Item>
          <Form.Item label="渠道记载结果" asterisk><Select aria-label="渠道记载结果" value={form.outcome} disabled={busy} dataSource={Object.entries(outcome).map(([value,label])=>({value,label}))} onChange={v=>set('outcome',v)}/></Form.Item>
          <Form.Item label="回执原件" asterisk><input hidden ref={pick} type="file" accept=".pdf,.png,.jpg,.jpeg" onChange={e=>setFile(e.target.files?.[0]||null)}/>
            <Button disabled={busy} onClick={()=>pick.current?.click()}>选择原件</Button> {file?.name||'PDF、PNG、JPEG，不超过 4 MB'}</Form.Item></>}
        {edit.mode==='REJECT'&&<Checkbox checked={!!form.wrongEvidenceConfirmed} disabled={busy} onChange={v=>set('wrongEvidenceConfirmed',v)}>已核实本次登记有误；不是渠道退回或付款撤销。</Checkbox>}
        <Form.Item label={edit.mode==='create'?'登记说明':'核对意见'} asterisk><Input.TextArea aria-label="回执办理说明" disabled={busy} maxLength={1000} value={form.reason} onChange={v=>set('reason',v)} rows={3}/></Form.Item>
        <Message type="notice" shape="inline">回执只证明资料收件或退回，不代表付款或到账。</Message>
      </Form>}
    </Dialog>}
  </section>;
}
