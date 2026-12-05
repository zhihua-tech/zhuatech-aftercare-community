# 接口说明

### 渠道回执及来源证明

人工凭证使用同一档案下已上传的附件；登记冻结 SHA-256，下载使用 `GET /api/assets/{id}/evidence/{proofId}/document-original`，核对原件内容、大小与档案归属。旧版没有提交摘要的已复核记录返回 LEGACY_DOCUMENT，不伪造历史摘要。建单 `GET /api/options/assets?purpose=orders&selected=<单个档案ID>` 只对当前选中项附上 orderAllowed 和 serviceBlocks；未选择的候选只是合同/状态初筛。保存时仍必须重新核验。

- `GET /api/entities/bills/{billId}/channel-receipts?page=1`：管理员或财务，分页 20 条；返回当时是否可登记 `canSubmit`。提交时服务端会重新核对。
- 同路径 POST multipart（需要 Idempotency-Key）：version、packetId、channel、reference、receiptDate、outcome（RECEIVED 或 RETURNED）、reason、file。核准资料日期至上海今天，PDF/PNG/JPEG ≤4 MiB。成功后刷新账单版本。
- `POST .../channel-receipts/{id}/review`：另一位财务或管理员提交 version、decision（VERIFY/REJECT）、reason；错录驳回需布尔值 wrongEvidenceConfirmed=true。拒绝跨单、原件不符及过期版本。GET 同级 `original` 取得禁止缓存的原件。不是软通 API 或支付回调。
- 厂家声明沿用 `POST /api/entities/assets/{id}/actions/EVIDENCE_SUBMIT`：传 version、reason、evidenceMode=SIGNED_V1、signedStatement；不接受另传结论或日期。沿用独立审批和撤销。GET `/api/assets/{id}/evidence/{proofId}/signed-original`：仅授权可查看原档案的用户可下载对应历史原文，列表不回传原文。详见[签名契约](MANUFACTURER-EVIDENCE.md)。
- `POST /api/entities/assets/{id}/actions/REISSUE_LABEL`：现有档案、当前版本、说明及幂等键，换签绑定租户和档案的内部标签。不会改写历史快照或执行厂商真伪判定。

**渠道结费核对（F21 内部段）**：沿用账单动作接口、版本和幂等键。财务对 CONFIRMED 账单发起 `PACK_PREPARE`，另一人 `PACK_APPROVE` 或 `PACK_RETURN`；编制人可 `PACK_CANCEL`。输入为 version、reason，不接受客户端传入的金额、行或支付状态。复核待办 `channelPackReview`。仅管理员/财务可访问 `GET /api/entities/bills/{id}/channel-packet/{packet}` 下载当前已核准 CSV。后台复查单据归属、快照、占用和编制摘要，写下载审计，响应禁止缓存。账单发起更正时旧包失效，不调用软通。

**费用报表**：单笔 amount 或汇总 amount 为 null 表示金额待核对，不表示 0。分组提供 knownAmountText、unknownAmountCount、unallocatedText；首页提供 confirmedKnownAmountText 和 confirmedUnknownCount。已知小计用十进制文本传输；CSV 异常行写明“待核对”。

### 退返与质检批次

`GET /api/parts/{id}/return-lots?page=1&pendingOnly=false` 在原备件申请权限内分页返回退返数量、经办人、时间、原因、待检、已回库和已核销，`matched` 表示与申请累计数一致。旧数据只显示 `id=legacy` 汇总，不倒推时间或经办人。创建退返批次仍在原申请 `RETURN` 动作中；原幂等键和版本检查不变。

`POST /api/entities/parts/{id}/actions/INSPECT` 使用 `returnLotId,accepted,rejected,version,reason`。只有一批待检时可不传批次；多批时不允许自动分摊。只允许原申请内的批次，拒绝跨批超量。原申请、批次、库存及审计任一更新失败均回滚；退返不入可用库存，只有合格数量回库。备件流水的 `returnLotId` 在当次退返及质检操作上可查。

### 费用来源与归集报表

结费报表各行 `data.ready` 仅对已确认、未占用且通过来源校验的费用返回 true；金额汇总中的 `unallocated` 与候选及角色待办按同一条件计算。已确认但来源异常的费用仍返回可见记录，不能归集。归集时会在写事务内复核，不以报表结果作为授权或占用凭证。

### 实物内部码与工单受理

`POST /api/verify` 通过 `assetId` 和可选 `code` 核验。合同权益 `covered` 不代表实物码匹配；主动提交错码、带码但密钥未配置、存在已复核的负面厂商凭证等情况都会使 `newServiceAllowed=false`，原因见 `serviceBlocks`。不预占次数。

`POST /api/entities/orders` 可选字段 `serviceCode`（最多 128 个字符）随建单重新验证；超长、错码或带码无法核验返回 400，不建单、不占用合同次数。为空时保留旧客户端行为。工单 `data.entitlement.authenticity` 是当时的内部码结论，不是厂商鉴定；工单和建单回执不包含实物标签码。

### 服务商账单申诉与财务处理

`POST /api/entities/bills/{id}/actions/DISPUTE` 沿用身份、幂等键、`version` 和必填 `reason`。可选 `claimFeeId` 必须同时在本单费用清单与冻结快照中，且在快照中唯一；不传表示整单。旧客户端仍可提交整单申诉。后端自行写入 `claimLine`，不采信客户端的行号、金额或工单编号。

`RESOLVE` 只允许财务或管理员对申诉中账单办理，完整核对占用、逐行快照与金额后转回 `PENDING`。不一致时保留原状态及占用。费用确需变更的，使用现有未结算账单作废与费用重审流程。服务商仍须另行 `CONFIRM`。历史详情接口只在本轮业务审计确有范围时返回 `claimLine`，不返回完整审计快照。

`GET /api/stock/{id}/reservations?page=1`：仓管或管理员可读本租户物料。每页 20 条，按备件申请创建时间、编号排序。只列已批未发余量及需核对数量的在途申请。返回来源工单与备件申请编号、标题、未发数量；`problem` 为空表示账面与可核对的全部原申请相符。`anomalies>0` 时，`expected` 只是数量有效记录的小计，不是完整预占。不会返回供应商资料、客户联系方式或运单报文。

账单详情的 `workflow.summary["归集核对"]`、`blockers` 和 `blockedActions` 提供当前只读核对结果。服务商确认与更正流程的写接口会在原写事务内重查费用及快照；不接受客户端提交的「已核对」作为依据。服务商待确认时可以申诉，未确认作废不以金额相等为条件，但须核实全部原费用的占用及外部结算状态。

