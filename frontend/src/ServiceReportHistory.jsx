import StatusText from "./StatusText.mjs";
import React, { useEffect, useState } from "react";
import { Button, Table, Pagination, Message, Loading } from "@alifd/next";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
const events = {
  SUBMIT_orders: "提交报告",
  RETURN_orders: "退回重办",
  CLOSE_orders: "复核关闭",
};
const checks = {
  DONE: "已完成",
  WAIVED: "已批准豁免",
  CANCELLED: "开工前已取消",
  TODO: "选做未完成",
};
export default function ServiceReportHistory({ api, item, download, time }) {
  const [page, setPage] = useState(1),
    [revision, setRevision] = useState(0);
  const [data, setData] = useState(null),
    [error, setError] = useState("");
  const [selected, setSelected] = useState(null),
    [detail, setDetail] = useState(null);
  const [detailError, setDetailError] = useState(""),
    [retry, setRetry] = useState(0);
  useEffect(() => {
    setPage(1);
  }, [item.id, item.version]);
  useEffect(() => {
    let active = true;
    setData(null);
    setError("");
    setSelected(null);
    setDetail(null);
    api(`/orders/${item.id}/reports?page=${page}`)
      .then((r) => active && setData(r))
      .catch((e) => active && setError(e.message));
    return () => {
      active = false;
    };
  }, [item.id, item.version, page, revision]);
  useEffect(() => {
    if (!selected) return;
    let active = true;
    setDetail(null);
    setDetailError("");
    api(`/orders/${item.id}/reports/${selected}`)
      .then((r) => active && setDetail(r))
      .catch((e) => active && setDetailError(e.message));
    return () => {
      active = false;
    };
  }, [item.id, item.version, selected, retry]);
  const report = detail?.report;
  return (
    <section className="detail-section">
      <div className="page-heading">
        <h3>服务报告与复核历史</h3>
        <Button text onClick={() => setRevision((v) => v + 1)}>
          刷新报告历史
        </Button>
      </div>
      <p className="muted">
        每次提交保留报告、工时里程、履约检查和当时附件。退回后重新提交生成新版本；不替代客户签收。
      </p>
      {error ? (
        <Message type="error">
          {error}
          <Button text onClick={() => setRevision((v) => v + 1)}>
            重试报告历史
          </Button>
        </Message>
      ) : (
        <Loading visible={!data} style={{ width: "100%" }}>
          <Table
            dataSource={data?.items || []}
            hasBorder={false}
            primaryKey="id"
            className="scroll-table"
            emptyContent={data ? "尚未提交服务报告" : "正在读取报告历史…"}
          >
            <Table.Column
              title="处理时间"
              dataIndex="created_at"
              width={180}
              cell={time}
            />
            <Table.Column
              title="环节"
              dataIndex="action"
              width={110}
              cell={(v) => events[v] || v}
            />
            <Table.Column title="办理人" dataIndex="actor_name" width={150} />
            <Table.Column
              title="操作"
              width={100}
              cell={(_, i, row) => (
                <Button
                  text
                  type="primary"
                  onClick={() => {
                    setDetail(null);
                    setDetailError("");
                    setSelected(row.id === selected ? null : row.id);
                  }}
                >
                  {selected === row.id ? "收起报告" : "查看报告"}
                </Button>
              )}
            />
          </Table>
        </Loading>
      )}
      {data && (
        <div className="pagination">
          <Pagination
            current={page}
            pageSize={20}
            total={data.total}
            onChange={setPage}
          />
        </div>
      )}
      {selected && (
        <div className="history-explanation" aria-live="polite">
          {detailError ? (
            <Message type="error">
              {detailError}
              <Button text onClick={() => setRetry((v) => v + 1)}>
                重试报告详情
              </Button>
            </Message>
          ) : !detail ? (
            <p>正在读取报告内容…</p>
          ) : (
            <>
              <h4>
                {events[detail.action]} ·{" "}
                {report.revision ? `第${report.revision}版` : "历史记录"}
              </h4>
              <p>
                {detail.actor} · {time(detail.time)} · 工单版本{" "}
                {detail.orderVersion}
              </p>
              {detail.legacy && (
                <Message type="notice">
                  此记录早于报告快照功能。仅展示当时审计中的报告文字，未记录附件和检查项快照，不以当前附件补作历史凭证。
                </Message>
              )}
              <dl className="settings-grid">
                <dt>办理说明</dt>
                <dd
                  style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}
                >
                  {detail.reason || "未记录"}
                </dd>
                <dt>服务报告</dt>
                <dd
                  style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}
                >
                  {report.report || "未记录"}
                </dd>
                <dt>工时 / 里程</dt>
                <dd>
                  {report.hours ?? "未记录"} 小时 /{" "}
                  {report.distance ?? "未记录"} 公里
                </dd>
                {!detail.legacy && (
                  <>
                    <dt>报告提交</dt>
                    <dd>
                      {report.submittedByName} · {time(report.submittedAt)}
                    </dd>
                  </>
                )}
              </dl>
              {!detail.legacy && (
                <>
                  <h4>提交时附件</h4>
                  {!report.attachments.length ? (
                    <p className="muted">本次提交未关联附件</p>
                  ) : (
                    report.attachments.map((file) => (
                      <div key={file.id}>
                        <Button
                          text
                          type="primary"
                          onClick={async () => {
                            try {
                              await download(
                                "/attachments/" + file.id,
                                file.name,
                              );
                            } catch (e) {
                              Message.error(e.message);
                            }
                          }}
                        >
                          {file.name}
                        </Button>{" "}
                        <span className="muted">
                          {Math.ceil(file.size_bytes / 1024)} KB
                        </span>
                      </div>
                    ))
                  )}
                  <h4>提交时履约检查</h4>
                  <Table
                    dataSource={report.checklist}
                    primaryKey="id"
                    className="scroll-table"
                    hasBorder={false}
                    emptyContent="本次报告未设置检查项"
                  >
                    <Table.Column
                      title="检查项"
                      dataIndex="title"
                      width={200}
                    />
                    <Table.Column
                      title="结果"
                      dataIndex="status"
                      width={120}
                      cell={(v) => <StatusText value={v} label={checks[v]} />}
                    />
                    <Table.Column
                      title="执行说明"
                      cell={(_, i, row) => (
                        <span
                          style={{
                            whiteSpace: "pre-wrap",
                            overflowWrap: "anywhere",
                          }}
                        >
                          {row.result || row.waiverReason || "—"}
                        </span>
                      )}
                    />
                    <Table.Column
                      title="模板版本"
                      width={150}
                      cell={(_, i, row) =>
                        row.templateCode
                          ? `${row.templateCode} · 第${row.templateRevision}版`
                          : "单独设置"
                      }
                    />
                  </Table>
                </>
              )}
            </>
          )}
        </div>
      )}
    </section>
  );
}
