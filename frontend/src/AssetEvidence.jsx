import StatusText from "./StatusText.mjs";
import React, { useEffect, useState } from "react";
import {
  Button,
  Table,
  Pagination,
  Dialog,
  Form,
  Input,
  Select,
  DatePicker,
  Message,
} from "@alifd/next";
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
const conclusions = {
  AUTHENTIC: "凭证表明为正品",
  NOT_AUTHENTIC: "凭证表明非正品",
  INCONCLUSIVE: "凭证无法确定真伪",
};
const statuses = {
  PENDING: "待复核",
  APPROVED: "当前复核结论",
  REJECTED: "已驳回",
  CANCELLED: "已撤销申请",
  REVOKED: "结论已撤销",
  SUPERSEDED: "历史结论",
};
const reviews = {
  NOT_REVIEWED: "未有复核结论",
  REVIEWED_DOCUMENT: "凭证已人工复核",
  LEGACY_DOCUMENT: "历史人工复核（未留存原件摘要）",
  EXPIRED: "凭证已过期",
  STALE: "档案信息已变化",
  NEEDS_CHECK: "已复核凭证待核对",
  UNTRUSTED_SIGNER: "签名或公钥待核对",
  VERIFIED_STATEMENT: "厂商签名已验证并复核",
};
const actionLabels = {
  EVIDENCE_APPROVE: "复核通过",
  EVIDENCE_REJECT: "驳回",
  EVIDENCE_CANCEL: "撤销申请",
  EVIDENCE_REVOKE: "撤销结论",
};
export default function AssetEvidence({
  api,
  asset,
  user,
  attachments,
  refresh,
  download,
  onDialogChange,
}) {
  const [page, setPage] = useState(1),
    [data, setData] = useState(null),
    [error, setError] = useState(""),
    [loading, setLoading] = useState(false),
    [revision, setRevision] = useState(0);
  const [editor, setEditor] = useState(null),
    [form, setForm] = useState({}),
    [reason, setReason] = useState(""),
    [busy, setBusy] = useState(false),
    [saveError, setSaveError] = useState("");
  useEffect(() => {
    onDialogChange(!!editor);
    return () => onDialogChange(false);
  }, [!!editor, onDialogChange]);
  useEffect(() => {
    let active = true;
    setLoading(true);
    setData(null);
    setError("");
    api("/assets/" + asset.id + "/evidence?page=" + page)
      .then((r) => {
        if (typeof r?.summary?.reviewStatus!=="string" || typeof r.summary.blocksNewService!=="boolean" ||
          typeof r.signedEvidenceAvailable!=="boolean" || !Number.isSafeInteger(r.total)||r.total<0||
          r.page!==page||r.pageSize!==20||!Array.isArray(r.items)||r.items.length>20||
          !r.items.every(x=>x?.id&&x.kind==="assetEvidence"&&x.data?.assetId===asset.id))
          throw Error("凭证复核数据不完整，请重试");
        if(active) setData(r);
      })
      .catch((e) => {if(active){setData(null);setError(e.message);}})
      .finally(() => active && setLoading(false));
    return () => {
      active = false;
    };
  }, [asset.id, asset.version, page, revision]);
  const open = (value) => {
    setEditor(value);
    setForm({ conclusion: "INCONCLUSIVE" });
    setReason("");
    setSaveError("");
  };
  const actions = (item) => [
    ...(item.status === "PENDING" &&
    item.owner !== user.id &&
    ["ADMIN", "REVIEWER"].includes(user.role)
      ? ["EVIDENCE_APPROVE", "EVIDENCE_REJECT"]
      : []),
    ...(item.status === "PENDING" &&
    item.owner === user.id &&
    ["ADMIN", "DISPATCHER"].includes(user.role)
      ? ["EVIDENCE_CANCEL"]
      : []),
    ...(item.status === "APPROVED" &&
    item.owner !== user.id &&
    ["ADMIN", "REVIEWER"].includes(user.role)
      ? ["EVIDENCE_REVOKE"]
      : []),
  ];
  const rowActions=x=><div className="row-actions">
    <Button text type="primary" disabled={loading||!!error} onClick={()=>open({item:x,view:true})}>查看凭证</Button>
    {actions(x).map(action=><Button text type="primary" key={action} disabled={loading||!!error}
      onClick={()=>open({item:x,action})}>{actionLabels[action]}</Button>)}</div>;
  const save = async () => {
    if (busy) return;
    setSaveError("");
    if (!reason.trim()) {
      setSaveError("请填写操作说明");
      return;
    }
    if (
      editor.create && !editor.signed &&
      [
        "issuer",
        "reference",
        "conclusion",
        "checkedDate",
        "validUntil",
        "attachmentId",
      ].some((k) => !String(form[k] || "").trim())
    ) {
      setSaveError("请填写全部必填字段，并选择本档案的凭证附件");
      return;
    }
    if(editor.signed&&!form.signedStatement?.trim()){setSaveError("请粘贴厂商签发的完整声明");return;}
    setBusy(true);
    try {
      await api(
        "/entities/assets/" +
          asset.id +
          "/actions/" +
          (editor.create ? "EVIDENCE_SUBMIT" : editor.action),
        {
          ...(editor.signed ? {evidenceMode:"SIGNED_V1",signedStatement:form.signedStatement.trim()} :
            editor.create ? form : { evidenceId: editor.item.id }),
          version: asset.version,
          reason,
        },
      );
      setEditor(null);
      setRevision((v) => v + 1);
      await refresh(asset.id);
      Message.success("凭证处理已保存");
    } catch (e) {
      setSaveError(e.message);
    } finally {
      setBusy(false);
    }
  };
  return (
    <section className="detail-section">
      <div className="page-heading">
        <h3>厂商凭证复核</h3>
        <div className="row-actions">
        {["ADMIN", "DISPATCHER"].includes(user.role) &&
          asset.status === "ACTIVE" && (
            <Button
              disabled={loading || !!error}
              onClick={() => open({ create: true })}
            >
              登记核验凭证
            </Button>
          )}
        {["ADMIN","DISPATCHER"].includes(user.role)&&asset.status==="ACTIVE"&&data?.signedEvidenceAvailable&&
          <Button disabled={loading||!!error} onClick={()=>open({create:true,signed:true})}>导入厂家签名声明</Button>}
        </div>
      </div>
      <Message type="notice" shape="inline">
        厂商凭证与合同权益、内部标签分开核验。此处不查询厂商在线系统。
      </Message>
      {error && (
        <Message type="error">
          {error}
          <Button text onClick={() => setRevision((v) => v + 1)}>
            重试
          </Button>
        </Message>
      )}
      {data && (
        <p>
          {reviews[data.summary.reviewStatus] || data.summary.reviewStatus}
          {data.summary.conclusion
            ? " · " + conclusions[data.summary.conclusion]
            : ""}
          {data.summary.blocksNewService
            ? (["NEEDS_CHECK","UNTRUSTED_SIGNER"].includes(data.summary.reviewStatus)?"；请核对原始凭证后再建单。":"；负面结论未处理，禁止新建服务工单。")
            : ""}
        </p>
      )}
      <Table
        dataSource={data?.items || []}
        loading={loading}
        hasBorder={false}
        className="scroll-table desktop-record-table"
        primaryKey="id"
        emptyContent={error ? "读取失败" : "暂无厂商凭证记录"}
      >
        <Table.Column
          title="凭证编号 / 出具方"
          width={200}
          cell={(_, i, x) => (
            <>
              <div>{x.data.reference}</div>
              <small className="muted">{x.data.issuer}</small>
            </>
          )}
        />
        <Table.Column
          title="凭证结论"
          width={150}
          cell={(_, i, x) => conclusions[x.data.conclusion]}
        />
        <Table.Column
          title="状态"
          width={120}
          cell={(_, i, x) => <StatusText value={x.status} label={statuses[x.status]} />}
        />
        <Table.Column
          title="有效至"
          width={110}
          cell={(_, i, x) => x.data.validUntil}
        />
        <Table.Column
          title="操作"
          width={200}
          cell={(_, i, x) => rowActions(x)}
        />
      </Table>
      <div className="mobile-record-list">
        {loading?<p role="status">正在读取凭证…</p>:data&&!data.items.length?<p>暂无厂商凭证记录</p>:null}
        {data?.items.map(x=><article key={x.id}>
          <div className="mobile-record-heading"><strong>{x.data.reference}</strong><StatusText value={x.status} label={statuses[x.status]}/></div>
          <p>{x.data.issuer} · {conclusions[x.data.conclusion]||'结论待核对'}<br/>有效至 {x.data.validUntil||'待核对'}</p>
          {rowActions(x)}</article>)}
      </div>
      {data?.total>20&&<div className="pagination">
        <span>共 {data?.total || 0} 份凭证</span>
        <Pagination
          current={page}
          pageSize={20}
          total={data?.total || 0}
          onChange={setPage}
          disabled={loading}
        />
      </div>}
      {editor && (
        <Dialog
          visible
          title={
            editor.signed?"导入厂家签名声明":editor.create
              ? "登记厂商核验凭证"
              : editor.view
                ? "厂商凭证详情"
                : actionLabels[editor.action]
          }
          style={{ width: 640, maxWidth: "calc(100vw - 24px)" }}
          closeMode={busy ? [] : ["close", "esc", "mask"]}
          onClose={() => !busy && setEditor(null)}
          footer={
            editor.view ? (
              <Button onClick={() => setEditor(null)}>关闭</Button>
            ) : (
              <>
                <Button disabled={busy} onClick={() => setEditor(null)}>
                  取消
                </Button>
                <Button type="primary" loading={busy} onClick={save}>
                  {editor.create ? "提交复核" : "确认处理"}
                </Button>
              </>
            )
          }
        >
          {saveError && <Message type="error">{saveError}</Message>}
          {editor.signed ? <Form component="div" field={false} labelAlign="top">
              <Form.Item label="厂商签名声明（JWS）" asterisk>
                <Input.TextArea aria-label="厂商签名声明" rows={5} maxLength={8192} disabled={busy} value={form.signedStatement||""}
                  onChange={v=>setForm({...form,signedStatement:v})}/>
              </Form.Item>
              <p className="muted">签发方、序列号、核验结论和有效期从签名原文读取，提交后由另一位复核人确认。</p>
            </Form>:editor.create ? (
            <Form component="div" field={false} labelAlign="top">
              <Form.Item label="凭证出具方" asterisk>
                <Input
                  aria-label="凭证出具方"
                  value={form.issuer || ""}
                  maxLength={120}
                  disabled={busy}
                  onChange={(v) => setForm({ ...form, issuer: v })}
                />
              </Form.Item>
              <Form.Item label="凭证编号或查询参考号" asterisk>
                <Input
                  aria-label="凭证参考号"
                  value={form.reference || ""}
                  maxLength={200}
                  disabled={busy}
                  onChange={(v) => setForm({ ...form, reference: v })}
                />
              </Form.Item>
              <Form.Item label="凭证记载的核验结论" asterisk>
                <Select
                  aria-label="凭证核验结论"
                  value={form.conclusion}
                  dataSource={Object.entries(conclusions).map(
                    ([value, label]) => ({ value, label }),
                  )}
                  disabled={busy}
                  onChange={(v) => setForm({ ...form, conclusion: v })}
                />
              </Form.Item>
              <Form.Item label="核验日期（北京时间）" asterisk>
                <DatePicker
                  aria-label="凭证核验日期"
                  value={form.checkedDate || null}
                  format="YYYY-MM-DD"
                  disabled={busy}
                  onChange={(v) =>
                    setForm({
                      ...form,
                      checkedDate: v ? v.format("YYYY-MM-DD") : "",
                    })
                  }
                />
              </Form.Item>
              <Form.Item label="凭证有效至" asterisk>
                <DatePicker
                  aria-label="凭证有效日期"
                  value={form.validUntil || null}
                  format="YYYY-MM-DD"
                  disabled={busy}
                  onChange={(v) =>
                    setForm({
                      ...form,
                      validUntil: v ? v.format("YYYY-MM-DD") : "",
                    })
                  }
                />
              </Form.Item>
              <Form.Item label="本档案的凭证附件" asterisk>
                <Select
                  aria-label="厂商凭证附件"
                  value={form.attachmentId || null}
                  dataSource={attachments.map((f) => ({
                    value: f.id,
                    label: f.name,
                  }))}
                  disabled={busy}
                  onChange={(v) => setForm({ ...form, attachmentId: v })}
                />
                {attachments.length === 0 && (
                  <p className="muted">
                    请先取消，在档案“附件”区上传 PDF 或图片后再登记。
                  </p>
                )}
              </Form.Item>
            </Form>
          ) : (
            <dl className="settings-grid">
              <dt>档案序列号</dt>
              <dd>{editor.item.data.serial}</dd>
              <dt>制造商</dt>
              <dd>{editor.item.data.manufacturer}</dd>
              <dt>凭证出具方</dt>
              <dd>{editor.item.data.issuer}</dd>
              <dt>凭证参考号</dt>
              <dd>{editor.item.data.reference}</dd>
              <dt>凭证结论</dt>
              <dd>{conclusions[editor.item.data.conclusion]}</dd>
              <dt>核验日期 / 有效至</dt>
              <dd>
                {editor.item.data.checkedDate} / {editor.item.data.validUntil}
              </dd>
              <dt>凭证附件</dt>
              <dd>
                {editor.item.data.evidenceMode==="SIGNED_V1"?<Button text type="primary" onClick={()=>download(
                    "/assets/"+asset.id+"/evidence/"+editor.item.id+"/signed-original","manufacturer-statement.jws")}>下载签名原文</Button>:
                <Button
                  text
                  type="primary"
                  onClick={() =>
                    download(
                      "/assets/"+asset.id+"/evidence/"+editor.item.id+"/document-original",
                      editor.item.data.attachmentName,
                    )
                  }
                >
                  {editor.item.data.attachmentName}
                </Button>}
              </dd>
              {editor.item.data.evidenceMode!=="SIGNED_V1"&&<><dt>登记时原件摘要</dt><dd className="identifier">{editor.item.data.documentSha256||"历史记录未留存"}</dd></>}
              {editor.item.data.signerKeyId&&<><dt>签发公钥编号</dt><dd>{editor.item.data.signerKeyId}</dd></>}
              <dt>提交人</dt>
              <dd>{editor.item.data.submittedBy}</dd>
              <dt>复核人</dt>
              <dd>{editor.item.data.reviewedBy || "待复核"}</dd>
              <dt>状态</dt>
              <dd><StatusText value={editor.item.status} label={statuses[editor.item.status]} /></dd>
              <dt>最近处理说明</dt>
              <dd>{editor.item.data.lastReason}</dd>
            </dl>
          )}
          {!editor.view && (
            <Form component="div" field={false} labelAlign="top">
              <Form.Item label="操作说明" asterisk>
                <Input.TextArea
                  aria-label="凭证操作说明"
                  rows={3}
                  maxLength={1000}
                  disabled={busy}
                  value={reason}
                  onChange={setReason}
                />
              </Form.Item>
            </Form>
          )}
        </Dialog>
      )}
    </section>
  );
}
