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
  Timeline,
  Loading,
} from "@alifd/next";
import { labels, userFields, names } from "./catalog";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
const date = (v) =>
  new Date(v).toLocaleString("zh-CN", {
    hour12: false,
    timeZone: "Asia/Shanghai",
  });
const accountStatus = {
  ACTIVE: "已开通",
  PENDING: "待审核",
  REJECTED: "已驳回",
  DISABLED: "已停用",
};
export default function UserDirectory({ api, Editor, user }) {
  const [q, setQ] = useState(""),
    [query, setQuery] = useState(""),
    [role, setRole] = useState(""),
    [status, setStatus] = useState(""),
    [page, setPage] = useState(1),
    [revision, setRevision] = useState(0);
  const [result, setResult] = useState({ items: [], total: 0 }),
    [loading, setLoading] = useState(false),
    [error, setError] = useState(""),
    [detail, setDetail] = useState(null),
    [detailId, setDetailId] = useState(""),
    [detailLoading, setDetailLoading] = useState(false),
    [detailError, setDetailError] = useState(""),
    [edit, setEdit] = useState(null);
  const detailRequest = useRef(0);
  useEffect(
    () => () => {
      detailRequest.current++;
    },
    [],
  );
  useEffect(() => {
    let active = true;
    setLoading(true);
    setError("");
    api(
      "/users/search?" + new URLSearchParams({ q: query, role, status, page }),
    )
      .then((r) => active && setResult(r))
      .catch((e) => {
        if (active) {
          setResult({ items: [], total: 0 });
          setError(e.message);
        }
      })
      .finally(() => active && setLoading(false));
    return () => {
      active = false;
    };
  }, [query, role, status, page, revision]);
  const open = async (id) => {
    const request = ++detailRequest.current;
    setDetailId(id);
    setDetail(null);
    setDetailError("");
    setDetailLoading(true);
    try {
      const next = await api("/users/" + id);
      if (request === detailRequest.current) setDetail(next);
    } catch (e) {
      if (request === detailRequest.current) setDetailError(e.message);
    } finally {
      if (request === detailRequest.current) setDetailLoading(false);
    }
  };
  const options = (items) =>
    items.map((value) => ({
      value,
      label: accountStatus[value] || labels[value] || value,
    }));
  const reviewStates = (x) =>
    x.status === "PENDING"
      ? ["ACTIVE", "REJECTED"]
      : x.status === "ACTIVE"
        ? ["DISABLED"]
        : ["ACTIVE"];
  return (
    <>
      <div className="page-heading">
        <div>
          <h1>账号与注册审核</h1>
          <p>
            核对工程师联系资料和服务商归属后开通账号。此处为人工审核，不代表第三方实名认证。
          </p>
        </div>
        <Button type="primary" onClick={() => setEdit({ create: true })}>
          新建账号
        </Button>
      </div>
      <div className="filters">
        <Input
          aria-label="账号姓名或服务商"
          placeholder="账号、姓名或服务商"
          value={q}
          onChange={setQ}
          onPressEnter={() => {
            setQuery(q);
            setPage(1);
            setRevision((v) => v + 1);
          }}
        />
        <Select
          aria-label="账号角色筛选"
          placeholder="全部角色"
          hasClear
          value={role}
          dataSource={options([
            "ADMIN",
            "DISPATCHER",
            "ENGINEER",
            "REVIEWER",
            "WAREHOUSE",
            "FINANCE",
            "SUPPLIER",
          ])}
          onChange={(v) => {
            setRole(v || "");
            setPage(1);
          }}
        />
        <Select
          aria-label="账号状态筛选"
          placeholder="全部状态"
          hasClear
          value={status}
          dataSource={options(["PENDING", "ACTIVE", "REJECTED", "DISABLED"])}
          onChange={(v) => {
            setStatus(v || "");
            setPage(1);
          }}
        />
        <Button
          type="primary"
          onClick={() => {
            setQuery(q);
            setPage(1);
            setRevision((v) => v + 1);
          }}
        >
          查询
        </Button>
        <Button
          onClick={() => {
            setQ("");
            setQuery("");
            setRole("");
            setStatus("");
            setPage(1);
            setRevision((v) => v + 1);
          }}
        >
          重置
        </Button>
      </div>
      {error && <Message type="error">{error}</Message>}
      <Table
        loading={loading}
        hasBorder={false}
        fixedHeader
        maxBodyHeight={480}
        className="scroll-table"
        dataSource={result.items}
        primaryKey="id"
        emptyContent={error ? "账号读取失败，请重新查询" : "没有符合条件的账号"}
      >
        <Table.Column title="账号" dataIndex="username" width={180} />
        <Table.Column title="姓名" dataIndex="name" width={130} />
        <Table.Column
          title="角色"
          dataIndex="role"
          width={130}
          cell={(v) => labels[v] || v}
        />
        <Table.Column title="服务商编号" dataIndex="supplier" width={210} />
        <Table.Column
          title="状态"
          dataIndex="status"
          width={120}
          cell={(v) => <StatusText value={v} label={accountStatus[v]} />}
        />
        <Table.Column
          title="管理"
          width={140}
          cell={(_, i, x) => (
            <Button text type="primary" onClick={() => open(x.id)}>
              资料 / 审核
            </Button>
          )}
        />
      </Table>
      <div className="pagination">
        <span>共 {result.total} 个账号</span>
        <Pagination
          current={page}
          pageSize={50}
          total={result.total}
          onChange={setPage}
          disabled={loading}
        />
      </div>
      {detailId && (
        <Drawer
          visible
          title={detail ? "账号：" + detail.item.name : "账号资料"}
          aria-label="账号资料"
          shouldLockScroll
          className="record-drawer"
          width="min(800px, 100vw)"
          onClose={() => {
            if (edit) return;
            detailRequest.current++;
            setDetailId("");
            setDetail(null);
            setDetailError("");
            setDetailLoading(false);
          }}
          closeMode={edit ? [] : ["close", "esc", "mask"]}
        >
          {detailError && (
            <Message type="error">
              {detailError}
              <Button text type="primary" onClick={() => open(detailId)}>
                重试
              </Button>
            </Message>
          )}
          <Loading
            visible={detailLoading}
            style={{ width: "100%", minHeight: 80 }}
          >
            {detail && (
              <>
                <div className="action-bar">
                  <Button
                    type="primary"
                    disabled={detail.item.id === user.id}
                    onClick={() => setEdit(detail.item)}
                  >
                    {detail.item.status === "PENDING"
                      ? "审核注册申请"
                      : detail.item.status === "ACTIVE"
                        ? "停用账号"
                        : "重新启用"}
                  </Button>
                  <Button onClick={() => open(detail.item.id)}>刷新资料</Button>
                  {detail.item.id === user.id && (
                    <span className="muted">不能停用当前登录账号</span>
                  )}
                </div>
                {detail.item.role === "ENGINEER" && detail.workImpact &&
                  (detail.workImpact.fieldOrders > 0 || detail.workImpact.openHandovers > 0) &&
                  <Message type="warning" shape="inline">
                    名下在途工单 {detail.workImpact.fieldOrders} 张，参与未完交接 {detail.workImpact.openHandovers} 张。
                    停用后不能登录，工单和备件不会自动转交。请由调度核对派工和实物交接。
                  </Message>}
                <dl className="settings-grid">
                  {["username", "name", "role", "supplier", "status"].map(
                    (key) => (
                      <React.Fragment key={key}>
                        <dt>{names[key]}</dt>
                        <dd>
                          {key === "status"
                            ? <StatusText value={detail.item[key]} label={accountStatus[detail.item[key]]} />
                            : (labels[detail.item[key]] || detail.item[key] || "—")}
                        </dd>
                      </React.Fragment>
                    ),
                  )}
                  {["phone", "skills", "serviceArea"].map((key) => (
                    <React.Fragment key={key}>
                      <dt>{names[key]}</dt>
                      <dd>{detail.item.profile[key] || "未填写"}</dd>
                    </React.Fragment>
                  ))}
                </dl>
                <section className="detail-section">
                  <h3>账号审核记录</h3>
                  <Timeline>
                    {detail.history.map((h) => (
                      <Timeline.Item
                        key={h.id}
                        title={
                          h.action === "ACCOUNT_CREATE"
                            ? "创建账号"
                            : {
                                ACCOUNT_ACTIVE: "审核开通 / 启用",
                                ACCOUNT_DISABLED: "停用账号",
                                ACCOUNT_REJECTED: "驳回注册",
                              }[h.action] || h.action
                        }
                        time={date(h.created_at)}
                        content={
                          h.actor_name +
                          " · " +
                          (JSON.parse(h.after_json).reason || "首次登记")
                        }
                      />
                    ))}
                  </Timeline>
                </section>
              </>
            )}
          </Loading>
        </Drawer>
      )}
      {edit && (
        <Editor
          title={edit.create ? "新建账号" : "处理账号：" + edit.name}
          initial={
            edit.create
              ? {}
              : { supplier: edit.supplier, status: reviewStates(edit)[0] }
          }
          fields={
            edit.create
              ? userFields
              : [
                  {
                    key: "status",
                    type: "select",
                    options: reviewStates(edit),
                  },
                  ...(edit.status === "PENDING" && edit.role === "ENGINEER"
                    ? [{ key: "supplier", type: "text", optional: true }]
                    : []),
                  { key: "reason", type: "textarea" },
                ]
          }
          onClose={() => setEdit(null)}
          onSave={async (values) => {
            await api(edit.create ? "/users" : "/users/" + edit.id, {
              ...values,
              ...(edit.create ? {} : { version: edit.version }),
            });
            Message.success("账号已更新");
            setRevision((v) => v + 1);
            if (!edit.create) await open(edit.id);
          }}
        />
      )}
    </>
  );
}
