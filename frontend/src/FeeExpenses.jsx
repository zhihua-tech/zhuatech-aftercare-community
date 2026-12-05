import React, { useState, useEffect } from "react";
import {
  Button,
  Table,
  Dialog,
  Form,
  Input,
  Select,
  Message,
} from "@alifd/next";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
const categories = {
  TRANSPORT: "交通",
  LODGING: "住宿",
  MATERIAL: "临时材料",
  OTHER: "其他",
};
const blank = () => ({
  category: "TRANSPORT",
  description: "",
  quantity: "1",
  unitPrice: "",
  attachmentIds: [],
  evidenceNote: "",
});
function cents(v) {
  if (!/^\d+(\.\d{1,2})?$/.test(String(v))) return null;
  const [a, b = ""] = String(v).split(".");
  return BigInt(a) * 100n + BigInt(b.padEnd(2, "0"));
}
function total(line) {
  const q = cents(line.quantity),
    p = cents(line.unitPrice);
  return q === null || p === null ? null : (q * p + 50n) / 100n;
}
function money(v) {
  return v === null
    ? "待填写"
    : `${v / 100n}.${String(v % 100n).padStart(2, "0")}`;
}
export default function FeeExpenses({
  api,
  item,
  user,
  attachments,
  download,
  refresh,
  onDialogChange,
}) {
  const [editing, setEditing] = useState(false),
    [lines, setLines] = useState([]),
    [selected, setSelected] = useState(0),
    [reason, setReason] = useState(""),
    [error, setError] = useState(""),
    [busy, setBusy] = useState(false);
  useEffect(() => {
    onDialogChange(editing);
    return () => onDialogChange(false);
  }, [editing, onDialogChange]);
  const saved = item.data.expenseLines || [];
  function begin() {
    setLines(
      saved.map((l) => ({
        category: l.category,
        description: l.description,
        quantity: String(l.quantity),
        unitPrice: String(l.unitPrice),
        attachmentIds: l.attachments.map((f) => f.id),
        evidenceNote: l.evidenceNote,
      })),
    );
    setReason("");
    setSelected(0);
    setError("");
    setEditing(true);
  }
  const current = lines[selected];
  function change(key, value) {
    setLines((all) =>
      all.map((l, i) => (i === selected ? { ...l, [key]: value } : l)),
    );
  }
  function add() {
    setLines((all) => [...all, blank()]);
    setSelected(lines.length);
  }
  async function save() {
    if (busy) return;
    setError("");
    if (!reason.trim()) {
      setError("请填写本次修改说明。");
      return;
    }
    for (let i = 0; i < lines.length; i++) {
      const l = lines[i],
        q = cents(l.quantity),
        price = cents(l.unitPrice),
        value = total(l);
      if (
        !l.description.trim() ||
        q === null ||
        q <= 0n ||
        q > 100000000n ||
        price === null ||
        value === null ||
        value <= 0n ||
        value > 10000000000n ||
        (!l.attachmentIds.length && !l.evidenceNote.trim())
      ) {
        setSelected(i);
        setError(
          `请核对第 ${i + 1} 条的名称、数量、单价和凭证；无附件必须填写说明。`,
        );
        return;
      }
    }
    setBusy(true);
    try {
      await api(`/entities/fees/${item.id}/actions/EDIT_EXPENSE_LINES`, {
        version: item.version,
        reason,
        lines,
      });
      setEditing(false);
      Message.success("非标费用明细已保存，须由其他财务人员审核。");
      await refresh(item.id);
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <section className="detail-section">
      <div className="page-heading">
        <div>
          <h3>非标费用明细</h3>
          <p>逐条四舍五入至分后汇总；不自动核验发票或计算税费。</p>
        </div>
        {["ADMIN", "FINANCE"].includes(user.role) &&
          item.status === "DRAFT" &&
          !item.data.allocationId && (
            <Button onClick={begin}>维护费用明细</Button>
          )}
      </div>
      {!Object.hasOwn(item.data, "expenseLines") &&
        Number(item.data.extra) > 0 && (
          <Message type="notice">
            本单现有非标费用为汇总金额 {item.data.extra}{" "}
            元，尚无结构化明细。首次保存明细将替换该金额，请完整录入全部费用。
          </Message>
        )}
      <Table
        dataSource={saved}
        primaryKey="lineNo"
        hasBorder={false}
        className="scroll-table"
        emptyContent="尚无非标费用明细"
      >
        <Table.Column title="序号" dataIndex="lineNo" width={60} />
        <Table.Column
          title="类别"
          width={90}
          cell={(_, i, l) => categories[l.category] || l.category}
        />
        <Table.Column title="费用说明" dataIndex="description" width={200} />
        <Table.Column title="数量" dataIndex="quantity" width={80} />
        <Table.Column
          title="单价（元）"
          dataIndex="unitPrice"
          width={100}
          cell={(v) => Number(v).toFixed(2)}
        />
        <Table.Column
          title="金额（元）"
          dataIndex="amount"
          width={100}
          cell={(v) => Number(v).toFixed(2)}
        />
        <Table.Column
          title="凭证 / 说明"
          width={230}
          cell={(_, i, l) => (
            <>
              {l.attachments.map((f) => (
                <div key={f.id}>
                  <Button
                    text
                    type="primary"
                    className="record-link"
                    onClick={async () => {
                      try {
                        await download("/attachments/" + f.id, f.name);
                      } catch (e) {
                        Message.error(e.message);
                      }
                    }}
                  >
                    {f.name}
                  </Button>
                </div>
              ))}
              {l.evidenceNote && <p>{l.evidenceNote}</p>}
            </>
          )}
        />
      </Table>
      {Object.hasOwn(item.data, "expenseLines") && (
        <p className="muted">
          非标费用合计：{item.data.extra}{" "}
          元；已纳入本单结费总额，不能再次重复加计。
        </p>
      )}
      <Dialog
        title="维护按单非标费用"
        visible={editing}
        className="editor"
        style={{ width: "min(1000px, 95vw)" }}
        shouldLockScroll
        onOk={save}
        onCancel={() => !busy && setEditing(false)}
        onClose={() => !busy && setEditing(false)}
        closeMode={busy ? [] : ["close", "esc"]}
        okProps={{ loading: busy }}
        cancelProps={{ disabled: busy }}
      >
        <Message type="notice">
          明细保存后替换原非标费用合计。请先在本结费单上传凭证，再关联到费用行；没有凭证时须填写原因，由独立审核人判断是否接受。
        </Message>
        {error && <Message type="error">{error}</Message>}
        <div className="action-bar">
          <Button disabled={busy || lines.length >= 30} onClick={add}>
            新增费用行
          </Button>
          <span className="muted">共 {lines.length} / 30 行</span>
        </div>
        <Table
          dataSource={lines.map((l, i) => ({ ...l, index: i }))}
          primaryKey="index"
          hasBorder={false}
          className="scroll-table"
          emptyContent="点击新增费用行；空明细保存会将非标费用清零"
        >
          <Table.Column title="序号" width={60} cell={(_, i) => i + 1} />
          <Table.Column
            title="类别"
            width={90}
            cell={(_, i, l) => categories[l.category]}
          />
          <Table.Column
            title="费用说明"
            width={230}
            cell={(_, i, l) => l.description || "待填写"}
          />
          <Table.Column
            title="金额（元）"
            width={110}
            cell={(_, i, l) => money(total(l))}
          />
          <Table.Column
            title="操作"
            width={150}
            cell={(_, i) => (
              <>
                <Button
                  text
                  type="primary"
                  disabled={busy}
                  onClick={() => setSelected(i)}
                >
                  {selected === i ? "正在编辑" : "编辑"}
                </Button>
                <Button
                  text
                  warning
                  disabled={busy}
                  onClick={() => {
                    setLines((all) => all.filter((_, n) => n !== i));
                    setSelected(0);
                  }}
                >
                  移除
                </Button>
              </>
            )}
          />
        </Table>
        {current && (
          <section className="detail-section">
            <h3>第 {selected + 1} 条费用</h3>
            <Form className="form-grid">
              <Form.Item label="费用类别" required>
                <Select
                  aria-label="非标费用类别"
                  value={current.category}
                  onChange={(v) => change("category", v)}
                  disabled={busy}
                  dataSource={Object.entries(categories).map(
                    ([value, label]) => ({ value, label }),
                  )}
                />
              </Form.Item>
              <Form.Item label="费用说明" required>
                <Input
                  aria-label="非标费用说明"
                  value={current.description}
                  maxLength={200}
                  onChange={(v) => change("description", v)}
                  disabled={busy}
                />
              </Form.Item>
              <Form.Item label="数量" required>
                <Input
                  aria-label="费用数量"
                  value={current.quantity}
                  maxLength={12}
                  onChange={(v) => change("quantity", v)}
                  disabled={busy}
                />
              </Form.Item>
              <Form.Item label="单价（元）" required>
                <Input
                  aria-label="费用单价"
                  value={current.unitPrice}
                  maxLength={14}
                  onChange={(v) => change("unitPrice", v)}
                  disabled={busy}
                />
              </Form.Item>
              <Form.Item label="本单凭证附件">
                <Select
                  aria-label="费用凭证附件"
                  mode="multiple"
                  value={current.attachmentIds}
                  disabled={busy}
                  dataSource={attachments.map((f) => ({
                    value: f.id,
                    label: f.name,
                  }))}
                  onChange={(v) => change("attachmentIds", v)}
                  placeholder="最多3份；只能选择本单附件"
                />
              </Form.Item>
              <Form.Item
                label="凭证说明"
                required={!current.attachmentIds.length}
              >
                <Input.TextArea
                  aria-label="费用凭证说明"
                  value={current.evidenceNote}
                  maxLength={500}
                  onChange={(v) => change("evidenceNote", v)}
                  disabled={busy}
                />
              </Form.Item>
            </Form>
          </section>
        )}
        <Form className="form-grid detail-section">
          <Form.Item label="本次修改说明" required>
            <Input.TextArea
              aria-label="费用明细修改说明"
              value={reason}
              maxLength={1000}
              onChange={setReason}
              disabled={busy}
            />
          </Form.Item>
        </Form>
        <p className="muted">
          保存后由服务端校验并重新计算，最终合计以保存结果为准。审核通过前不能归集到账单或提现。
        </p>
      </Dialog>
    </section>
  );
}
