# 外部来源接入与结果查询

可选[金蝶云星空只读采集器](../connectors/k3cloud/README.md)与[厂商离线声明协议](MANUFACTURER-EVIDENCE.md)各自独立。前者将指定组织的项目/合同送入业务批次，后者认证签发方与档案归属。软通协议未确认，现有渠道核对和回执是人工收件流程，不调用外部结费或支付接口。

上海如静知华信息科技有限公司 · https://www.zhuatech.cn/

本契约对应需求 F01、F14、F15：项目/合同/工单写入后，第三方可按自己的编号回查实际处理状态及审核通过的服务报告。不是客户金蝶或“软通”的专有接口，不能代替现场字段映射和联调。

## 独立来源授权

每份请求始终按其实际原文字节重新签名。已签收批次重放时允许合法 JSON 的排版及对象字段次序不同；数组/事件顺序、值类型和值不能改。重复字段、尾随正文、无效类型拒绝，不把对象转成人名，不把小数版本取整。新事件同样按对象字段排序判重；升级前只有原字段次序摘要的事件，先用原事件重放一次才能兼容重新排序。原文和已保存摘要或来源/批次不符时不可重新处理，也不展示可疑原文；失败任务仍可由管理员按版本取消。报文有 200000 个 UTF-16 编码单元上限，且最多100条事件。参考 [RFC 8259](https://www.rfc-editor.org/rfc/rfc8259.html) 的对象/数组约定。

正式多方接入使用 `INTEGRATION_CLIENTS_FILE`，指向源码、网站目录及 Git 仓库之外的私有 UTF-8 JSON 文件。Linux/macOS 权限必须为服务账号独占（0400 或 0600，目录也应受保护）；容器密钥挂载需相应设置权限。文件不得进入镜像、日志、接口请求或浏览器。

结构如下，`secret` 为占位符，必须替换为各来源不同的、密码学安全随机生成的密钥（建议32随机字节编码为64位十六进制）：

```json
{
  "clients": [
    {
      "source": "customer-erp",
      "secret": "<替换为该来源的独立随机密钥>",
      "enabled": true,
      "permissions": ["write", "read"]
    }
  ]
}
```

- `source` 为1—80位字母/数字及 `_.:-`，首位为字母/数字；不同来源不得仅大小写不同。调用时大小写必须与授权文件完全一致。
- `permissions` 只能包含 `read`、`write`，按需授予；停用使用 `enabled:false`。最多100个来源，整个文件不超过64KiB。空列表拒绝全部来源。
- 配置文件每次请求读取。用权限正确的新文件原子替换可立即轮换/停用，无须把密钥填入网页。正在通过验签的请求可能已获准执行；停用不回滚已提交业务。若需确保停用时零在途请求，先在网关暂停该来源并等待请求完成。
- 指定该文件后，旧 `INTEGRATION_SECRET` 共用密钥不再用于写入。文件不存在、格式错误、权限过宽或重复来源时全部接入失败关闭，返回503，不降级到共用密钥。响应不包含文件内容或路径。
- 未配置文件时保留旧签名写入，用于完全可信的内部集成桥；结果查询关闭。不要把共用密钥发给多个外部合作方。

## v1 签名（独立来源模式）

所有接口使用 POST，发送 `Content-Type: application/json`、`X-Timestamp`（Unix秒）、`X-Signature`（HMAC-SHA256的小写十六进制）。时间偏差最多±300秒，服务器和接入方必须同步时间。

签名原文为以下六行，用 LF 连接，末尾不加换行：

```text
v1
POST
/api/integrations/query/records
customer-erp
<X-Timestamp>
<原始请求体UTF-8的SHA256小写十六进制>
```

第三行使用实际请求路径，包括 `/api`，不能带查询串。不同路径的签名不能复用。必须先得到最终原始JSON字符串再签名；签名后不能重新排序、格式化或改变空白。HTTPS代理不能改写请求体。

Node.js 内置库示例（`secret` 应从本机受保护配置读入，不写在脚本里）：

```js
import { createHash, createHmac } from 'node:crypto';
const raw = JSON.stringify(payload);
const timestamp = String(Math.floor(Date.now() / 1000));
const digest = createHash('sha256').update(raw, 'utf8').digest('hex');
const canonical = ['v1', 'POST', path, payload.source, timestamp, digest].join('\n');
const signature = createHmac('sha256', secret).update(canonical, 'utf8').digest('hex');
// fetch(baseUrl + path, { method:'POST', body:raw,
//   headers:{'Content-Type':'application/json','X-Timestamp':timestamp,'X-Signature':signature} });
```

现有 `POST /api/integrations/inbound`、`POST /api/integrations/jobs` 要求 `write`；两种回查接口要求 `read`。同一签名在5分钟有效期内重放只读查询不会改变业务；写入仍依靠永久事件/批次去重，不能依靠签名时效代替幂等。

## 查询业务结果

`POST /api/integrations/query/records`：

```json
{"source":"customer-erp","kind":"orders","externalIds":["WO-001","WO-002"]}
```

每次1—50个不同外部编号，保持请求顺序返回。`kind` 仅 `projects`、`contracts`、`orders`；只查来源自己写入、当前单企业部署默认租户内的记录。未找到、其他来源、其他租户、类型不符统一为 `{ "externalId":"WO-002", "found":false }`，不透露是否在别处存在。不接受内部 recordId、任意 tenant、财务类型或额外字段。

找到时返回 externalId、found、kind、title、status、version、createdAt、updatedAt、data。时间为UTC Unix毫秒。

- 项目：只返回上述基础元信息，不返回客户联系人。
- 合同 data：startDate/endDate/maxServices/serviceScope。
- 工单 data：priority/appointmentStart/appointmentEnd。仅 CLOSED 且有关单审核记录和报告正文时返回 `reportAvailable:true`、report/hours/distance/closedAt；有版本快照时同时返回 `reportRevision`。退回重提以最终关单审核采用的提交版本为准，不取当前工单上的可变正文。旧版有关单审计但无提交快照时只回传关单审计当时的报告，不补造版本。无可核对的关单报告时保留 CLOSED、返回 `reportAvailable:false` 和 `closedAt:null`，不返回报告字段。该字段表示正式报告可用性，不能用来推断已付款或客户已签收。
- 不返回账号、收款身份、联系方式、内部审批意见、支付状态、附件文件或防伪密钥。需要附件交付或更多个人信息时应单独评审授权范围。
- 返回的是查询时的当前状态，不是变更事件流；建议按己方保存的外部编号批量轮询并用version去重，不提供无限全表扫描。批次记录查询和业务结果查询为不同请求，不能视为跨请求原子快照。

## 查询接入批次

`POST /api/integrations/query/jobs`：

```json
{"source":"customer-erp","batchIds":["BATCH-001"]}
```

每次1—50个不同批次编号。返回 batchId、found、status、attempts、version、createdAt、updatedAt；不返回原始业务输入、内部堆栈或其他来源的业务 ID。FAILED 不等于可自行无限重试；管理员在“接口接入任务”排查原因、补齐依赖后重试。错误数据需用新批次编号提交修正数据，已受理批次内容不可改写。

## 运维与验证

- 每个来源、每个进程：只读120次/分钟、写入60次/分钟，独立计数；超过返回429，稍后重试。仅对签名成功请求计数，不代替公网网关的IP限流、连接/请求体限制或分布式限流。
- 400为参数/时间错误；403为未知/停用来源、权限或签名错误；503为来源授权文件不可用。应区别“未认证”与“查无数据”，不要对失败返回伪成功。
- 本地测试覆盖独立来源、错误签名、路径绑定、跨来源/租户、密钥轮换/停用、配置失败关闭、限频、批次去重与正式报告发布条件。测试密钥只用于隔离数据库，不是可部署凭据。
- 正式上线必须配置HTTPS、受控网络/网关、日志脱敏、密钥交付/吊销流程；密钥不应成为资金或高敏感操作的唯一授权。这里没有外部付款、改派、关单或财务操作接口。

安全设计参考：[OWASP REST Security Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/REST_Security_Cheat_Sheet.html)。没有宣称通过渗透测试或客户接口验收。
