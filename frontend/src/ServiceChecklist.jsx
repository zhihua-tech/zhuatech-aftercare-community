import StatusText from "./StatusText.mjs";
import React, { useEffect, useState } from "react";
import { ChecklistTemplatePicker } from "./ChecklistTemplates";
import {
  Button,
  Table,
  Pagination,
  Dialog,
  Form,
  Input,
  Select,
  Message,
  Timeline,
} from "@alifd/next";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
const states = {
  TODO: "待执行",
  DONE: "已完成",
  WAIVER_PENDING: "豁免待审",
  WAIVED: "已批准豁免",
  CANCELLED: "已取消",
};
const names = {
  CREATE: "新增检查项",
  COMPLETE: "登记完成",
  REQUEST_WAIVER: "申请豁免",
  APPROVE_WAIVER: "批准豁免",
  REJECT_WAIVER: "退回执行",
  REOPEN: "要求重新执行",
  CANCEL: "取消检查项",
};
const date = (v) =>
  v
    ? new Date(v).toLocaleString("zh-CN", {
        timeZone: "Asia/Shanghai",
        hour12: false,
      })
    : "—";
export default function ServiceChecklist({
  api,
  item,
  attachments,
  refresh,
  download,
  onDialogChange,
}) {
  const [result, setResult] = useState(null),
    [error, setError] = useState(""),
    [revision, setRevision] = useState(0),
    [page, setPage] = useState(1);
  const [editing, setEditing] = useState(null),
    [form, setForm] = useState({}),
    [saving, setSaving] = useState(false),
    [saveError, setSaveError] = useState("");
  const [history, setHistory] = useState(null),
    [historyPage, setHistoryPage] = useState(1),
    [historyResult, setHistoryResult] = useState(null),
    [historyError, setHistoryError] = useState("");
  const [templatePicker, setTemplatePicker] = useState(null);
  const base = `/orders/${item.id}/checklist`;
  useEffect(() => {
    onDialogChange(Boolean(editing || history || templatePicker));
    return () => onDialogChange(false);
  }, [editing, history, templatePicker, onDialogChange]);
  useEffect(() => {
    let active = true;
    setResult(null);
    setError("");
    api(base)
      .then((r) => {
        if (active) {
          setResult(r);
          setPage((p) => Math.min(p, Math.max(1, Math.ceil(r.total / 10))));
        }
      })
      .catch((e) => active && setError(e.message));
    return () => {
      active = false;
    };
  }, [base, item.version, revision]);
  useEffect(() => {
    if (!history) return;
    let active = true;
    setHistoryResult(null);
    setHistoryError("");
    api(`${base}/${history.id}/history?page=${historyPage}`)
      .then((r) => active && setHistoryResult(r))
      .catch((e) => active && setHistoryError(e.message));
    return () => {
      active = false;
    };
  }, [base, history, historyPage, revision]);
  function begin(action, task) {
    setEditing({ action, task, orderVersion: result.orderVersion });
    setSaveError("");
    setForm({
      title: "",
      instruction: "",
      required: true,
      evidenceRequired: false,
      reason: "",
      result: "",
      attachments: [],
    });
  }
  function set(key, value) {
    setForm((v) => ({ ...v, [key]: value }));
  }
  async function save() {
    if (saving) return;
    const action = editing.action;
    if (
      !form.reason.trim() ||
      (action === "CREATE" &&
        (!form.title.trim() || !form.instruction.trim())) ||
      (action === "COMPLETE" && !form.result.trim())
    ) {
      setSaveError("请填写必填内容和操作说明。");
      return;
    }
    if (
      action === "COMPLETE" &&
      editing.task.data.evidenceRequired &&
      !form.attachments.length
    ) {
      setSaveError("本检查项要求关联至少一份本工单附件。");
      return;
    }
    setSaving(true);
    setSaveError("");
    try {
      await api(
        action === "CREATE" ? base : `${base}/${editing.task.id}/${action}`,
        {
          orderVersion: editing.orderVersion,
          reason: form.reason,
          ...(action === "CREATE"
            ? {
                title: form.title,
                instruction: form.instruction,
                required: form.required,
                evidenceRequired: form.evidenceRequired,
              }
            : {
                version: editing.task.version,
                ...(action === "COMPLETE"
                  ? { result: form.result, attachments: form.attachments }
                  : {}),
              }),
        },
      );
      setEditing(null);
      setRevision((v) => v + 1);
      await refresh(item.id);
      Message.success("履约检查已更新");
    } catch (e) {
      setSaveError(e.message);
    } finally {
      setSaving(false);
    }
  }
  const files = (evidence) =>
    (evidence || []).map((file) => (
      <div key={file.id}>
        <Button
          text
          type="primary"
          onClick={async () => {
            try {
              await download("/attachments/" + file.id, file.name);
            } catch (e) {
              Message.error(e.message);
            }
          }}
        >
          {file.name}
        </Button>
      </div>
    ));
  return (
    <section className="detail-section">
      <div className="page-heading">
        <div>
          <h3>履约检查</h3>
          <p>必做项完成或经独立审核豁免后，才能提交服务报告。</p>
        </div>
        <div className="row-actions">
          <Button onClick={() => setRevision((v) => v + 1)}>刷新检查项</Button>
          {result?.canCreate &&
            ["NEW", "ASSIGNED", "ACCEPTED"].includes(item.status) && (
              <Button
                onClick={() =>
                  setTemplatePicker({ orderVersion: result.orderVersion })
                }
              >
                应用检查模板
              </Button>
            )}
          {result?.canCreate && (
            <Button type="primary" onClick={() => begin("CREATE", null)}>
              新增检查项
            </Button>
          )}
        </div>
      </div>
      {templatePicker && (
        <ChecklistTemplatePicker
          api={api}
          orderId={item.id}
          orderVersion={templatePicker.orderVersion}
          close={() => setTemplatePicker(null)}
          completed={async () => {
            setTemplatePicker(null);
            setRevision((v) => v + 1);
            await refresh(item.id);
          }}
        />
      )}
      {error && (
        <Message type="error">
          {error}
          <Button text onClick={() => setRevision((v) => v + 1)}>
            重试检查项
          </Button>
        </Message>
      )}
      {result?.pending > 0 && (
        <Message type="warning" shape="inline">
          尚有 {result.pending} 项必做检查未完成或豁免待审。
        </Message>
      )}
      <Table
        primaryKey="id"
        dataSource={(result?.items || [])
          .slice((page - 1) * 10, page * 10)
          .map((row) => ({ ...row.item, available: row.actions }))}
        loading={!result && !error}
        hasBorder={false}
        className="scroll-table"
        emptyContent={error ? "查询失败" : "此工单尚未设置履约检查项"}
      >
        <Table.Column
          title="检查项目 / 要求"
          width={250}
          cell={(_, i, row) => (
            <>
              <strong>{row.title}</strong>
              {row.data.templateCode && (
                <p className="muted">
                  模板：{row.data.templateCode} · 第{row.data.templateRevision}
                  版
                </p>
              )}
              <p
                className="muted"
                style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}
              >
                {row.data.instruction}
              </p>
              <span>
                {row.data.required ? "必做" : "选做"} ·{" "}
                {row.data.evidenceRequired ? "须附件证据" : "附件可选"}
              </span>
            </>
          )}
        />
        <Table.Column
          title="状态 / 办理结果"
          width={250}
          cell={(_, i, row) => (
            <>
              <StatusText value={row.status} label={states[row.status]} />
              {row.data.result && (
                <p style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>
                  {row.data.result}
                </p>
              )}
              {row.data.waiverReason && (
                <p>豁免申请：{row.data.waiverReason}</p>
              )}
              {row.data.lastHandledByName && (
                <p className="muted">
                  {row.data.lastHandledByName} · {date(row.data.lastHandledAt)}
                </p>
              )}
              {files(row.data.evidence)}
            </>
          )}
        />
        <Table.Column
          title="操作"
          width={180}
          cell={(_, i, row) => (
            <div className="row-actions">
              {row.available.map((action) => (
                <Button
                  key={action}
                  text
                  type="primary"
                  onClick={() => begin(action, row)}
                >
                  {names[action]}
                </Button>
              ))}
              <Button
                text
                type="primary"
                onClick={() => {
                  setHistoryPage(1);
                  setHistory(row);
                }}
              >
                办理历史
              </Button>
            </div>
          )}
        />
      </Table>
      {result && (
        <div className="pagination">
          <span>共 {result.total} 项（含取消项，最多50项）</span>
          <Pagination
            current={page}
            total={result.total}
            pageSize={10}
            onChange={setPage}
          />
        </div>
      )}
      {editing && (
        <Dialog
          visible
          title={names[editing.action]}
          className="editor"
          style={{ width: "min(720px,95vw)" }}
          shouldLockScroll
          closeable={!saving}
          onClose={() => !saving && setEditing(null)}
          footer={
            <>
              <Button disabled={saving} onClick={() => setEditing(null)}>
                取消
              </Button>
              <Button
                type="primary"
                disabled={saving}
                loading={saving}
                onClick={save}
              >
                确认保存
              </Button>
            </>
          }
        >
          {editing.task && (
            <>
              <h3>{editing.task.title}</h3>
              <p style={{ whiteSpace: "pre-wrap" }}>
                {editing.task.data.instruction}
              </p>
            </>
          )}
          {saveError && <Message type="error">{saveError}</Message>}
          {["APPROVE_WAIVER", "REJECT_WAIVER"].includes(editing.action) && (
            <Message type="notice">
              申请人：{editing.task.data.waiverRequestedByName}；申请原因：
              {editing.task.data.waiverReason}。批准豁免不代表该检查已实际执行。
            </Message>
          )}
          {editing.action === "REOPEN" && (
            <Message type="warning">
              重新执行会恢复为待执行，原结果保留在办理历史；必须重新完成或申请豁免。
            </Message>
          )}
          <Form className="form-grid" labelAlign="left">
            {editing.action === "CREATE" && (
              <>
                <Form.Item label="检查项目" required>
                  <Input
                    aria-label="检查项目名称"
                    maxLength={160}
                    value={form.title}
                    onChange={(v) => set("title", v)}
                  />
                </Form.Item>
                <Form.Item label="执行要求" required>
                  <Input.TextArea
                    aria-label="检查执行要求"
                    rows={4}
                    maxLength={2000}
                    value={form.instruction}
                    onChange={(v) => set("instruction", v)}
                  />
                </Form.Item>
                <Form.Item label="是否必做" required>
                  <Select
                    aria-label="检查是否必做"
                    value={String(form.required)}
                    onChange={(v) => set("required", v === "true")}
                    dataSource={[
                      { value: "true", label: "必做：未完成会阻止提交" },
                      { value: "false", label: "选做：可保留未执行状态" },
                    ]}
                  />
                </Form.Item>
                <Form.Item label="证据要求" required>
                  <Select
                    aria-label="检查证据要求"
                    value={String(form.evidenceRequired)}
                    onChange={(v) => set("evidenceRequired", v === "true")}
                    dataSource={[
                      { value: "false", label: "附件可选" },
                      { value: "true", label: "完成时必须关联本工单附件" },
                    ]}
                  />
                </Form.Item>
              </>
            )}
            {editing.action === "COMPLETE" && (
              <>
                <Form.Item label="执行结果" required>
                  <Input.TextArea
                    aria-label="检查执行结果"
                    rows={5}
                    maxLength={2000}
                    value={form.result}
                    onChange={(v) => set("result", v)}
                  />
                </Form.Item>
                <Form.Item
                  label="证据附件"
                  required={editing.task.data.evidenceRequired}
                  help="最多5份。先在本工单附件区上传，再关联。"
                >
                  <Select
                    aria-label="检查证据附件"
                    mode="multiple"
                    value={form.attachments}
                    onChange={(v) => set("attachments", v || [])}
                    dataSource={(attachments || []).map((f) => ({
                      value: f.id,
                      label: f.name,
                    }))}
                  />
                </Form.Item>
              </>
            )}
            <Form.Item
              label={
                editing.action === "REQUEST_WAIVER"
                  ? "无法执行的原因"
                  : "操作说明"
              }
              required
            >
              <Input.TextArea
                aria-label="检查操作说明"
                rows={3}
                maxLength={1000}
                value={form.reason}
                onChange={(v) => set("reason", v)}
              />
            </Form.Item>
          </Form>
        </Dialog>
      )}
      {history && (
        <Dialog
          visible
          title={"检查项办理历史：" + history.title}
          className="editor"
          style={{ width: "min(760px,95vw)" }}
          shouldLockScroll
          onClose={() => setHistory(null)}
          footer={<Button onClick={() => setHistory(null)}>关闭历史</Button>}
        >
          {historyError && (
            <Message type="error">
              {historyError}
              <Button text onClick={() => setRevision((v) => v + 1)}>
                重试历史
              </Button>
            </Message>
          )}
          {!historyResult && !historyError && <p>正在加载办理历史…</p>}
          <Timeline>
            {(historyResult?.items || []).map((row) => (
              <Timeline.Item
                key={row.id}
                title={
                  row.action === "CREATE_servicetasks"
                    ? "新增检查项"
                    : names[row.action.replace("CHECKLIST_", "")] || row.action
                }
                time={date(row.time)}
                content={
                  <>
                    <p>
                      {row.actor} · {states[row.before] || "新建"} →{" "}
                      {states[row.after] || row.after}
                    </p>
                    <p
                      style={{
                        whiteSpace: "pre-wrap",
                        overflowWrap: "anywhere",
                      }}
                    >
                      说明：{row.reason}
                    </p>
                    {row.result && (
                      <p
                        style={{
                          whiteSpace: "pre-wrap",
                          overflowWrap: "anywhere",
                        }}
                      >
                        当时结果：{row.result}
                      </p>
                    )}
                    {files(row.evidence)}
                  </>
                }
              />
            ))}
          </Timeline>
          {historyResult && (
            <Pagination
              current={historyPage}
              total={historyResult.total}
              pageSize={20}
              onChange={setHistoryPage}
            />
          )}
        </Dialog>
      )}
    </section>
  );
}
