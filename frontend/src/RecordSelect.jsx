import React, { useEffect, useState } from "react";
import { Select, Button, Message } from "@alifd/next";
import { labels } from "./catalog";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
export default function RecordSelect({
  kind,
  purpose = "",
  recordId = "",
  orderIds = "",
  firstFee = "",
  value,
  onChange,
  multiple,
  disabled,
  id,
  label,
  api,
}) {
  const [search, setSearch] = useState(""),
    [query, setQuery] = useState(""),
    [page, setPage] = useState(1),
    [revision, setRevision] = useState(0);
  const [result, setResult] = useState({ items: [], selected: [], total: 0 }),
    [loading, setLoading] = useState(false),
    [error, setError] = useState("");
  const selected = Array.isArray(value) ? value.join(",") : value || "";
  useEffect(() => {
    const timer = setTimeout(() => {
      setQuery(search);
      setPage(1);
    }, 250);
    return () => clearTimeout(timer);
  }, [search]);
  useEffect(() => {
    setPage(1);
  }, [purpose, recordId, orderIds, firstFee]);
  useEffect(() => {
    let active = true;
    setLoading(true);
    setError("");
    api(
      "/options/" +
        kind +
        "?" +
        new URLSearchParams({
          q: query,
          page,
          purpose,
          recordId,
          orderIds,
          firstFee,
          selected,
        }),
    )
      .then((r) => {
        if (![r?.items,r?.selected].every(rows=>Array.isArray(rows)&&rows.every(v=>v&&typeof v.value==='string'&&typeof v.label==='string')))
          throw Error("关联候选数据不完整，请重试");
        if (active) setResult(r);
      })
      .catch((e) => {
        if (active) setError(e.message);
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [kind, query, page, purpose, recordId, orderIds, firstFee, selected, revision]);
  const choices = [
    ...new Map(
      [...result.items, ...result.selected].map((r) => [
        r.value,
        {
          ...r,
          disabled: loading || Boolean(error) || r.orderAllowed===false,
          label: r.label + " / " + (labels[r.status] || r.status),
        },
      ]),
    ).values(),
  ];
  const activeChain = kind === "contracts" && purpose === "assets"
    || kind === "assets" && purpose === "orders";
  return (
    <div>
      <Select
        id={id}
        aria-label={label}
        showSearch
        filterLocal={false}
        onSearch={setSearch}
        hasClear={!disabled && !loading && !error}
        disabled={disabled}
        mode={multiple ? "multiple" : "single"}
        dataSource={choices}
        value={value}
        onChange={(next) => {
          if (!loading && !error) onChange(next, multiple ? undefined : choices.find(row => row.value === next));
        }}
        state={loading ? "loading" : error ? "error" : undefined}
        placeholder="输入名称、编号或编码搜索"
        style={{ width: "100%" }}
        notFoundContent={
          error
            ? "查询失败，请重试"
            : loading
              ? "正在查询"
              : kind === "assets" && purpose === "orders"
                ? "无可建单档案，请核对合同有效期、剩余次数、自销状态及厂商凭证"
              : activeChain
                ? "没有可用记录，请检查项目、合同及档案状态"
                : kind === "engineers" && (orderIds || recordId)
                  ? "没有符合查询条件且预约不冲突的工程师"
                : kind === "orders" && purpose === "fees"
                  ? "没有可补建结费的已关单工单"
                  : kind === "orders" && purpose === "parts"
                    ? "没有可申请备件的工单"
                    : "没有符合条件的记录"
        }
      />
      {kind==="assets"&&purpose==="orders"&&selected&&!loading&&!error&&
        (result.selected.find(x=>x.value===selected)?.orderAllowed===false?
          <Message type="warning" shape="inline">{result.selected.find(x=>x.value===selected)?.serviceBlocks?.join("；")||"此档案当前不可建单，请重新选择"}</Message>:
          !result.selected.some(x=>x.value===selected)&&<Message type="warning" shape="inline">所选档案已不符合受理条件，请重新选择。</Message>)}
      {error && (
        <Message type="error" shape="inline">
          {error}{" "}
          <Button text type="primary" onClick={() => setRevision((v) => v + 1)}>
            重试
          </Button>
        </Message>
      )}
      {!disabled && !error && result.total > 50 && (
        <div className="lookup-paging">
          <span>
            共 {result.total} 项 · 第 {page} 页
          </span>
          <Button
            text
            disabled={loading || page === 1}
            onClick={() => setPage((v) => v - 1)}
          >
            上一页
          </Button>
          <Button
            text
            disabled={loading || page * 50 >= result.total}
            onClick={() => setPage((v) => v + 1)}
          >
            下一页
          </Button>
        </div>
      )}
    </div>
  );
}
