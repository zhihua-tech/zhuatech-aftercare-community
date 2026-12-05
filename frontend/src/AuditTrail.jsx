import React, { useEffect, useState } from "react";
import {
  Button,
  Input,
  DatePicker,
  Table,
  Pagination,
  Message,
  Dialog,
} from "@alifd/next";
import moment from "moment";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
export default function AuditTrail({ api, actionName }) {
  const initial = {
    action: "",
    target: "",
    actor: "",
    start: moment().subtract(30, "days").format("YYYY-MM-DD"),
    end: moment().format("YYYY-MM-DD"),
  };
  const [form, setForm] = useState(initial),
    [query, setQuery] = useState(initial),
    [page, setPage] = useState(1),
    [revision, setRevision] = useState(0);
  const [result, setResult] = useState({ items: [], total: 0 }),
    [loading, setLoading] = useState(false),
    [error, setError] = useState(""),
    [detail, setDetail] = useState(null);
  useEffect(() => {
    let active = true;
    setLoading(true);
    setError("");
    api("/audit?" + new URLSearchParams({ ...query, page }))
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
  }, [query, page, revision]);
  const update = (key, value) => setForm((f) => ({ ...f, [key]: value }));
  const open = async (id) => {
    try {
      setDetail(await api("/audit/" + id));
    } catch (e) {
      Message.error(e.message);
    }
  };
  return (
    <>
      <div className="page-heading">
        <div>
          <h1>操作审计</h1>
          <p>
            复核员只能查看权限范围内的记录。
          </p>
        </div>
      </div>
      <div className="filters report-filters">
        <label>
          开始日期
          <DatePicker
            format="YYYY-MM-DD"
            value={form.start ? moment(form.start) : null}
            onChange={(v) =>
              update("start", v ? moment(v).format("YYYY-MM-DD") : "")
            }
            inputProps={{ "aria-label": "审计开始日期" }}
          />
        </label>
        <label>
          结束日期
          <DatePicker
            format="YYYY-MM-DD"
            value={form.end ? moment(form.end) : null}
            onChange={(v) =>
              update("end", v ? moment(v).format("YYYY-MM-DD") : "")
            }
            inputProps={{ "aria-label": "审计结束日期" }}
          />
        </label>
        <label>
          操作类型
          <Input
            aria-label="审计操作类型"
            placeholder="例如 UPDATE_contracts"
            value={form.action}
            onChange={(v) => update("action", v)}
            maxLength={80}
          />
        </label>
        <label>
          单据编号
          <Input
            aria-label="审计单据编号"
            value={form.target}
            onChange={(v) => update("target", v)}
            maxLength={80}
          />
        </label>
        <label>
          操作人
          <Input
            aria-label="审计操作人"
            placeholder="姓名或账号 ID（精确）"
            value={form.actor}
            onChange={(v) => update("actor", v)}
            maxLength={120}
          />
        </label>
        <Button
          type="primary"
          onClick={() => {
            setQuery({ ...form });
            setPage(1);
            setRevision((v) => v + 1);
          }}
        >
          查询
        </Button>
        <Button
          onClick={() => {
            setForm(initial);
            setQuery(initial);
            setPage(1);
          }}
        >
          重置
        </Button>
      </div>
      {error && <Message type="error">{error}</Message>}
      <Table
        hasBorder={false}
        fixedHeader
        maxBodyHeight={480}
        className="scroll-table"
        dataSource={result.items}
        loading={loading}
        primaryKey="id"
        emptyContent={error ? "读取失败，请重新查询" : "没有符合条件的审计记录"}
      >
        <Table.Column
          title="操作"
          dataIndex="action"
          width={220}
          cell={(v) => (
            <>
              {actionName(v)}
              <small className="code-line muted">{v}</small>
            </>
          )}
        />
        <Table.Column title="操作人" dataIndex="actor_name" width={130} />
        <Table.Column title="单据编号" dataIndex="target_id" width={330} />
        <Table.Column
          title="时间"
          dataIndex="created_at"
          width={190}
          cell={(v) => moment(v).utcOffset(480).format("YYYY-MM-DD HH:mm:ss")}
        />
        <Table.Column
          title="变更"
          width={80}
          cell={(_, i, r) => (
            <Button text type="primary" onClick={() => open(r.id)}>
              查看
            </Button>
          )}
        />
      </Table>
      <div className="pagination">
        <span>{error ? "查询未完成" : `共 ${result.total} 条`}</span>
        <Pagination
          current={page}
          pageSize={30}
          total={result.total}
          onChange={setPage}
          disabled={loading || Boolean(error)}
        />
      </div>
      {detail && (
        <Dialog
          visible
          title="审计变更"
          onClose={() => setDetail(null)}
          onOk={() => setDetail(null)}
          footerActions={["ok"]}
          className="editor"
          style={{ width: 800, maxWidth: "95vw" }}
        >
          <p>
            操作人：{detail.actor_name} · 操作：{actionName(detail.action)}
          </p>
          <h3>变更前</h3>
          <pre>{JSON.stringify(detail.before, null, 2)}</pre>
          <h3>变更后</h3>
          <pre>{JSON.stringify(detail.after, null, 2)}</pre>
        </Dialog>
      )}
    </>
  );
}
