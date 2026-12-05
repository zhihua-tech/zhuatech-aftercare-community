// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
import React, {useEffect, useState} from "react";
import {Button, Message, Pagination, Table} from "@alifd/next";

export default function OrderShipments({api, order, open, disabled}) {
  const [page,setPage]=useState(1), [revision,reload]=useState(0);
  const [result,setResult]=useState(null), [error,setError]=useState("");
  useEffect(()=>{
    let active=true;
    setResult(null);setError("");
    api("/orders/"+order.id+"/shipments?page="+page)
      .then(r=>{if(active)setResult(r);}).catch(e=>{if(active)setError(e.message);});
    return ()=>{active=false;};
  },[api,order.id,order.version,page,revision]);
  const time=value=>new Date(value).toLocaleString("zh-CN",{timeZone:"Asia/Shanghai",hour12:false});
  const empty=result?"暂无可查看的发货批次；历史发货可查备件流水":"正在加载…";
  const partLink=row=><Button text type="primary" disabled={disabled} onClick={()=>open(row.partId,"parts")}>{row.partTitle}</Button>;
  return <section className="detail-section" aria-label="工单发货明细">
    <div className="page-heading"><h3>工单发货明细</h3>
      <Button text type="primary" onClick={()=>reload(v=>v+1)}>刷新物流</Button></div>
    {error ? <Message type="error">{error}</Message> : <>
    <Table dataSource={result?.items||[]} primaryKey="id" hasBorder={false} className="scroll-table desktop-record-table"
        loading={!result} emptyContent={empty}>
      <Table.Column title="备件申请" width={205} cell={(_,i,row)=>partLink(row)}/>
      <Table.Column title="数量" width={65} dataIndex="quantity"/>
      <Table.Column title="承运商 / 运单号" width={195} cell={(_,i,row)=><>{row.carrier||"未登记承运商"}<small className="code-line">{row.tracking}</small></>}/>
      <Table.Column title="发货时间（北京时间）" width={165} cell={(_,i,row)=>time(row.shippedAt)}/>
    </Table>
    <div className="mobile-record-list">
      {!result?.items.length&&<p role="status">{empty}</p>}
      {result?.items.map(row=><article key={row.id}>{partLink(row)}
        <p>{time(row.shippedAt)} · 发货 {row.quantity} 件</p>
        <span>{row.carrier||"未登记承运商"}</span><small className="code-line">{row.tracking}</small>
      </article>)}
    </div></>}
    {result?.total>20&&<div className="pagination"><span>共 {result.total} 批</span><Pagination current={page} total={result.total} pageSize={20} onChange={setPage}/></div>}
  </section>;
}
