import StatusText from "./StatusText.mjs";
import React, { useEffect, useRef, useState } from "react";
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
  Checkbox,
  Timeline,
} from "@alifd/next";
import RecordSelect from "./RecordSelect";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
const states = {
  REQUESTED: "待原工程师移交",
  WAIT_RECEIPT: "待新工程师接收",
  DISPUTED: "接收有异议，待收回确认",
  COMPLETE: "已完成交接",
  CANCELLED: "已撤销交接",
  REJECTED: "原工程师已拒绝",
};
const actions = {
  RELEASE: "确认移交",
  ACCEPT: "确认接收并接管工单",
  DECLINE: "拒绝移交",
  CANCEL: "撤销未移交申请",
  DISPUTE: "拒收并确认未持有交接实物",
  RECALL: "确认已收回全部交接实物",
};
const when = (v) =>
  v
    ? new Date(v).toLocaleString("zh-CN", {
        timeZone: "Asia/Shanghai",
        hour12: false,
      })
    : "—";
function warehousePending(line) {
  const counts = [line.returned, line.restocked, line.writtenOff];
  if (!counts.every(v => Number.isSafeInteger(v) && v >= 0)) return "待核对";
  const pending = counts[0] - counts[1] - counts[2];
  return pending >= 0 ? pending : "待核对";
}
export default function OrderHandovers({ api, user, recordId }) {
  const orderId =
    new URLSearchParams(location.hash.split("?")[1] || "").get("order") || "";
  const [page, setPage] = useState(1),
    [status, setStatus] = useState(""),
    [revision, setRevision] = useState(0);
  const [result, setResult] = useState(null),
    [loading, setLoading] = useState(false),
    [error, setError] = useState("");
  const [detail, setDetail] = useState(null),
    [detailId, setDetailId] = useState(""),
    [detailLoading, setDetailLoading] = useState(false),
    [detailError, setDetailError] = useState(""),
    [source, setSource] = useState(null),
    [sourceError, setSourceError] = useState(""),
    [creating, setCreating] = useState(false),
    [action, setAction] = useState("");
  const [form, setForm] = useState({}),
    [reason, setReason] = useState(""),
    [acknowledged, setAcknowledged] = useState(false),
    [saving, setSaving] = useState(false),
    [saveError, setSaveError] = useState("");
  const requestVersion = useRef(0);
  useEffect(
    () => () => {
      requestVersion.current++;
    },
    [],
  );
  useEffect(() => {
    let active = true;
    setLoading(true);
    setError("");
    setResult(null);
    api("/handovers?" + new URLSearchParams({ page, status, orderId }))
      .then((x) => active && setResult(x))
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
  }, [page, status, revision, orderId]);
  useEffect(() => {
    setSource(null);
    setSourceError("");
    if (!orderId) {
      return;
    }
    let active = true;
    api(`/entities/orders/${orderId}`)
      .then((x) => active && setSource({...x.item, noNewHandover:x.workflow?.blockedActions?.includes("CREATE_HANDOVER")}))
      .catch((e) => active && setSourceError(e.message));
    return () => {
      active = false;
    };
  }, [orderId, revision]);
  const open = async (id) => {
    const token = ++requestVersion.current;
    setDetailId(id);
    setDetail(null);
    setDetailLoading(true);
    setDetailError("");
    try {
      const next = await api("/handovers/" + id);
      if (token === requestVersion.current) setDetail(next);
    } catch (e) {
      if (token === requestVersion.current) setDetailError(e.message);
    } finally {
      if (token === requestVersion.current) setDetailLoading(false);
    }
  };
  useEffect(() => {
    if (recordId) open(recordId);
  }, [recordId]);
  const change = (key, value) => setForm((v) => ({ ...v, [key]: value }));
  const beginCreate = () => {
    setForm({ engineerId: "", progress: "", reason: "" });
    setSaveError("");
    setCreating(true);
  };
  const beginAction = (key) => {
    setAction(key);
    setReason("");
    setAcknowledged(false);
    setSaveError("");
  };
  const submit = async () => {
    if (
      creating &&
      (!form.engineerId || !form.progress?.trim() || !form.reason?.trim())
    ) {
      setSaveError("请填写接收工程师、工作进度及交接原因");
      return;
    }
    if (
      !creating &&
      (!reason.trim() ||
        (["RELEASE", "ACCEPT", "DISPUTE", "RECALL"].includes(action) &&
          !acknowledged))
    ) {
      setSaveError("请填写处理说明，并完成所需核对确认");
      return;
    }
    setSaving(true);
    setSaveError("");
    try {
      const next = creating
        ? await api("/handovers", {
            ...form,
            orderId: source.id,
            version: source.version,
          })
        : await api(`/handovers/${detail.item.id}/${action}`, {
            version: detail.item.version,
            reason,
            acknowledged,
          });
      setCreating(false);
      setAction("");
      setRevision((v) => v + 1);
      await open(next.id);
      Message.success("交接记录已更新");
    } catch (e) {
      setSaveError(e.message);
    } finally {
      setSaving(false);
    }
  };
  const item = detail?.item,
    data = item?.data || {};
  const sender = item?.owner === user.id && user.role === "ENGINEER",
    receiver = data.incomingEngineerId === user.id && user.role === "ENGINEER",
    manager = ["ADMIN", "DISPATCHER"].includes(user.role);
  const available = [];
  if (item?.status === "REQUESTED") {
    if (sender) {
      if (!detail.releaseBlocked && !detail.partsBlocker) available.push("RELEASE");
      available.push("DECLINE");
    }
    if (manager) available.push("CANCEL");
  }
  if (item?.status === "WAIT_RECEIPT" && receiver) {
    if (!detail.partsBlocker) available.push("ACCEPT");
    available.push("DISPUTE");
  }
  if (item?.status === "DISPUTED" && sender) available.push("RECALL");
  return (
    <>
      <div className="page-heading">
        <div>
          <h1>工单交接</h1>
          <p>
            交接工作进度和关联备件责任；双方确认后转移办理权限，不重复扣减库存。
          </p>
        </div>
        {manager &&
          source &&
          ["ACCEPTED", "IN_PROGRESS", "WAITING_PARTS"].includes(
            source.status,
          ) &&
          !source.noNewHandover && !source.data.pendingHandoverId && (
            <Button type="primary" onClick={beginCreate}>
              发起交接
            </Button>
          )}
      </div>
      {source && (
        <Message type="notice">
          关联工单：
          <Button
            text
            type="primary"
            onClick={() => {
              location.hash = "#orders?record=" + source.id;
            }}
          >
            {source.title}
          </Button>
          。交接期间不能同时处理工单、消耗备件或质检。
        </Message>
      )}
      {sourceError && (
        <Message type="error">
          关联工单读取失败：{sourceError}。
          <Button text onClick={() => setRevision((v) => v + 1)}>
            重新读取工单
          </Button>
        </Message>
      )}
      {!orderId && manager && (
        <p className="muted">请从工单详情的“办理工单交接”进入并发起申请。</p>
      )}
      <div className="filters">
        <Select
          aria-label="交接状态"
          value={status}
          dataSource={[
            { value: "", label: "全部交接状态" },
            ...Object.entries(states).map(([value, label]) => ({
              value,
              label,
            })),
          ]}
          onChange={(v) => {
            setStatus(v);
            setPage(1);
          }}
        />
        <Button onClick={() => setRevision((v) => v + 1)} disabled={loading}>
          刷新交接
        </Button>
        {orderId && (
          <Button
            onClick={() => {
              location.hash = "#handovers";
              location.reload();
            }}
          >
            查看全部交接
          </Button>
        )}
      </div>
      {error && <Message type="error">{error}</Message>}
      <Table
        dataSource={result?.items || []}
        loading={loading}
        hasBorder={false}
        fixedHeader
        maxBodyHeight={480}
        className="scroll-table desktop-record-table"
        primaryKey="id"
        emptyContent={error ? "交接读取失败，请刷新重试" : "暂无交接记录"}
      >
        <Table.Column
          title="工单 / 交接"
          width={250}
          cell={(_, i, x) => (
            <Button text type="primary" onClick={() => open(x.id)}>
              {x.title}
            </Button>
          )}
        />
        <Table.Column
          title="状态"
          width={185}
          cell={(_, i, x) => <StatusText value={x.status} label={states[x.status]} />}
        />
        <Table.Column
          title="原工程师"
          width={130}
          cell={(_, i, x) => x.data.outgoingEngineerName}
        />
        <Table.Column
          title="接收工程师"
          width={130}
          cell={(_, i, x) => x.data.incomingEngineerName}
        />
        <Table.Column
          title="创建时间"
          width={190}
          cell={(_, i, x) => when(x.createdAt)}
        />
      </Table>
      <div className="mobile-record-list">{(result?.items||[]).map(row=><article key={row.id}>
        <Button text type="primary" onClick={()=>open(row.id)}>{row.title}</Button>
        <p><StatusText value={row.status} label={states[row.status]}/></p>
        <p>移交：{row.data.outgoingEngineerName} · 接收：{row.data.incomingEngineerName}</p>
        <small>{when(row.createdAt)}</small>
      </article>)}{!result?.items?.length&&<p>{error?"交接读取失败":loading?"正在读取交接…":"暂无交接记录"}</p>}</div>
      <div className="pagination">
        <span>{error ? "查询未完成" : `共 ${result?.total || 0} 条交接`}</span>
        <Pagination
          current={page}
          total={result?.total || 0}
          pageSize={20}
          onChange={setPage}
          disabled={loading || Boolean(error)}
        />
      </div>
      <Drawer
        title={item?.title || "交接详情"}
        visible={!!detailId}
        style={{ width: "min(880px, 100vw)" }}
        className="record-drawer"
        shouldLockScroll
        closeMode={saving || action ? [] : ["close", "esc", "mask"]}
        onClose={() => {
          if (!saving && !action) {
            requestVersion.current++;
            setDetail(null);
            setDetailId("");
          }
        }}
      >
        {detailLoading && <p className="muted">正在读取交接详情…</p>}
        {detailError && (
          <Message type="error">
            交接详情读取失败：{detailError}。
            <Button text onClick={() => open(detailId)}>
              重试交接详情
            </Button>
          </Message>
        )}
        {item && (
          <>
            <p>
              <StatusText value={item.status} label={states[item.status]} /> · 版本 {item.version}
            </p>
            <Message type="notice">{data.settlementNotice}</Message>
            {detail.partsBlocker && <Message type="warning">{detail.partsBlocker}</Message>}
            {detail.releaseBlocked ? <Message type="warning">接收工程师当前不可接单，请勿移交实物。原工程师可退回，调度可撤销后重新选择接收人。</Message>
              : detail.handlerDisabled && <Message type="warning">本环节的工程师账号已停用。请调度核对实物和人员；待移交的申请可撤销，已移交的不得代签接收或自动解冻。</Message>}
            <div className="action-bar">
              {available.map((key) => (
                <Button
                  key={key}
                  type={
                    key === "RELEASE" || key === "ACCEPT" ? "primary" : "normal"
                  }
                  onClick={() => beginAction(key)}
                >
                  {actions[key]}
                </Button>
              ))}
              {item.status === "COMPLETE" && (manager || receiver) && (
                <Button
                  onClick={() => {
                    location.hash = "#orders?record=" + data.orderId;
                  }}
                >
                  办理交接后的工单
                </Button>
              )}
            </div>
            <dl className="settings-grid">
              <dt>原工程师</dt>
              <dd>{data.outgoingEngineerName}</dd>
              <dt>接收工程师</dt>
              <dd>{data.incomingEngineerName}</dd>
              <dt>交接原因</dt>
              <dd>{data.reason}</dd>
              <dt>工作进度 / 待办事项</dt>
              <dd className="long-text">{data.progress}</dd>
              <dt>最近处理说明</dt>
              <dd className="long-text">{data.lastReason}</dd>
              <dt>移交确认时间</dt>
              <dd>{when(data.releasedAt)}</dd>
              <dt>接收时间</dt>
              <dd>{when(data.receivedAt)}</dd>
            </dl>
            <h2>备件清单快照</h2>
            <p className="muted">
              待交实物 = 已发货 − 已使用 −
              已退返。待检退件留在仓库；未发申请及历史消耗一并保留责任记录。本次只支持整单交接，不支持部分实物接收。
            </p>
            <Table
              dataSource={data.parts || []}
              hasBorder={false}
              className="scroll-table desktop-record-table"
              primaryKey="id"
              emptyContent="本工单没有需交接的备件申请"
            >
              <Table.Column title="备件申请" dataIndex="title" width={200} />
              <Table.Column title="物料" dataIndex="sku" width={150} />
              <Table.Column title="申请" dataIndex="requested" width={75} />
              <Table.Column title="已发" dataIndex="shipped" width={75} />
              <Table.Column title="已用" dataIndex="used" width={75} />
              <Table.Column title="已退" dataIndex="returned" width={75} />
              <Table.Column title="仓库待检" width={85} cell={(_,i,r)=>warehousePending(r)} />
              <Table.Column
                title="待交实物"
                dataIndex="handoverQuantity"
                width={100}
              />
            </Table>
            <div className="mobile-record-list">{(data.parts||[]).map(r=><article key={r.id}>
              <strong>{r.title}</strong><p>{r.sku} · 申请 {r.requested} · 已发 {r.shipped}</p>
              <p>已用 {r.used} · 已退 {r.returned}</p><p>工程师待交 {r.handoverQuantity} · 仓库待检 {warehousePending(r)}</p>
            </article>)}{!data.parts?.length&&<p>本工单没有需交接的备件申请</p>}</div>
            <h2>交接记录</h2>
            <Timeline>
              {detail.history.map((h) => (
                <Timeline.Item
                  key={h.id}
                  title={
                    actions[h.action.replace("HANDOVER_", "")] ||
                    (h.action === "CREATE_handovers"
                      ? "创建交接申请"
                      : h.action)
                  }
                  content={h.actor_name}
                  time={when(h.created_at)}
                />
              ))}
            </Timeline>
          </>
        )}
      </Drawer>
      <Dialog
        title={creating ? "发起工单交接" : actions[action]}
        visible={creating || !!action}
        onOk={submit}
        onCancel={() => {
          if (!saving) {
            setCreating(false);
            setAction("");
          }
        }}
        onClose={() => {
          if (!saving) {
            setCreating(false);
            setAction("");
          }
        }}
        okProps={{ loading: saving }}
        cancelProps={{ disabled: saving }}
        closeMode={saving ? [] : ["esc", "close"]}
        style={{ width: "min(620px, 95vw)" }}
      >
        {saveError && <Message type="error">{saveError}</Message>}
        {creating ? (
          <Form>
            <Form.Item label="接收工程师" required>
              <RecordSelect
                api={api}
                kind="engineers"
                purpose="handover"
                recordId={source?.id}
                value={form.engineerId}
                onChange={(v) => change("engineerId", v)}
                label="接收工程师"
                disabled={saving}
              />
            </Form.Item>
            <Form.Item label="工作进度及待办" required>
              <Input.TextArea
                aria-label="工作进度及待办"
                value={form.progress || ""}
                maxLength={4000}
                onChange={(v) => change("progress", v)}
                disabled={saving}
              />
            </Form.Item>
            <Form.Item label="交接原因" required>
              <Input.TextArea
                aria-label="交接原因"
                value={form.reason || ""}
                maxLength={1000}
                onChange={(v) => change("reason", v)}
                disabled={saving}
              />
            </Form.Item>
          </Form>
        ) : (
          <Form>
            <Message type="notice">
              {action === "DISPUTE"
                ? "拒收表示未持有交接实物，或已将全部交接实物退回；原工程师仍须确认收回，工单才恢复办理。"
                : action === "RECALL"
                  ? "只有核实全部交接实物回到本人后才能恢复原工单。"
                  : "请核对工作进度、全部备件数量及结费责任。交接完成后原工程师不能继续办理原工单。"}
            </Message>
            <Form.Item label="处理说明" required>
              <Input.TextArea
                aria-label="交接处理说明"
                value={reason}
                maxLength={1000}
                onChange={setReason}
                disabled={saving}
              />
            </Form.Item>
            {["RELEASE", "ACCEPT", "DISPUTE", "RECALL"].includes(action) && (
              <Checkbox
                checked={acknowledged}
                onChange={setAcknowledged}
                disabled={saving}
              >
                已逐项核对并确认上述说明
              </Checkbox>
            )}
          </Form>
        )}
      </Dialog>
    </>
  );
}
