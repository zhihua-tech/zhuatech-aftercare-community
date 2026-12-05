import StatusText from "./StatusText.mjs";
import React, { useState, useEffect, useRef } from "react";
import { Button, Input, Form, Table, Pagination, Message } from "@alifd/next";
import { labels } from "./catalog";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
export default function FormulaTools({ api, item, open }) {
  const [page, setPage] = useState(1),
    [versions, setVersions] = useState(null),
    [error, setError] = useState(""),
    [revision, setRevision] = useState(0);
  const [input, setInput] = useState({ hours: "1", distance: "0", extra: "0" }),
    [result, setResult] = useState(null),
    [busy, setBusy] = useState(false),
    [trialError, setTrialError] = useState("");
  const generation = useRef(0);
  useEffect(() => {
    generation.current++;
    setResult(null);
    setTrialError("");
    setBusy(false);
    return () => {
      generation.current++;
    };
  }, [item.id, item.version]);
  useEffect(() => {
    let active = true;
    setVersions(null);
    setError("");
    api(`/formulas/${item.id}/versions?page=${page}`)
      .then((x) => active && setVersions(x))
      .catch((e) => active && setError(e.message));
    return () => {
      active = false;
    };
  }, [item.id, item.version, page, revision]);
  async function calculate() {
    if (
      Object.values(input).some(
        (v) => !/^\d+(\.\d{1,2})?$/.test(v) || Number(v) > 100000000,
      )
    ) {
      setTrialError("工时、里程和非标费用须为非负数字，最多两位小数。");
      return;
    }
    setBusy(true);
    setTrialError("");
    setResult(null);
    const current = generation.current;
    try {
      const value = await api(`/formulas/${item.id}/preview`, {
        ...input,
        version: item.version,
      });
      if (current === generation.current) setResult(value);
    } catch (e) {
      if (current === generation.current) setTrialError(e.message);
    } finally {
      if (current === generation.current) setBusy(false);
    }
  }
  const rows = result
    ? [
        { name: "基础费用", value: result.calculation.base },
        {
          name: `工时 ${result.calculation.hours} × 单价 ${item.data.hourRate}`,
          value: result.calculation.labor,
        },
        {
          name: `里程 ${result.calculation.distance} × 单价 ${item.data.kmRate}`,
          value: result.calculation.travel,
        },
        { name: "非标费用", value: result.calculation.extra },
        { name: "合计（四舍五入至分）", value: result.calculation.amount },
      ]
    : [];
  return (
    <>
      <section className="detail-section">
        <h2>公式试算</h2>
        <p className="muted">
          按当前查看的规则版本试算，仅用于核对，不生成费用、不发起付款。未生效或停用版本不能直接用于新工单。
        </p>
        <Form className="form-grid">
          {[
            ["hours", "工时"],
            ["distance", "里程（公里）"],
            ["extra", "非标费用（元）"],
          ].map(([key, label]) => (
            <Form.Item label={label} key={key} required>
              <Input
                aria-label={"试算" + label}
                value={input[key]}
                disabled={busy}
                onChange={(v) => {
                  setInput((x) => ({ ...x, [key]: v }));
                  setResult(null);
                }}
              />
            </Form.Item>
          ))}
        </Form>
        <Button onClick={calculate} loading={busy}>
          计算费用
        </Button>
        {trialError && <Message type="error">{trialError}</Message>}
        {result && (
          <>
            <Table dataSource={rows} hasBorder={false} primaryKey="name">
              <Table.Column title="计算项" dataIndex="name" />
              <Table.Column
                title="金额（元）"
                dataIndex="value"
                cell={(v) => String(v)}
              />
            </Table>
            <p className="muted">{result.notice}</p>
          </>
        )}
      </section>
      <section className="detail-section">
        <h2>同系列规则版本</h2>
        <p className="muted">
          新版本启用后，旧版标记为历史版本；已配置旧版的工单仍按原版结费。主动停用则阻断尚未生成的结费，需财务重新配置。
        </p>
        {error && (
          <Message type="error">
            {error}
            <Button text onClick={() => setRevision((v) => v + 1)}>
              重试版本查询
            </Button>
          </Message>
        )}
        <Table
          dataSource={versions?.items || []}
          loading={!versions && !error}
          hasBorder={false}
          primaryKey="id"
          emptyContent={error ? "版本读取失败" : "暂无版本"}
        >
          <Table.Column
            title="版本"
            cell={(_, i, x) => (
              <Button
                text
                type="primary"
                disabled={x.id === item.id}
                onClick={() => open(x.id, "formulas")}
              >
                V{x.data.ruleVersion || 1}
                {x.id === item.id ? "（当前查看）" : ""}
              </Button>
            )}
          />
          <Table.Column
            title="状态"
            cell={(_, i, x) => <StatusText value={x.status} label={labels[x.status]} />}
          />
          <Table.Column
            title="基础费"
            cell={(_, i, x) => String(x.data.base)}
          />
          <Table.Column
            title="工时单价"
            cell={(_, i, x) => String(x.data.hourRate)}
          />
          <Table.Column
            title="里程单价"
            cell={(_, i, x) => String(x.data.kmRate)}
          />
        </Table>
        {versions && (
          <div className="pagination">
            <span>共 {versions.total} 个版本</span>
            <Pagination
              current={page}
              pageSize={20}
              total={versions.total}
              onChange={setPage}
            />
          </div>
        )}
      </section>
    </>
  );
}
