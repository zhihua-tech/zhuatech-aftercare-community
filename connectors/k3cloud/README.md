# 金蝶云星空项目、合同只读同步

上海如静知华信息科技有限公司 · https://www.zhuatech.cn/

本工具对应 F01。读取**一个指定组织**的项目、合同，先校验，再按项目→合同提交到售后系统。成功后可在「接口接入任务」打开原项目/合同；该合同实际用于档案鉴权、服务次数和建单。它不写回金蝶、不碰付款，也不代表客户实际账套已经联通。

## 实施前确认

- 只适用于具备 `ExecuteBillQuery` 和第三方应用授权的**金蝶云星空**。不是 KIS 或苍穹通用适配器。软件管理员应确认产品版本、组织、两张业务对象的表单 ID、稳定递增的正整数主键、版本及启停/审核字段。
- Python 3.9+；仅现场提取需要客户授权使用的金蝶官方 Python SDK。在专用虚拟环境从[金蝶官方资料包](https://open.kingdee.com/K3Cloud/Open/ApiCenterReportDetail.aspx)安装与现场匹配的 wheel，不把 SDK、密钥或客户快照提交源码库。已按资料包中的 3.0.0 核对 `InitConfig/BuildHeader` 签名；其他版本须先兼容测试。仅复用签名，网络使用校验证书、不跟随重定向的 HTTPS。
- 金蝶账号仅授予该组织、这两张表单的查询权。每个账套/组织使用不同的售后接入来源/密钥；售后启用 `INTEGRATION_CLIENTS_FILE` 并授予该来源 write 权限，见[签名接入说明](../../docs/INTEGRATION.md)。不接受把账号/密钥写在命令行。
- 复制 `mapping.example.json` 后逐项替换和确认。示例表单名/列名/状态对照**不是客户字段**。`organization` 是用于查询与逐行复核的组织内码；ERP 私有配置的 `orgNumber` 是同一组织的授权编码，二者不一定相同。每行内码唯一且严格递增，表单必须是主表行粒度，不能把含重复主表内码的明细展开查询当作主数据。

## 运行

在项目根目录执行。先建一个仅实施账号可访问的工作目录，私有配置文件设为 0600 或 0400。以下路径是示意路径：

```sh
python3 connectors/k3cloud/sync.py extract --mapping /private/mapping.json \
  --erp-config /private/k3-reader.json --snapshot /private/first.json --read-erp
python3 connectors/k3cloud/sync.py preview --mapping /private/mapping.json --snapshot /private/first.json
python3 connectors/k3cloud/sync.py apply --mapping /private/mapping.json --snapshot /private/first.json \
  --receiver-config /private/aftercare-writer.json --apply-confirmed
```

- `k3-reader.json`：`baseUrl, accountId, userName, appId, appSecret` 为文本；`orgNumber` 必须是官方 SDK 可用的正整数授权组织号（例如 7 或 "7"，不接受默认 0 或字母编码）。可给 `caFile` 指向管理员信任的 CA 证书。baseUrl 形如 `https://erp.example.invalid/K3Cloud/`。只访问固定的单据查询服务。
- `aftercare-writer.json`：`baseUrl, source, secret`；可给 `caFile`。两端凭据和连接完全独立。除了本机 IPv4/IPv6 回环测试都必须使用 HTTPS，不使用系统代理。无需向浏览器或普通工程师分发这两个文件。
- extract 只读，不提交售后；preview 只检查本地快照，不访问网络；apply 才写售后。提取写新的 0600 快照，不覆盖旧文件。快照含客户资料：妥善保管，不对外分发。内容摘要用于防止误用/意外变化，不代替文件访问控制；不要信任陌生人发来的快照。
- 首批检查：在售后打开接入任务回执→合同→关联项目，再从有效合同登记服务档案并建单。停用合同不能纳入新服务；已生成的工单不因合同同步被覆盖。

## 对账和恢复

查询按组织内码过滤、主键游标翻页，不使用会随插入移动的行偏移。一次最多一万行，需要更大规模先验证客户口径。项目与合同采用不同编号前缀；先在本机验证全部来源数据和父项目，才允许提交。未审核或停用如何处理必须显式映射，未知状态整次校验失败。未读取到的单据**不会**自动停用。源系统分页读取不是数据库快照，客户应选择稳定读取窗口，并在操作后再次同步比对。

版本可选 正整数 或 上海时间戳（支持显式 UTC/偏移、毫秒以内精度）。时间戳必须能区分同一单据的每次变更；同版本不同内容会被拒，不能用本机时间伪造新版。接收端保持每批原子性，不承诺跨项目与合同批次的全局事务。批次号由规范化内容确定：超时或中途失败时，先在售后查原批次；再次用**同一份快照**执行不会重建已成功单据。FAILED 批次应先核对原因，由有权管理员重试；不要改编号绕过冲突或盲目重新登记。客户字段、读取权限、分页稳定性和实库负载需现场验收。

本地测试（不用 SDK，不访问外网）：`python3 -m unittest discover -s connectors/k3cloud -p 'test_*.py' -v`。

另可在安装官方 SDK 的独立环境运行 `python connectors/k3cloud/verify_vendor_transport.py -v`。仅用临时证书和合成账号验证回环 TLS、签名、组织号和禁止重定向；不会读取实施配置或访问金蝶账套。
