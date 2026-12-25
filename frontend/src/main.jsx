import React, { useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { createPortal } from "react-dom";
import moment from "moment";
import "moment/dist/locale/zh-cn";
import zhCN from "@alifd/next/es/locale/zh-cn";
import {
  Button,
  Input,
  Select,
  Table,
  Tab,
  Pagination,
  Dialog,
  Message,
  Loading,
  Icon,
  Drawer,
  Nav,
  Breadcrumb,
  DatePicker,
  Form,
  ConfigProvider,
} from "@alifd/next";
import "./vendor/aliyun-wind.css";
import "./style.css";
import Status from "./StatusText.mjs";
import SettlementReport from "./SettlementReport";
import { reportTotal, listMoney, stockBalanceText } from "./SnapshotAmount.mjs";
import IntegrationJobs from "./IntegrationJobs";
import PaymentChecks from "./PaymentChecks";
import WechatConfirmation from "./WechatConfirmation";
import RecordSelect from "./RecordSelect";
import UserDirectory from "./UserDirectory";
import AuditTrail from "./AuditTrail";
import PolicyCenter from "./PolicyCenter";
import ChecklistTemplates from "./ChecklistTemplates";
import { createAttachmentUploader } from "./AttachmentUpload.mjs";
import AssetEvidence from "./AssetEvidence";
import EntitlementCheck from "./EntitlementCheck";
import RecordHistory from "./RecordHistory";
import RelatedRecords from "./RelatedRecords";
import OrderHandovers from "./OrderHandovers";
import BatchDispatch from "./BatchDispatch";
import ShipmentBatches from "./ShipmentBatches";
import ChannelReceipts from "./ChannelReceipts";
import OrderShipments from "./OrderShipments";
import StockReservations from "./StockReservations";
import FormulaTools from "./FormulaTools";
import FeeExpenses from "./FeeExpenses";
import SettlementLines from "./SettlementLines";
import PartReturnLots from "./PartReturnLots";
import ServiceReport from "./ServiceReport";
import WorkOrderNotes from "./WorkOrderNotes";
import ServiceReportHistory from "./ServiceReportHistory";
import { primaryWorkflowAction, reportResubmissionDefaults, warningWorkflowAction, partActionAvailable } from "./WorkflowActions.mjs";
import { readRoute, taskLink, taskActionLabel, orderHandoverLink } from "./RouteState.mjs";
import { loadLatestDetail } from "./DetailRequest.mjs";
import ServiceChecklist from "./ServiceChecklist";
import {WechatIdentityPanel,WechatBindingReturn,WechatRecipient} from "./WechatIdentity";
import {
  modules,
  actions,
  labels,
  names,
  userFields,
  profileFields,
  visible,
  moduleStates,
} from "./catalog";

// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/
// 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。
const stateText = (x) => labels[x] || x;
const recordStateText = (kind,status) => kind==="contracts" && status==="ACTIVE" ? "已启用" : stateText(status);
const contractPeriod = data => (data.startDate || "待核对")+" 至 "+(data.endDate || "待核对");
moment.locale('zh-cn');
const time = (x) => new Date(x).toLocaleString("zh-CN", { hour12: false, timeZone: "Asia/Shanghai" });
let expired = () => {};
const pendingKeys = new Map();
const uploadAttachment = createAttachmentUploader({token:()=>sessionStorage.getItem('aftercare-token')||'',onUnauthorized:()=>expired()});
// 上海如静知华信息科技有限公司 https://www.zhuatech.cn/：业务文字操作统一使用主题组件。
function ActionLink({className = "text-button", children, ...props}) {
  return <Button text type="primary" className={className} {...props}>{children}</Button>;
}
function actionName(value) {
  if(value.startsWith('CHANNEL_RECEIPT_'))return ({SUBMIT:'登记渠道回执',VERIFY:'核实渠道回执',REJECT:'驳回回执登记'})[value.replace('CHANNEL_RECEIPT_','').replace(/_bills$/,'')]||'渠道回执办理';
  if(value==="DOWNLOAD_CHANNEL_PACKET")return "下载渠道结费核对资料";
  if(value.startsWith('CHECKLIST_'))return ({CHECKLIST_ADD:'新增履约检查项',CHECKLIST_COMPLETE:'登记检查完成',CHECKLIST_REQUEST_WAIVER:'申请检查豁免',CHECKLIST_APPROVE_WAIVER:'批准检查豁免',CHECKLIST_REJECT_WAIVER:'退回执行检查',CHECKLIST_REOPEN:'要求重新执行检查',CHECKLIST_CANCEL:'取消未开工检查项',CHECKLIST_TEMPLATE_APPLIED:'应用履约检查模板',CHECKLIST_TEMPLATE_EDIT:'编辑检查模板',CHECKLIST_TEMPLATE_SUBMIT:'提交检查模板审批',CHECKLIST_TEMPLATE_APPROVE:'批准检查模板生效',CHECKLIST_TEMPLATE_REJECT:'驳回检查模板',CHECKLIST_TEMPLATE_CANCEL:'撤销检查模板',CHECKLIST_TEMPLATE_DISABLE:'停用检查模板',CHECKLIST_TEMPLATE_SUPERSEDED:'替换检查模板旧版'})[value]||value;
  if(value==='CREATE_checklistTemplates')return '创建检查模板版本';
  if(value==='CREATE_worklogs')return '新增工单处理记录';
  if(value==='WORKLOG_ADDED')return '登记工单处理进展';
  if(value==='WORKLOG_SUPERSEDED')return '保留原处理记录并登记更正';
  if(value==='CREATE_shipments')return '登记发货批次';
  if(value==='SHIPMENT_CORRECT')return '更正发货批次物流';
  if(value==='EDIT_EXPENSE_LINES_fees')return '维护非标费用明细';
  if(value==='SUPERSEDE_formulas')return '启用新版并保留历史规则';
  if(value.startsWith('HANDOVER_'))return ({HANDOVER_REQUEST_orders:'发起工单交接',HANDOVER_COMPLETE_orders:'完成工单交接',HANDOVER_END_orders:'结束交接并恢复工单',HANDOVER_parts:'转移备件办理责任',HANDOVER_RELEASE:'确认移交',HANDOVER_ACCEPT:'确认接收',HANDOVER_DECLINE:'拒绝移交',HANDOVER_CANCEL:'撤销交接',HANDOVER_DISPUTE:'交接拒收',HANDOVER_RECALL:'确认实物收回'})[value]||value;
  if(value==='VERIFY_ENTITLEMENT')return '核验服务权益与产品来源';
  if(value==='ATTACHMENT_UPLOAD')return '上传业务附件';
  if(value==='CORRECTION_RELEASE_FEE')return '账单更正确认后释放费用';
  if(value==='CANCEL_WITHDRAWAL_RELEASE')return '本人撤销提现后释放费用';
  const proofAction=({EVIDENCE_SUBMIT:'提交厂商凭证',EVIDENCE_APPROVE:'复核厂商凭证',EVIDENCE_REJECT:'驳回厂商凭证',EVIDENCE_CANCEL:'撤销凭证申请',EVIDENCE_REVOKE:'撤销凭证结论',EVIDENCE_SUPERSEDED:'替换历史凭证'})[value.replace(/_assets$/,'')];
  if(proofAction)return proofAction;
  for(const [kind,items] of Object.entries(actions)) {
    const found=items.find(a=>a.key+'_'+kind===value);
    if(found) return found.label;
  }
  if(value.startsWith('CREATE_')) return '创建'+(modules[value.slice(7)]?.name||'单据');
  return ({ALLOCATE_FEE:'占用结费金额',RELEASE_FEE:'释放结费金额',STOCK_SHIP:'备件出库',STOCK_INSPECT:'质检入库',STOCK_APPROVE:'库存预占',LOGIN:'账号登录',PASSWORD_CHANGED:'修改密码',PROFILE_CHANGED:'更新个人信息',ACCOUNT_CREATE:'创建账号',ACCOUNT_CHANGE:'审核或调整账号',VIEW_DOCUMENT:'查看业务单据',INTEGRATION_CANCEL:'取消接入任务',INTEGRATION_PROCESS:'开始接入处理',INTEGRATION_RESULT:'记录接入结果',INTEGRATION_CREATE:'接收接口任务',SUBMIT_policy:'提交配置审批',APPROVE_policy:'批准配置生效',REJECT_policy:'驳回配置',CANCEL_policy:'撤销配置',SUPERSEDE_policy:'替换历史配置'})[value]||value;
}
function choiceOptions(kind, options={}, value={}) {
  const result=Object.fromEntries(Object.entries(options).map(([k,rows])=>[k,rows.map(r=>({...r,label:r.label.replace(/ \/ ([A-Z_]+)$/,(_,s)=>' / '+stateText(s))}))]));
  if(kind==='parts') result.orders=(result.orders||[]).filter(r=>['ACCEPTED','IN_PROGRESS','WAITING_PARTS'].includes(r.status));
  if(kind==='fees') {
    result.orders=(result.orders||[]).filter(r=>r.status==='CLOSED');
    result.formulas=(result.formulas||[]).filter(r=>r.status==='ACTIVE');
  }
  if(['bills','withdrawals'].includes(kind)) {
    const chosen=String(value.feeIds||'').split(',')[0];
    const supplier=(result.fees||[]).find(f=>f.value===chosen)?.supplier;
    result.fees=(result.fees||[]).filter(r=>r.status==='CONFIRMED'&&!r.allocationId&&r.payeeType===(kind==='bills'?'SUPPLIER':'PERSON')&&(supplier===undefined||r.supplier===supplier));
  }
  return result;
}
async function api(path, body, extra = {}) {
  const session = sessionStorage.getItem('aftercare-token') || '';
  const identity = body !== undefined && (path.startsWith('/entities/')||path.startsWith('/config/policies')||path.startsWith('/orders/')||path.startsWith('/parts/')||path.startsWith('/handovers')||path.startsWith('/checklist-templates'))
    ? session + '\n' + path + '\n' + JSON.stringify(body) : null;
  if(identity && !pendingKeys.has(identity) && pendingKeys.size>=128) throw Error('未确认提交过多，请先核对业务结果后刷新页面；已有提交仍可重试。');
  const requestKey = (identity && pendingKeys.get(identity)) || crypto.randomUUID();
  if(identity) pendingKeys.set(identity,requestKey);
  const response = await fetch("/api" + path, {
    signal: AbortSignal.timeout(20000),
    method: body === undefined ? "GET" : "POST",
    headers: {
      Authorization:
        "Bearer " + session,
      ...(body === undefined
        ? {}
        : {
            "Content-Type": "application/json",
            "Idempotency-Key": requestKey,
          }),
      ...extra,
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  }).catch(()=>{throw Error('请求超时或网络中断，请重试；未确认的业务提交会复用原提交标识。');});
  const retrySeconds=Number(response.headers?.get?.('Retry-After'));
  const rateMessage=Number.isInteger(retrySeconds)&&retrySeconds>0&&retrySeconds<=3600
    ? '操作过于频繁，请在 '+retrySeconds+' 秒后重试。' : '操作过于频繁，请稍后重试。';
  let data;
  try { data = await response.json(); }
  catch {
    if (!response.ok && response.status < 500) {
      if(identity) pendingKeys.delete(identity);
      if(response.status===401 && path!=="/login") expired();
      throw Error(response.status===429?rateMessage:response.status===401?'登录已失效，请重新登录':response.status===413?'提交内容超过服务允许的大小，请缩小后重试':'请求被服务拒绝（HTTP '+response.status+'），请检查后重试');
    }
    throw Error('响应格式异常，提交结果尚未确认，请重试；会复用原提交标识。');
  }
  if (!response.ok) {
    if(identity && response.status < 500) pendingKeys.delete(identity);
    if (response.status === 401 && path !== "/login") expired();
    throw Error(response.status===429?rateMessage:data?.error || "操作未完成");
  }
  if(!data || typeof data!=='object' || body!==undefined && Array.isArray(data)) throw Error('未收到有效的业务响应，结果尚未确认，请重试；会复用原提交标识。');
  if(identity) pendingKeys.delete(identity);
  return data;
}
async function download(path, name) {
  try {
  const res = await fetch("/api" + path, {
    signal: AbortSignal.timeout(60000),
    headers: {
      Authorization: "Bearer " + sessionStorage.getItem("aftercare-token"),
    },
  });
  if (!res.ok) {
    if(res.status===401)expired();
    Message.error((await res.json()).error || "下载失败");
    return;
  }
  const url = URL.createObjectURL(await res.blob());
  const link = document.createElement("a");
  link.href = url;
  link.download = name;
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
  }catch{Message.error('下载失败或网络超时，请稍后重试；未生成不完整文件。');}
}
// 统一使用官方 Wind 提示样式，避免各页面自行绘制提示框。
function Notice({children}) { return <Message type="notice" shape="inline" className="business-notice">{children}</Message>; }
function Fields({ fields, value, setValue, options = {}, locked = [], invalidField = '', kind='', recordId='', engineerPurpose='' }) {
  const formId=React.useId();
  const [feeOrder, setFeeOrder] = useState(null);
  return (
    <Form component="div" field={false} className="form-grid" labelAlign="left">
      {fields.map((f) => {
        const opts = f.key === 'claimFeeId' ? (options.billClaimLines || []) : Array.isArray(f.options)
          ? f.options.map((x) => ({ value: x, label: stateText(x) }))
          : options[f.options] || [];
        const current = value[f.key] ?? "";
        const fixed = locked.includes(f.key) || Boolean(kind === 'fees' && feeOrder?.value === value.orderId
          && ['formulaId','payeeType'].includes(f.key) && feeOrder?.[f.key]);
        return (
          <Form.Item key={f.key} id={formId+f.key} label={names[f.key] || f.key}
            asterisk={!f.optional} fullWidth
            validateState={invalidField===f.key?'error':undefined}
            help={invalidField===f.key?'请填写'+(names[f.key]||f.key):f.key==='password'&&fields.some(x=>x.key!=='username'&&x.key!=='password')?'新密码12—64字符，UTF-8编码不超过72字节；中文通常每字占3字节。':undefined}>
            {f.key==='payeeReference'?<WechatRecipient api={api} value={current} id={formId+f.key} label={names[f.key]} onChange={v=>setValue(previous=>({...previous,payeeReference:v}))}/>: ["select", "multi"].includes(f.type)&&typeof f.options==='string' ? (
              <RecordSelect id={formId+f.key} label={names[f.key]||f.key} kind={f.options} purpose={f.key==='engineerId' && engineerPurpose ? engineerPurpose : kind}
                recordId={kind==='fees' && f.key==='formulaId' ? value.orderId || '' : recordId} firstFee={['bills','withdrawals'].includes(kind)?String(value.feeIds||'').split(',')[0]:''}
                multiple={f.type==='multi'} disabled={fixed} api={api}
                value={f.type==='multi'?(current?current.split(','):[]):current}
                onChange={(v,row)=>{
                  if(kind==='fees' && f.key==='orderId' && v!==current){
                    setFeeOrder(row || null);
                    setValue({...value,orderId:v || '',formulaId:row?.formulaId || '',payeeType:row?.payeeType || ''});
                  } else setValue({...value,...(kind==='orders'&&f.key==='assetId'&&current!==v?{serviceCode:''}:{}),[f.key]:Array.isArray(v)?v.join(','):(v??'')});
                }}/>
            ) : ["select", "multi"].includes(f.type) ? (
              <Select
                id={formId+f.key}
                aria-label={names[f.key] || f.key}
                showSearch
                hasClear={f.key==='claimFeeId'}
                disabled={fixed}
                mode={f.type === "multi" ? "multiple" : "single"}
                dataSource={opts}
                value={
                  f.type === "multi"
                    ? current
                      ? current.split(",")
                      : []
                    : current
                }
                onChange={(v) =>
                  setValue({
                    ...value,
                    [f.key]: Array.isArray(v) ? v.join(",") : (v ?? ""),
                  })
                }
                placeholder={f.key==='claimFeeId'?'整张账单':'请选择'}
                style={{ width: "100%" }}
              />
            ) : ['date','datetime-local'].includes(f.type) ? (
              <DatePicker
                value={current?moment(current):null}
                format="YYYY-MM-DD"
                showTime={f.type==='datetime-local'?{format:'HH:mm'}:false}
                inputProps={{id:formId+f.key,'aria-label':names[f.key]||f.key}}
                disabled={locked.includes(f.key)}
                onChange={date=>setValue({...value,[f.key]:date?moment(date).format(f.type==='date'?'YYYY-MM-DD':'YYYY-MM-DD[T]HH:mm'):''})}
                style={{width:'100%'}}
              />
            ) : f.type === "textarea" ? (
              <Input.TextArea
                id={formId+f.key}
                aria-label={names[f.key] || f.key}
                rows={3}
                maxLength={4000}
                value={current}
                onChange={(v) => setValue({ ...value, [f.key]: v })}
              />
            ) : (
              <Input
                id={formId+f.key}
                aria-label={names[f.key] || f.key}
                type={f.type}
                htmlType={f.type}
                maxLength={f.key==='serviceCode'?128:f.type === "password" ? 64 : 400}
                placeholder={f.key==='serviceCode'?'选填；填写后须与档案匹配':undefined}
                disabled={fixed}
                value={current}
                onChange={(v) => setValue({ ...value, [f.key]: v })}
                style={{ width: "100%" }}
              />
            )}
          </Form.Item>
        );
      })}
    </Form>
  );
}
function Editor({
  title,
  fields,
  initial = {},
  options,
  onClose,
  onSave,
  note,
  locked = [],
  kind,
  recordId='',
  engineerPurpose='',
}) {
  const [value, setValue] = useState(initial),
    [busy, setBusy] = useState(false),
    [error, setError] = useState("");
  const [invalidField,setInvalidField]=useState('');
  async function submit() {
    const missing = fields.find(
      (f) =>
        !f.optional &&
        (value[f.key] === undefined || String(value[f.key]).trim() === ""),
    );
    if (missing) {
      setInvalidField(missing.key);
      setError('');
      return;
    }
    setBusy(true);
    setInvalidField('');
    setError("");
    try {
      await onSave(value);
      onClose();
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <Dialog
      title={title}
      visible
      onClose={() => !busy && onClose()}
      onCancel={() => !busy && onClose()}
      onOk={submit}
      okProps={{ loading: busy }}
      locale={{ok:"提交",cancel:"取消"}}
      className="editor"
      style={{ width: 680 }}
    >
      {note && <Notice>{note}</Notice>}
      {error && (
        <Message type="error" className="form-error">
          {error}
        </Message>
      )}
      <Fields
        fields={fields}
        value={value}
        setValue={next=>{setValue(next);if(String(next[invalidField]??'').trim())setInvalidField('');setError('');}}
        invalidField={invalidField}
        options={choiceOptions(kind, options, value)}
        locked={locked}
        kind={kind} recordId={recordId} engineerPurpose={engineerPurpose}
      />
    </Dialog>
  );
}
function Login({ onLogin }) {
  const [register, setRegister] = useState(false),
    [value, setValue] = useState({}),
    [busy, setBusy] = useState(false),
    [error, setError] = useState("");
  async function submit(e) {
    e.preventDefault();
    setBusy(true);
    setError("");
    try {
      if (register) {
        await api("/register", value);
        Message.success("注册已提交，请等待管理员审核");
        setRegister(false);
        setValue({});
      } else {
        const r = await api("/login", value);
        sessionStorage.setItem("aftercare-token", r.token);
        onLogin(r.user);
      }
    } catch (ex) {
      setError(ex.message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <div className="login-page">
      <header>
        <a className="brand" href="#dashboard"><strong>知华科技</strong><span>售后服务控制台</span></a>
      </header>
      <main className="login-content">
        <form onSubmit={submit}>
          <h1>{register ? "工程师注册" : "账号登录"}</h1>
          {register && <p className="muted">审核通过后可登录。</p>}
          {error && <Message type="error">{error}</Message>}
          <Fields
            fields={
              register
                ? [...userFields.filter((f) => f.key !== "role"),...profileFields]
                : userFields.filter((f) =>
                    ["username", "password"].includes(f.key),
                  )
            }
            value={value}
            setValue={setValue}
          />
          <Button
            type="primary"
            htmlType="submit"
            loading={busy}
            className="full"
          >
            {register ? "提交注册" : "登录"}
          </Button>
          <Button
            htmlType="button" text type="primary"
            className="login-register"
            onClick={() => {
              setRegister(!register);
              setError("");
              setValue({});
            }}
          >
            {register ? "返回登录" : "灵活用工工程师注册"}
          </Button>
        </form>
      </main>
      <footer>
        上海如静知华信息科技有限公司 ·{" "}
        <a href="https://www.zhuatech.cn/" target="_blank" rel="noreferrer">
          www.zhuatech.cn
        </a>
      </footer>
    </div>
  );
}
function DataValue({ value }) {
  if (value === null || value === undefined || value === "")
    return <span className="muted">—</span>;
  if (typeof value === "object")
    return (
      <div className="nested">
        {Array.isArray(value)
          ? value.map((v, i) => <div key={i}><DataValue value={v}/></div>)
          : Object.entries(value).map(([k, v]) => (
              <div key={k}>
                <span className="muted">{names[k] || k}：</span>
                <DataValue value={v} />
              </div>
            ))}
      </div>
    );
  return <>{stateText(String(value))}</>;
}
function RecordDetail({ data, kind, user, options, close, refresh, open, back, backLabel }) {
  const [editor, setEditor] = useState(null);
  const [downstream,setDownstream]=useState(null);
  const [document,setDocument]=useState(null);
  const documentTrigger=React.useRef(null);
  const returnSection=React.useRef(null);
  const attachmentInput=React.useRef(null);
  const [uploading,setUploading]=useState(false);
  const [uploadError,setUploadError]=useState('');
  const [confirmingPayment,setConfirmingPayment]=useState(false);
  const [evidenceOpen,setEvidenceOpen]=useState(false);
  const [expensesOpen,setExpensesOpen]=useState(false);
  const [settlementLinesOpen,setSettlementLinesOpen]=useState(false);
  const [shipmentsOpen,setShipmentsOpen]=useState(false);
  const [notesOpen,setNotesOpen]=useState(false);
  const [checklistOpen,setChecklistOpen]=useState(false);
  const x = data.item;
  const participants = data.participants || {};
  const participantFields = new Set(['createdBy','submittedBy','approvedBy','lastEditedBy','activatedBy','disabledBy','cancelledBy','correctionRequestedBy','correctionReviewedBy','correctionConfirmedBy','expenseEditedBy','lastDeclinedBy','previousEngineerId','recipientVerifiedBy','lastProgressBy']);
  const participant = (id) => participants[id] ? <span title={'内部编号：'+id}>{participants[id].name}{participants[id].status==='DISABLED'?'（已停用）':''}</span> : <span className="identifier">{id || '未分配'}</span>;
  const flow=data.workflow||{links:[],next:[],summary:{},blockers:[]};
  const available = (actions[kind] || []).filter(
    (a) => !flow.handoverPending && !x.data.pendingHandoverId && a.roles.includes(user.role) && a.states.includes(x.status)&&!(x.data.externalSource&&['UPDATE','ENABLE'].includes(a.key))
      &&!(['CORRECTION_APPROVE','CORRECTION_REJECT'].includes(a.key)&&x.data.correctionRequestedBy===user.id)
      &&!(a.key==='EDIT_EXTRA'&&Object.hasOwn(x.data,'expenseLines'))
      &&!(a.key==='CORRECTION_CANCEL'&&x.data.correctionRequestedBy!==user.id)
      &&(!a.key.startsWith('PACK_')||(a.key==='PACK_PREPARE'
        ? ['','RETURNED','CANCELLED','INVALIDATED'].includes(x.data.channelPackState||'')
        : x.data.channelPackState==='REVIEW' && (a.key==='PACK_CANCEL')===(x.data.channelPackMaker===user.id)))
      &&(kind!=='parts'||partActionAvailable(a.key,x.data)),
  ).map(a=>({...a,disabled:flow.blockedActions?.includes(a.key)}));
  const primaryAction=primaryWorkflowAction(kind,available);
  async function upload(e) {
    if (uploading || !e.target.files?.length) return;
    setUploadError('');
    const input=e.target;
    const file=input.files[0];
    if(file.size>4*1024*1024||!(/\.(pdf|png|jpe?g)$/i.test(file.name))) {
      setUploadError('仅支持 PDF / PNG / JPEG，单个文件不超过 4 MB');
      input.value='';return;
    }
    setUploading(true);
    try {
      await uploadAttachment(x.id,file);
      Message.success("附件已保存");
      await refresh(x.id);
    } catch (err) {
      setUploadError(err.message);
    }
    input.value = "";
    setUploading(false);
  }
  return (
    <Drawer visible title={x.title} className="record-drawer" width="min(880px, 100vw)"
      onClose={()=>{if(!editor&&!downstream&&!document&&!uploading&&!confirmingPayment&&!evidenceOpen&&!expensesOpen&&!settlementLinesOpen&&!shipmentsOpen&&!notesOpen&&!checklistOpen) close();}}
      closeMode={editor||downstream||document||uploading||confirmingPayment||evidenceOpen||expensesOpen||settlementLinesOpen||shipmentsOpen||notesOpen||checklistOpen?[]:['close','esc','mask']}
      aria-label="单据详情" shouldLockScroll>
        <div className="detail-context"><span className="muted">{modules[kind].name} / 详情</span>
          {back&&<Button text type="primary" disabled={uploading||confirmingPayment} onClick={back}>{backLabel || '返回来源单据'}</Button>}</div>
        <div className="detail-meta">
          <Status value={x.status} label={recordStateText(kind,x.status)} />
          <span>版本 {x.version}</span>
          <span>更新于 {time(x.updatedAt)}</span>
        </div>
        {kind==='bills'&&['CORRECTION_REVIEW','CORRECTION_CONFIRM','CORRECTED'].includes(x.status)&&<Message type="notice" shape="inline">独立审核及服务商确认后才释放原费用。原金额和明细保留，不代表退款。</Message>}
        <div className="action-bar">
          {kind==='orders'&&['ADMIN','DISPATCHER','ENGINEER','REVIEWER','SUPPLIER'].includes(user.role)&&<Button disabled={uploading} onClick={()=>{location.hash=orderHandoverLink(x);}}>{x.data.pendingHandoverId?'查看当前交接单':['ADMIN','DISPATCHER'].includes(user.role)&&!flow.blockedActions?.includes('CREATE_HANDOVER')&&['ACCEPTED','IN_PROGRESS','WAITING_PARTS'].includes(x.status)?'办理工单交接':'查看交接记录'}</Button>}
          {kind==='orders'&&x.data.pendingHandoverId&&<Message type="notice">本工单交接中，完成或结束交接后恢复办理。</Message>}
          <WechatConfirmation item={x} user={user} api={api} refresh={refresh} onBusy={setConfirmingPayment}/>
          {kind==='withdrawals'&&user.role==='ENGINEER'&&x.owner===user.id
            &&['WAIT_USER_CONFIRM','PAYMENT_PENDING','PAYMENT_UNKNOWN'].includes(x.status)
            &&<Button disabled={confirmingPayment} onClick={()=>refresh(x.id)}>刷新到账状态</Button>}
          {(kind==='orders'&&x.status==='CLOSED'||['bills','withdrawals'].includes(kind))&&<Button disabled={confirmingPayment||flow.blockedActions?.includes('PRINT_REPORT')} onClick={async(event)=>{
            documentTrigger.current=event.currentTarget;
            try{setDocument(await api(`/entities/${kind}/${x.id}/document`));}catch(e){Message.error(e.message);}
          }}>{kind==='orders'?'查看/打印正式报告':'查看/打印单据'}</Button>}
          {available.map((a, index) => (
            <Button
              key={a.key}
              disabled={a.disabled||uploading||confirmingPayment}
              type={a.key===primaryAction?'primary':'normal'}
              warning={warningWorkflowAction(a.key)}
              onClick={() => {
                if(kind==='parts'&&a.key==='INSPECT'){returnSection.current?.focus();returnSection.current?.scrollIntoView({block:'center'});}
                else setEditor(a);
              }}
            >
              {a.label}
            </Button>
          ))}
          {flow.next.filter(n=>kind!=='assets'||n.kind!=='orders').map(n=><Button key={n.kind} disabled={uploading||confirmingPayment||Boolean(x.data.pendingHandoverId)} onClick={()=>setDownstream(n)}>{n.label}</Button>)}
        </div>
        {(Object.keys(flow.summary).length>0||flow.blockers.length>0||flow.notices?.length>0)&&<section className="detail-section">
          <h3>办理进度</h3>
          {Object.entries(flow.summary).map(([k,v])=><p key={k}>{k}：{v}</p>)}
          {flow.blockers.map(b=><Message key={b} type="warning">{b}</Message>)}
          {!!flow.unsettledPartLinks?.length&&<div className="action-bar" aria-label="未结备件">
            <span>查看未结备件：</span>
            {flow.unsettledPartLinks.map(part=><Button key={part.id} text type="primary" disabled={uploading||confirmingPayment} onClick={()=>open(part.id,'parts')}>{part.title}</Button>)}
          </div>}
          {flow.notices?.map(note=><Notice key={note}>{note}</Notice>)}
        </section>}
        {kind==='orders' && <section className="detail-section" aria-label="受理时的合同依据">
          <h3>受理时的合同依据</h3>
          {x.data.entitlement ? <div className="details-grid">
            <label>服务合同</label><div>{x.data.entitlement.contract || "未留存"}</div>
            <label>合同版本</label><div>{x.data.entitlement.contractVersion ?? "未留存"}</div>
            <label>约定期限</label><div>{x.data.entitlement.validFrom || "未留存"} 至 {x.data.entitlement.validUntil || "未留存"}</div>
            <label>约定服务范围</label><div>{x.data.entitlement.serviceScope || "未留存"}</div>
            <label>本单占用前剩余</label><div>{x.data.entitlement.remainingServices == null ? "未留存" : x.data.entitlement.remainingServices+" 次"}</div>
            <label>受理时内部码</label><div><Status value={x.data.entitlement.authenticity || ''}/></div>
            <label>受理时厂商凭证</label><div>{typeof x.data.entitlement.manufacturerReview?.reviewStatus==='string'?
              <><Status value={x.data.entitlement.manufacturerReview.reviewStatus}/>
                {typeof x.data.entitlement.manufacturerReview.conclusion==='string'&&<small className="code-line">{labels[x.data.entitlement.manufacturerReview.conclusion]||'结论待核对'}</small>}
                {typeof x.data.entitlement.manufacturerReview.reference==='string'&&<small className="code-line">凭证编号：{x.data.entitlement.manufacturerReview.reference}</small>}
                {typeof x.data.entitlement.manufacturerReview.validUntil==='string'&&<small className="code-line">有效至：{x.data.entitlement.manufacturerReview.validUntil}</small>}</>:'未留存'}</div>
          </div> : <Notice>此历史工单未留存受理时的合同依据。</Notice>}
        </section>}
        {kind==='orders' && visible('parts',user.role) && flow.summary['备件申请数']>0 &&
          <OrderShipments key={'ship-'+x.id} order={x} api={api} open={open} disabled={uploading||confirmingPayment}/>}
        {kind==='bills'&&x.data.channelPackId&&<section className="detail-section" aria-label="渠道结费核对资料">
          <h3>渠道结费核对资料</h3>
          <div className="details-grid">
            <label>状态</label><div>{{REVIEW:"待独立复核",APPROVED:"已复核，可供核对",RETURNED:"已退回",CANCELLED:"已撤回",INVALIDATED:"账单已发起更正，资料失效"}[x.data.channelPackState]||"待核对"}</div>
            <label>资料编号</label><div className="identifier">{x.data.channelPackId}</div>
            <label>编制</label><div>{participant(x.data.channelPackMaker)} · {time(x.data.channelPackMadeAt)}</div>
            {x.data.channelPackReviewer&&<><label>复核</label><div>{participant(x.data.channelPackReviewer)} · {time(x.data.channelPackReviewedAt)}</div></>}
            <label>处理说明</label><div>{x.data.channelPackReason}</div>
          </div>
          {x.status==="CONFIRMED" && x.data.channelPackState==="APPROVED" && ["FINANCE","ADMIN"].includes(user.role)&&
            <Button disabled={flow.blockedActions?.includes("PACK_DOWNLOAD")} onClick={()=>download("/entities/bills/"+x.id+"/channel-packet/"+x.data.channelPackId,"结费核对-"+x.data.channelPackId+".csv")}>下载复核明细</Button>}
          <p className="muted">本系统不自动外发。核对资料和渠道回执均不代表付款。</p>
        </section>}
        {kind==='bills'&&x.data.channelPackId&&['FINANCE','ADMIN'].includes(user.role)&&<ChannelReceipts key={'receipt-'+x.id}
          bill={x} user={user} api={api} upload={uploadAttachment} download={download} refresh={refresh}
          blocked={!!flow.blockedActions?.includes('PACK_DOWNLOAD')} onDialogChange={setExpensesOpen}/>}
        {kind==='bills'&&x.data.claim&&<section className="detail-section" aria-label="最近一次账单申诉">
          <h3>最近一次账单申诉</h3>
          <div className="details-grid">
            <label>申诉范围</label><div>{x.data.claimLine||'历史记录未注明'} {x.data.claimFeeId&&<Button text type="primary" onClick={()=>open(x.data.claimFeeId,'fees')}>打开原费用</Button>}</div>
            <label>服务商说明</label><div>{x.data.claim}</div>
            {x.data.resolution&&<><label>财务处理意见</label><div>{x.data.resolution}</div></>}
            {x.status==='VOID'&&!x.data.resolution&&<><label>作废原因</label><div>{x.data.lastReason}</div></>}
          </div>
        </section>}
        <RelatedRecords key={x.id} api={api} item={x} open={open} disabled={uploading||confirmingPayment} modules={modules} Status={Status}/>
        {kind==='orders'&&<ServiceChecklist key={x.id+'checklist'} api={api} item={x} attachments={data.attachments} refresh={refresh} download={download} onDialogChange={setChecklistOpen}/>}
        {['bills','withdrawals'].includes(kind)&&<SettlementLines key={x.id+'settlement-lines'} item={x} open={open} download={download} onDialogChange={setSettlementLinesOpen}/>}
        <div className="details-grid">
          <label>单据编号</label>
          <div className="identifier">{x.id}</div>
          {x.owner && <><label>{['orders','parts'].includes(kind)?'当前负责工程师':kind==='withdrawals'?'申请人':'关联工程师'}</label><div>{participant(x.owner)}</div></>}
          {x.supplier && (
            <>
              <label>服务商编号</label>
              <div>{x.supplier}</div>
            </>
          )}
          {Object.entries(x.data).filter(([key])=>!(kind==='bills'&&(key.startsWith('channelPack')||key.startsWith('channelReceipt')||key.startsWith('channelConfirmed')||['claim','claimLine','claimFeeId','resolution'].includes(key)))&&!['paymentPayload','packageInfo','paymentLease','expenseLines','feeLines','serviceChecklist','submittedReport','reportRevision'].includes(key)).map(([key, value]) => (
            <React.Fragment key={key}>
              <label>{kind==='parts'&&key==='tracking'?'原发货登记（最新物流见发货批次）':names[key] || key}</label>
              <div>
                {typeof value==='string'&&participantFields.has(key)&&participants[value]?participant(value):typeof value==='string'&&['projectId','contractId','assetId','channelId','orderId','stockId','formulaId','allocationId','lastCorrectedBillId','supersedesFormulaId','supersededByFormulaId'].includes(key)&&flow.links.some(l=>l.id===value)
                  ?<ActionLink disabled={confirmingPayment} onClick={()=>{const target=flow.links.find(l=>l.id===value);open(target.id,target.kind);}}>{flow.links.find(l=>l.id===value).title}</ActionLink>
                  :key==='entitlement'&&kind==='orders'&&value?<DataValue value={Object.fromEntries(Object.entries(value).filter(([k])=>!['contract','contractVersion','validFrom','validUntil','serviceScope','remainingServices','authenticity'].includes(k)))}/>
                  :['paymentCheckedAt','recipientVerifiedAt','correctionRequestedAt','correctionReviewedAt','correctionConfirmedAt','cancelledAt','expenseEditedAt','lastProgressAt','checklistUpdatedAt'].includes(key)?time(value):key==='correctionOutcome'?actionName(value+'_bills'):<DataValue value={value} />}
              </div>
            </React.Fragment>
          ))}
        </div>
        {kind==='assets'&&<EntitlementCheck key={x.id+':'+x.version} api={api} assetId={x.id} disabled={uploading||confirmingPayment}
          createOrder={flow.next.some(n=>n.kind==='orders') ? code=>{
            const n=flow.next.find(n=>n.kind==='orders');
            setDownstream({...n,initial:{...n.initial,serviceCode:code}});
          } : undefined}/>}
        {kind==='assets'&&<AssetEvidence api={api} asset={x} user={user} attachments={data.attachments} refresh={refresh} download={download} onDialogChange={setEvidenceOpen}/>}
        {kind==='fees'&&<FeeExpenses key={x.id+'expenses'} api={api} item={x} user={user} attachments={data.attachments} refresh={refresh} download={download} onDialogChange={setExpensesOpen}/>}
        {kind==='stock'&&['ADMIN','WAREHOUSE'].includes(user.role)&&<StockReservations key={x.id} api={api} stock={x} open={open} disabled={uploading||confirmingPayment}/>}
        {kind==='parts'&&<ShipmentBatches key={x.id+'shipments'} api={api} part={x} user={user} onDialogChange={setShipmentsOpen}/>}
        {kind==='parts'&&Number(x.data.returned)>0&&<PartReturnLots key={x.id+'returns'} api={api} part={x} time={time}
          disabled={uploading||confirmingPayment||!!available.find(a=>a.key==='INSPECT')?.disabled}
          sectionRef={returnSection} inspect={available.some(a=>a.key==='INSPECT')?lot=>setEditor({...available.find(a=>a.key==='INSPECT'),lot}):null}/>}
        {kind==='orders'&&<WorkOrderNotes key={x.id+'notes'} api={api} item={x} user={user} attachments={data.attachments} refresh={refresh} download={download} onDialogChange={setNotesOpen}/>}
        {kind==='orders'&&<ServiceReportHistory key={x.id+'reports'} api={api} item={x} download={download} time={time}/>}
        {['parts','stock'].includes(kind)&&<Movements key={x.id+':'+x.version} kind={kind} id={x.id} open={open}/>}
        <section className="detail-section">
          <h3>附件</h3>
          {uploadError&&<Message type="error">{uploadError}</Message>}
          {uploading&&<p role="status">附件正在上传，请等待保存结果；上传期间暂不能流转工单。</p>}
          {data.attachments.length === 0 ? (
            <p className="muted">暂无附件</p>
          ) : (
            data.attachments.map((file) => (
              <div key={file.id}>
                <ActionLink
                  onClick={() => download("/attachments/" + file.id, file.name)}
                >
                  {file.name}
                </ActionLink>
                <span className="muted">
                  {" "}
                  {Math.ceil(file.size_bytes / 1024)} KB
                </span>
              </div>
            ))
          )}
          {data.canUploadAttachment === true && (
              <div className="upload">
                <Button loading={uploading} disabled={confirmingPayment} onClick={()=>attachmentInput.current?.click()}><Icon type="upload"/> 上传附件</Button>
                <span className="muted">PDF / PNG / JPEG，单个不超过 4 MB</span>
                <input
                  ref={attachmentInput}
                  hidden
                  aria-label="上传附件"
                  type="file"
                  accept=".pdf,.png,.jpg,.jpeg"
                  onChange={upload}
                />
              </div>
            )}
        </section>
        <RecordHistory key={x.id+'history'} api={api} item={x} actionName={actionName} time={time}/>
        {kind==='formulas'&&<FormulaTools key={x.id+'formula-tools'} api={api} item={x} open={open}/>}
        {editor && (
          <Editor
            title={editor.label}
            kind={kind} recordId={x.id}
            engineerPurpose={editor.key==='REASSIGN'?'reassign':editor.key==='ASSIGN'?'assign':''}
            fields={editor.fields}
            initial={['UPDATE','UPDATE_DRAFT','REVISE'].includes(editor.key)?Object.fromEntries(editor.fields.map(f=>[f.key,f.key==='title'?x.title:f.key==='reason'?'':f.key==='selfSold'?String(x.data.selfSold):x.data[f.key]??''])):editor.key==='SCHEDULE'?{appointmentStart:x.data.appointmentStart||'',appointmentEnd:x.data.appointmentEnd||'',appointmentContact:x.data.appointmentContact||x.data.contact||''}:kind==='orders'&&editor.key==='SUBMIT'?reportResubmissionDefaults(x):{}}
            options={{...options,billClaimLines:Array.isArray(x.data.feeLines)?x.data.feeLines.flatMap((line,i)=>line?.feeId?[{value:line.feeId,label:`第 ${i+1} 笔 · ${line.orderTitle||line.orderId||'未留存工单名称'} · ${line.amount??'—'} 元`}]:[]):[],engineers:(options.engineers||[]).filter(e=>e.supplier===x.supplier),formulas:(options.formulas||[]).filter(f=>f.status==='ACTIVE')}}
            onClose={() => setEditor(null)}
            note={
              editor.lot?`本批待检 ${editor.lot.pending} 件。合格数量回库，不合格数量核销；两项合计不得超过本批待检数量。`:
              kind==='bills'&&editor.key==='RESOLVE'?'提交后由服务商重新确认，账单金额不变。':
              editor.key==='REISSUE_LABEL'?'保存即作废原实物码。请领取本档案的新码并更换实物标签。已受理工单不受影响。':
              kind==='fees'&&editor.key==='REVISE_REJECTED'?'保留原驳回记录并恢复为草稿，修订后仍须独立审核及收款方确认。若本工单已另开有效费用，不能恢复旧单。':
              kind==='formulas'&&['UPDATE_DRAFT','REVISE','DISABLE'].includes(editor.key)?(editor.key==='DISABLE'?'主动停用会阻止引用该版本、尚未生成费用的工单关单结费；不会改变已生成费用。日常调价请创建修订版本。':'只修改草稿，启用须由非制单人且非最后修改人复核。创建修订版不会立即替换生效规则或改写历史费用。'):
              kind==='withdrawals'&&editor.key==='CANCEL'?'仅本人尚未审核的提现可撤销。撤销后释放原费用，保留提现及审计记录；审核后、付款中和结果未知的提现不能自行撤销。':
              editor.key.startsWith('CORRECTION_')?'此流程只更正未付款且未发送外部结算的账单，不执行退款。通过独立审核后仍需服务商确认，才释放费用供重新审核和归集。':
              editor.key==='UPDATE'?'修改会保留前后值和操作人。已被工单引用的序列号、物料编码及合同关联不允许直接改写。':
              ['CANCEL','REASSIGN'].includes(editor.key)?'仅支持尚未开工且没有发货记录的工单；系统同步处理未发备件及库存预占。':
              editor.key==='SCHEDULE'?'时间统一按北京时间填写，同一工程师预约时段不得重叠。':
              kind==='orders'&&editor.key==='DECLINE'?'仅接单前可退回调度，须填写原因。提交后本单回到待派单，原工程师不再查看或办理；已经接单或存在备件申请时须联系调度改派或交接。':
              ["fees", "formulas"].includes(kind) && ["APPROVE", "ACTIVATE"].includes(editor.key)
                ? "财务规则和费用审核要求制单人与审核人不同。"
                : null
            }
            onSave={async (v) => {
              const endpoint=kind==='withdrawals'&&['PAY','QUERY'].includes(editor.key)
                ? `/withdrawals/${x.id}/payment/${editor.key}`
                : `/entities/${kind}/${x.id}/actions/${editor.key}`;
              const result=await api(endpoint, {
                ...v,
                ...(editor.lot?{returnLotId:editor.lot.id}:{}),
                version: x.version,
              });
              Message.success("操作已保存");
              if(kind==='orders'&&editor.key==='DECLINE') {
                setEditor(null);close();await refresh();location.hash='orders';return;
              }
              await refresh(editor.key==='REVISE'?result.id:x.id);
            }}
          />
        )}
        {downstream&&<Editor title={downstream.label} fields={modules[downstream.kind].fields}
          kind={downstream.kind} initial={downstream.initial} locked={[downstream.field,...(downstream.kind==='orders'&&downstream.initial.serviceCode?['serviceCode']:[]),...(downstream.kind==='fees'?['formulaId','payeeType'].filter(k=>downstream.initial[k]):[])]} options={options}
          note={'来源：'+x.title+'。关联关系已带入，保存后可继续办理。'}
          onClose={()=>setDownstream(null)} onSave={async value=>{
            const result=await api('/entities/'+downstream.kind,value);
            setDownstream(null);Message.success('已生成'+modules[downstream.kind].name);await open(result.id,result.kind);
          }}/>}
        {document&&<DocumentPreview document={document} close={()=>setDocument(null)} returnFocus={()=>documentTrigger.current?.focus()}/>}
    </Drawer>
  );
}
function DocumentPreview({document:d,close,returnFocus}) {
  const panel=React.useRef(null);
  useEffect(()=>{
    const overflow=window.document.body.style.overflow;
    window.document.body.style.overflow='hidden';panel.current?.querySelector('button')?.focus();
    return()=>{window.document.body.style.overflow=overflow;requestAnimationFrame(returnFocus);};
  },[]);
  const columns=d.lines.length?Object.keys(d.lines[0]):[];
  return createPortal(<div className="document-backdrop"><section ref={panel} className="business-document" role="dialog" aria-modal="true" aria-label="单据预览" onKeyDown={e=>{
    if(e.key==='Escape'){e.preventDefault();e.stopPropagation();close();}
    if(e.key==='Tab') {const buttons=[...panel.current.querySelectorAll('button')];const edge=e.shiftKey?buttons[0]:buttons.at(-1);
      if(window.document.activeElement===edge){e.preventDefault();(e.shiftKey?buttons.at(-1):buttons[0]).focus();}}
  }}>
    <div className="document-toolbar"><Button type="primary" onClick={()=>window.print()}>打印</Button><Button onClick={close}>关闭预览</Button></div>
    <h2>{d.title}</h2><p>单号：{d.id}　版本：{d.version}　状态：{stateText(d.status)}</p>
    <p>单据更新时间：{time(d.updatedAt)}</p>
    <dl>{Object.entries(d.fields).map(([key,value])=><React.Fragment key={key}><dt>{names[key]||key}</dt><dd>{String(value??'—')}</dd></React.Fragment>)}</dl>
    {columns.length>0&&<div className="document-table"><table><thead><tr>{columns.map(c=><th key={c}>{names[c]||c}</th>)}</tr></thead><tbody>{d.lines.map((row,i)=><tr key={i}>{columns.map(c=><td key={c}>{String(row[c]??'—')}</td>)}</tr>)}</tbody></table></div>}
  </section></div>,window.document.body);
}
function Movements({kind,id,open}) {
  const [page,setPage]=useState(1),[result,setResult]=useState(null),[error,setError]=useState('');
  const [revision,retry]=useState(0);
  useEffect(()=>{
    let active=true;setResult(null);setError('');
    api(`/entities/${kind}/${id}/movements?page=${page}`).then(r=>{
      if(!Array.isArray(r?.items)||!r.items.every(m=>m?.id&&m.changes&&typeof m.changes==='object')) throw Error('流水数据不完整');
      if(active)setResult(r);
    }).catch(e=>active&&setError(e.message));return()=>{active=false;};
  },[kind,id,page,revision]);
  const quantities=m=><>{Object.entries(m.changes).map(([key,delta])=>{
    const change=m.quantities?.[key];
    return <div key={key}>{names[key]||key}：{change?`${change.before} → ${change.after}（${delta>0?'+':''}${delta}）`:`${delta>0?'+':''}${delta}`}</div>;
  })}{m.snapshotIncomplete?<small>历史数量快照待核对</small>:m.uncertainFields?.length?
    <small>{m.uncertainFields.map(k=>names[k]||k).join('、')}待核对</small>:!Object.keys(m.changes).length?'—':null}</>;
  const reason=m=><span className="movement-reason">{m.reason||'—'}{m.tracking&&<small className="code-line">运单：{m.tracking}</small>}{m.returnLotId&&<small className="code-line">退返批次：{m.returnLotId==="legacy"?"历史退返汇总":m.returnLotId}</small>}</span>;
  const links=m=><div className="row-actions">{m.partId&&<ActionLink onClick={()=>open(m.partId,'parts')}>查看备件申请</ActionLink>}
    {m.orderId&&<ActionLink onClick={()=>open(m.orderId,'orders')}>查看工单</ActionLink>}{!m.partId&&!m.orderId?'—':null}</div>;
  return <section className="detail-section"><h3>{kind==='stock'?'库存流水':'备件处理流水'}</h3>
    {error?<Message type="error">{error} <ActionLink onClick={()=>retry(v=>v+1)}>重试流水</ActionLink></Message>:<>
      <div className="scroll-table movement-table desktop-record-table" tabIndex={0} role="region" aria-label={kind==='stock'?'库存流水表':'备件处理流水表'}>
        <Table dataSource={result?.items||[]} loading={!result} primaryKey="id" emptyContent={result?'暂无流水':'正在读取流水…'}>
          <Table.Column title="处理动作" width={155} cell={(_,i,m)=><>{actionName(m.action)}<small className="muted code-line">{m.actor} · {time(m.time)}</small></>}/>
          <Table.Column title="数量变化（前 → 后）" width={185} cell={(_,i,m)=>quantities(m)}/>
          <Table.Column title="办理说明" width={205} cell={(_,i,m)=>reason(m)}/>
          <Table.Column title="来源" width={142} cell={(_,i,m)=>links(m)}/>
        </Table>
      </div>
      <div className="mobile-record-list movement-mobile" aria-label="流水逐笔明细">{result?.items.map(m=><article key={m.id}>
        <strong>{actionName(m.action)}</strong><p>{m.actor} · {time(m.time)}</p><div>{quantities(m)}</div>
        {(m.reason||m.tracking||m.returnLotId)&&<p>{reason(m)}</p>}{(m.partId||m.orderId)&&links(m)}
      </article>)}{!result?.items.length&&<p>{result?'暂无流水':'正在读取流水…'}</p>}</div>
      {result?.total>result?.pageSize&&<div className="pagination"><span>共 {result.total} 条</span>
        <Pagination current={page} pageSize={result.pageSize} total={result.total} onChange={setPage}/></div>}
    </>}
  </section>;
}
function Records({ kind, user, initialRecord, returnToReport, originLabel }) {
  const [result, setResult] = useState({ items: [], total: 0 }),
    [page, setPage] = useState(1),
    [query, setQuery] = useState(""),
    [search, setSearch] = useState(""),
    [status, setStatus] = useState(""),
    [busy, setBusy] = useState(false),
    [error, setError] = useState(""),
    [editor, setEditor] = useState(false),
    [detail, setDetail] = useState(null),
    [detailRequest, setDetailRequest] = useState(null),
    [trail, setTrail] = useState([]),
    [options, setOptions] = useState({});
  const cfg = modules[kind];
  const loadVersion=React.useRef(0);
  const detailVersion=React.useRef(0);
  useEffect(()=>()=>{loadVersion.current++;detailVersion.current++;},[]);
  async function load() {
    const version=++loadVersion.current;
    setBusy(true);
    setError("");
    try {
      const next=await api(
          `/entities/${kind}?page=${page}&q=${encodeURIComponent(search)}&status=${status}&summary=true`,
        );
      if(version===loadVersion.current)setResult(next);
    } catch (e) {
      if(version===loadVersion.current){setResult({items:[],total:0});setError(e.message);}
    } finally {
      if(version===loadVersion.current)setBusy(false);
    }
  }
  useEffect(() => {
    load();
  }, [kind, page, search, status]);
  useEffect(()=>{if(initialRecord) open(initialRecord);},[kind,initialRecord]);
  function closeDetail() {
    detailVersion.current++;setDetail(null);setDetailRequest(null);setTrail([]);
    if (returnToReport) returnToReport();
  }
  function requestDetail(target) {
    return loadLatestDetail({sequence:detailVersion,target,
      load:t=>api(`/entities/${t.kind}/${t.id}`),
      onStart:t=>{setDetail(null);setDetailRequest({...t,pending:true,error:''});},
      onSuccess:(next,t)=>{setDetail(next);setTrail(t.trail);setDetailRequest(null);},
      onFailure:(e,t)=>setDetailRequest({...t,pending:false,error:e.message}),
    });
  }
  function open(id, recordKind=kind) {
    const nextTrail=detail&&detail.item.id!==id?[...trail,{id:detail.item.id,kind:detail.item.kind}]:trail;
    return requestDetail({id,kind:recordKind,trail:nextTrail});
  }
  async function refresh(id) {
    await Promise.all([load(),id?open(id,detail?.item.kind||kind):Promise.resolve()]);
  }
  const states = (moduleStates[kind]||[]).map((x) => ({ value: x, label: recordStateText(kind,x) }));
  return (
    <>
      <div className="page-heading">
        <div>
          <h1>{cfg.name}</h1>
          {kind === "withdrawals" && <p>仅已确认费用可提现。未配置支付商户时不会打款。</p>}
          {kind === "formulas" && <p>费用＝基础费＋工时×工时单价＋里程×里程单价＋非标费用。启用前须由另一人复核。</p>}
        </div>
        {kind==='orders'&&['ADMIN','DISPATCHER'].includes(user.role)&&<Button onClick={()=>{location.hash='dispatch';}}>批量派单</Button>}
        {cfg.roles.includes(user.role) && (
          <Button type="primary" onClick={() => setEditor(true)}>
            新建{cfg.name}
          </Button>
        )}
      </div>
      <div className="table-panel">
        <div className="filters">
          <Input
            aria-label="按名称搜索"
            placeholder={['projects','contracts','orders'].includes(kind)?'名称、编号、服务商、外部编号或来源':'名称、编号、服务商、序列号、物料或渠道编码'}
            value={query}
            onChange={setQuery}
            onPressEnter={() => {
              setPage(1);
              setSearch(query);
            }}
          />
          <Select
            aria-label="状态筛选"
            placeholder="全部状态"
            hasClear
            dataSource={states}
            value={status}
            onChange={(v) => {
              setPage(1);
              setStatus(v || "");
            }}
          />
          <Button
            type="primary"
            onClick={() => {
              setPage(1);
              setSearch(query);
            }}
          >
            查询
          </Button>
          <Button
            onClick={() => {
              setQuery("");
              setSearch("");
              setStatus("");
              setPage(1);
            }}
          >
            重置
          </Button>
          <div className="spacer" />
          {["ADMIN", "FINANCE", "REVIEWER"].includes(user.role) && (
            <Button onClick={() => download("/export/" + kind+'?'+new URLSearchParams({q:search,status}), kind + ".csv")}>
              导出 CSV
            </Button>
          )}
          <Button onClick={load}>刷新</Button>
        </div>
        {error ? (
          <Message type="error">
            {error}{" "}
            <ActionLink onClick={load}>
              重试
            </ActionLink>
          </Message>
        ) : null}
        <Loading visible={busy} style={{ width: "100%" }}>
          <div className="mobile-record-list">
            {result.items.length===0 && <p className="muted">{busy?'正在加载…':error?'查询失败，请重试':'暂无业务记录'}</p>}
            {result.items.map(x=>{
              const summary = kind==='contracts' ? contractPeriod(x.data) : kind==='stock' ? stockBalanceText(x.data,true) : x.data.problem||x.data.reason||x.data.description||x.supplier;
              const money=listMoney(kind,x.data);
              return <article key={x.id}>
              <div className="mobile-record-heading"><ActionLink className="record-link" onClick={()=>open(x.id)}>{x.title}</ActionLink><Status value={x.status} label={recordStateText(kind,x.status)}/></div>
              {summary && <p>{summary}</p>}
              <div className="mobile-record-footer"><small className="muted">{time(x.updatedAt)}</small>{money&&<strong>{money}</strong>}<Button onClick={()=>open(x.id)}>详情 / 处理</Button></div>
            </article>})}
          </div>
          <Table
            className="desktop-record-table"
            dataSource={result.items}
            primaryKey="id"
            hasBorder={false}
            emptyContent={busy ? "正在加载…" : "暂无记录，请按业务流程新建"}
            fixedHeader
            maxBodyHeight={560}
          >
            <Table.Column
              title="名称 / 编号"
              width={300}
              cell={(_, i, x) => (
                <div>
                  <ActionLink className="record-link" onClick={() => open(x.id)}>
                    {x.title}
                  </ActionLink>
                  <small className="muted code-line">{x.id.slice(0, 8)}</small>
                </div>
              )}
            />
            <Table.Column
              title="状态"
              width={160}
              dataIndex="status"
              cell={(v) => <Status value={v} label={recordStateText(kind,v)} />}
            />
            <Table.Column
              title={kind === "contracts" ? "约定服务期限" : kind === "stock" ? "在库 / 预占 / 可分配" : "服务商 / 金额"}
              width={180}
              cell={(_, i, x) =>
                kind === "contracts" ? contractPeriod(x.data) : kind === "stock" ? (
                  stockBalanceText(x.data)
                ) : (
                  <>
                    {x.supplier || "—"}
                    {listMoney(kind,x.data) && (
                      <small className="code-line">
                        {listMoney(kind,x.data)}
                      </small>
                    )}
                  </>
                )
              }
            />
            <Table.Column
              title="更新时间"
              width={180}
              dataIndex="updatedAt"
              cell={time}
            />
            <Table.Column
              title="操作"
              width={85}
              lock="right"
              cell={(_, i, x) => (
                <Button text type="primary" onClick={() => open(x.id)}>
                  详情
                </Button>
              )}
            />
          </Table>
        </Loading>
        <div className="pagination">
          <span>{error?'查询未完成':`共 ${result.total} 条`}</span>
          <Pagination
            current={page}
            pageSize={20}
            total={result.total}
            onChange={setPage}
            disabled={busy || Boolean(error)}
          />
        </div>
      </div>
      {editor && (
        <Editor
          title={"新建" + cfg.name}
          fields={cfg.fields}
          kind={kind}
          options={options}
          onClose={() => setEditor(false)}
          onSave={async (v) => {
            await api("/entities/" + kind, v);
            Message.success("创建成功");
            await load();
          }}
        />
      )}
      {detailRequest&&<Drawer visible title="单据详情" aria-label="单据详情" className="record-drawer" width="min(880px, 100vw)" shouldLockScroll onClose={closeDetail}>
        {detailRequest.pending?<Loading visible style={{width:'100%'}}><p role="status">正在读取最新单据，请稍候…</p></Loading>:<Message type="error">{detailRequest.error}<p>未加载单据内容，不能据此判断先前操作是否成功。请重试读取后核对。</p><Button type="primary" onClick={()=>requestDetail(detailRequest)}>重试单据详情</Button></Message>}
      </Drawer>}
      {detail && (
        <RecordDetail
          key={detail.item.id}
          data={detail}
          kind={detail.item.kind}
          user={user}
          options={options}
          close={closeDetail}
          refresh={refresh}
          open={open}
          back={trail.length?()=>{const target=trail[trail.length-1];return requestDetail({...target,trail:trail.slice(0,-1)});}:returnToReport}
          backLabel={!trail.length && returnToReport ? originLabel : undefined}
        />
      )}
    </>
  );
}
function Dashboard() {
  const [r, setR] = useState(null),
    [err, setErr] = useState("");
  useEffect(() => {
    api("/reports")
      .then(setR)
      .catch((e) => setErr(e.message));
  }, []);
  return (
    <>
      <div className="page-heading">
        <div>
          <h1>运营工作台</h1>
          <p>统计范围：当前账号可见数据</p>
        </div>
      </div>
      {err && <Message type="error">{err}</Message>}
      <WorkQueue/>
      {r ? (
        <>
          <div className="metrics">
            {[
              ["工单总数", r.orders],
              ["已完成关单", r.closed],
              ["未完结备件申请", r.pendingParts],
              [r.confirmedUnknownCount>0?"已确认结费已知小计（元）":"已确认结费（元）", reportTotal(r.confirmedKnownAmountText??r.confirmedAmount)],
            ].map(([k, v]) => (
              <div key={k}>
                <span>{k}</span>
                <strong>{v}</strong>
              </div>
            ))}
          </div>
          {r.confirmedUnknownCount>0&&<Message type="warning">另有 {r.confirmedUnknownCount} 笔已确认费用金额待核对，未计入小计。</Message>}
          <section className="table-panel dashboard-table">
            <h2>工单状态分布</h2>
            <Table
              hasBorder={false}
              dataSource={Object.entries(r.states).map(([status, count]) => ({
                status,
                count,
              }))}
              emptyContent="暂无工单。请先维护项目、合同和服务档案，再创建工单。"
            >
              <Table.Column
                title="状态"
                dataIndex="status"
                cell={(v) => <Status value={v} />}
              />
              <Table.Column title="数量" dataIndex="count" />
            </Table>
          </section>
          <Notice>
            业务流程：项目/合同 → 服务档案 → 工单分派 → 工程师处理/备件 →
            独立复核 → 费用审核 → 服务商账单或个人提现。
            <br />
            {r.limitNote}
          </Notice>
        </>
      ) : (
        !err && <p>正在加载工作台…</p>
      )}
    </>
  );
}
function WorkQueue() {
  const [queue,setQueue]=useState(''),[page,setPage]=useState(1),[result,setResult]=useState(null),[queues,setQueues]=useState([]),[error,setError]=useState(''),[revision,setRevision]=useState(0);
  useEffect(()=>{
    let active=true;
    setError('');setResult(null);
    api('/workbench?queue='+encodeURIComponent(queue)+'&page='+page)
      .then(r=>{
        if(!active)return;
        setQueues(r.queues);
        const lastPage=Math.max(1, Math.ceil(r.total/r.pageSize));
        if(page>lastPage)setPage(lastPage);
        else setResult(r);
      }).catch(e=>active&&setError(e.message));
    return()=>{active=false;};
  },[queue,page,revision]);
  return <section className="table-panel work-queue"><div className="filters"><h2>我的待办</h2>
    <Select aria-label="待办分类" value={queue} dataSource={[{value:'',label:'全部待办'},...queues.map(q=>({value:q.key,label:q.label+' ('+q.count+')'}))]} onChange={v=>{setQueue(v);setPage(1);}}/>
    <Button loading={!result&&!error} onClick={()=>setRevision(r=>r+1)}>刷新待办</Button></div>
    {error&&<Message type="error">{error}</Message>}
    {!result&&!error&&<p>正在加载待办…</p>}
    {result&&<>{result.items.length===0&&<p className="muted">当前没有待办事项</p>}
      {result.items.map(item=><div className="task-row" key={item.id}><div><a href={taskLink(item)}>{item.title}</a><small className="muted">{item.kind==='checklistTemplates'?'履约检查模板':item.kind==='handovers'?'工单交接':item.kind==='assets'?'厂商凭证待复核':item.kind==='policies'?'业务配置':modules[item.kind]?.name} · {time(item.updatedAt)}</small></div>{item.kind==='handovers'?<span>{({REQUESTED:'待移交',WAIT_RECEIPT:'待接收',DISPUTED:'待收回确认'})[item.status]||stateText(item.status)}</span>:<Status value={item.kind==='assets'?'PENDING_REVIEW':item.status}/>}<Button component="a" text type="primary" className="task-handle" href={taskLink(item)}>{taskActionLabel(item)}</Button></div>)}
      <div className="pagination"><span>共 {result.total} 条</span><Pagination current={page} pageSize={20} total={result.total} onChange={setPage}/></div></>}
  </section>;
}
function Configuration({user,recordId,templateId}) {
  const [info, setInfo] = useState(null),[loading,setLoading]=useState(false),[error,setError]=useState(''),[revision,setRevision]=useState(0);
  const [section,setSection]=useState(templateId?'templates':recordId?'policies':'runtime');
  useEffect(()=>{if(templateId)setSection('templates');else if(recordId)setSection('policies');},[recordId,templateId]);
  useEffect(() => {
    let active=true;setLoading(true);setError('');
    api("/config")
      .then(value=>active&&setInfo(value))
      .catch((e) => active&&setError(e.message)).finally(()=>active&&setLoading(false));
    return()=>{active=false;};
  }, [revision]);
  const titles = {
    deployment: "部署方式",
    kingdee: "金蝶同步",
    thirdParty: "第三方工单接口",
    softtong: "外部结费渠道",
    payment: "真实付款",
    authenticity: "防伪配置",
    manufacturerEvidence: "厂商签名凭证",
    wechatIdentity:"微信身份绑定",wechatConfirmation:"微信收款确认",paymentReconciliation:"自动付款核对",
  };
  return (
    <>
      <div className="page-heading">
        <div>
          <h1>配置中心</h1>
          <p>
            密钥通过环境变量配置。
          </p>
        </div>
        <Button loading={loading} onClick={()=>setRevision(v=>v+1)}>刷新配置状态</Button>
      </div>
      <Tab activeKey={section} onChange={setSection}>
      <Tab.Item key="runtime" title="接入与运行状态">
      {error&&<Message type="error">配置状态读取失败：{error}。{info?'下方保留上次成功读取的状态，不能视为当前状态。':''}<Button text onClick={()=>setRevision(v=>v+1)}>重试</Button></Message>}
      {loading&&!info&&<p className="muted">正在读取配置状态…</p>}
      <dl className="settings-grid">
        {Object.entries(info||{}).map(([k, v]) => (
          <React.Fragment key={k}><dt>{titles[k] || k}</dt><dd>{v}</dd></React.Fragment>
        ))}
      </dl>
      <Notice>
        接口、支付商户和厂商验真服务必须在客户提供正式资料后完成联调。此页面不把未接入能力标记为成功。
      </Notice>
      </Tab.Item>
      <Tab.Item key="policies" title="业务规则">
      <PolicyCenter api={api} user={user} recordId={recordId} />
      </Tab.Item>
      <Tab.Item key="templates" title="履约检查模板">
      <ChecklistTemplates api={api} recordId={templateId} actionName={actionName} time={time} />
      </Tab.Item>
      </Tab>
    </>
  );
}
function Profile({user}) {
  const [value, setValue] = useState({}),
    [edit, setEdit] = useState(false),
    [password, setPassword] = useState(false);
  useEffect(() => {
    api("/profile")
      .then(setValue)
      .catch((e) => Message.error(e.message));
  }, []);
  return (
    <>
      <div className="page-heading">
        <div>
          <h1>个人信息</h1>
        </div>
        <Button onClick={() => setPassword(true)}>修改密码</Button>
      </div>
      <section className="table-panel">
        <dl className="settings-grid">
          {profileFields.map(field=><React.Fragment key={field.key}><dt>{names[field.key]||field.key}</dt><dd><DataValue value={value[field.key]}/></dd></React.Fragment>)}
        </dl>
        <Button type="primary" onClick={() => setEdit(true)}>
          编辑资料
        </Button>
      </section>
      {user.role==='ENGINEER'&&<WechatIdentityPanel api={api}/>}
      {edit && (
        <Editor
          title="编辑个人信息"
          fields={profileFields}
          initial={value}
          onClose={() => setEdit(false)}
          onSave={async (v) => setValue(await api("/profile", v))}
        />
      )}{" "}
      {password && (
        <Editor
          title="修改密码"
          fields={[
            { key: "oldPassword", type: "password" },
            { key: "password", type: "password" },
          ]}
          onClose={() => setPassword(false)}
          onSave={async (v) => {
            await api("/password", v);
            Message.success("密码已修改，请重新登录");
            expired();
          }}
        />
      )}
    </>
  );
}
function App() {
  const reportVisit=React.useRef(null);
  const [user, setUser] = useState(null),
    [checking, setChecking] = useState(true),
    [{route,recordId,templateId},setRouteState]=useState(()=>readRoute(location.hash)),
    [menu, setMenu] = useState(false);
  expired = () => {
    reportVisit.current=null;
    sessionStorage.removeItem("aftercare-token");
    setUser(null);
  };
  useEffect(()=>{
    const visit=reportVisit.current;
    if (visit && (visit.userId!==user?.id || !(route===visit.source || (route===visit.target && recordId===visit.id)))) reportVisit.current=null;
  },[route,recordId,user?.id]);
  useEffect(() => {
    if (sessionStorage.getItem("aftercare-token"))
      api("/me")
        .then(setUser)
        .catch(() => expired())
        .finally(() => setChecking(false));
    else setChecking(false);
    const listener = () => {
      setRouteState(readRoute(location.hash));
      setMenu(false);
    };
    window.addEventListener("hashchange", listener);
    return () => window.removeEventListener("hashchange", listener);
  }, []);
  if (checking) return <div className="boot">正在连接售后服务系统…</div>;
  if (!user)
    return (
      <Login
        onLogin={(u) => {
          setRouteState(readRoute(location.hash));
          setUser(u);
        }}
      />
    );
  const items = Object.entries(modules).filter(([k]) => visible(k, user.role));
  const groups = [...new Set(items.map(([,value])=>value.group))];
  const allowed =
    route === "dashboard" ||
    route === "profile" ||
    (route === "settlementReport" && ["ADMIN", "FINANCE", "ENGINEER", "SUPPLIER"].includes(user.role)) ||
    (route === "paymentChecks" && ["ADMIN", "FINANCE"].includes(user.role)) ||
    (route === "serviceReport" && ["ADMIN","DISPATCHER","REVIEWER","FINANCE","ENGINEER","SUPPLIER"].includes(user.role)) ||
    (route === "handovers" && ["ADMIN","DISPATCHER","ENGINEER","REVIEWER","SUPPLIER"].includes(user.role)) ||
    (route === "dispatch" && ["ADMIN","DISPATCHER"].includes(user.role)) ||
    (modules[route] && visible(route, user.role)) ||
    (["config", "users", "integrations"].includes(route) && user.role === "ADMIN") ||
    (route === "audit" && ["ADMIN", "REVIEWER"].includes(user.role));
  return (
    <div className="app">
      <WechatBindingReturn api={api}/>
      <header className="topbar">
        <Button text
          className="menu-toggle"
          aria-label="打开导航"
          onClick={() => setMenu(!menu)}
        >
          <Icon type="toggle-left" size="small"/>
        </Button>
        <a className="brand" href="#dashboard">
          <strong>知华科技</strong><span>售后服务控制台</span>
        </a>
        <span className="edition">企业标准版</span>
        <div className="spacer" />
        <a href="#profile">
          {user.name} · {stateText(user.role)}
        </a>
        <Button text
          onClick={async () => {
            try {
              await api("/logout", {});
            } finally {
              location.hash = "dashboard";
              expired();
            }
          }}
        >
          退出
        </Button>
      </header>
      <aside className={menu ? "sidebar open" : "sidebar"}>
        <div className="sidebar-title">售后服务管理</div>
        <Nav className="business-nav" aria-label="业务导航" embeddable selectedKeys={[route]}
          onItemClick={key=>{location.hash=key;setMenu(false);}}>
          <Nav.Item key="dashboard">运营工作台</Nav.Item>
          {['ADMIN','DISPATCHER','REVIEWER','FINANCE','ENGINEER','SUPPLIER'].includes(user.role)&&<Nav.Item key="serviceReport">服务业务报表</Nav.Item>}
          {['ADMIN','FINANCE','ENGINEER','SUPPLIER'].includes(user.role)&&<Nav.Item key="settlementReport">结费明细报表</Nav.Item>}
          {['ADMIN','FINANCE'].includes(user.role)&&<Nav.Item key="paymentChecks">付款核对记录</Nav.Item>}
          {['ADMIN','DISPATCHER','ENGINEER','REVIEWER','SUPPLIER'].includes(user.role)&&<Nav.Item key="handovers">工单交接</Nav.Item>}
          {['ADMIN','DISPATCHER'].includes(user.role)&&<Nav.Item key="dispatch">批量派单</Nav.Item>}
          {groups.map(group=><Nav.Group key={group} label={group}>
            {items.filter(([,value])=>value.group===group).map(([key,value])=><Nav.Item key={key}>{value.name}</Nav.Item>)}
          </Nav.Group>)}
          <Nav.Group label="平台设置">
            {user.role==='ADMIN'&&<Nav.Item key="users">账号与注册审核</Nav.Item>}
            {user.role==='ADMIN'&&<Nav.Item key="config">配置中心</Nav.Item>}
            {user.role==='ADMIN'&&<Nav.Item key="integrations">接口接入任务</Nav.Item>}
            {['ADMIN','REVIEWER'].includes(user.role)&&<Nav.Item key="audit">操作审计</Nav.Item>}
            <Nav.Item key="profile">个人信息</Nav.Item>
          </Nav.Group>
        </Nav>
        <div className="nav-footer">
          知华科技
          <br />
          www.zhuatech.cn
        </div>
      </aside>
      <main className="workspace">
      <div style={{marginBottom:12,fontSize:13}}><a href="/handover.html" target="_blank" rel="noopener noreferrer">工单备件核销核对</a></div>
        <Breadcrumb className="breadcrumb" aria-label="当前位置">
          <Breadcrumb.Item link="#dashboard">服务控制台</Breadcrumb.Item>
          <Breadcrumb.Item>
          {modules[route]?.name ||
            {
              dashboard: "运营工作台",
              settlementReport: "结费明细报表",
              paymentChecks: "付款核对记录",
              handovers: "工单交接",
              dispatch: "批量派单",
              serviceReport: "服务业务报表",
              users: "账号管理",
              config: "配置中心",
              integrations: "接口接入任务",
              audit: "操作审计",
              profile: "个人信息",
            }[route] ||
            "页面"}
          </Breadcrumb.Item>
        </Breadcrumb>
        {!allowed ? (
          <Message type="error">无此页面访问权限，请返回工作台。</Message>
        ) : modules[route] ? (
          <Records key={route+recordId} kind={route} user={user} initialRecord={recordId}
            originLabel={reportVisit.current?.source==='dispatch'?'返回批量派单':reportVisit.current?.source==='integrations'?'返回接入批次':reportVisit.current?.source==='settlementReport'?'返回结费报表':route==='withdrawals'?'返回付款核对':'返回服务报表'}
            returnToReport={route===reportVisit.current?.target && reportVisit.current?.userId===user.id && reportVisit.current.id===recordId ? ()=>history.back() : null}/>
        ) : route === "users" ? (
          <UserDirectory api={api} Editor={Editor} user={user}/>
        ) : route === "handovers" ? (
          <OrderHandovers key={'handovers'+location.hash} api={api} user={user} recordId={recordId}/>
        ) : route === "dispatch" ? (
          <BatchDispatch api={api} saved={reportVisit.current?.source==='dispatch' && reportVisit.current.userId===user.id ? reportVisit.current.state : null}
            openOrder={(id,state)=>{reportVisit.current={source:route,target:'orders',userId:user.id,id,state};location.hash='#orders?record='+encodeURIComponent(id);}}/>
        ) : route === "settlementReport" ? (
          <SettlementReport api={api} download={download} saved={reportVisit.current?.source==='settlementReport' && reportVisit.current.userId===user.id ? reportVisit.current.state : null}
            openRecord={(target,id,state)=>{reportVisit.current={source:route,target,userId:user.id,id,state};location.hash='#'+target+'?record='+encodeURIComponent(id);}}/>
        ) : route === "serviceReport" ? (
          <ServiceReport api={api} download={download} saved={reportVisit.current?.source==='serviceReport' && reportVisit.current.userId===user.id ? reportVisit.current.state : null}
            openOrder={(id,state)=>{reportVisit.current={source:route,target:'orders',userId:user.id,id,state};location.hash='#orders?record='+encodeURIComponent(id);}}/>
        ) : route === "paymentChecks" ? (
          <PaymentChecks api={api} saved={reportVisit.current?.source==='paymentChecks' && reportVisit.current.userId===user.id ? reportVisit.current.state : null}
            openWithdrawal={(id,state)=>{reportVisit.current={source:route,target:'withdrawals',userId:user.id,id,state};location.hash='#withdrawals?record='+encodeURIComponent(id);}}/>
        ) : route === "audit" ? (
          <AuditTrail api={api} actionName={actionName}/>
        ) : route === "config" ? (
          <Configuration user={user} recordId={recordId} templateId={templateId} />
        ) : route === "integrations" ? (
          <IntegrationJobs api={api} saved={reportVisit.current?.source==='integrations' && reportVisit.current.userId===user.id ? reportVisit.current.state : null}
            openRecord={(target,id,state)=>{reportVisit.current={source:route,target,userId:user.id,id,state};location.hash='#'+target+'?record='+encodeURIComponent(id);}}/>
        ) : route === "profile" ? (
          <Profile user={user}/>
        ) : (
          <Dashboard />
        )}
        <footer className="app-footer">
          上海如静知华信息科技有限公司 ·{" "}
          <a href="https://www.zhuatech.cn/" target="_blank" rel="noreferrer">
            知华科技
          </a>
        </footer>
      </main>
    </div>
  );
}
createRoot(document.getElementById("root")).render(<ConfigProvider locale={zhCN}><App /></ConfigProvider>);
