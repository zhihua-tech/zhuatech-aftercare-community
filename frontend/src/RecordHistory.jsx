import React, { useEffect, useState } from "react";
import { Button, Timeline, Pagination, Message, Loading } from "@alifd/next";
import { labels } from "./catalog";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
export default function RecordHistory({ api, item, actionName, time }) {
  const [page, setPage] = useState(1),
    [revision, setRevision] = useState(0),
    [result, setResult] = useState(null),
    [loading, setLoading] = useState(false),
    [error, setError] = useState("");
  const [selected, setSelected] = useState(null),
    [detail, setDetail] = useState(null),
    [detailError, setDetailError] = useState(""),
    [detailRevision, setDetailRevision] = useState(0);
  useEffect(() => {
    setPage(1);
  }, [item.id, item.version]);
  useEffect(() => {
    setSelected(null);
    setDetail(null);
    setDetailError("");
  }, [item.id, item.version, page, revision]);
  useEffect(() => {
    if (!selected) return;
    let active = true;
    setDetail(null);
    setDetailError("");
    api(`/entities/${item.kind}/${item.id}/history/${selected}`)
      .then((value) => active && setDetail(value))
      .catch((e) => active && setDetailError(e.message));
    return () => {
      active = false;
    };
  }, [selected, detailRevision, item.id, item.kind, item.version]);
  useEffect(() => {
    let current = true;
    setLoading(true);
    setError("");
    setResult(null);
    api(`/entities/${item.kind}/${item.id}/history?page=${page}`)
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
      <div className="page-heading">
        <h3>操作记录</h3>
        <Button
          text
          onClick={() => setRevision((v) => v + 1)}
          disabled={loading}
        >
          刷新记录
        </Button>
      </div>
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
          <p className="muted">暂无操作记录</p>
        )}
        <Timeline>
          {(result?.items || []).map((h) => (
            <Timeline.Item
              key={h.id}
              title={actionName(h.action)}
              time={time(h.created_at)}
              content={
                <div>
                  <div className="row-actions">
                    <span>{h.actor_name || h.actor_id}</span>
                    <Button
                      text
                      type="primary"
                      onClick={() => {
                        setDetail(null);
                        setDetailError("");
                        setSelected(selected === h.id ? null : h.id);
                      }}
                    >
                      {selected === h.id ? "收起办理说明" : "查看办理说明"}
                    </Button>
                  </div>
                  {selected === h.id && (
                    <div aria-live="polite" className="history-explanation">
                      {detailError ? (
                        <Message type="error">
                          {detailError}
                          <Button
                            text
                            type="primary"
                            onClick={() => setDetailRevision((v) => v + 1)}
                          >
                            重试办理说明
                          </Button>
                        </Message>
                      ) : !detail ? (
                        <p className="muted">正在读取办理说明…</p>
                      ) : (
                        <>
                          {detail.claimLine&&<p>本次申诉范围：{detail.claimLine}</p>}
                          {!detail.statusBefore && !detail.statusAfter ? (
                            <p>此操作未记录状态变化。</p>
                          ) : (
                            <p>
                              状态：
                              {labels[detail.statusBefore] ||
                                detail.statusBefore ||
                                "未创建"}{" "}
                              →{" "}
                              {labels[detail.statusAfter] ||
                                detail.statusAfter ||
                                "未记录"}
                            </p>
                          )}
                          {(detail.versionBefore >= 0 ||
                            detail.versionAfter >= 0) && (
                            <p>
                              版本：
                              {detail.versionBefore < 0
                                ? "—"
                                : detail.versionBefore}{" "}
                              →{" "}
                              {detail.versionAfter < 0
                                ? "—"
                                : detail.versionAfter}
                            </p>
                          )}
                          <p
                            style={{
                              whiteSpace: "pre-wrap",
                              overflowWrap: "anywhere",
                            }}
                          >
                            说明：
                            {detail.reason ||
                              "此操作未记录人工办理说明；完整审计由授权管理员查询。"}
                          </p>
                        </>
                      )}
                    </div>
                  )}
                </div>
              }
            />
          ))}
        </Timeline>
      </Loading>
      <div className="pagination">
        <span>
          {error
            ? "操作记录尚未读取成功"
            : `共 ${result?.total || 0} 条操作记录`}
        </span>
        <Pagination
          current={page}
          pageSize={20}
          total={result?.total || 0}
          onChange={setPage}
          disabled={loading || Boolean(error)}
        />
      </div>
    </section>
  );
}
