import StatusText from "./StatusText.mjs";
import React, { useEffect, useState } from "react";
import RecordHistory from "./RecordHistory";
import {
  primaryTemplateAction,
  destructiveTemplateAction,
} from "./WorkflowActions.mjs";
import {
  Button,
  Table,
  Pagination,
  Dialog,
  Form,
  Input,
  Select,
  Message,
} from "@alifd/next";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
const states = {
  DRAFT: "草稿",
  PENDING: "待审批",
  ACTIVE: "生效中",
  SUPERSEDED: "历史版本",
  REJECTED: "已驳回",
  CANCELLED: "已撤销",
  DISABLED: "已停用",
};
const labels = {
  CREATE: "新增模板",
  EDIT: "编辑草稿",
  SUBMIT: "提交审批",
  APPROVE: "批准生效",
  REJECT: "驳回",
  CANCEL: "撤销",
  DISABLE: "停用模板",
  REVISE: "修订模板",
};
const emptyRow = () => ({
  title: "",
  instruction: "",
  required: true,
  evidenceRequired: false,
});
const yesNo = [
  { value: "true", label: "是" },
  { value: "false", label: "否" },
];

function useTemplates(api, status, revision) {
  const [page, setPage] = useState(1),
    [query, setQuery] = useState(""),
    [q, setQ] = useState(""),
    [data, setData] = useState(null),
    [error, setError] = useState("");
  useEffect(() => {
    let active = true;
    setData(null);
    setError("");
    api(
      `/checklist-templates?page=${page}&status=${encodeURIComponent(status)}&q=${encodeURIComponent(q)}`,
    )
      .then((r) => active && setData(r))
      .catch((e) => active && setError(e.message));
    return () => {
      active = false;
    };
  }, [page, status, q, revision]);
  return {
    page,
    setPage,
    query,
    setQuery,
    data,
    error,
    search: () => {
      setPage(1);
      setQ(query);
    },
  };
}
function Rows({ rows }) {
  return (
    <Table
      dataSource={rows || []}
      hasBorder={false}
      primaryKey="title"
      className="scroll-table"
      emptyContent="暂无检查项"
    >
      <Table.Column title="检查项" dataIndex="title" width={190} />
      <Table.Column
        title="执行要求"
        dataIndex="instruction"
        cell={(v) => (
          <span style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>
            {v}
          </span>
        )}
      />
      <Table.Column
        title="必做"
        dataIndex="required"
        width={70}
        cell={(v) => (v ? "是" : "否")}
      />
      <Table.Column
        title="须附证据"
        dataIndex="evidenceRequired"
        width={90}
        cell={(v) => (v ? "是" : "否")}
      />
    </Table>
  );
}
function SearchBar({ state, refresh }) {
  return (
    <div className="filters">
      <Input
        aria-label="检查模板名称或编码"
        placeholder="模板名称或编码"
        value={state.query}
        maxLength={120}
        onChange={state.setQuery}
        onPressEnter={state.search}
      />
      <Button type="primary" onClick={state.search}>
        查询模板
      </Button>
      <Button onClick={refresh}>刷新模板</Button>
    </div>
  );
}
function LoadingState({ state, retry }) {
  return state.error ? (
    <Message type="error">
      {state.error}
      <Button text onClick={retry}>
        重试模板
      </Button>
    </Message>
  ) : !state.data ? (
    <p className="muted">正在读取模板…</p>
  ) : null;
}
function Pages({ state }) {
  return state.data ? (
    <div className="pagination">
      <Pagination
        current={state.page}
        pageSize={20}
        total={state.data.total}
        onChange={state.setPage}
      />
    </div>
  ) : null;
}