## 公开登录与注册保护

POST `/api/login`及`/api/register`在解析业务前经过进程内有界来源IP频率控制；默认分别为60次/分钟与10次/10分钟。超过返回HTTP429、JSON错误说明及Retry-After秒数，不创建账号、不计算口令或写业务。来源按容器地址判定，不信任用户填写的代理头；容器解码后的路径及矩阵参数形式同样受限。登录失败的账号锁定独立保留。部署参数及代理限制见DEPLOYMENT.md。

## 列表摘要兼容模式

`GET /api/entities/{kind}?summary=true&page=1&q=&status=`沿用原身份、角色、本人/服务商范围、筛选和20条分页，只在返回阶段投影列表展示字段。items保留id、kind、title、status、owner、supplier、version及时间；data仅可包含problem/reason/description（各最多240个Unicode码点及省略号）、amount、available、reserved。金额和零库存保留原始数值表示，不转换为浮点。项目、合同、工单支持在 `q` 中按外部编号或来源搜索，最长120字符，列表及导出采用同一筛选及权限。

省略summary或传false继续返回原格式；详情、导出及审计不受影响。报告、检查快照、文件元信息及收款配置不随摘要列表重复下发。此改动减少响应传输，并未替换JSON存储或消除数据库读取正文的成本；不据此声称已完成容量压测。

## 服务报告版本与复核

`GET /api/orders/{orderId}/reports?page=1`返回每页20条SUBMIT_orders、RETURN_orders、CLOSE_orders事件，含办理时间/人及总数；`GET /api/orders/{orderId}/reports/{eventId}`返回该次的说明、工单版本及报告白名单字段。两个入口均先验证当前工单的数据权限，不因曾经办理过或知道历史ID获得永久读取权。

报告在工单SUBMIT事务内保存`submittedReport`，包括递增revision、提交人/时间、文字、工时、里程、履约检查及当时附件元信息。提交失败整体回滚；同键重试不生成下一版；后续补件或检查变动不会回写原审计快照。退回和关单历史引用当时的已提交版本。文件内容仍通过有权限的附件下载接口读取。

旧记录没有快照时返回`legacy=true`，仅展示当时审计已有文字/工时；附件和检查项为空，不拿当前数据补造历史。此功能不等同客户电子签收。

通用实体写入命中幂等回执仍校验当前记录归属。原工程师被改派/交接后重放旧提交不能读取旧工单；本人DECLINE成功导致失去归属时，仅返回`id,action,applied,accessEnded`的最小确认，不返回工单正文。

## 附件保存确认

`POST /api/attachments/{recordId}`接受multipart的file；支持非空PDF/PNG/JPEG、单件最大4MiB、每单最多20份，扩展名与文件头必须匹配。可带16—80位`Idempotency-Key`。服务端对父单、文件名、检测类型和实际内容SHA256计算摘要，同键异文件拒绝；同键成功回执重放不增加附件或审计。

回执重放之前重验身份和父单数据范围。已成功上传后来进入冻结状态，仍可读取本人的原保存回执，但不能新建文件；权限撤销后连原回执也拒绝。工单及关联备件在交接中、待复核或终结状态禁止新增证据。旧调用不传幂等键仍兼容，但不保证网络重试去重。

前端在当前页面/登录会话内保留未确认提交键，网络中断、5xx、损坏的200响应不标记保存成功；重选同一文件重试。明确4xx拒绝释放该键，401退出失效会话。刷新页面或换会话前应先核对已上传列表，不能据客户端错误认定服务器必未保存。不支持自动病毒扫描，文件头检查不是完整恶意文件检测。

## 工单履约检查

`GET /api/orders/{orderId}/checklist`返回本工单全部检查项（上限50，包含取消项）、逐项允许动作、pending及orderVersion。`POST`创建须`orderVersion,title,instruction,required,evidenceRequired,reason`和幂等键；两个要求字段必须为布尔值。仅管理员/调度可以创建，不允许同工单有效项规范化同名。

`POST /api/orders/{orderId}/checklist/{taskId}/{action}`须`orderVersion,version,reason`和幂等键。`COMPLETE`另须`result,attachments`（本工单0—5份文件，要求证据时至少1份）。本人负责工程师在处理中/待件时可COMPLETE或REQUEST_WAIVER；管理员/复核员且非申请人可APPROVE_WAIVER/REJECT_WAIVER；DONE/WAIVED可由管理员/复核员REOPEN。取消CANCEL仅管理员/调度在工单开工前对TODO项操作，保留原记录。

交接中、待复核、关闭或取消均禁止修改。检查项与父工单同时版本推进，旧版本不覆盖，审计和幂等回执同事务。必做TODO及任何WAIVER_PENDING阻止报告提交；关单再次校验。提交时保存完整检查快照，已关闭服务报告出具快照而不是推断全部完成。选做未执行明确标记，不冒充执行结果。

`GET /api/orders/{orderId}/checklist/{taskId}/history?page=1`提供权限内20条历史分页，包含当时执行结果、说明及文件元信息，不返回文件内容或其他模块审计。交接后按当前工单归属读取。复核工作台`checklistWaiver`队列直接定位有待审核项的工单；交接冻结期间不列为可办。

## 工单过程记录

`GET /api/orders/{orderId}/notes?page=1`：先校验当前工单数据权限，返回每页20条记录（包括被更正原文）、total、canWrite、orderVersion。交接后原工程师不再有读取权限，新工程师可以查看此前记录但不能更正前任记录。

`POST /api/orders/{orderId}/notes`：提交`orderVersion,category,note,attachments`及`Idempotency-Key`。分类为PROGRESS/DIAGNOSIS/COMMUNICATION/FOLLOW_UP，正文最多3000字，附件为本工单最多5个不重复附件ID。仅管理员/调度，以及已接单且当前负责的工程师可写；交接中、待复核、已关闭或取消时禁止写入。

更正须附`correctsId,correctionVersion,correctionReason`，仅本人可更正仍有效的记录。原记录保留全文并标记SUPERSEDED，新记录另行创建。记录、原文标记、工单版本推进、操作审计及幂等结果在同一事务保存；旧版本返回409。记录不改变工单业务状态、工时或结费金额，也不代替正式服务报告。

## 单据经办人及账号保护

`GET /api/entities/{kind}/{id}`通过原单据权限校验后，额外返回`participants`映射，键为服务端维护的负责人/经办人ID，值仅含`name`和`status`。只解析白名单业务字段及同企业账号，不提供任意账号查询，不返回口令、联系方式或收款身份。停用账号仍可在获准查看的历史单据中显示姓名。

