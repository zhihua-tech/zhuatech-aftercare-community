import StatusText from "./StatusText.mjs";
import React, { useEffect, useState } from "react";
import {
  Button,
  DatePicker,
  Select,
  Input,
  Table,
  Pagination,
  Message,
  Tab,
} from "@alifd/next";
import moment from "moment";
import { labels } from "./catalog";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
const time = (value) =>
  value
    ? new Date(value).toLocaleString("zh-CN", {
        timeZone: "Asia/Shanghai",
        hour12: false,
      })
    : "—";
export default function ServiceReport({ api, download, saved, openOrder }) {
  const today = moment.utc().utcOffset(480).format("YYYY-MM-DD");
  const initial = {
    start: moment(today).subtract(29, "days").format("YYYY-MM-DD"),
    end: today,
    basis: "created",
    view: "orders",
    status: "",
    supplier: "",
    source: "",
    overdue: "",
    engineer: "",
    channel: "",
  };
  const [form, setForm] = useState(saved?.form ?? initial),
    [query, setQuery] = useState(saved?.query ?? initial),
    [page, setPage] = useState(saved?.page ?? 1),
    [revision, setRevision] = useState(0);
  const [result, setResult] = useState(null),
    [error, setError] = useState(""),
    [loading, setLoading] = useState(false),
    [exporting, setExporting] = useState(false),
    [selection, setSelection] = useState(saved?.selection ?? {});
  const params = new URLSearchParams(query).toString();
  useEffect(() => {
    let active = true;
    setLoading(true);
    setError("");
    setResult(null);
    api("/reports/service?" + params + "&page=" + page)
      .then((x) => {if (!active) return;
        const last=Math.max(1,Math.ceil(x.total/20));
        if (page>last) setPage(last); else setResult(x);
      })
      .catch((e) => active && setError(e.message))
      .finally(() => active && setLoading(false));
    return () => {
      active = false;
    };
  }, [params, page, revision]);
  const change = (key, value) => setForm((v) => ({ ...v, [key]: value || "" }));
  const views = [
    { key: "orders", label: "工单明细" },
    { key: "engineers", label: "工程师汇总" },
    { key: "channels", label: "渠道汇总" },
  ];
  function drill(row) {
    const field = query.view === "engineers" ? "engineer" : "channel";
    const next = {
      ...query,
      view: "orders",
      [field]: row.id || (field === "engineer" ? "__UNASSIGNED__" : "__NONE__"),
    };
    setQuery(next);
    setForm(next);
    setPage(1);
    setSelection(current => ({...current, [field]:row.name}));
  }
  function clearSelection(field) {
    const next = { ...query, [field]: "" };
    setQuery(next);
    setForm(next);
    setPage(1);
    setSelection(current => {const copy={...current};delete copy[field];return copy;});
  }
  const queryNow = () => {
    setQuery({ ...form });
    setPage(1);
    setRevision((v) => v + 1);
  };
  const summary = result ? [result.summary] : [];
  return (
    <>
      <div className="page-heading">
        <div>
          <h1>服务业务报表</h1>
        </div>
        <Button
          loading={exporting}
          disabled={loading || !result || exporting}
          onClick={async () => {
            setExporting(true);
            try {
              await download(
                "/reports/service/export?" + params,
                "服务业务-" +
                  query.view +
                  "-" +
                  query.start +
                  "-" +
                  query.end +
                  ".csv",
              );
            } catch (e) {
              setError(e.message);
            } finally {
              setExporting(false);
            }
          }}
        >
          导出当前视图
        </Button>
      </div>
      <div className="filters report-filters">
        <label>
          时间口径
          <Select
            aria-label="服务报表时间口径"
            value={form.basis}
            onChange={(v) => change("basis", v)}
            dataSource={[
              { value: "created", label: "创建日期" },
              { value: "closed", label: "关单日期" },
            ]}
          />
        </label>
        <label>
          开始日期
          <DatePicker
            value={form.start ? moment(form.start) : null}
            format="YYYY-MM-DD"
            inputProps={{ "aria-label": "服务报表开始日期" }}
            onChange={(v) =>
              change("start", v ? moment(v).format("YYYY-MM-DD") : "")
            }
          />
        </label>
        <label>
          结束日期
          <DatePicker
            value={form.end ? moment(form.end) : null}
            format="YYYY-MM-DD"
            inputProps={{ "aria-label": "服务报表结束日期" }}
            onChange={(v) =>
              change("end", v ? moment(v).format("YYYY-MM-DD") : "")
            }
          />
        </label>
        <label>
          工单状态
          <Select
            aria-label="服务报表工单状态"
            value={form.status}
            onChange={(v) => change("status", v)}
            dataSource={[
              { value: "", label: "全部状态" },
              ...[
                "NEW",
                "ASSIGNED",
                "ACCEPTED",
                "IN_PROGRESS",
                "WAITING_PARTS",
                "PENDING_REVIEW",
                "CLOSED",
                "CANCELLED",
              ].map((value) => ({ value, label: labels[value] })),
            ]}
          />
        </label>
        <label>
          服务商编号
          <Input
            aria-label="服务报表服务商编号"
            value={form.supplier}
            maxLength={120}
            onChange={(v) => change("supplier", v)}
            onPressEnter={queryNow}
          />
        </label>
        <label>
          工单来源
          <Select
            aria-label="服务报表工单来源"
            value={form.source}
            onChange={(v) => change("source", v)}
            dataSource={[
              { value: "", label: "全部来源" },
              { value: "LOCAL", label: "本地创建" },
              { value: "EXTERNAL", label: "第三方接入" },
            ]}
          />
        </label>
        <label>
          预约情况
          <Select
            aria-label="服务报表预约情况"
            value={form.overdue}
            onChange={(v) => change("overdue", v)}
            dataSource={[
              { value: "", label: "不限" },
              { value: "true", label: "仅预约超时" },
            ]}
          />
        </label>
        <Button type="primary" onClick={queryNow} loading={loading}>
          查询报表
        </Button>
        <Button
          onClick={() => {
            setForm(initial);
            setQuery(initial);
            setPage(1);
            setSelection({});
            setRevision((v) => v + 1);
          }}
        >
          重置条件
        </Button>
      </div>
      {Object.entries(selection).map(([field,name]) => (
        <Message key={field} type="notice" shape="inline">
          {field === "engineer" ? "工程师" : "渠道"}：{name}。
          <Button text onClick={()=>clearSelection(field)}>
            清除此条件
          </Button>
        </Message>
      ))}
      {error && (
        <Message type="error">
          {error}
          <Button text onClick={() => setRevision((v) => v + 1)}>
            重试查询
          </Button>
        </Message>
      )}
      <p className="muted">
        当前结果：{query.start} 至 {query.end} ·{" "}
        {query.basis === "closed" ? "关单日期" : "创建日期"}
        {result ? " · 统计截至 " + time(result.asOf) : ""}
      </p>
      <Table
        dataSource={summary}
        loading={loading}
        hasBorder={false}
        className="scroll-table"
        emptyContent={error ? "统计读取失败" : "暂无统计"}
      >
        <Table.Column title="工单数" dataIndex="total" width={100} />
        <Table.Column title="已关闭" dataIndex="closed" width={100} />
        <Table.Column title="已取消" dataIndex="cancelled" width={100} />
        <Table.Column title="等待备件" dataIndex="waitingParts" width={100} />
        <Table.Column title="预约超时" dataIndex="overdue" width={100} />
        <Table.Column title="累计复核退回" dataIndex="returned" width={130} />
        <Table.Column
          title="平均历时（小时）"
          dataIndex="averageHours"
          cell={(v) => v ?? "—"}
          width={150}
        />
      </Table>
      {result?.summary.missingCloseTime > 0 && (
        <Message type="warning">
          有 {result.summary.missingCloseTime}{" "}
          张已关闭工单缺少关闭审计时间，不计入平均历时，不能用最后修改时间代替。
        </Message>
      )}
      {result?.summary.invalidCloseTime > 0 &&
        <Message type="warning">有 {result.summary.invalidCloseTime} 张工单的关单时间早于创建时间，未计入平均历时。请核对原单审计记录。</Message>}
      <Tab
        activeKey={query.view}
        onChange={(view) => {
          setQuery((v) => ({ ...v, view }));
          setForm((v) => ({ ...v, view }));
          setPage(1);
        }}
      >
        {views.map((v) => (
          <Tab.Item title={v.label} key={v.key} />
        ))}
      </Tab>
      <Table
        dataSource={result?.items || []}
        loading={loading}
        primaryKey="id"
        hasBorder={false}
        fixedHeader
        maxBodyHeight={540}
        className="scroll-table"
        emptyContent={error ? "报表读取失败，请重试" : "当前条件没有工单"}
      >
        {query.view === "orders"
          ? [
              <Table.Column
                key="title"
                title="工单"
                width={250}
                cell={(_, i, x) => (
                  <Button
                    text
                    type="primary"
                    className="record-link"
                    onClick={() => {
                      openOrder(x.id,{form,query,page,selection});
                    }}
                  >
                    {x.title}
                  </Button>
                )}
              />,
              <Table.Column
                key="status"
                title="状态"
                width={100}
                cell={(_, i, x) => <StatusText value={x.status} label={labels[x.status]} />}
              />,
              <Table.Column
                key="owner"
                title="工程师"
                dataIndex="owner_name"
                width={120}
              />,
              <Table.Column
                key="supplier"
                title="服务商"
                dataIndex="supplier"
                width={140}
              />,
              <Table.Column
                key="channel"
                title="渠道"
                dataIndex="channel_name"
                width={140}
              />,
              <Table.Column
                key="source"
                title="外部来源"
                width={130}
                cell={(_, i, x) => x.external_source || "本地创建"}
              />,
              <Table.Column
                key="created"
                title="创建时间"
                width={165}
                cell={(_, i, x) => time(x.createdAt)}
              />,
              <Table.Column
                key="closed"
                title="关闭时间"
                width={165}
                cell={(_, i, x) =>
                  x.closedAt
                    ? time(x.closedAt)
                    : x.status === "CLOSED"
                      ? "无关闭审计"
                      : "—"
                }
              />,
              <Table.Column
                key="overdue"
                title="预约超时"
                width={100}
                cell={(_, i, x) => (x.overdue ? "是" : "否")}
              />,
              <Table.Column
                key="returned"
                title="退回次数"
                dataIndex="returned"
                width={100}
              />,
            ]
          : [
              <Table.Column
                key="name"
                title={query.view === "engineers" ? "工程师" : "渠道"}
                dataIndex="name"
                width={180}
              />,
              <Table.Column
                key="total"
                title="工单数"
                dataIndex="total"
                width={100}
              />,
              <Table.Column
                key="closed"
                title="已关闭"
                dataIndex="closed"
                width={100}
              />,
              <Table.Column
                key="cancelled"
                title="已取消"
                dataIndex="cancelled"
                width={100}
              />,
              <Table.Column
                key="waiting"
                title="等待备件"
                dataIndex="waitingParts"
                width={100}
              />,
              <Table.Column
                key="overdue"
                title="预约超时"
                dataIndex="overdue"
                width={100}
              />,
              <Table.Column
                key="returned"
                title="累计退回"
                dataIndex="returned"
                width={100}
              />,
              <Table.Column
                key="average"
                title="平均历时（小时）"
                dataIndex="averageHours"
                width={150}
                cell={(v) => v ?? "—"}
              />,
              <Table.Column
                key="action"
                title="操作"
                width={110}
                cell={(_, i, x) => (
                  <Button text type="primary" onClick={() => drill(x)}>
                    查看明细
                  </Button>
                )}
              />,
            ]}
      </Table>
      <div className="pagination">
        <span>
          共 {result?.total || 0}{" "}
          {query.view === "orders" ? "张工单" : "个分组"}
        </span>
        <Pagination
          current={page}
          pageSize={20}
          total={result?.total || 0}
          disabled={loading || Boolean(error)}
          onChange={setPage}
        />
      </div>
      {result && <Message type="notice">{result.basis}</Message>}
    </>
  );
}