export default function ChecklistTemplates({
  api,
  recordId,
  actionName,
  time,
}) {
  const [status, setStatus] = useState(""),
    [revision, setRevision] = useState(0),
    [editor, setEditor] = useState(null),
    [form, setForm] = useState({}),
    [busy, setBusy] = useState(false),
    [saveError, setSaveError] = useState("");
  const state = useTemplates(api, status, revision),
    refresh = () => setRevision((v) => v + 1);
  function open(action, item, available = []) {
    setEditor({ action, item, available });
    setSaveError("");
    setForm({
      code: item?.data.code || "",
      title: item?.title || "",
      description: item?.data.description || "",
      rows: item ? item.data.rows.map((r) => ({ ...r })) : [emptyRow()],
      reason: "",
    });
  }
  useEffect(() => {
    if (!recordId) return;
    let active = true;
    api("/checklist-templates/" + encodeURIComponent(recordId))
      .then((r) => {
        if (active) open("VIEW", r.item, r.actions);
      })
      .catch((e) => {
        if (active) Message.error(e.message);
      });
    return () => {
      active = false;
    };
  }, [recordId]);
  const set = (key, value) => setForm((f) => ({ ...f, [key]: value }));
  const rowSet = (index, key, value) =>
    setForm((f) => ({
      ...f,
      rows: f.rows.map((r, i) => (i === index ? { ...r, [key]: value } : r)),
    }));
  async function save() {
    if (busy) return;
    const { action, item } = editor,
      editing = ["CREATE", "EDIT", "REVISE"].includes(action);
    if (
      !form.reason.trim() ||
      (editing &&
        (!form.code.trim() ||
          !form.title.trim() ||
          !form.description.trim() ||
          form.rows.some((r) => !r.title.trim() || !r.instruction.trim())))
    ) {
      setSaveError("请填写模板信息、每条执行要求和操作说明。");
      return;
    }
    setBusy(true);
    setSaveError("");
    try {
      const isNew = action === "CREATE" || action === "REVISE";
      await api(
        isNew
          ? "/checklist-templates"
          : `/checklist-templates/${item.id}/${action}`,
        {
          reason: form.reason,
          ...(isNew
            ? {
                code: form.code,
                title: form.title,
                description: form.description,
                rows: form.rows,
                sourceId: action === "REVISE" ? item.id : "",
                sourceVersion: action === "REVISE" ? item.version : 0,
              }
            : {
                version: item.version,
                ...(action === "EDIT"
                  ? {
                      title: form.title,
                      description: form.description,
                      rows: form.rows,
                    }
                  : {}),
              }),
        },
      );
      setEditor(null);
      refresh();
      Message.success("检查模板已更新");
    } catch (e) {
      setSaveError(e.message);
    } finally {
      setBusy(false);
    }
  }
  const editing =
    editor && ["CREATE", "EDIT", "REVISE"].includes(editor.action);
  return (
    <section className="detail-section">
      <div className="page-heading">
        <div>
          <h2>履约检查模板</h2>
          <p>
            模板经另一名管理员批准后生效。修订不覆盖已经应用到工单的检查项。
          </p>
        </div>
        <Button type="primary" onClick={() => open("CREATE", null)}>
          新增模板
        </Button>
      </div>
      <div className="filters">
        <Select
          aria-label="模板状态"
          value={status}
          onChange={(v) => {
            setStatus(v);
            state.setPage(1);
          }}
          dataSource={[
            { value: "", label: "全部状态" },
            ...Object.entries(states).map(([value, label]) => ({
              value,
              label,
            })),
          ]}
        />
      </div>
      <SearchBar state={state} refresh={refresh} />
      <LoadingState state={state} retry={refresh} />
      {state.data && (
        <Table
          dataSource={state.data.items.map((r) => ({ ...r, id: r.item.id }))}
          primaryKey="id"
          className="scroll-table"
          hasBorder={false}
          emptyContent="暂无符合条件的检查模板"
        >
          <Table.Column
            title="模板名称"
            cell={(_, i, r) => (
              <Button
                text
                type="primary"
                onClick={() => open("VIEW", r.item, r.actions)}
              >
                {r.item.title}
              </Button>
            )}
          />
          <Table.Column
            title="编码"
            cell={(_, i, r) => r.item.data.code}
            width={160}
          />
          <Table.Column
            title="版本"
            cell={(_, i, r) => `第${r.item.data.revisionNumber}版`}
            width={85}
          />
          <Table.Column
            title="状态"
            cell={(_, i, r) => <StatusText value={r.item.status} label={states[r.item.status]} />}
            width={95}
          />
          <Table.Column
            title="检查项"
            cell={(_, i, r) => r.item.data.rows.length}
            width={75}
          />
          <Table.Column
            title="操作"
            width={240}
            cell={(_, i, r) => (
              <div className="row-actions">
                {r.actions.map((a) => (
                  <Button
                    key={a}
                    text
                    type="primary"
                    warning={destructiveTemplateAction(a)}
                    onClick={() => open(a, r.item)}
                  >
                    {labels[a]}
                  </Button>
                ))}
              </div>
            )}
          />
        </Table>
      )}
      <Pages state={state} />
      {editor && (
        <Dialog
          visible
          title={
            editor.action === "VIEW" ? "检查模板详情" : labels[editor.action]
          }
          className="editor"
          style={{ width: "min(960px,95vw)" }}
          shouldLockScroll
          closeable={!busy}
          onClose={() => !busy && setEditor(null)}
          footer={
            <>
              <Button disabled={busy} onClick={() => setEditor(null)}>
                {editor.action === "VIEW" ? "关闭模板" : "取消"}
              </Button>
              {editor.action === "VIEW" &&
                editor.available.map((action) => (
                  <Button
                    key={action}
                    type={
                      action === primaryTemplateAction(editor.available)
                        ? "primary"
                        : "normal"
                    }
                    warning={destructiveTemplateAction(action)}
                    onClick={() => open(action, editor.item)}
                  >
                    {labels[action]}
                  </Button>
                ))}
              {editor.action !== "VIEW" && (
                <Button type="primary" loading={busy} onClick={save}>
                  确认{labels[editor.action]}
                </Button>
              )}
            </>
          }
        >
          {saveError && <Message type="error">{saveError}</Message>}
          {editing ? (
            <Form labelAlign="top">
              <Form.Item label="模板编码" required>
                <Input
                  aria-label="模板编码"
                  value={form.code}
                  disabled={editor.action !== "CREATE"}
                  maxLength={40}
                  onChange={(v) => set("code", v)}
                />
              </Form.Item>
              <Form.Item label="模板名称" required>
                <Input
                  aria-label="模板名称"
                  value={form.title}
                  maxLength={160}
                  onChange={(v) => set("title", v)}
                />
              </Form.Item>
              <Form.Item label="适用说明" required>
                <Input.TextArea
                  aria-label="模板适用说明"
                  value={form.description}
                  maxLength={2000}
                  onChange={(v) => set("description", v)}
                />
              </Form.Item>
              {form.rows.map((row, i) => (
                <section className="detail-section" key={i}>
                  <div className="page-heading">
                    <h3>检查项 {i + 1}</h3>
                    <Button
                      text
                      disabled={form.rows.length === 1}
                      onClick={() =>
                        set(
                          "rows",
                          form.rows.filter((_, n) => n !== i),
                        )
                      }
                    >
                      移除第{i + 1}项
                    </Button>
                  </div>
                  <Form.Item label="检查项名称" required>
                    <Input
                      aria-label={`第${i + 1}项名称`}
                      value={row.title}
                      maxLength={160}
                      onChange={(v) => rowSet(i, "title", v)}
                    />
                  </Form.Item>
                  <Form.Item label="执行要求" required>
                    <Input.TextArea
                      aria-label={`第${i + 1}项执行要求`}
                      value={row.instruction}
                      maxLength={2000}
                      onChange={(v) => rowSet(i, "instruction", v)}
                    />
                  </Form.Item>
                  <div className="filters">
                    <Form.Item label="必须完成" required>
                      <Select
                        aria-label={`第${i + 1}项必做`}
                        value={String(row.required)}
                        dataSource={yesNo}
                        onChange={(v) => rowSet(i, "required", v === "true")}
                      />
                    </Form.Item>
                    <Form.Item label="完成须附证据" required>
                      <Select
                        aria-label={`第${i + 1}项证据要求`}
                        value={String(row.evidenceRequired)}
                        dataSource={yesNo}
                        onChange={(v) =>
                          rowSet(i, "evidenceRequired", v === "true")
                        }
                      />
                    </Form.Item>
                  </div>
                </section>
              ))}
              <Button
                disabled={form.rows.length >= 20}
                onClick={() => set("rows", [...form.rows, emptyRow()])}
              >
                添加检查项（最多20项）
              </Button>
            </Form>
          ) : (
            <>
              <p>
                {editor.item.data.code} · 第{editor.item.data.revisionNumber}版
                · <StatusText value={editor.item.status} label={states[editor.item.status]} />
              </p>
              <p>{editor.item.data.description}</p>
              <Rows rows={editor.item.data.rows} />
              <p className="muted">
                创建人：{editor.item.data.createdByName}；批准人：
                {editor.item.data.approvedByName || "尚未批准"}
              </p>
              <p>最近说明：{editor.item.data.lastReason}</p>
              {editor.action === "VIEW" && (
                <RecordHistory
                  key={editor.item.id}
                  api={api}
                  item={editor.item}
                  actionName={actionName}
                  time={time}
                />
              )}
            </>
          )}
          {editor.action !== "VIEW" && (
            <Form labelAlign="top">
              <Form.Item label="操作说明" required>
                <Input.TextArea
                  aria-label="模板操作说明"
                  value={form.reason}
                  maxLength={1000}
                  onChange={(v) => set("reason", v)}
                />
              </Form.Item>
            </Form>
          )}
          {editor.action === "DISABLE" && (
            <Message type="notice">
              停用后不能再应用到新工单；历史工单已保存的检查要求继续执行。
            </Message>
          )}
        </Dialog>
      )}
    </section>
  );
}

