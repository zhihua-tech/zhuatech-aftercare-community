// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
import React,{useEffect,useState} from "react";
import {Button,Message,Pagination,Table} from "@alifd/next";

export default function StockReservations({stock,api,open,disabled}){
  const [page,setPage]=useState(1),[revision,refresh]=useState(0);
  const [result,setResult]=useState(null),[error,setError]=useState("");
  useEffect(()=>{
    let active=true;setResult(null);setError("");
    api("/stock/"+encodeURIComponent(stock.id)+"/reservations?page="+page)
      .then(data=>{
        if(!active)return;
        const last=Math.max(1,Math.ceil(data.total/20));
        if(page>last)setPage(last);else setResult(data);
      }).catch(e=>{if(active)setError(e.message);});
    return ()=>{active=false;};
  },[api,stock.id,stock.version,page,revision]);
  const link=(row,kind)=>kind==="orders" && !row.orderId ? "未找到原工单" :
    <Button text type="primary" className="record-link" disabled={disabled} onClick={()=>open(kind==="parts"?row.id:row.orderId,kind)}>
      {kind==="parts"?row.title:row.orderTitle}</Button>;
  const empty=result?"暂无未发预占":"正在加载…";
  return <section className="detail-section" aria-label="库存预占明细">
    <div className="page-heading"><h3>库存预占明细</h3><Button text type="primary" onClick={()=>refresh(v=>v+1)}>刷新明细</Button></div>
    {error?<Message type="error">{error}</Message>:<>
      {result && (result.problem?<Message type="warning">{result.problem}</Message>:<p>已审核未发：{result.expected} 件</p>)}
      <Table hasBorder={false} className="scroll-table desktop-record-table" primaryKey="id"
        dataSource={result?.items||[]} loading={!result} emptyContent={empty}>
        <Table.Column title="备件申请" width={210} cell={(_,i,r)=>link(r,"parts")}/>
        <Table.Column title="来源工单" width={210} cell={(_,i,r)=>link(r,"orders")}/>
        <Table.Column title="已批未发（件）" width={105} cell={(_,i,r)=>r.remaining??"待核对"}/>
      </Table>
      <div className="mobile-record-list">
        {!result?.items.length&&<p role="status">{empty}</p>}
        {result?.items.map(r=><article key={r.id}><div className="mobile-record-heading">{link(r,"parts")}<strong>{r.remaining==null?"待核对":r.remaining+" 件"}</strong></div>
          来源工单：{link(r,"orders")}</article>)}
      </div>
      {result?.total>20&&<div className="pagination"><span>共 {result.total} 笔</span>
        <Pagination current={page} total={result.total} pageSize={20} onChange={setPage}/></div>}
    </>}
  </section>;
}
