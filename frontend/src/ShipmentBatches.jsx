import React, { useState, useEffect } from "react";
import {
  Button,
  Table,
  Pagination,
  Message,
  Dialog,
  Form,
  Input,
} from "@alifd/next";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
const date = (value) =>
  new Date(value).toLocaleString("zh-CN", {
    timeZone: "Asia/Shanghai",
    hour12: false,
  });
export default function ShipmentBatches({ api, part, user, onDialogChange }) {
  const [page, setPage] = useState(1),
    [revision, setRevision] = useState(0);
  const [result, setResult] = useState(null),
    [error, setError] = useState("");
  const [editing, setEditing] = useState(null),
    [form, setForm] = useState({});
  const [saving, setSaving] = useState(false),
    [saveError, setSaveError] = useState("");
  const [history, setHistory] = useState(null),
    [historyPage, setHistoryPage] = useState(1),
    [historyResult, setHistoryResult] = useState(null),
    [historyError, setHistoryError] = useState("");
  const base = "/parts/" + part.id + "/shipments";
  useEffect(() => {
    onDialogChange(Boolean(editing || history));
    return () => onDialogChange(false);
  }, [editing, history, onDialogChange]);
  useEffect(() => {
    let active = true;
    setResult(null);
    setError("");
    api(base + "?page=" + page)
      .then((r) => active && setResult(r))
      .catch((e) => active && setError(e.message));
    return () => {
      active = false;
    };
  }, [base, page, revision, part.version]);
  useEffect(() => {
    if (!history) return;
    let active = true;
    setHistoryResult(null);
    setHistoryError("");
    api(base + "/" + history.id + "/history?page=" + historyPage)
      .then((r) => active && setHistoryResult(r))
      .catch((e) => active && setHistoryError(e.message));
    return () => {
      active = false;
    };
  }, [base, history, historyPage, revision]);
  async function save() {
    if (saving) return;
    if (![form.carrier, form.tracking, form.reason].every((v) => v?.trim())) {
      setSaveError("请填写承运商、运单号和更正原因。");
      return;
    }
    setSaving(true);
    setSaveError("");
    try {
      await api(base + "/" + editing.id + "/correct", {
        version: editing.version,
        ...form,
      });
      setEditing(null);
      setRevision((v) => v + 1);
      Message.success("物流信息已更正，发货数量和库存未改变。");
    } catch (e) {
      setSaveError(e.message);
    } finally {
      setSaving(false);
    }
  }
  return (
    <section className="detail-section">
      <div className="page-heading">
        <div>
          <h3>发货批次</h3>
          <p>每次部分发货独立留档；此处是人工物流登记，不代表承运商已签收。</p>
        </div>
        <Button onClick={() => setRevision((v) => v + 1)}>刷新发货批次</Button>
      </div>
      {error && (
        <Message type="error">
          {error}{" "}
          <Button text type="primary" onClick={() => setRevision((v) => v + 1)}>
            重试
          </Button>
        </Message>
      )}
      <Table
        dataSource={result?.items || []}
        primaryKey="id"
        hasBorder={false}
        className="scroll-table"
        loading={!result && !error}
        emptyContent={
          error
            ? "查询失败"
            : !result
              ? "正在加载…"
              : "暂无独立发货批次；升级前发货请查看下方处理流水"
        }
      >
        <Table.Column
          title="发货时间（北京时间）"
          width={180}
          cell={(_, i, row) => date(row.data.shippedAt)}
        />
        <Table.Column
          title="批次数量"
          width={90}
          cell={(_, i, row) => row.data.quantity}
        />
        <Table.Column
          title="承运商 / 配送方式"
          width={180}
          cell={(_, i, row) => row.data.carrier || "未登记"}
        />
        <Table.Column
          title="运单号 / 配送凭证"
          width={220}
          cell={(_, i, row) => row.data.tracking}
        />
        <Table.Column
          title="操作"
          width={160}
          cell={(_, i, row) => (
            <div className="row-actions">
              <Button
                text
                type="primary"
                onClick={() => {
                  setHistoryPage(1);
                  setHistory(row);
                }}
              >
                物流记录
              </Button>
              {["ADMIN", "WAREHOUSE"].includes(user.role) && (
                <Button
                  text
                  type="primary"
                  onClick={() => {
                    setEditing(row);
                    setSaveError("");
                    setForm({
                      carrier: row.data.carrier,
                      tracking: row.data.tracking,
                      reason: "",
                    });
                  }}
                >
                  更正物流
                </Button>
              )}
            </div>
          )}
        />
      </Table>
      {!!result?.total && (
        <div className="pagination">
          <span>共 {result.total} 批</span>
          <Pagination
            current={page}
            total={result.total}
            pageSize={20}
            onChange={setPage}
          />
        </div>
      )}
      <Dialog
        title="更正发货批次物流"
        visible={Boolean(editing)}
        className="editor"
        style={{ width: "min(680px, 95vw)" }}
        shouldLockScroll
        closeable={!saving}
        onClose={() => {
          if (!saving) setEditing(null);
        }}
        footer={
          <>
            <Button disabled={saving} onClick={() => setEditing(null)}>
              取消
            </Button>
            <Button
              type="primary"
              loading={saving}
              disabled={saving}
              onClick={save}
            >
              保存更正
            </Button>
          </>
        }
      >
        {saveError && <Message type="error">{saveError}</Message>}
        <p>
          发货数量 {editing?.data.quantity}
          ，只能更正物流文字；数量错误须核查实物和原业务，不可在此修改。
        </p>
        <Form fullWidth labelAlign="top">
          <Form.Item label="承运商 / 配送方式（必填）">
            <Input
              aria-label="批次承运商"
              maxLength={100}
              value={form.carrier || ""}
              disabled={saving}
              onChange={(v) => setForm((f) => ({ ...f, carrier: v }))}
            />
          </Form.Item>
          <Form.Item label="运单号 / 配送凭证（必填）">
            <Input
              aria-label="批次运单号"
              maxLength={160}
              value={form.tracking || ""}
              disabled={saving}
              onChange={(v) => setForm((f) => ({ ...f, tracking: v }))}
            />
          </Form.Item>
          <Form.Item label="更正原因（必填）">
            <Input.TextArea
              aria-label="物流更正原因"
              maxLength={1000}
              rows={3}
              value={form.reason || ""}
              disabled={saving}
              onChange={(v) => setForm((f) => ({ ...f, reason: v }))}
            />
          </Form.Item>
        </Form>
      </Dialog>
      <Dialog
        title="发货批次物流记录"
        visible={Boolean(history)}
        className="editor"
        style={{ width: "min(1080px, 95vw)" }}
        shouldLockScroll
        onClose={() => setHistory(null)}
        footer={<Button onClick={() => setHistory(null)}>关闭物流记录</Button>}
      >
        {historyError && (
          <Message type="error">
            {historyError}{" "}
            <Button
              text
              type="primary"
              onClick={() => setRevision((v) => v + 1)}
            >
              重试
            </Button>
          </Message>
        )}
        <Table
          dataSource={historyResult?.items || []}
          primaryKey="id"
          hasBorder={false}
          className="scroll-table"
          loading={!historyResult && !historyError}
          emptyContent="暂无记录"
        >
          <Table.Column
            title="操作时间"
            width={180}
            cell={(_, i, row) => date(row.time)}
          />
          <Table.Column title="操作人" dataIndex="actor" width={130} />
          <Table.Column
            title="动作"
            width={100}
            cell={(_, i, row) =>
              row.action === "CREATE_shipments" ? "登记发货" : "更正物流"
            }
          />
          <Table.Column
            title="更正前"
            width={220}
            cell={(_, i, row) =>
              `${row.before.carrier || "—"} / ${row.before.tracking || "—"}`
            }
          />
          <Table.Column
            title="更正后"
            width={220}
            cell={(_, i, row) =>
              `${row.after.carrier || "未登记"} / ${row.after.tracking}`
            }
          />
          <Table.Column title="说明" dataIndex="reason" width={240} />
        </Table>
        {!!historyResult?.total && (
          <div className="pagination">
            <span>共 {historyResult.total} 条</span>
            <Pagination
              current={historyPage}
              total={historyResult.total}
              pageSize={20}
              onChange={setHistoryPage}
            />
          </div>
        )}
      </Dialog>
    </section>
  );
}
