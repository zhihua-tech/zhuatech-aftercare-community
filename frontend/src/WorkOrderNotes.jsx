import React, { useEffect, useState } from "react";
import {
  Button,
  Dialog,
  Form,
  Input,
  Select,
  Timeline,
  Pagination,
  Loading,
  Message,
} from "@alifd/next";
import { labels } from "./catalog";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
const categories = {
  PROGRESS: "处理进展",
  DIAGNOSIS: "故障诊断",
  COMMUNICATION: "沟通记录",
  FOLLOW_UP: "跟进事项",
};
const when = (value) =>
  new Date(value).toLocaleString("zh-CN", {
    timeZone: "Asia/Shanghai",
    hour12: false,
  });
export default function WorkOrderNotes({
  api,
  item,
  user,
  attachments,
  refresh,
  download,
  onDialogChange,
}) {
  const [page, setPage] = useState(1),
    [revision, setRevision] = useState(0),
    [result, setResult] = useState(null),
    [error, setError] = useState(""),
    [loading, setLoading] = useState(false);
  const [edit, setEdit] = useState(null),
    [form, setForm] = useState({}),
    [saving, setSaving] = useState(false),
    [saveError, setSaveError] = useState("");
  useEffect(() => {
    onDialogChange(Boolean(edit));
    return () => onDialogChange(false);
  }, [edit, onDialogChange]);
  useEffect(() => {
    let active = true;
    setResult(null);
    setError("");
    setLoading(true);
    api(`/orders/${item.id}/notes?page=${page}`)
      .then((x) => active && setResult(x))
      .catch((e) => active && setError(e.message))
      .finally(() => active && setLoading(false));
    return () => {
      active = false;
    };
  }, [item.id, item.version, page, revision]);
  const begin = (original) => {
    setEdit({ original, orderVersion: result.orderVersion });
    setForm({
      category: original?.data.category || "PROGRESS",
      note: original?.data.note || "",
      attachments: (original?.data.evidence || []).map((x) => x.id),
      correctionReason: "",
    });
    setSaveError("");
  };
  const set = (key, value) => setForm((old) => ({ ...old, [key]: value }));
  const save = async () => {
    if (
      !form.note.trim() ||
      form.note.length > 3000 ||
      (edit.original && !form.correctionReason.trim())
    ) {
      setSaveError("请填写处理内容；更正时必须说明原因。");
      return;
    }
    setSaving(true);
    setSaveError("");
    try {
      await api(`/orders/${item.id}/notes`, {
        orderVersion: edit.orderVersion,
        category: form.category,
        note: form.note,
        attachments: form.attachments,
        ...(edit.original
          ? {
              correctsId: edit.original.id,
              correctionVersion: edit.original.version,
              correctionReason: form.correctionReason,
            }
          : {}),
      });
      setEdit(null);
      setPage(1);
      setRevision((v) => v + 1);
      await refresh(item.id);
      Message.success("处理记录已保存，原业务状态和结费金额不变");
    } catch (e) {
      setSaveError(e.message);
    } finally {
      setSaving(false);
    }
  };
  return (
    <section className="detail-section">
      <div className="page-heading">
        <h3>工单处理记录</h3>
        <div className="row-actions">
          <Button
            text
            disabled={loading}
            onClick={() => setRevision((v) => v + 1)}
          >
            刷新处理记录
          </Button>
          {result?.canWrite && (
            <Button type="primary" onClick={() => begin(null)}>
              新增处理记录
            </Button>
          )}
        </div>
      </div>
      <p className="muted">
        按工单保留诊断、进展、沟通及跟进事项。记录不自动折算工时或费用；正式服务报告仍需提交复核。
      </p>
      {error && (
        <Message type="error">
          {error}
          <Button text onClick={() => setRevision((v) => v + 1)}>
            重试处理记录
          </Button>
        </Message>
      )}
      <Loading visible={loading} style={{ width: "100%", minHeight: 40 }}>
        {result?.items.length === 0 && <p className="muted">暂无处理记录</p>}
        {result && !result.canWrite && (
          <p className="muted">
            当前身份或工单状态仅可查看；交接中、待复核、已关闭或已取消的工单不能补写或更正。
          </p>
        )}
        <Timeline>
          {(result?.items || []).map((row) => (
            <Timeline.Item
              key={row.id}
              title={
                (categories[row.data.category] || row.data.category) +
                (row.status === "SUPERSEDED" ? " · 已被更正" : "")
              }
              time={when(row.createdAt)}
              content={
                <>
                  <p className="muted">
                    {row.data.authorName} ·{" "}
                    {labels[row.data.authorRole] || row.data.authorRole} ·
                    登记时：{labels[row.data.orderState] || row.data.orderState}
                  </p>
                  <p
                    style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}
                  >
                    {row.data.note}
                  </p>
                  {row.data.correctsId && (
                    <p className="muted">
                      更正说明：{row.data.correctionReason}
                      <br />
                      原记录：
                      <span className="identifier">{row.data.correctsId}</span>
                    </p>
                  )}
                  {row.data.supersededBy && (
                    <p className="muted">
                      后续记录：
                      <span className="identifier">
                        {row.data.supersededBy}
                      </span>
                      ；原文保留供追溯。
                    </p>
                  )}
                  {(row.data.evidence || []).map((file) => (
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
                      </Button>
                    </div>
                  ))}
                  {result.canWrite &&
                    row.status === "RECORDED" &&
                    row.owner === user.id && (
                      <Button text type="primary" onClick={() => begin(row)}>
                        更正本人记录
                      </Button>
                    )}
                </>
              }
            />
          ))}
        </Timeline>
      </Loading>
      {result && (
        <div className="pagination">
          <span>共 {result.total} 条（含更正历史）</span>
          <Pagination
            current={page}
            total={result.total}
            pageSize={20}
            disabled={loading}
            onChange={setPage}
          />
        </div>
      )}
      {edit && (
        <Dialog
          visible
          title={edit.original ? "更正处理记录（保留原文）" : "新增处理记录"}
          className="editor"
          style={{ width: 680 }}
          onClose={() => !saving && setEdit(null)}
          closeMode={saving ? [] : ["close", "esc", "mask"]}
          footer={
            <>
              <Button type="primary" loading={saving} onClick={save}>
                保存记录
              </Button>
              <Button disabled={saving} onClick={() => setEdit(null)}>
                取消
              </Button>
            </>
          }
        >
          {saveError && <Message type="error">{saveError}</Message>}
          <Form className="form-grid" labelAlign="left">
            <Form.Item label="记录分类" required>
              <Select
                aria-label="处理记录分类"
                value={form.category}
                onChange={(v) => set("category", v)}
                dataSource={Object.entries(categories).map(
                  ([value, label]) => ({ value, label }),
                )}
              />
            </Form.Item>
            <Form.Item
              label="处理内容"
              required
              help="最多3000字；请勿记录密码、支付密钥或无关个人信息。"
            >
              <Input.TextArea
                aria-label="处理记录内容"
                value={form.note}
                rows={7}
                maxLength={3000}
                onChange={(v) => set("note", v)}
              />
            </Form.Item>
            <Form.Item
              label="证据附件"
              help="最多5份。先在工单附件区上传，再选择关联。"
            >
              <Select
                aria-label="处理记录附件"
                mode="multiple"
                value={form.attachments}
                onChange={(v) => set("attachments", v || [])}
                dataSource={attachments.map((f) => ({
                  value: f.id,
                  label: f.name,
                }))}
              />
            </Form.Item>
            {edit.original && (
              <Form.Item label="更正原因" required>
                <Input.TextArea
                  aria-label="处理记录更正原因"
                  value={form.correctionReason}
                  rows={3}
                  maxLength={1000}
                  onChange={(v) => set("correctionReason", v)}
                />
              </Form.Item>
            )}
          </Form>
        </Dialog>
      )}
    </section>
  );
}
