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
} from "@alifd/next";
import moment from "moment";
import { labels } from "./catalog";
import { reportTotal, snapshotAmount } from "./SnapshotAmount.mjs";

// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
export default function SettlementReport({ api, download, saved, openRecord }) {
  const today = moment.utc().utcOffset(480).format("YYYY-MM-DD");
  const initial = {
    start: moment(today).subtract(29, "days").format("YYYY-MM-DD"),
    end: today,
    status: "",
    payee: "",
    supplier: "",
  };
  const [form, setForm] = useState(saved?.form||initial),
    [query, setQuery] = useState(saved?.query||initial),
    [page, setPage] = useState(saved?.page||1);
  const [revision, setRevision] = useState(0);
  const [result, setResult] = useState(null),
    [loading, setLoading] = useState(false),
    [error, setError] = useState(""),
    [exporting, setExporting] = useState(false);
  const params = new URLSearchParams(query).toString();
  useEffect(() => {
    let active = true;
    setLoading(true);
    setError("");
    setResult(null);
    api("/reports/settlement?" + params + "&page=" + page)
      .then((r) => {
        if(!Array.isArray(r?.items)||!r.items.every(row=>row?.id&&row.data)||!Array.isArray(r.summary)||!r.summary.every(row=>row?.status))
          throw Error("报表数据不完整，请重试");
        if(active) setResult(r);
      })
      .catch((e) => active && setError(e.message))
      .finally(() => active && setLoading(false));
    return () => {
      active = false;
    };
  }, [params, page, revision]);
  const change = (key, value) => setForm((v) => ({ ...v, [key]: value || "" }));
  const link=(kind,id,title)=>id?<Button text type="primary" onClick={()=>openRecord(kind,id,{form,query,page})}>{title}</Button>:"—";
  const allocation=r=>r.data.allocationKnown===false?"归集待核对":r.data.allocationId ? <>
    <StatusText value={r.data.allocationStatus}/>{" "}
    {link(r.data.payeeType==="PERSON"?"withdrawals":"bills",r.data.allocationId,r.data.payeeType==="PERSON"?"查看提现":"查看账单")}
  </> : r.data.allocated?"已归集":r.data.ready?"可归集":r.status==="CONFIRMED"?"来源待核对":"未归集";
  return (
    <>
      <div className="page-heading">
        <div>
          <h1>结费明细报表</h1>
        </div>
        <Button
          disabled={loading || exporting || !result}
          onClick={async () => {
            setExporting(true);
            try {
              await download(
                "/reports/settlement/export?" + params,
                "结费明细-" + query.start + "-" + query.end + ".csv",
              );
            } catch (e) {
              setError(e.message);
            } finally {
              setExporting(false);
            }
          }}
          loading={exporting}
        >
          导出当前查询
        </Button>
      </div>
      <div className="filters report-filters">
        <label>
          创建开始日期
          <DatePicker
            value={form.start ? moment(form.start) : null}
            format="YYYY-MM-DD"
            inputProps={{ "aria-label": "报表开始日期" }}
            onChange={(v) =>
              change("start", v ? moment(v).format("YYYY-MM-DD") : "")
            }
          />
        </label>
        <label>
          创建结束日期
          <DatePicker
            value={form.end ? moment(form.end) : null}
            format="YYYY-MM-DD"
            inputProps={{ "aria-label": "报表结束日期" }}
            onChange={(v) =>
              change("end", v ? moment(v).format("YYYY-MM-DD") : "")
            }
          />
        </label>
        <label>
          费用状态
          <Select
            aria-label="报表费用状态"
            value={form.status}
            onChange={(v) => change("status", v)}
            dataSource={[
              { value: "", label: "全部状态" },
              ...[
                "DRAFT",
                "APPROVED",
                "CONFIRMED",
                "DISPUTED",
                "REJECTED",
                "PAID",
              ].map((value) => ({ value, label: labels[value] })),
            ]}
          />
        </label>
        <label>
          收款主体
          <Select
            aria-label="报表收款主体"
            value={form.payee}
            onChange={(v) => change("payee", v)}
            dataSource={[
              { value: "", label: "全部主体" },
              { value: "PERSON", label: "个人" },
              { value: "SUPPLIER", label: "服务商" },
            ]}
          />
        </label>
        <label>
          服务商编号
          <Input
            aria-label="报表服务商编号"
            value={form.supplier}
            maxLength={120}
            onChange={(v) => change("supplier", v)}
            placeholder="精确匹配"
          />
        </label>
        <Button
          type="primary"
          loading={loading}
          onClick={() => {
            if (!form.start || !form.end) {
              setError("请选择起止日期");
              return;
            }
            setPage(1);
            setQuery({ ...form });
            setRevision((v) => v + 1);
          }}
        >
          查询
        </Button>
        <Button
          disabled={loading}
          onClick={() => {
            setForm(initial);
            setQuery(initial);
            setPage(1);
            setRevision((v) => v + 1);
          }}
        >
          重置
        </Button>
      </div>
      {error && <Message type="error">{error}</Message>}
      {result && (
        <>
          <Message type="notice">{result.basis}</Message>
          <section className="table-panel dashboard-table">
            <h2>查询结果汇总</h2>
            <Table
              hasBorder={false}
              dataSource={result.summary}
              primaryKey="status"
              emptyContent="当前条件下没有费用记录"
            >
              <Table.Column
                title="费用状态"
                dataIndex="status"
                cell={(v) => <StatusText value={v} label={labels[v]} />}
              />
              <Table.Column title="笔数" dataIndex="count" />
              <Table.Column
                title="金额（元）"
                dataIndex="amount"
                cell={(v,i,row) => row.unknownAmountCount>0
                  ? <>已知 {reportTotal(row.knownAmountText??row.knownAmount)}<small className="code-line">另有 {row.unknownAmountCount} 笔待核对</small></>
                  : reportTotal(row.knownAmountText??v)}
              />
              <Table.Column
                title="其中可归集金额（元）"
                cell={(_, i, row) =>
                  row.status === "CONFIRMED"
                    ? reportTotal(row.unallocatedText??row.unallocated)
                    : "—"
                }
              />
            </Table>
          </section>
        </>
      )}
      <section className="table-panel dashboard-table">
        <h2>费用明细</h2>
        <Table
          loading={loading}
          hasBorder={false}
          fixedHeader
          maxBodyHeight={460}
          className="scroll-table desktop-record-table"
          dataSource={result?.items || []}
          primaryKey="id"
          emptyContent={
            error ? "查询失败，请调整条件后重试" : "没有符合条件的费用"
          }
        >
          <Table.Column
            title="费用单"
            width={210}
            lock="left"
            cell={(_, i, r) => link("fees",r.id,r.title)}
          />
          <Table.Column
            title="状态"
            dataIndex="status"
            width={110}
            cell={(v) => <StatusText value={v} label={labels[v]} />}
          />
          <Table.Column
            title="收款主体"
            width={100}
            cell={(_, i, r) => labels[r.data.payeeType] || r.data.payeeType}
          />
          <Table.Column title="服务商编号" dataIndex="supplier" width={150} />
          <Table.Column
            title="金额（元）"
            width={120}
            cell={(_, i, r) => snapshotAmount(r.data.amount)}
          />
          <Table.Column
            title="关联工单"
            width={180}
            cell={(_, i, r) => link("orders",r.data.orderId,"查看工单")}
          />
          <Table.Column
            title="归集状态"
            width={140}
            cell={(_, i, r) => allocation(r)}
          />
          <Table.Column
            title="创建时间（北京时间）"
            width={210}
            cell={(_, i, r) =>
              moment(r.createdAt).utcOffset(480).format("YYYY-MM-DD HH:mm:ss")
            }
          />
        </Table>
        <div className="mobile-record-list" aria-label="结费明细">
          {result?.items.map(r=><article key={r.id}>
            <div className="mobile-record-heading">{link("fees",r.id,r.title)}<StatusText value={r.status}/></div>
            <p>{labels[r.data.payeeType]||"收款主体待核对"} · {snapshotAmount(r.data.amount)==="待核对"?"金额待核对":snapshotAmount(r.data.amount)+" 元"}{r.supplier?" · "+r.supplier:""}</p>
            <p>{moment(r.createdAt).utcOffset(480).format("YYYY-MM-DD HH:mm")}（北京时间）</p>
            <div className="row-actions">{allocation(r)}{r.data.orderId&&link("orders",r.data.orderId,"查看工单")}</div>
          </article>)}
          {!result?.items.length&&<p role="status">{loading?"正在查询…":error?"查询未完成":"没有符合条件的费用"}</p>}
        </div>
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
      </section>
    </>
  );
}