`POST /api/users/{id}`停用管理员时，在事务锁内复查有效管理员数量，拒绝停用最后一名有效管理员；仍保留禁止修改自身状态、版本冲突及原有角色校验。

## 结费公式版本及试算

公式继续使用通用`entities/formulas`与带幂等键、version、reason的actions接口。

- `UPDATE_DRAFT(base,hourRate,kmRate,description)`修改草稿，保留创建人并记录最后编辑人；两人均不可启用该草稿。
- `REVISE`从最新ACTIVE/DISABLED规则建立同系列草稿，参数同草稿修改；返回新记录ID，旧记录不变。每系列限一个DRAFT，历史编号不回收。
- `ACTIVATE`由独立管理员/财务启用，新版与旧版转SUPERSEDED在同一事务完成；`CANCEL_DRAFT`保留已撤销草稿；`DISABLE`可停用ACTIVE/SUPERSEDED版本。
- `GET /api/formulas/{id}/versions?page=1`每页20条，系列最多1000条，超限明确报错不静默截断，兼容无系列字段的历史单版规则。
- `POST /api/formulas/{id}/preview`提交`version,hours,distance,extra`，返回基础费、工时费、里程费、非标费用、合计、币种及取整说明。不写入业务单据，不收费，不付款；只向有公式读取权限的租户内管理员/财务开放。

被正常新版替换的旧规则，仅可用于已经配置该formulaId的工单；主动DISABLED不允许生成新费用。费用保存公式快照、规则版本及calculation明细。维护非标费会按快照重算；申诉金额差异另保存formulaAmount/adjustment，不把人工调整伪装成公式计算结果。

## 工单交接

`GET /api/handovers?orderId=&status=&page=1`及`GET /api/handovers/{id}`：调度/管理员/复核员、原工程师、接收工程师及本服务商按各自范围读取；每页20条，未知状态或非法页码拒绝。接收前仅开放交接快照，不开放原工单办理权。

`POST /api/handovers`：管理员/调度提交`orderId,version,engineerId,progress,reason`，并附`Idempotency-Key`。同服务商有效工程师之间发起，限ACCEPTED/IN_PROGRESS/WAITING_PARTS，冻结工单及备件；保留数量与版本快照。

`POST /api/handovers/{id}/{action}`：需`version,reason`和幂等键。RELEASE由原工程师确认移交，ACCEPT由接收工程师接收，二者还须`acknowledged=true`；接收时重新校验账号、预约冲突、全部备件版本，原子转移责任，不改变库存余额。REQUESTED可由原工程师DECLINE，管理员/调度CANCEL。WAIT_RECEIPT只允许接收人DISPUTE，确认未持有/已返还全部实物后进入DISPUTED；原工程师RECALL明确收回后结束并解除冻结。DISPUTE/RECALL也须明确确认。已终结记录不再改写。

跨服务商、部分接收、多人费用拆分不支持。交接不发送第三方消息，不发生真实物流。独立交接权限不复用通用entities接口，所有动作及上下游变更处于同一事务。

上海如静知华信息科技有限公司 · https://www.zhuatech.cn/

业务接口前缀 `/api`，登录后带 `Authorization: Bearer <token>`。除 health、login、register、HMAC验签入站接口及微信支付验签通知外，均需用户认证；接入例外使用各自密码学验证，不是匿名业务通道。普通业务变更要求 `Idempotency-Key`（16—80位字母、数字、下划线或连接符），操作 body 带当前 version、reason。重放同一用户同一键同一内容返回原结果，不重复操作；同键异内容拒绝。

错误返回 `{ "error": "说明" }`；常见 400 参数/状态不允许，401 未登录，403 无权限，404 不可见或不存在，409 版本/重复/未配置冲突。角色被停用、修改密码会撤销会话。外部状态未知不作为付款失败。

## 认证与业务

| 方法与路径 | 说明 |
|---|---|
| POST /login | username、password，返回 token、user |
| POST /register | username、name、password、supplier；工程师待审 |
| GET /me、POST /logout | 当前身份、会话注销 |
| POST /password | oldPassword、password，成功后重新登录 |
| GET /users、POST /users | 管理员列账号/创建角色账号 |
| POST /users/{id} | version、status、reason，审核/停用；禁止自停用 |
| GET/POST /profile | 本人 phone、skills、serviceArea |
| GET /entities/{kind} | page 从1开始，q 名称筛选，status，固定20条/页 |
| POST /entities/{kind} | 新建；字段契约见 frontend/src/catalog.js，后端再校验 |
| GET /entities/{kind}/{id} | item、history、attachments；权限隔离 |
| POST /entities/{kind}/{id}/actions/{action} | 明确动作、版本、操作说明及动作字段 |
| GET /options | 当前角色允许的选择项；工程师仅获得库存名称选择信息 |
| POST /verify | assetId、code（可省，最长128字符）；分别返回合同权益 `covered`、剩余次数 `remainingServices`、建单资格 `newServiceAllowed` 与原因 `serviceBlocks`、内部码和人工凭证结论。同时返回本地合同版本 `contractVersion`、约定期限 `validFrom/validUntil` 和 `serviceScope`。不返回用户输入的码；建单仍在写事务内重算并保存当时的结果 |
| GET /reports、GET /export/{kind} | 基础统计、授权 CSV 导出（防公式注入） |
| GET /config、GET /audit?page=1 | 管理员配置状态；管理员/复核员审计 |
| POST /attachments/{recordId} | multipart file，4MB，PDF/PNG/JPEG、最多20份 |
| GET /attachments/{fileId} | 校验归属权限后以附件下载，不允许公共链接 |

权益结果还返回 `usedServices`（已关单）与 `reservedServices`（在途）；两者之和仍为原字段 `usedOrReserved`。按上海日期，合同首尾两天都有效。`GET /api/options/assets?purpose=orders` 的搜索、总数、分页与已选项只包含当前可新建工单的档案。此查询不预占额度，实际建单时以事务内重新核验为准。

kind 固定为 projects、contracts、assets、orders、stock、parts、formulas、fees、bills、withdrawals、channels；不能传任意表名。

工单动作：ASSIGN(engineerId)、ACCEPT、START、WAIT_PARTS、RESUME、SUBMIT(report/hours/distance)、RETURN、CLOSE。工程师必须是对应服务商的活动账号；非本人不能办理，复核人不能为服务提交人。

备件动作：APPROVE、REJECT、SHIP(quantity/tracking)、USE(quantity)、RETURN(quantity)、INSPECT(accepted/rejected)、CANCEL_REMAINDER。关单要求所有备件 COMPLETE 或 REJECTED。

