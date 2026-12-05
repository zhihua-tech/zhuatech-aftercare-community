import StatusText from "./StatusText.mjs";
import React, { useEffect, useState } from "react";
import {
  Button,
  Input,
  Select,
  Table,
  Pagination,
  Message,
  Drawer,
  Dialog,
  Form,
} from "@alifd/next";
import moment from "moment";
import {loadLatestDetail} from "./DetailRequest.mjs";
import {checkedJobDetail} from "./JobDetail.mjs";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
const states = {
  PENDING: "待处理",
  RUNNING: "处理中",
  SUCCEEDED: "已成功",
  FAILED: "失败待处理",
  CANCELLED: "已取消",
  INTERRUPTED: "处理中断",
};
const date = (v) =>
  v ? moment(v).utcOffset(480).format("YYYY-MM-DD HH:mm:ss") : "—";
export default function IntegrationJobs({ api, saved, openRecord }) {
  const [status, setStatus] = useState(saved?.status||""),
    [source, setSource] = useState(saved?.source||""),
    [query, setQuery] = useState(saved?.query||""),
    [page, setPage] = useState(saved?.page||1),
    [revision, setRevision] = useState(0);
  const [result, setResult] = useState(null),
    [loading, setLoading] = useState(false),
    [error, setError] = useState(""),
    [detail, setDetail] = useState(null),
    [target,setTarget] = useState(""),
    [detailError,setDetailError] = useState(""),
    [edit, setEdit] = useState(null),
    [reason, setReason] = useState(""),
    [saving, setSaving] = useState(false),
    [editError, setEditError] = useState("");
  useEffect(() => {
    let active = true;
    setLoading(true);
    setError("");
    api(
      "/integrations/jobs?" +
        new URLSearchParams({ status, source: query, page }),
    )
      .then((r) => {if(active){const last=Math.max(1,Math.ceil(r.total/20));if(page>last)setPage(last);else setResult(r);}})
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
  }, [status, query, page, revision]);
  const request=React.useRef(0);
  const open = id => loadLatestDetail({sequence:request,target:id,
    onStart:id=>{setTarget(id);setDetail(null);setDetailError("");setEdit(null);},
    load:async id=>checkedJobDetail(await api("/integrations/jobs/"+id),id),
    onSuccess:setDetail,onFailure:e=>setDetailError(e.message)});
  const close=()=>{if(!edit&&!saving){request.current++;setTarget("");setDetail(null);setDetailError("");}};
  useEffect(()=>{if(saved?.jobId)open(saved.jobId);return ()=>{request.current++;};},[]);
  const outcome=r=>({DUPLICATE:"重复事件，已去重",UPDATED:"已更新",CREATED:"已创建"})[r.outcome]||"—";
  const original=r=>r.id?<Button text type="primary" className="record-link"
    onClick={()=>openRecord(r.kind,r.id,{page,status,source,query,jobId:detail.item.id})}>{r.title}</Button>:"原单不可用";
  const choose = (action) => {
    setEdit(action);
    setReason("");
    setEditError("");
  };
  const submit = async () => {
    if(saving || !edit || !detail || detail.item.id!==target)return;
    if (!reason.trim()) {
      setEditError("请填写处理说明");
      return;
    }
    setSaving(true);
    setEditError("");
    try {
      await api("/integrations/jobs/" + detail.item.id + "/" + edit, {
        version: detail.item.version,
        reason,
      });
      setEdit(null);
      await open(detail.item.id);
      setRevision((v) => v + 1);
    } catch (e) {
      setEditError(e.message);
    } finally {
      setSaving(false);
    }
  };
  return (
    <>
      <div className="page-heading">
        <div>
          <h1>接口接入任务</h1>
        </div>
        <Button onClick={() => setRevision((v) => v + 1)} disabled={loading}>
          刷新
        </Button>
      </div>
      <div className="filters">
        <Input
          aria-label="接入来源"
          value={source}
          onChange={setSource}
          placeholder="来源名称（精确匹配）"
          maxLength={80}
        />
        <Select
          aria-label="接入任务状态"
          value={status}
          onChange={(v) => {
            setStatus(v);
            setPage(1);
          }}
          dataSource={[
            { value: "", label: "全部状态" },
            ...Object.entries(states)
              .filter(([v]) => v !== "INTERRUPTED")
              .map(([value, label]) => ({ value, label })),
          ]}
        />
        <Button
          type="primary"
          onClick={() => {
            setQuery(source);
            setPage(1);
          }}
        >
          查询
        </Button>
      </div>
      {error && <Message type="error">{error}</Message>}
      <Table
        hasBorder={false}
        loading={loading}
        fixedHeader
        maxBodyHeight={520}
        className="scroll-table"
        primaryKey="id"
        dataSource={result?.items || []}
        emptyContent={
          error
            ? "读取失败，请重试"
            : "暂无接入批次。外部系统通过签名接口提交后将在此显示。"
        }
      >
        <Table.Column
          title="批次编号"
          dataIndex="request_key"
          width={220}
          cell={(v, i, r) => (
            <Button text type="primary" onClick={() => open(r.id)}>
              {v}
            </Button>
          )}
        />
        <Table.Column title="来源" dataIndex="source" width={160} />
        <Table.Column
          title="状态"
          dataIndex="status"
          width={120}
          cell={(v) => <StatusText value={v} label={states[v]} />}
        />
        <Table.Column title="处理次数" dataIndex="attempts" width={90} />
        <Table.Column title="最近错误" dataIndex="error_text" width={320} />
        <Table.Column
          title="更新时间"
          dataIndex="updated_at"
          width={190}
          cell={date}
        />
      </Table>
      <div className="pagination">
        <span>共 {result?.total || 0} 条</span>
        <Pagination
          current={page}
          pageSize={20}
          total={result?.total || 0}
          onChange={setPage}
          disabled={loading}
        />
      </div>
      {target && (
        <Drawer
          visible
          title={detail?"接入批次：" + detail.item.request_key:"接入批次详情"}
          width="min(960px, 100vw)"
          className="record-drawer"
          onClose={close}
        >
          {!detail && (detailError?<Message type="error">{detailError} <Button text onClick={()=>open(target)}>重新读取</Button></Message>:<p role="status">正在读取批次…</p>)}
          {detail && <>
          <dl className="settings-grid">
            <dt>接入来源</dt>
            <dd>{detail.item.source}</dd>
            <dt>处理状态</dt>
            <dd><StatusText value={detail.item.status} label={states[detail.item.status]} /></dd>
            <dt>处理次数</dt>
            <dd>{detail.item.attempts} / 10</dd>
            <dt>创建时间</dt>
            <dd>{date(detail.item.created_at)}</dd>
          </dl>
          {detail.item.error_text && (
            <Message type="error">{detail.item.error_text}</Message>
          )}
          {detail.inputVerified===false&&<Message type="warning">原始报文与留存摘要或批次归属不符，不能重试。请联系接入方核对原批次。</Message>}
          {detail.receiptIncomplete&&detail.inputVerified!==false&&<Message type="warning">本批处理回执不完整，请核对处理记录；不能凭此页确认原单。</Message>}
          <div className="action-bar">
            {(detail.item.status === "FAILED" ||
              detail.item.status === "PENDING" ||
              (detail.item.status === "RUNNING" &&
                detail.item.lease_until < Date.now())) &&
              detail.inputVerified!==false && detail.item.attempts < 10 && (
                <Button type="primary" onClick={() => choose("retry")}>
                  重新处理
                </Button>
              )}
            {(["FAILED", "PENDING"].includes(detail.item.status)||detail.exhaustedLease) && (
              <Button onClick={() => choose("cancel")}>取消批次</Button>
            )}
            <Button onClick={() => open(detail.item.id)}>刷新详情</Button>
          </div>
          {detail.exhaustedLease&&<Message type="warning">第 10 次处理已超时，不能再重试。请核对来源记录，确认后取消批次。</Message>}
          <section className="detail-section">
            <h3>业务处理结果</h3>
            <Table
              hasBorder={false}
              primaryKey="eventNo"
              className="scroll-table desktop-record-table"
              dataSource={detail.records || []}
              emptyContent="尚无成功结果"
            >
              <Table.Column title="外部编号" dataIndex="externalId" />
              <Table.Column title="本批处理" cell={(_,i,r)=>outcome(r)} />
              <Table.Column title="业务单据" cell={(_,i,r)=>original(r)} />
              <Table.Column title="当前业务状态" cell={(_,i,r)=><StatusText value={r.status}/>} />
            </Table>
            <div className="mobile-record-list">
              {detail.records?.length?detail.records.map(r=><article key={r.eventNo}>
                <div className="mobile-record-heading">{original(r)}<StatusText value={r.status}/></div>
                <p>第 {r.eventNo} 条 · {r.externalId} · {outcome(r)}</p></article>):<p>尚无成功结果</p>}
            </div>
          </section>
          <section className="detail-section">
            <h3>处理记录</h3>
            <Table
              hasBorder={false}
              className="scroll-table"
              primaryKey="id"
              dataSource={detail.attempts}
              emptyContent="尚未处理"
            >
              <Table.Column title="次数" dataIndex="attempt_no" width={70} />
              <Table.Column
                title="状态"
                dataIndex="status"
                width={120}
                cell={(v) => <StatusText value={v} label={states[v]} />}
              />
              <Table.Column
                title="开始时间"
                dataIndex="started_at"
                width={180}
                cell={date}
              />
              <Table.Column
                title="结束时间"
                dataIndex="finished_at"
                width={180}
                cell={date}
              />
              <Table.Column title="错误" dataIndex="error_text" width={280} />
            </Table>
          </section>
          <section className="detail-section">
            <h3>原始业务数据</h3>
            {detail.inputVerified===false?<p>原文未通过核对，不予展示。</p>:<pre>{JSON.stringify(detail.input, null, 2)}</pre>}
          </section>
          </>}
        </Drawer>
      )}
      {edit && (
        <Dialog
          visible
          title={edit === "retry" ? "重新处理接入批次" : "取消接入批次"}
          onClose={() => !saving && setEdit(null)}
          onCancel={() => !saving && setEdit(null)}
          onOk={submit}
          okProps={{ loading: saving }}
          cancelProps={{ disabled: saving }}
          style={{ width: 560, maxWidth: "95vw" }}
        >
          {editError && <Message type="error">{editError}</Message>}
          <Form component="div" field={false}>
            <Form.Item label="处理说明" asterisk>
              <Input.TextArea
                aria-label="接入处理说明"
                value={reason}
                onChange={setReason}
                maxLength={1000}
                rows={4}
              />
            </Form.Item>
          </Form>
        </Dialog>
      )}
    </>
  );
}
