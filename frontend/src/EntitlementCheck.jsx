import React, { useEffect, useRef, useState } from "react";
import { Button, Form, Input, Message, Table } from "@alifd/next";
import { labels } from "./catalog.js";
import StatusText from "./StatusText.mjs";

// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
export default function EntitlementCheck({ api, assetId, createOrder, disabled }) {
  const [code, setCode] = useState("");
  const [result, setResult] = useState(null);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const request = useRef(0);
  useEffect(() => () => { request.current++; }, []);

  async function verify() {
    if (busy) return;
    const current = ++request.current;
    setResult(null);
    setError("");
    setBusy(true);
    try {
      const data = await api("/verify", { assetId, code: code.trim() });
      if(typeof data?.newServiceAllowed!=="boolean" || !Array.isArray(data.serviceBlocks)
          || !data.serviceBlocks.every(reason=>typeof reason==='string') || typeof data.covered!=="boolean"
          || typeof data.authenticity!=="string" || (code.trim() && data.newServiceAllowed && data.authenticity!=="VERIFIED_INTERNAL"))
        throw Error("核验结果不完整或不一致，请重新核验");
      if (current === request.current) setResult(data);
    } catch (e) {
      if (current === request.current) setError(e.message);
    } finally {
      if (current === request.current) setBusy(false);
    }
  }

  const proof = result?.manufacturerReview;
  const rows = result ? [
    { key: "contract", name: "服务合同", value: result.contract },
    { key: "period", name: "合同期限", value: [result.validFrom || "待核对", result.validUntil || "待核对"].join(" 至 ") },
    { key: "scope", name: "约定服务范围", value: result.serviceScope || "未记录" },
    { key: "covered", name: "服务权益", value: (
      <><StatusText value={result.covered ? "ACTIVE" : "EXPIRED"} label={result.covered ? "有效" : "不可用"} />
        <small className="code-line">{result.maxServices > 0 ? `总计 ${result.maxServices} 次，已关单 ${result.usedServices} 次，在途占用 ${result.reservedServices} 次，剩余 ${result.remainingServices} 次` : "合同服务次数待核对"}</small></>
    ) },
    { key: "code", name: "内部签发码", value: (
      <StatusText value={result.authenticity} label={result.authenticity === "NOT_CHECKED" ? "未输入签发码" : undefined} />
    ) },
    { key: "proof", name: "厂商凭证", value: (
      <><StatusText value={proof?.reviewStatus} />
        {proof?.conclusion && <small className="code-line">{labels[proof.conclusion] || proof.conclusion}{proof.validUntil ? " · 有效至 " + proof.validUntil : ""}</small>}</>
    ) },
  ] : [];

  return (
    <section className="detail-section">
      <h3>服务权益与来源核验</h3>
      <Form inline onSubmit={e => { e.preventDefault(); verify(); }}>
        <Form.Item label="内部签发码">
          <Input
            aria-label="内部签发码"
            placeholder="不填则仅检查权益与凭证"
            value={code}
            maxLength={128}
            disabled={busy}
            onChange={value => { setCode(value); setResult(null); setError(""); }}
          />
        </Form.Item>
        <Form.Item>
          <Button type="primary" htmlType="submit" loading={busy} disabled={busy}>核验</Button>
        </Form.Item>
        {createOrder && <Form.Item>
          <Button htmlType="button" disabled={disabled || busy || !!error ||
            (result ? !result.newServiceAllowed : !!code.trim())} onClick={()=>createOrder(code.trim())}>创建工单</Button>
        </Form.Item>}
      </Form>
      {error && <Message type="error">{error}</Message>}
      {result && <>
        <Message type={result.newServiceAllowed ? "success" : "warning"} shape="inline">
          {result.newServiceAllowed ? "当前可建单，保存时重新核验。" : "当前不能新建工单：" + result.serviceBlocks.join("；")}
        </Message>
        <Table dataSource={rows} primaryKey="key" hasBorder={false}>
          <Table.Column title="核验项目" dataIndex="name" width={112} />
          <Table.Column title="核验结果" dataIndex="value" />
        </Table>
        <Message type="notice" shape="inline">内部标签、人工凭证和厂商离线签名均不等同于厂商在线鉴定。</Message>
      </>}
    </section>
  );
}
