import React, { useEffect, useState } from "react";
import { Button, Pagination, Loading, Message } from "@alifd/next";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
const linkNames = {
  projects: {contracts:"项目合同"},
  contracts: {projects:"所属项目", assets:"服务档案", orders:"履约工单"},
  assets: {contracts:"服务合同", orders:"维修工单"},
  orders: {contracts:"服务合同", assets:"报修档案", channels:"受理渠道", parts:"备件申请", formulas:"计费规则", fees:"工单费用", bills:"服务商账单", withdrawals:"提现记录"},
  parts: {orders:"来源工单", stock:"库存物料"},
  stock: {parts:"备件申请"},
  formulas: {orders:"配置工单", fees:"计费单据"},
  fees: {orders:"来源工单", formulas:"计费规则", bills:"服务商账单", withdrawals:"提现记录"},
  bills: {fees:"账单费用", orders:"来源工单"},
  withdrawals: {fees:"提现费用", orders:"来源工单"},
  channels: {orders:"受理工单"},
};
export default function RelatedRecords({
  api,
  item,
  open,
  disabled,
  modules,
  Status,
}) {
  const [page, setPage] = useState(1),
    [revision, setRevision] = useState(0),
    [result, setResult] = useState(null),
    [loading, setLoading] = useState(false),
    [error, setError] = useState("");
  useEffect(() => {
    setPage(1);
  }, [item.id, item.version]);
  useEffect(() => {
    let current = true;
    setLoading(true);
    setError("");
    api(`/entities/${item.kind}/${item.id}/related?page=${page}`)
      .then((data) => current && setResult(data))
      .catch((e) => {
        if (current) {
          setResult(null);
          setError(e.message);
        }
      })
      .finally(() => current && setLoading(false));
    return () => {
      current = false;
    };
  }, [item.id, item.kind, item.version, page, revision]);
  return (
    <section className="detail-section">
      <h3>关联单据</h3>
      {error && (
        <Message type="error">
          {error}
          <Button text onClick={() => setRevision((v) => v + 1)}>
            重试
          </Button>
        </Message>
      )}
      <Loading visible={loading} style={{ width: "100%" }}>
        {!error && result?.items.length === 0 && (
          <p className="muted">暂无可查看的关联单据</p>
        )}
        {(result?.items || []).map((link) => (
          <div className="linked-record" key={link.id}>
            <span>{linkNames[item.kind]?.[link.kind] || modules[link.kind]?.name}</span>
            <Button
              className="text-button"
              text
              type="primary"
              disabled={disabled || loading}
              onClick={() => open(link.id, link.kind)}
            >
              {link.title}
            </Button>
            <Status value={link.status} />
          </div>
        ))}
      </Loading>
      {result?.total > 20 && (
        <div className="pagination">
          <span>共 {result.total} 条关联单据</span>
          <Pagination
            current={page}
            pageSize={20}
            total={result.total}
            onChange={setPage}
            disabled={disabled || loading}
          />
        </div>
      )}
    </section>
  );
}