export function ChecklistTemplatePicker({
  api,
  orderId,
  orderVersion,
  close,
  completed,
}) {
  const [revision, setRevision] = useState(0),
    [selected, setSelected] = useState(null),
    [reason, setReason] = useState(""),
    [busy, setBusy] = useState(false),
    [error, setError] = useState("");
  const state = useTemplates(api, "ACTIVE", revision),
    refresh = () => setRevision((v) => v + 1);
  useEffect(() => {
    // 查询或翻页后不沿用已不在当前结果中的旧版本，后端仍进行版本及生效状态校验。
    setSelected(null);
  }, [state.data]);
  async function apply() {
    if (busy) return;
    if (!selected || !reason.trim()) {
      setError("请选择模板并填写应用说明。");
      return;
    }
    setBusy(true);
    setError("");
    try {
      const result = await api(
        `/checklist-templates/${selected.id}/apply-to-order/${orderId}`,
        { version: selected.version, orderVersion, reason },
      );
      await completed();
      Message.success(`已添加${result.appliedCount}条检查项`);
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <Dialog
      visible
      title="应用履约检查模板"
      className="editor"
      style={{ width: "min(940px,95vw)" }}
      shouldLockScroll
      closeable={!busy}
      onClose={() => !busy && close()}
      footer={
        <>
          <Button disabled={busy} onClick={close}>
            取消应用
          </Button>
          <Button
            type="primary"
            loading={busy}
            disabled={!selected}
            onClick={apply}
          >
            确认应用模板
          </Button>
        </>
      }
    >
      {error && <Message type="error">{error}</Message>}
      <p>
        仅开工前可应用，整份追加；同名冲突或超出50条上限时整批拒绝，不覆盖原有检查项。
      </p>
      <SearchBar state={state} refresh={refresh} />
      <LoadingState state={state} retry={refresh} />
      {state.data && (
        <Table
          dataSource={state.data.items.map((r) => ({ ...r, id: r.item.id }))}
          primaryKey="id"
          className="scroll-table"
          hasBorder={false}
          emptyContent="暂无已生效模板，请管理员维护并审批"
        >
          <Table.Column title="模板名称" cell={(_, i, r) => r.item.title} />
          <Table.Column
            title="编码 / 版本"
            cell={(_, i, r) =>
              `${r.item.data.code} / 第${r.item.data.revisionNumber}版`
            }
          />
          <Table.Column
            title="选择"
            width={90}
            cell={(_, i, r) => (
              <Button
                text
                type="primary"
                disabled={busy}
                onClick={() => setSelected(r.item)}
              >
                {selected?.id === r.item.id ? "已选中" : "选择模板"}
              </Button>
            )}
          />
        </Table>
      )}
      <Pages state={state} />
      {selected && (
        <section className="detail-section">
          <h3>
            {selected.title} · 第{selected.data.revisionNumber}版
          </h3>
          <p>{selected.data.description}</p>
          <Rows rows={selected.data.rows} />
        </section>
      )}
      <Form labelAlign="top">
        <Form.Item label="应用说明" required>
          <Input.TextArea
            aria-label="模板应用说明"
            value={reason}
            maxLength={1000}
            onChange={setReason}
          />
        </Form.Item>
      </Form>
    </Dialog>
  );
}
