import StatusText from "./StatusText.mjs";
import React, { useEffect, useState } from "react";
import { Button, Table, Pagination, Message, Tab } from "@alifd/next";
import moment from "moment";
import { labels } from "./catalog";
import {checkOutcomes,checkQueuePage,withdrawalSource} from "./PaymentQueue.mjs";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
export default function PaymentChecks({ api, saved, openWithdrawal }) {
  const [loaded, setResult] = useState(null),
    [view,setView]=useState(saved?.view||"pending"),
    [page, setPage] = useState(saved?.page||1),
    [revision, setRevision] = useState(0),
    [loading, setLoading] = useState(false),
    [error, setError] = useState("");
  const result=loaded?.view===view && loaded?.page===page ? loaded : null;
  useEffect(() => {
    let active = true;
    setLoading(true);
    setResult(null);
    setError("");
    api("/payments/checks?page=" + page+"&view="+view)
      .then((r) => {
        if(!active)return;
        checkQueuePage(r,view,page);
        const last=Math.max(1,Math.ceil(r.total/20));
        if(page>last)setPage(last);else setResult(r);
      })
      .catch((e) => {
        if (active) {
          setResult(null);
          setError(e.message);
        }
      })
      .finally(() => active && setLoading(false));
    return () => {
      active = false;
    };
  }, [page, view, revision, api]);
  const source=r=>{const id=withdrawalSource(r,view);return id?<Button text type="primary" className="record-link" onClick={()=>
    openWithdrawal(id,{page,view})}>{r.title || id}</Button>:<span>原提现单待核对</span>;};
  const date = (v) =>
    v ? moment(v).utcOffset(480).format("YYYY-MM-DD HH:mm:ss") : "尚未结束";
  return (
    <>
      <div className="page-heading">
        <div>
          <h1>付款核对记录</h1>
        </div>
        <Button disabled={loading} onClick={() => setRevision((v) => v + 1)}>
          刷新
        </Button>
      </div>
      {error && <Message type="error">{error}</Message>}
      {result && (
        <>
          <dl className="settings-grid">
            <dt>自动核对开关</dt>
            <dd>{result.enabled ? "已开启" : "未开启"}</dd>
            <dt>商户支付配置</dt>
            <dd>
              {result.configured
                ? "基础配置检查通过（不代表商户验收通过）"
                : "未启用或配置不完整，不会访问支付网关"}
            </dd>
            <dt>待核对提现</dt>
            <dd>{result.pending} 笔</dd>
          </dl>
          <Message type="notice">{result.note}</Message>
        </>
      )}
      <section className="table-panel dashboard-table">
        <Tab activeKey={view} onChange={v=>{setPage(1);setView(v);}}>
          <Tab.Item key="pending" title="待核对提现"/><Tab.Item key="history" title="自动查单历史"/>
        </Tab>
        {view==="pending" ? <>
          <Table hasBorder={false} primaryKey="id" loading={loading} className="scroll-table desktop-record-table"
              dataSource={result?.items||[]} emptyContent={error?"读取失败，请重试":"暂无待核对提现"}>
            <Table.Column title="提现单" width={240} cell={(_,i,r)=>source(r)}/>
            <Table.Column title="当前状态" width={150} cell={(_,i,r)=><StatusText value={r.status}/>}/>
            <Table.Column title="更新时间" width={170} cell={(_,i,r)=>date(r.updated_at)}/>
            <Table.Column title="最近自动查单" width={170} cell={(_,i,r)=>r.last_check_at?date(r.last_check_at):"尚无记录"}/>
          </Table>
          <div className="mobile-record-list">
            {!result?.items?.length&&<p>{loading?"正在加载…":error?"读取失败，请重试":"暂无待核对提现"}</p>}
            {result?.items.map(r=><article key={r.id}><div className="mobile-record-heading">{source(r)}<StatusText value={r.status}/></div>
              <p>更新：{date(r.updated_at)}<br/>最近自动查单：{r.last_check_at?date(r.last_check_at):"尚无记录"}</p></article>)}
          </div>
        </> : <>
        <Table
          hasBorder={false}
          fixedHeader
          maxBodyHeight={480}
          className="scroll-table desktop-record-table"
          loading={loading}
          primaryKey="id"
          dataSource={result?.items || []}
          emptyContent={error ? "读取失败，请重试" : "暂无自动核对记录"}
        >
          <Table.Column
            title="提现单"
            width={220}
            cell={(_, i, r) => source(r)}
          />
          <Table.Column
            title="核对前状态"
            dataIndex="before_status"
            width={150}
            cell={(v) => <StatusText value={v} label={labels[v]} />}
          />
          <Table.Column
            title="核对后状态"
            dataIndex="after_status"
            width={150}
            cell={(v) => <StatusText value={v} label={labels[v]} />}
          />
          <Table.Column
            title="结果"
            dataIndex="outcome"
            width={100}
            cell={v=>checkOutcomes[v]||"未知结果，须核对"}
          />
          <Table.Column title="说明" dataIndex="message" width={270} />
          <Table.Column
            title="开始时间"
            dataIndex="started_at"
            width={190}
            cell={date}
          />
          <Table.Column
            title="结束时间"
            dataIndex="finished_at"
            width={190}
            cell={date}
          />
        </Table>
        <div className="mobile-record-list">
          {!result?.items?.length&&<p>{loading?'正在加载…':error?'读取失败，请重试':'暂无自动核对记录'}</p>}
          {result?.items.map(r=><article key={r.id}><div className="mobile-record-heading">{source(r)}<span>{checkOutcomes[r.outcome]||'结果待核对'}</span></div>
            <p>{labels[r.before_status]||'原状态待核对'} → {labels[r.after_status]||'结果待核对'}<br/>{r.message}</p>
            <small>开始：{date(r.started_at)}<br/>结束：{date(r.finished_at)}</small></article>)}
        </div></>}
        {result?.total>20&&<div className="pagination">
          <span>共 {result?.total || 0} 条</span>
          <Pagination
            current={page}
            pageSize={20}
            total={result?.total || 0}
            onChange={setPage}
            disabled={loading}
          />
        </div>}
      </section>
    </>
  );
}