结费：规则 ACTIVATE/DISABLE，费用 APPROVE/REJECT/CONFIRM/DISPUTE/RESOLVE(amount)，账单 CONFIRM/DISPUTE/RESOLVE。规则/费用审批与制单人分离。提现 APPROVE/REJECT，不确定付款不可释放。

## 入站对接

正式多来源接入和业务结果回查见 [来源授权与查询契约](INTEGRATION.md)。配置 INTEGRATION_CLIENTS_FILE 后使用每来源独立密钥、read/write权限及绑定请求路径的v1签名，旧共用密钥禁用；新增 `/api/integrations/query/records`、`/api/integrations/query/jobs` 均只读本来源结果，不向外部开放内部资金操作。

兼容可信集成桥模式（未配置来源授权文件）：`POST /integrations/inbound`，配置 INTEGRATION_SECRET 至少32字符。X-Timestamp 为秒级 Unix 时间（±300秒）；X-Signature 为 HMAC-SHA256 小写十六进制，签名原文 `timestamp + "." + 原始JSON字符串`。该模式不开放外部结果查询，不应向多个外部合作方发放共用密钥。

```json
{"source":"customer-adapter","events":[{"externalId":"project-event-001","kind":"projects","data":{"title":"项目名称","customer":"客户名称","contact":"联系人"}}]}
```

每批1—100条，任何失败整批回滚；默认新增事件按 source/externalId 永久去重，同事件内容变化拒绝。仅允许项目、合同、工单。普通新增不能携带 `data.status` 或 `revision`；传入会明确报错，防止停用数据被误作生效记录。合同可用 externalProjectId 引用同来源已同步的外部项目（不能同时传 projectId），其余关联使用系统 ID。重放成功返回 duplicate=true。它是标准接收契约，不是已经完成客户金蝶字段适配或双向同步。

### 版本化项目与合同

事件增加 `operation: "UPSERT"` 和正整数 `revision` 后，externalId 表示稳定主数据编号。首次创建、后续更高版本更新；同版本同内容重放去重，同版本异内容及旧版本拒绝。更新需全量业务字段，不能用于工单；不可覆盖原先无版本的新增事件。项目允许更新名称/客户/联系人；合同允许更新名称/日期/服务次数/范围，但不允许更换所属项目。`data.status` 为 ACTIVE（默认）或 DISABLED。合同次数不能少于已有未取消工单占用；合同/项目停用会阻断新的服务权益。

### 可追溯接入批次

- `POST /integrations/jobs`：与 inbound 相同签名，额外必填 `batchId`；原始 JSON 不可变。返回 HTTP202 及实际 status（SUCCEEDED/FAILED 等），202 仅表示已受理，不代表成功。首批立即处理；重放批次只返回已有结果，不重复重试。
- `GET /integrations/jobs?status=&source=&page=1`：仅 ADMIN，来源精确筛选，20条分页。
- `GET /integrations/jobs/{id}`：仅 ADMIN。除批次、原始输入和处理历史外，`records[]` 依事件顺序返回 `eventNo/externalId/outcome`。本来源映射仍指向同租户原单且类型一致时，才附上 `kind/id/title/status`（当前业务状态，不是批次状态）。同一外部编号出现两次仍有两条处理回执。映射失效不提供跳转，失败/取消批次不返回成功明细。
- `POST /integrations/jobs/{id}/retry`：ADMIN，version/reason，最多10次；失败事务全回滚，成功结果不会再次创建。
- `POST /integrations/jobs/{id}/cancel`：ADMIN，version/reason。可取消待处理/失败批次；第10次仍为 RUNNING 且租约已过期时亦可结束，此时运行中的尝试记 INTERRUPTED。版本过旧、有效租约或尚可重试的 RUNNING 不适用；不回撤成功业务。详情的 `exhaustedLease` 表示读取时符合此条件，提交时仍在锁内复核。
- 进程崩溃遗留 RUNNING 的租约为5分钟，到期后可重试；仍在事务执行的任务受数据库锁保护。业务错误需源端修正并发送新批次，重试原批次适用于依赖补齐等可恢复问题。来源凭据保存在部署侧私有配置，勿将密钥写入事件。

签名只读接口 `POST /integrations/query/jobs` 对有明确错误行的失败批次额外返回 `failedEventNo`（从1起），不回显内部错误原文或报文。该行失败代表整批回滚，不代表前面事件已成功。

### 服务业务报表

`GET /reports/service`及`/reports/service/export`：start/end北京时间日期，最长367天（含首尾）；basis=created|closed、view=orders|engineers|channels、status、supplier、source=LOCAL|EXTERNAL、overdue=true，以及钻取的engineer/channel。空筛选不限制；engineer=__UNASSIGNED__、channel=__NONE__表示未归属。page从1开始，每页20条。

管理员、调度、复核、财务按权限读取，工程师只读本人，服务商只读本企业；仓库角色不开放报表。相同筛选与权限下生成summary、items、total及CSV导出（最多100000条/3200万字符，超限拒绝并要求缩小范围）。导出有审计，文本防公式注入。

创建日期统计期间创建工单的当前状态；关闭日期只使用CLOSE_orders审计并要求工单CLOSED。平均历时为创建到关闭的自然小时，不是工时；退回是该工单累计复核退回次数；预约超时不含已关闭、取消和待复核。工程师汇总按当前负责人，交接后归新负责人，不作为历史绩效分摊。查询使用重复读事务保持单次统计与分页一致，不保证跨页快照。

### 结费报表

`GET /reports/settlement?start=2026-11-01&end=2026-11-30&status=&payee=&supplier=&page=1`：按创建日期（北京时间、含结束日）、当前费用状态、PERSON/SUPPLIER、精确服务商编号查询。最多跨366天，20条分页；返回 items/total/summary/basis。ADMIN/FINANCE 可查询权限内全量，ENGINEER 仅本人、SUPPLIER 仅本企业，其余角色拒绝。summary 按状态给出笔数、金额和未占用金额；只有 CONFIRMED 的未占用额才可归集。

`GET /reports/settlement/export`：相同筛选及权限，CSV 防公式注入，最多100000条且不静默截断，记录导出条件与行数审计。这是费用台账，不是期间收付款流水。

## 微信转账（默认关闭）

`POST /withdrawals/{id}/payment/PAY` 或 `/QUERY`，仅管理员/财务，需 version、reason；PAY 还需 recipientVerified=true，表示财务已核对身份和 OpenID。完整配置见 .env.example。

