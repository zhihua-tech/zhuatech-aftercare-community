import StatusText from "./StatusText.mjs";
import React, { useEffect, useState } from "react";
import {
  Button,
  Table,
  Pagination,
  Dialog,
  Form,
  Input,
  Switch,
  Select,
  Message,
} from "@alifd/next";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
const fields = {
  registrationEnabled: "允许工程师自主注册",
  appointmentRequired: "开工前必须登记预约",
  reportAttachmentRequired: "提交服务报告必须有附件",
  withdrawalMinimum: "单笔提现下限（元）",
  withdrawalMaximum: "单笔提现上限（元）",
};
const statuses = {
  DRAFT: "草稿",
  PENDING: "待审批",
  ACTIVE: "生效中",
  SUPERSEDED: "历史版本",
  REJECTED: "已驳回",
  CANCELLED: "已撤销",
};
const actionNames = {
  SUBMIT: "提交审批",
  APPROVE: "批准生效",
  REJECT: "驳回",
  CANCEL: "撤销",
};
const rendered = (key, value) =>
  typeof value === "boolean" ? (value ? "是" : "否") : (value ?? "—");
export default function PolicyCenter({ api, user, recordId }) {
  const [data, setData] = useState({ current: {}, items: [], total: 0 }),
    [page, setPage] = useState(1),
    [status, setStatus] = useState(""),
    [revision, setRevision] = useState(0),
    [loading, setLoading] = useState(false),
    [error, setError] = useState("");
  const [editor, setEditor] = useState(null),
    [reason, setReason] = useState(""),
    [busy, setBusy] = useState(false),
    [saveError, setSaveError] = useState("");
  useEffect(() => {
    let active = true;
    setLoading(true);
    setError("");
    api(
      "/config/policies?page=" + page + "&status=" + encodeURIComponent(status),
    )
      .then((r) => active && setData(r))
      .catch((e) => {
        if (active) {
          setData({ current: {}, items: [], total: 0 });
          setError(e.message);
        }
      })
      .finally(() => active && setLoading(false));
    return () => {
      active = false;
    };
  }, [page, revision, status]);
  useEffect(() => {
    if (!recordId) return;
    let active = true;
    api("/config/policies/" + encodeURIComponent(recordId))
      .then((item) => {
        if (active) {
          setEditor({ item, view: true });
          setSaveError("");
          setReason("");
        }
      })
      .catch((e) => active && setError(e.message));
    return () => {
      active = false;
    };
  }, [recordId]);
  const open = (value) => {
    setEditor(value);
    setReason("");
    setSaveError("");
  };
  const actions = (x) => [
    ...(x.owner === user.id && x.status === "DRAFT" ? ["SUBMIT"] : []),
    ...(x.owner !== user.id && x.status === "PENDING"
      ? ["APPROVE", "REJECT"]
      : []),
    ...(x.owner === user.id && ["DRAFT", "PENDING"].includes(x.status)
      ? ["CANCEL"]
      : []),
  ];
  const save = async () => {
    if (busy) return;
    if (!reason.trim()) {
      setSaveError("请填写变更或审批原因");
      return;
    }
    setBusy(true);
    setSaveError("");
    try {
      if (editor.create) {
        if (!editor.title?.trim()) throw Error("请填写版本名称");
        await api("/config/policies", {
          ...editor.values,
          title: editor.title,
          reason,
        });
      } else
        await api("/config/policies/" + editor.item.id + "/" + editor.action, {
          version: editor.item.version,
          reason,
        });
      setEditor(null);
      setPage(1);
      setRevision((v) => v + 1);
      Message.success("配置操作已保存");
    } catch (e) {
      setSaveError(e.message);
    } finally {
      setBusy(false);
    }
  };
  return (
    <section className="detail-section">
      <div className="page-heading">
        <div>
          <h2>业务规则版本</h2>
          <p>
            新版本经另一位管理员批准后生效。工单创建时固定规则快照，历史工单不追溯变更。
          </p>
        </div>
        <Button
          type="primary"
          disabled={loading || !!error}
          onClick={() =>
            open({
              create: true,
              title: "",
              values: Object.fromEntries(
                Object.keys(fields).map((k) => [k, data.current[k]]),
              ),
            })
          }
        >
          新建配置版本
        </Button>
      </div>
      {error && <Message type="error">{error}</Message>}
      <dl className="settings-grid">
        {Object.entries(fields).map(([k, label]) => (
          <React.Fragment key={k}>
            <dt>{label}</dt>
            <dd>{rendered(k, data.current[k])}</dd>
          </React.Fragment>
        ))}
      </dl>
      <Message type="notice" shape="inline">
        注册开关即时作用于新申请。提现限额作用于新提现申请，不替代支付渠道自身限额。密钥、商户及服务器配置不在此页面修改。
      </Message>
      <div className="filters">
        <Select
          aria-label="配置版本状态"
          value={status}
          dataSource={[
            { value: "", label: "全部版本状态" },
            ...Object.entries(statuses).map(([value, label]) => ({
              value,
              label,
            })),
          ]}
          onChange={(value) => {
            setStatus(value);
            setPage(1);
          }}
        />
        <Button
          onClick={() => setRevision((value) => value + 1)}
          disabled={loading}
        >
          刷新版本
        </Button>
      </div>
      <Table
        loading={loading}
        dataSource={data.items}
        hasBorder={false}
        className="scroll-table"
        primaryKey="id"
        emptyContent={
          error ? "配置读取失败，请重试" : "尚未创建业务版本，使用上述默认规则"
        }
      >
        <Table.Column title="版本名称" dataIndex="title" width={220} />
        <Table.Column
          title="状态"
          dataIndex="status"
          width={100}
          cell={(v) => <StatusText value={v} label={statuses[v]} />}
        />
        <Table.Column
          title="变更说明"
          width={260}
          cell={(_, i, x) => x.data.lastReason}
        />
        <Table.Column
          title="创建时间（北京时间）"
          dataIndex="createdAt"
          width={180}
          cell={(v) =>
            new Date(v).toLocaleString("zh-CN", {
              timeZone: "Asia/Shanghai",
              hour12: false,
            })
          }
        />
        <Table.Column
          title="操作"
          width={220}
          cell={(_, i, x) => (
            <div className="row-actions">
              <Button
                text
                type="primary"
                onClick={() => open({ item: x, view: true })}
              >
                查看
              </Button>
              {actions(x).map((action) => (
                <Button
                  text
                  type="primary"
                  key={action}
                  onClick={() => open({ item: x, action })}
                >
                  {actionNames[action]}
                </Button>
              ))}
            </div>
          )}
        />
      </Table>
      <div className="pagination">
        <span>共 {data.total} 个版本</span>
        <Pagination
          current={page}
          total={data.total}
          pageSize={20}
          onChange={setPage}
          disabled={loading}
        />
      </div>
      {editor && (
        <Dialog
          visible
          title={
            editor.create
              ? "新建业务配置版本"
              : editor.view
                ? "业务配置详情"
                : actionNames[editor.action]
          }
          style={{ width: 640, maxWidth: "calc(100vw - 24px)" }}
          closeMode={busy ? [] : ["close", "esc", "mask"]}
          onClose={() => !busy && setEditor(null)}
          footer={
            editor.view ? (
              <>
                <Button onClick={() => setEditor(null)}>关闭</Button>
                {actions(editor.item).map((action) => (
                  <Button
                    key={action}
                    type="primary"
                    onClick={() => open({ item: editor.item, action })}
                  >
                    {actionNames[action]}
                  </Button>
                ))}
              </>
            ) : (
              <>
                <Button disabled={busy} onClick={() => setEditor(null)}>
                  取消
                </Button>
                <Button type="primary" loading={busy} onClick={save}>
                  保存
                </Button>
              </>
            )
          }
        >
          {saveError && <Message type="error">{saveError}</Message>}
          {editor.create ? (
            <Form component="div" field={false} labelAlign="top">
              <Form.Item label="版本名称" asterisk>
                <Input
                  aria-label="配置版本名称"
                  value={editor.title}
                  maxLength={120}
                  onChange={(v) => setEditor({ ...editor, title: v })}
                />
              </Form.Item>
              {Object.entries(fields).map(([k, label]) => (
                <Form.Item label={label} key={k} asterisk>
                  {typeof editor.values[k] === "boolean" ? (
                    <Switch
                      aria-label={label}
                      checked={editor.values[k]}
                      disabled={busy}
                      onChange={(v) =>
                        setEditor({
                          ...editor,
                          values: { ...editor.values, [k]: v },
                        })
                      }
                    />
                  ) : (
                    <Input
                      aria-label={label}
                      value={editor.values[k]}
                      disabled={busy}
                      maxLength={30}
                      onChange={(v) =>
                        setEditor({
                          ...editor,
                          values: { ...editor.values, [k]: v },
                        })
                      }
                    />
                  )}
                </Form.Item>
              ))}
            </Form>
          ) : (
            <dl className="settings-grid">
              {Object.entries(fields).map(([k, label]) => (
                <React.Fragment key={k}>
                  <dt>{label}</dt>
                  <dd>{rendered(k, editor.item.data[k])}</dd>
                </React.Fragment>
              ))}
              <dt>版本名称</dt>
              <dd>{editor.item.title}</dd>
              <dt>状态</dt>
              <dd><StatusText value={editor.item.status} label={statuses[editor.item.status]} /></dd>
              <dt>变更说明</dt>
              <dd>{editor.item.data.lastReason}</dd>
            </dl>
          )}
          {!editor.view && (
            <Form component="div" field={false} labelAlign="top">
              <Form.Item label="变更或审批原因" asterisk>
                <Input.TextArea
                  aria-label="配置变更原因"
                  rows={3}
                  value={reason}
                  disabled={busy}
                  maxLength={1000}
                  onChange={setReason}
                />
              </Form.Item>
            </Form>
          )}
        </Dialog>
      )}
    </section>
  );
}
