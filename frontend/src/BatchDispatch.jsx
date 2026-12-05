import React, { useEffect, useState } from "react";
import {
  Button,
  Input,
  Table,
  Pagination,
  Message,
  Dialog,
  Form,
  Tab,
  Checkbox,
} from "@alifd/next";
import RecordSelect from "./RecordSelect";
import { labels } from "./catalog";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
export default function BatchDispatch({ api, saved, openOrder }) {
  const [query, setQuery] = useState(saved?.query||""),
    [search, setSearch] = useState(saved?.search||""),
    [view,setView]=useState(saved?.view||"ALL");
  const [page, setPage] = useState(saved?.page||1),
    [revision, setRevision] = useState(0);
  const [result, setResult] = useState(null),
    [selected, setSelected] = useState([]);
  const [loading, setLoading] = useState(false),
    [error, setError] = useState("");
  const [dialog, setDialog] = useState(false),
    [engineer, setEngineer] = useState("");
  const [reason, setReason] = useState(""),
    [saving, setSaving] = useState(false),
    [saveError, setSaveError] = useState("");
  const [success, setSuccess] = useState("");
  useEffect(() => {
    let active = true;
    setLoading(true);
    setError("");
    setResult(null);
    setSelected([]);
    api(
      "/orders/dispatch-queue?" +
        new URLSearchParams({ page, q: search, view }),
    )
      .then((r) => {if(active){const last=Math.max(1,Math.ceil(r.total/20));if(page>last)setPage(last);else setResult(r);}})
      .catch((e) => active && setError(e.message))
      .finally(() => active && setLoading(false));
    return () => {
      active = false;
    };
  }, [page, search, view, revision, api]);
  const orderLink=r=><Button text type="primary" className="record-link" onClick={()=>openOrder(r.id,{page,view,query,search})}>{r.title}</Button>;
  const slot=r=>[r.data.appointmentStart,r.data.appointmentEnd].filter(Boolean).map(t=>String(t).replace("T"," ")).join(" 至 ")||"尚未登记预约";
  const returned=r=>r.data.lastDeclineReason|| (r.data.declineCount ? "未留存说明" : "—");
  const rows = (result?.items || []).filter((r) => selected.includes(r.id));
  const sameSupplier = new Set(rows.map((r) => r.supplier)).size === 1;
  const refresh = () => {
    setSelected([]);
    setRevision((r) => r + 1);
  };
  const close = () => {
    if (!saving) setDialog(false);
  };
  async function submit() {
    if (saving || !rows.length || !sameSupplier || !engineer || !reason.trim())
      return;
    setSaving(true);
    setSaveError("");
    try {
      const value = await api("/orders/batch-assign", {
        reason: reason.trim(),
        assignments: rows.map((r) => ({
          orderId: r.id,
          version: r.version,
          engineerId: engineer,
        })),
      });
      setSuccess(
        `已派发 ${value.count} 条工单，等待工程师接单。每条工单均保留派单审计记录。`,
      );
      setDialog(false);
      refresh();
    } catch (e) {
      setSaveError(e.message);
    } finally {
      setSaving(false);
    }
  }
  return (
    <>
      <div className="page-heading">
        <div>
          <h1>批量派单</h1>
          <p>
            选择本页同一服务商的待派单工单，统一分配工程师；任一条校验失败，整批不生效。
          </p>
        </div>
        <Button
          onClick={() => {
            location.hash = "orders";
          }}
        >
          返回工单列表
        </Button>
      </div>
      {success && (
        <Message type="success" closeable onClose={() => setSuccess("")}>
          {success}
        </Message>
      )}
      <div className="table-panel">
        <Tab activeKey={view} onChange={key=>{if(!dialog){setSelected([]);setView(key);setPage(1);}}}>
          <Tab.Item key="ALL" title="全部待派"/><Tab.Item key="RETURNED" title="退回待重派"/>
        </Tab>
        <div className="filters">
          <Input
            aria-label="查询待派单工单"
            placeholder="工单名称、服务商、设备序列号"
            value={query}
            onChange={setQuery}
            onPressEnter={() => {
              setPage(1);
              setSearch(query);
              refresh();
            }}
            disabled={dialog}
          />
          <Button
            type="primary"
            disabled={dialog}
            onClick={() => {
              setPage(1);
              setSearch(query);
              refresh();
            }}
          >
            查询
          </Button>
          <Button
            disabled={dialog}
            onClick={() => {
              setQuery("");
              setSearch("");
              setPage(1);
              refresh();
            }}
          >
            重置
          </Button>
          <div className="spacer" />
          <Button disabled={dialog} onClick={refresh}>
            刷新
          </Button>
          <Button
            type="primary"
            disabled={loading || !rows.length || !sameSupplier || dialog}
            onClick={() => {
              setEngineer("");
              setReason("");
              setSaveError("");
              setDialog(true);
            }}
          >
            派单（{rows.length}）
          </Button>
        </div>
        {error && (
          <Message type="error">
            {error}{" "}
            <Button text type="primary" onClick={refresh}>
              重试
            </Button>
          </Message>
        )}
        {rows.length > 0 && !sameSupplier && (
          <Message type="warning">
            所选工单属于不同服务商，请分批选择。同一批次不能跨服务商分配工程师。
          </Message>
        )}
        <Table
          dataSource={result?.items || []}
          primaryKey="id"
          hasBorder={false}
          className="scroll-table desktop-record-table"
          fixedHeader
          maxBodyHeight={560}
          loading={loading}
          emptyContent={
            loading
              ? "正在加载…"
              : error
                ? "查询失败，请重试"
                : "没有待派单工单"
          }
          rowSelection={{
            selectedRowKeys: selected,
            onChange: (keys) => {
              if (!loading && !dialog) setSelected(keys);
            },
            getProps: () => ({ disabled: loading || dialog }),
            columnProps: () => ({ width: 44 }),
          }}
        >
          <Table.Column
            title="工单"
            width={280}
            cell={(_, i, r) => orderLink(r)}
          />
          <Table.Column title="服务商" dataIndex="supplier" width={170} />
          <Table.Column
            title="优先级"
            width={90}
            cell={(_, i, r) =>
              labels[r.data.priority] || r.data.priority || "—"
            }
          />
          <Table.Column
            title="上门预约（北京时间）"
            width={300}
            cell={(_, i, r) => slot(r)}
          />
          <Table.Column
            title="最近退回原因" width={220} cell={(_,i,r)=>returned(r)}
          />
          <Table.Column
            title="故障描述"
            width={280}
            cell={(_, i, r) => r.data.problem || "—"}
          />
        </Table>
        <div className="mobile-record-list">
          {!result?.items.length&&<p role="status">{loading?"正在加载…":error?"查询失败，请重试":"没有待派单工单"}</p>}
          {result?.items.map(r=><article key={r.id}>
            <div className="mobile-record-heading">{orderLink(r)}
              <Checkbox aria-label={"选择"+r.title} checked={selected.includes(r.id)} disabled={loading||dialog}
                onChange={v=>setSelected(old=>v?[...new Set([...old,r.id])]:old.filter(id=>id!==r.id))}/></div>
            <p>{r.supplier} · {labels[r.data.priority]||r.data.priority||"未登记优先级"}<br/>{slot(r)}</p>
            {(r.data.lastDeclineReason||r.data.declineCount>0)&&<p>最近退回：{returned(r)}</p>}
          </article>)}
        </div>
        <div className="pagination">
          <span>
            待派单 {result?.total || 0} 条 · 仅选择当前页，翻页清空选择
          </span>
          <Pagination
            current={page}
            pageSize={20}
            total={result?.total || 0}
            disabled={loading || dialog}
            onChange={(v) => {
              setSelected([]);
              setPage(v);
            }}
          />
        </div>
      </div>
      <Dialog
        title="确认批量派单"
        visible={dialog}
        className="editor"
        style={{ width: "min(780px, 95vw)" }}
        shouldLockScroll
        onClose={close}
        closeable={!saving}
        footer={
          <>
            <Button disabled={saving} onClick={close}>
              取消
            </Button>
            <Button
              type="primary"
              loading={saving}
              disabled={
                saving ||
                !engineer ||
                !reason.trim() ||
                !sameSupplier ||
                !rows.length
              }
              onClick={submit}
            >
              确认派单
            </Button>
          </>
        }
      >
        {saveError && <Message type="error">{saveError}</Message>}
        <p>
          服务商：{rows[0]?.supplier} · 共 {rows.length} 条工单
        </p>
        <Table
          dataSource={rows}
          primaryKey="id"
          hasBorder={false}
          className="scroll-table"
          fixedHeader
          maxBodyHeight={230}
        >
          <Table.Column title="待分配工单" dataIndex="title" width={300} />
          <Table.Column
            title="预约时段（北京时间）"
            width={280}
            cell={(_, i, r) => r.data.appointmentStart
              ? [r.data.appointmentStart, r.data.appointmentEnd].map(t=>t?.replace("T"," ") || "—").join(" 至 ")
              : "未登记"}
          />
        </Table>
        <Form fullWidth labelAlign="top">
          <Form.Item label="接单工程师（必填）">
            <RecordSelect
              kind="engineers"
              purpose="batch"
              orderIds={rows.map(r=>r.id).join(",")}
              value={engineer}
              onChange={setEngineer}
              api={api}
              label="批量派单工程师"
              disabled={saving}
            />
          </Form.Item>
          <Form.Item label="派单说明（必填）">
            <Input.TextArea
              aria-label="批量派单说明"
              value={reason}
              onChange={setReason}
              maxLength={1000}
              rows={3}
              disabled={saving}
            />
          </Form.Item>
        </Form>
        <p className="muted">
          提交时再次校验账号、服务商、预约冲突和工单版本。已有发货或处理中工单不进入此列表；相关交接请使用工单交接功能。
        </p>
      </Dialog>
    </>
  );
}
