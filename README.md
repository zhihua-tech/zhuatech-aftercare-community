# 知华售后服务工单系统 · 社区源码版

[简体中文](README.md) · [English](README.en.md)

从客户报修到财务结费，围绕同一张工单追溯合同权益、工程师履约和物料去向。适合学习 Java 售后工单系统、备件库存管理和服务商对账。

由 [知华科技（上海如静知华信息科技有限公司）](https://www.zhuatech.cn/) 提供。关键功能：售后工单、维修派单、备件库存与结费。

## 工单备件核销核对

在工作台打开「工单备件核销核对」或访问部署后的 `/handover.html`。每行代表一个工单物料行。按领用、消耗、完好退库、报废和实盘数量找出未归还或账实不符的备件。 先点击“载入示例”再“执行核对”，可复制输入格式，或导入最多 1 MiB、500 行的 UTF-8 JSON 数组。字段顺序不限：工单行号、累计领用、已装机、完好退库、批准报废、工程师实盘。可筛选异常并导出 CSV。

**备件盘差核对清单：** 工单行、账面结余、实际盘点、盘差及待退件数。正负盘差分列，跨单不抵销。按编号及当前筛选导出本期数据，缺失记录不参与复算。

**整改后复核：** 首次核对后点击「设为基线」，更新输入或导入同一范围的新批次，再执行核对。按工单行号匹配，区分转为异常、持续异常、已恢复、新增及本期缺失。两期均无异常时也会标明调整。缺失不代表已解决，需单独核实。可按编号、变化和本期异常联合筛选，CSV 仅导出筛选结果。基线只在当前页内存保留，移除基线可保留本期输入；清空两期或离开页面即清除。

本地浏览器只读工具，不自动读取后台数据、不回写、不代替审批。请使用经授权的脱敏数据；关闭前妥善保存报告。测试：`node --test test/handover.test.mjs`。

## 业务流程

合同和服务权益 → 派单与交接 → 领料、退返和质检 → 报告复核 → 服务商账单或个人结费。

微信真实支付默认关闭；金蝶项目与合同接入须单独配置和联调，外部渠道回执不等于付款。

![批量派单（培训数据）](docs/images/06-dispatch.png)

## 本地运行

需要 Java 21、Maven 3.9+、Node.js 22.12+（建议 Node 24）。在项目根目录执行：

```bash
npm --prefix frontend ci
npm --prefix frontend run build
mvn -f backend/pom.xml clean package
node scripts/start-local.mjs
```

访问 [本机页面](http://127.0.0.1:18960/)。首次在空本地库启动会创建 `admin`，随机初始密码见 `var/local-credentials.json`；不向仓库提交凭据。修改密码后以新密码为准。前端为 React、JavaScript、Vite 与 Fusion Next，后端为 Java 21／Spring Boot／Spring JDBC，Flyway 管理迁移。本地使用 H2，MySQL 8.4 作为关系数据库选项。

- [接口说明](docs/API.md) · [配置变量示例](.env.example)
- [接入对接](docs/INTEGRATION.md) · [可选金蝶适配器](connectors/k3cloud/README.md)

## 使用许可与联系

按 [知华科技社区源码许可](LICENSE) 公开源码，仅可用于**个人非商业学习、研究与技术交流**；商用须事先取得**书面授权**。这不是 OSI 认可的开源许可证。第三方依赖按各自许可证使用，见 [NOTICE](NOTICE)。

如需商业授权、深度定制、私有化部署、系统集成或软件实施，请访问 [知华科技官网](https://www.zhuatech.cn/)；也可以任选一个二维码扫码，微信号 **zhuatech** 或 **zhuatech2**。

<p>
  <img src="docs/images/zhuatech-wechat-consulting.png" width="220" alt="知华科技微信咨询二维码一" />
  <img src="docs/images/zhuatech-wechat-consulting-2.png" width="220" alt="知华科技微信咨询二维码二" />
</p>

Copyright © 2026 上海如静知华信息科技有限公司（知华科技）