付款记录先提交本地事务，使用提现 UUID 去连字符后的固定32位外部单号；HTTP 请求在事务之外。仅审批通过、无付款痕迹的单据可发起首次付款。结果未知时保留费用占用，只查询原单，不再次发起转账。验签且核对金额/单号/AppID/OpenID的查询 SUCCESS，或符合下述回调验证的 SUCCESS，才置 PAID，已占用费用随之记 PAID；明确 FAIL/CANCELLED 后允许人工驳回释放。

返回 WAIT_USER_CONFIRM 不等于到账。网页已支持微信 JSAPI 收款确认及 OAuth 身份绑定；新PAY必须匹配当前可信绑定、提现中冻结的payeeAppId/OpenID及商户AppID，手填历史单不能新出款。QUERY不要求新绑定，以便核对历史已发起单据。真实商户联调、银行流水对账及大额实名加密尚未完成，保留财务核验与单笔低于2000元限制。未配置商户返回409，不调用网关。

`POST /payments/wechat/notify`：无需网页登录，但必须带官方 Wechatpay-Timestamp/Nonce/Serial/Signature 签名头。公钥 ID 精确匹配已配置公钥，时间窗口±300秒，RSA-SHA256验签后使用32字节 APIv3密钥进行AES-GCM解密；只接收 `MCHTRANSFER.BILL.FINISHED`。商户、固定商户单号、收款人、金额、微信单号以及原始冻结费用须一致，才原子写入支付终态。通知ID去重，回调与查单共用结算逻辑，重复成功不重复记费用；冲突终态拒绝自动改账。成功返回204，失败非2xx及FAIL报文，供平台重试。付款开关关闭不阻断已配置的合法回调，以免已发出的单据丢失结果。

