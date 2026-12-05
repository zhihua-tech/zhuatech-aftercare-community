import React,{useEffect,useState} from "react";
import {Button,Checkbox,Message,Pagination,Table} from "@alifd/next";

// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
export default function PartReturnLots({api,part,inspect,disabled,time,sectionRef}){
  const [only,setOnly]=useState(false),[page,setPage]=useState(1),[rev,reload]=useState(0);
  const [rows,setRows]=useState(null),[error,setError]=useState("");
  useEffect(()=>{
    let active=true;setRows(null);setError("");
    api("/parts/"+part.id+"/return-lots?page="+page+"&pendingOnly="+only)
      .then(data=>{
        if(!Array.isArray(data?.items)||typeof data.matched!=="boolean") throw Error("退返批次数据不完整，请重试");
        if(active) setRows(data);
      }).catch(e=>{if(active)setError(e.message);});
    return ()=>{active=false;};
  },[api,part.id,part.version,page,only,rev]);
  const name=r=>r.id==="legacy"?"历史退返汇总":time(r.returnedAt)+" · "+(r.actor||"未留存");
  const handle=r=>inspect&&r.pending>0?<Button text type="primary" disabled={disabled||!rows?.matched}
    onClick={()=>inspect(r)}>办理本批质检</Button>:r.pending>0?"待仓库质检":"已检完";
  return <section ref={sectionRef} tabIndex={-1} className="detail-section" aria-label="退返与质检批次">
    <div className="page-heading"><h3>退返与质检批次</h3>
      <Checkbox checked={only} onChange={v=>{setPage(1);setOnly(v);}}>仅待检</Checkbox></div>
    {error?<Message type="error">{error} <Button text onClick={()=>reload(v=>v+1)}>重试</Button></Message>:<>
      {rows&&!rows.matched&&<Message type="warning">批次与申请累计数量不一致，请核对后再质检。</Message>}
      <Table primaryKey="id" hasBorder={false} dataSource={rows?.items||[]} loading={!rows} className="scroll-table desktop-record-table"
        emptyContent={rows?"没有符合条件的退返批次":"正在读取…"}>
        <Table.Column title="退返批次（北京时间）" width={230} cell={(_,i,r)=><>{name(r)}<small className="code-line">{r.id!=="legacy"&&r.id}</small></>}/>
        <Table.Column title="退返" dataIndex="received" width={58}/><Table.Column title="待检" dataIndex="pending" width={58}/>
        <Table.Column title="已回库" dataIndex="accepted" width={68}/><Table.Column title="已核销" dataIndex="rejected" width={68}/>
        <Table.Column title="退返说明" dataIndex="reason" width={150} cell={v=>v||"未留存"}/>
        <Table.Column title="办理" width={120} cell={(_,i,r)=>handle(r)}/>
      </Table>
      <div className="mobile-record-list">{rows?.items.map(r=><article key={r.id}>
        <strong>{name(r)}</strong><small className="code-line">{r.id!=="legacy"&&r.id}</small>
        <p>退返 {r.received} · 待检 {r.pending} · 已回库 {r.accepted} · 已核销 {r.rejected}</p>
        <p>{r.reason||"退返说明未留存"}</p>{handle(r)}
      </article>)}{!rows?.items.length&&<p>{rows?"没有符合条件的退返批次":"正在读取…"}</p>}</div>
      {rows?.total>20&&<Pagination current={page} pageSize={20} total={rows.total} onChange={setPage}/>}
    </>}
  </section>;
}