设置 WECHAT_NOTIFY_URL 为公网HTTPS的上述路径，并设置 WECHAT_API_V3_KEY、WECHAT_PUBLIC_KEY_ID/FILE、WECHAT_MCH_ID。不要在浏览器或源码保存密钥。回调测试使用本地生成的RSA密钥与AES加密数据，不代表微信真实商户联调通过。接口依据[微信商家转账通知](https://pay.wechatpay.cn/doc/v3/merchant/4012712115)与[商户单号查询](https://pay.wechatpay.cn/doc/v3/merchant/4012716437)。

`GET /withdrawals/{id}/confirmation?url=<当前网页去掉hash的完整URL>`：仅单据本人工程师、WAIT_USER_CONFIRM状态、原AppID/商户及确认凭据匹配时返回签名和唤起参数。URL须与WECHAT_WEB_URL的HTTPS协议、主机、端口、路径完全一致，允许原查询串，不允许片段。返回值无AccessToken/AppSecret，前端不会根据JSAPI回调修改支付终态。

`GET /payments/checks?page=1&view=pending`：仅 ADMIN/FINANCE，限当前租户，每页20条。pending 列出付款中、结果未知和待收款人确认的原单，包含从未自动查单的记录，按原单更新时间从早到晚排序。history（省略 view 时的默认值）查自动核对历史；NO_REQUEST 表示缺少原请求、未访问支付平台。自动任务默认关闭，只发 QUERY，不发 PAY；保留原付款单号和费用占用。参考[微信支付按商户单号查单](https://pay.wechatpay.cn/doc/v3/merchant/4012716437)，超出网关可查询期限应核对商户账单，不能据此判为失败。

## 档案维护、分页选择与审计

### 本人微信收款身份

- `GET /profile/wechat`：ENGINEER本人，返回enabled/bound/maskedOpenid/appId/boundAt，不返回完整OpenID或公众号凭据。
- `POST /profile/wechat/start`：输入当前登录password，校验首次绑定、密码及每10分钟5次限制后返回官方authorizationUrl和expiresIn=300。随机状态摘要绑定tenant/user/session/appId，错误密码亦计数并记录脱敏审计。
- `POST /profile/wechat/finish`：输入微信返回state/code，必须仍是原会话。状态先原子占用，事务外交换code，成功后再次检查账号/会话，再绑定OpenID；一次性状态不可重放。同一微信不得绑定本企业多个工程师，已绑定身份不能自助覆盖。
- 开启WECHAT_OAUTH_ENABLED后，新withdrawals由服务端填入绑定身份；客户端payeeReference可空或WECHAT_BOUND，不接受其他收款人。关闭时手填仅供本地流程验证，不满足真实新PAY条件。

### 业务配置版本

- `GET /config/policies?page=1&status=`：ADMIN，当前有效规则及历史，20条分页；状态DRAFT/PENDING/ACTIVE/SUPERSEDED/REJECTED/CANCELLED。
- `GET /config/policies/{id}`：ADMIN本企业版本详情，待办可直接跳转，不依赖前20条历史。
- `POST /config/policies`：title/reason，registrationEnabled、appointmentRequired、reportAttachmentRequired三个布尔值，以及withdrawalMinimum/withdrawalMaximum金额字符串。要求幂等键，创建DRAFT。
- `POST /config/policies/{id}/{SUBMIT|APPROVE|REJECT|CANCEL}`：version/reason及幂等键。创建人提交/撤销，另一ADMIN批准/驳回；批准时基准版本必须仍一致，原ACTIVE原子转SUPERSEDED。
- 工单与新提现保存businessPolicy快照。预约/附件规则由服务端执行，旧工单无快照按兼容默认规则。注册及新提现限额使用当时有效配置。
- 工作台增加仅ADMIN可见的policyApprove队列，制单人不能审核自己的配置；办理地址`#config?record=<id>`。

### 查询及维护接口

- `GET /assets/{id}/evidence?page=1`：ADMIN/DISPATCHER/REVIEWER按档案权限读取分页凭证及当前复核摘要。
- 通过原资产动作接口提交`EVIDENCE_SUBMIT`：version/reason/issuer/reference/conclusion/checkedDate/validUntil/attachmentId及幂等键。conclusion为AUTHENTIC/NOT_AUTHENTIC/INCONCLUSIVE；附件必须属于当前档案，核验日期不得晚于今天，有效期须覆盖今天。只有ADMIN/DISPATCHER可提交。
- `EVIDENCE_APPROVE/REJECT`：ADMIN/REVIEWER且不是提交人；`EVIDENCE_CANCEL`仅提交人；`EVIDENCE_REVOKE`仅非提交人的ADMIN/REVIEWER。均传父档案version、evidenceId、reason及幂等键；更新父档案和凭证记录的同一事务保证版本冲突不会半提交。
- 复核批准后原APPROVED转SUPERSEDED；历史保留，撤销不删除。负面结论会阻止本地及标准接入路径新建工单，不自动取消在途单。`/verify`增加manufacturerReview，和covered及内部码authenticity分别返回；负面凭证过期不自动解禁。

- 项目/合同/资产/库存/渠道支持 `UPDATE`、`DISABLE`、`ENABLE` 动作，沿用 version、reason、Idempotency-Key。项目/合同/资产仅ADMIN或DISPATCHER；库存仅ADMIN或WAREHOUSE；渠道仅ADMIN。
- UPDATE需title及原模块可维护字段。合同projectId不可改；合同次数不得低于已用/占用次数。资产serial/category不可改，被工单引用后contractId不可改。库存sku及所有库存数量不可直接改。渠道code不可改。外部同步档案本地只允许紧急DISABLE，修改和恢复需来源提交更高版本。
- `GET /options/{kind}?q=&page=1&purpose=&recordId=&firstFee=&selected=`：关联选择每页50条。kind支持projects/contracts/assets/orders/stock/formulas/fees/channels/engineers；purpose为目标业务模块，recordId可限定派单服务商，firstFee可限定同服务商账单归集，selected为最多100个逗号分隔编号。返回items/selected/total/page/pageSize；选中项也按权限和业务状态校验，不随搜索词丢失。服务端正式提交仍重新检查业务规则。
- `GET /export/{kind}?q=&status=`：与列表同条件，最多100000条及3200万字符，超限400。q匹配名称/编号/服务商及关联serial/sku，百分号、下划线、叹号按字面转义。按模块输出业务列，排除内部验真码、OpenID、支付package/payload；CSV防公式注入，记录筛选及行数。ADMIN/FINANCE/REVIEWER还必须有对应模块读取权限。
- `GET /users/search?q=&role=&status=&page=1`：ADMIN，每页50；账号、姓名、服务商名称搜索。`GET /users/{id}` 返回联系资料与最近100条账号审核记录，不返回密码散列或会话。
- 账号审核使用原POST /users/{id}；首次审核PENDING工程师可更正supplier；已有账号不能借审核更改业务归属。ACTIVE账号只能停用，不能作为注册申请驳回。状态更改撤销全部会话，保留前后值、理由、审核人。
- `GET /audit?page=1&action=&target=&actor=&start=&end=`：返回items/total/page/pageSize=30，不再返回无总数的数组。action/target/actor精确匹配；actor可为账号ID或姓名；start/end同时提供，按北京时间含结束日，最多366天。
- `GET /audit/{id}`：按日志权限返回before/after及操作人。ADMIN可读本企业记录；REVIEWER仅有权复核的项目、合同、资产、工单、备件日志，不能查询账号/资金日志。密码/密钥/票据/冻结付款请求等字段在展示层遮蔽，日志列表不传递完整前后JSON。
# 跨模块关联补充（2026-11-27）

`GET /api/entities/{kind}/{id}` 返回 `workflow`：`links`（有权查看的上下游单据摘要）、`next`（当前可创建的下游单据及预填字段）、`summary`、`blockers`（处理条件说明）、`blockedActions`（只禁用对应动作）和 `notices`（不触发业务动作的提示）。前端状态不代替服务端校验。服务商费用需同时满足本服务商和收款主体为 `SUPPLIER`，个人结费/提现不会随工单泄露。关联显示最多 100 条，并返回 total。

`POST /api/entities/orders/{id}/actions/SET_SETTLEMENT`：ADMIN / FINANCE 可为未关闭工单设置 `formulaId`、`payeeType`，同时要求 `version`、`reason` 和 Idempotency-Key。关单时自动创建基础规则计算的待审费用，非标费用仍走原费用维护及审核流程；任何失败回滚关单。不得将待审费用视为已确认或已支付。

`GET /api/options` 增加 status / payeeType / allocationId 元数据，供界面筛选有效选项。筛选不代替服务端校验。

`POST /api/entities/fees/{id}/actions/EDIT_EXTRA`：ADMIN / FINANCE 对 DRAFT 费用维护 `extra` 和正金额必填的 `extraReason`。按原公式快照、工时和里程重新计算总额，更新制单人，继续要求独立审核。已审核、确认或付款费用不可修改。仍需 version / reason / Idempotency-Key。

# 工作台与处理流水

## 预约、改派与结算重审

- `SCHEDULE` 工单动作：调度/管理员提交 appointmentStart、appointmentEnd（`yyyy-MM-ddTHH:mm`，北京时间）、appointmentContact。窗口最多24小时；同一工程师的非关闭/取消工单不能预约重叠，首派/改派也校验冲突。边界相接允许，未分派工单仅保存预约，分派时再校验容量。
- `ASSIGN` 仅用于 NEW 工单。`REASSIGN(engineerId)`、`CANCEL` 仅限尚未开工的 NEW/ASSIGNED/ACCEPTED，且没有任何发货记录。改派同步未发备件归属、要求工程师重新接单；取消释放库存预占和合同次数。已发货的实物交接不支持直接改派。
- `fees/REOPEN`：管理员/财务将 CONFIRMED 且未被占用的费用退回 DRAFT；重新维护、独立审核及收款方确认。不能重开已占用或已支付费用。
- `bills/VOID`：管理员/财务作废 PENDING/DISPUTED 账单，原子释放每笔费用占用；CONFIRMED 或后续状态禁止直接作废。作废不删除历史明细，不代表撤销真实外部付款。
- `GET /entities/{kind}/{id}/document`：仅已关闭工单、账单、提现单；返回有权查看的打印数据，记录查询审计。新账单/提现单保存 feeLines 不可变快照，旧单据无快照明确提示，不伪造历史金额。报告不含客户电子签名，明细单不是发票/付款回单。
- workbench 新增 `overdue` 队列：预约结束且尚未提交复核、关闭或取消的本人/本服务商工单。只提醒，不自动变更服务状态或费用。

`GET /api/workbench?queue=&page=1`：返回本角色的分类计数、单据摘要、total、pageSize=20。每条摘要仅有 `id`、`kind`、`title`、`status`、`updatedAt`，不返回详情、收款参数或付款报文。队列在服务端固定定义，按账号、租户、工程师/服务商范围筛选；未知或无权限队列拒绝。工程师的 `withdrawConfirm` 仅含本人处于 `WAIT_USER_CONFIRM` 的提现，离开该状态即退出；点开原单须重新校验权限。没有手工标记完成或从待办直接付款的接口。

`GET /api/entities/{parts|stock}/{id}/movements?page=1`：有该模块与记录访问权限才可读取。每页 20 条，返回动作、操作人、时间、`changes` 数量增减、`quantities`（仅变动字段的 `before`、`after`）、原发货登记运单和操作说明。只有由工单备件触发且有审计记录的库存动作才返回来源工单；普通补货、改档、停用不继承上一笔工单编号。最新运单以发货批次为准。

`GET /api/reports` 改为数据库全量聚合。confirmedAmount 是已确认费用总额，包含被账单/提现占用的金额，不等于可提现金额。

## 账单更正与本人提现撤销

以下均沿用`POST /api/entities/{kind}/{id}/actions/{action}`、Bearer身份、Idempotency-Key、version和reason，操作及费用释放在同一事务内。

- `bills/CORRECTION_REQUEST`：管理员/财务发起，只限CONFIRMED且无外部结算/支付记录；须传`unsettledConfirmed=true`，进入CORRECTION_REVIEW。该字段是经人工核账后的声明，不是银行对账结果。
- `CORRECTION_APPROVE`：另一名管理员/财务复核并再次声明未结算，进入CORRECTION_CONFIRM；`CORRECTION_REJECT`驳回至CONFIRMED，金额保持占用。
- `CORRECTION_CANCEL`：仅申请人可在以上两个审核阶段撤销，回到CONFIRMED；费用不释放。
- `CORRECTION_CONFIRM`：仅本服务商可确认，须再次声明未结算；检查全部费用状态、主体、总额和占用后原子释放，账单变为CORRECTED。原amount和feeLines不变；打印明确标注已更正作废，不能重复结算。
- `CORRECTION_DECLINE`：服务商拒绝更正，回到CONFIRMED，保留占用和处理历史。
- `withdrawals/CANCEL`：仅申请人ENGINEER可撤销PENDING、无付款记录的提现，变为CANCELLED并释放本人CONFIRMED费用。旧幂等请求重放只返回旧结果，不会释放后来新申请的占用。已审批、在途、未知或已支付不得走此路径。

账单待办增加`billCorrectionReview`（财务协作）和`billCorrectionConfirm`（本服务商确认）。更正不调用外部退款；付款、发票或外部结算冲销不在此接口范围。

## 完整关联与单据历史

- `GET /api/entities/{kind}/{id}/related?page=1`：每页20条，返回`items[{id,kind,title,status}],total,page,pageSize`，支持超过100条下游；工单的费用与归集单据同时追溯，去重。来源和结果均校验租户、角色、本人/服务商权限，不返回整个关联记录JSON。
  账单/提现可以通过归集费用回查来源工单，反向也可查询已释放的历史归集单据；中间费用同样校验权限。历史关联不表示仍占用费用或已支付。公式同时关联使用该版本的工单和费用；只按业务外键及匹配的单据类型建立关联，不按名称或物料、渠道编码猜测。
- `GET /api/entities/{kind}/{id}/history?page=1`：每页20条操作摘要，返回操作编号、动作、操作人和时间；不向普通业务账号返回审计before/after完整内容。旧详情接口中的history仅为兼容摘要，完整记录使用本分页接口。
- `GET /api/entities/{kind}/{id}/history/{historyId}`：按需返回该单据该条操作的动作、操作人、时间、前后状态/版本及人工办理说明；校验来源单据、租户和当前读取权限。内部自动事件不复用旧人工说明，不返回整个快照、支付请求或收款标识。旧记录没有说明时返回空字符串，不编造处理原因。
- 配置状态仅说明开关及必填配置是否存在，不证明第三方连通或真实联调成功；`GET /api/config`不返回密钥值。

## 批量派单

`GET /api/orders/dispatch-queue?view=RETURNED&q=&page=1`：管理员/调度员按当前租户读取待派队列，每页20条。ALL 为全部 NEW，RETURNED 只取已发生接单前退回审计且仍为 NEW 的原单。按最后更新时间倒序、编号稳定分页；返回名称、服务商、版本与派单所需摘要，不返回地址或联系方式。可搜索关联设备序列号，% 和 _ 按字面搜索。后台对整个派单批次校验同一服务商，即使逐条工程师都合法，混合服务商也整批回滚。

工程师候选沿用 `GET /api/options/engineers`：单张派单、改派、交接分别传 `purpose=assign|reassign|handover` 和 `recordId`；批量传 `purpose=batch` 和 `orderIds`（1–50 张不重复的待派工单，逗号分隔，不同时传 recordId）。按同租户、服务商、账号状态和预约时段筛选，搜索、总数与已选回显口径一致。批内预约冲突返回 400，不自动改约。未预约不等同已预约或已锁定工程师。

`POST /api/orders/batch-assign`，管理员/调度员，Bearer及`Idempotency-Key`必填。正文只接受`reason`及`assignments`；后者为1至50条`{orderId,version,engineerId}`。同一工单不能重复出现，工程师必须为该工单服务商的有效账号。仅NEW允许分派，预约重叠、旧版本、未完成交接、错误归属或权限失败均使整批及审计回滚。成功返回`{count,items:[{id,title,status,version,engineerId}]}`。

这是原有ASSIGN状态流转的事务批处理，不是绕过规则的批量更新。服务端逐条校验；页面每次最多选择当前页20条同服务商工单。每条工单记录原有ASSIGN_orders审计。相同幂等键及正文重放返回原结果，不再次派单；超时后先用相同请求重试，不能换键盲目重发。接口为READ_COMMITTED加业务写锁，在等待锁后读取最新状态和预约。

## 非标费用明细及驳回修订

`POST /api/entities/fees/{id}/actions/EDIT_EXPENSE_LINES`：管理员/财务，仅未归集DRAFT，正文`version,reason,lines`。最多30行，每行只接受`category,description,quantity,unitPrice,attachmentIds,evidenceNote`。分类为TRANSPORT/LODGING/MATERIAL/OTHER；数量大于0且最多2位小数，单价非负且最多2位小数；单行四舍五入至分后必须大于0。逐行取整后汇总，按原费用内冻结公式重算总额，不按现行价格重算。空lines可清空非标明细，但总费用仍须大于0。

每行最多3个凭证且必须属于此费用同一租户；没有凭证必须填写evidenceNote。凭证本身不会被移动或复制到其他单据。修改人写入createdBy和expenseEditedBy，不能自己审核。已采用结构化明细的费用禁止再用旧EDIT_EXTRA覆盖汇总金额。

`REVISE_REJECTED`：管理员/财务填写version/reason，将未归集的REJECTED费用恢复DRAFT；同一工单若已有另一笔非REJECTED费用则拒绝。保留原审核/驳回历史，并重新要求独立审批。工作台feeRevise只列可修订的驳回单。

生成账单/提现时feeLines内保存expenseLines历史快照；全部快照超过512000字符时整单拒绝，不截断行、不留下费用占用。页面按20条分页查阅冻结快照，凭证下载仍验证原费用访问权限。打印及费用CSV包含非标费用摘要；不表示发票核验、税务处理或到账证明。

## 履约检查模板

- `GET /api/checklist-templates?page=1&status=&q=`：ADMIN分页查询全部版本，DISPATCHER仅能看到ACTIVE；编码/名称支持字面搜索，每页20条。
- `GET /api/checklist-templates/{id}`：返回`item,actions`。调度不能读取未生效模板。
- `POST /api/checklist-templates`：ADMIN创建草稿；字段严格为`code,title,description,rows,sourceId,sourceVersion,reason`。新系列来源为空、版本为0；修订来源须为当前生效或停用版本，编码保持不变。每份模板1—20条，各条仅接受`title,instruction,required,evidenceRequired`。
- `POST /api/checklist-templates/{id}/{action}`：`EDIT`须提交`version,title,description,rows,reason`；`SUBMIT/APPROVE/REJECT/CANCEL/DISABLE`仅提交`version,reason`。创建人编辑/送审，另一名管理员批准。批准修订同时将原版本置为SUPERSEDED；来源版本变化则409，不覆盖他人修改。REJECTED可编辑后重新送审。
- `POST /api/checklist-templates/{id}/apply-to-order/{orderId}`：ADMIN/DISPATCHER提交`version,orderVersion,reason`及幂等键，只允许在NEW/ASSIGNED/ACCEPTED、非交接冻结工单上应用ACTIVE版本。整份追加并保存模板编码/修订号/执行要求快照；同名冲突、超过50条、同系列重复应用或版本冲突时全部不写入。后续模板修订、停用不追溯已有工单。

模板写入与应用采用同一写锁、身份复验、版本校验、审计及幂等回执事务；不提供通用实体接口绕过审批。工单报告的`serviceChecklist`快照保留`templateId/templateCode/templateTitle/templateRevision`，打印展示来源版本。待审批模板进入独立管理员待办。

## 写入身份复验及附件冻结

业务写入先认证、等待数据库写锁后再按READ_COMMITTED重新校验会话及当前角色。账号停用、会话到期、注销或角色变更发生在等待期间时，旧请求不能继续提交。付款/授权/接入重试在领取任务或准备支付前复验，不把外部网络调用放入全局写锁；已受理的外部结果仍须记录，不因随后注销而丢失付款状态。

单据详情新增`canUploadAttachment`。工单待复核、关闭、取消或交接冻结期间，以及其关联备件冻结期间，不可上传新附件；界面按钮和后端使用同一规则。退回处理或交接结束后重新读取权限。

工单处理记录、检查项、交接和检查模板等写入在页面内遇到超时/异常响应时复用原请求标识；合法业务拒绝后重新提交生成新标识。刷新浏览器会结束页面级标识缓存，服务端版本/重复应用约束仍生效。

## 接单前退回派单（接口）

`POST /api/entities/orders/{id}/actions/DECLINE`：仅当前受派ENGINEER对ASSIGNED工单提交`version,reason`及幂等键。存在有效备件申请或未结束交接时拒绝；成功恢复NEW，清空工程师及其预约占用，保留原工单预约窗口、合同次数占用和退回原因。工单回到调度待办；原工程师失去当前单据访问权。接单或开工后的转交走既有改派/交接流程，不能退回伪装成未接单。

## 分批发货与物流更正


- `GET /api/orders/{orderId}/shipments?page=1`：查询本工单下可见备件申请的发货批次，每页20条，按批次创建时间倒序，同时间按 ID 稳定分页。返回批次编号、备件编号与名称、发货数量与时间、当前承运商与运单号。工单和备件分别校验权限，财务不可读取。无独立批次的历史登记不推测为一次发货。

原`parts/SHIP`在扣减库存的同一事务内新增独立发货批次；新页面提交`quantity,carrier,tracking,version,reason`。兼容旧调用时carrier可空，查询明确显示未登记；tracking必填。

- `GET /api/parts/{partId}/shipments?page=1`：每页20批。权限依据当前备件责任人/服务商，不沿用交接前批次创建时的旧负责人。
- `GET /api/parts/{partId}/shipments/{id}/history?page=1`：物流前后值、办理人、时间和说明，每页20条；不得用另一个备件编号读取该批次。
- `POST /api/parts/{partId}/shipments/{id}/correct`：仅ADMIN/WAREHOUSE。正文仅接受`version,reason,carrier,tracking`；幂等键必填，更正不变更数量、关联工单、库存或财务。无变化、旧版本、非法字段拒绝。已结清备件也可更正文字，但不支持撤销已发生的实物业务。

历史原备件tracking字段保留原发货登记，不被物流更正改写；最新物流以独立批次为准。升级前没有批次的发货仅从原流水查询，不补造批次或签收。

## 请求体、密码与渠道编码

普通API写请求在解析JSON前按实际字节限制1MiB，支持分块传输；伪造multipart不能绕过。真实附件POST继续受单文件4MiB/请求5MiB限制。超限413，配置反向代理时须保留原始签名请求体。

新密码12—64字符且UTF-8编码不超过72字节；不截断密码。超限注册/改密返回400且不写账号、不撤销现有会话；超限错误登录按认证失败累计次数。合法改密才更新散列并撤销所有旧会话。

渠道编码创建时按NFKC及Locale.ROOT大写后的SHA256索引判重，包含停用渠道。原显示值保留，不能直接修改编码；V12仅回填索引，不清除历史重复。列表/导出及分页选项可按原渠道编码检索，选项显示名称和编码避免同名误选。

### 结费报表的明细与归集口径

`items[].data` 为报表摘要：金额、收款主体、可见来源工单编号、是否已归集（`allocated`）、可见归集单据编号及状态（`allocationId`、`allocationStatus`）。后两者为空不能视为未归集，应以 `allocated` 为准。权限校验同时覆盖报表与导出；完整费用数据仍从费用详情接口按权限读取。汇总的 `unallocated` 仅计入已确认且尚未占用的金额。

### 库存及备件处理流水补充

`GET /api/entities/{stock|parts}/{id}/movements?page=1` 的逐行数量以 `quantities`、`changes` 为准。若有 `uncertainFields` 或 `snapshotIncomplete`，不得用零代替未知数量。可选 `partId`、`orderId` 仅对来源一致且当前可见的业务返回；补货没有工单来源是正常情况。点开来源详情仍由服务端鉴权。
