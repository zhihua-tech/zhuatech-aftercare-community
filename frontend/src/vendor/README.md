# 阿里云 Wind 官方主题

本目录是第三方样式资源，不是知华自行设计的基础组件主题。

- 来源：npm `@alicloud/console-components@1.6.2` 的 `dist/wind.css`，原样保存。
- 官方仓库：https://github.com/aliyun/alibabacloud-console-components 。仓库已归档；本工程不引入其旧运行时、DVA、开发服务器或构建工具链。
- 官方文件头：`@alife/theme-xconsole-v4@0.12.0`、`@alifd/next@1.24.18`。应用逻辑继续使用现有 Fusion Next 1.27.34，兼容性以本工程浏览器回归为准，不能声称完整支持官方所有组件。
- CSS SHA-256：`242e01fd23b5b7c93659bf45ae0595ab4961af16ad4673e29f436215d83b0e21`。
- 图标字体：CSS 指向的 `https://at.alicdn.com/t/font_1899989_lqawitevtzp.woff2`，原文件落地至 `public/fonts/aliyun-wind.woff2`。
- 字体 SHA-256：`c874f7cd3f3afa1298da79e92174957e3de5d883d5b2ea0969f1a76babf7769e`。
- WindIcon 字体：`https://at.alicdn.com/t/font_1435786_ccri5b3kw0n.woff2`，本地 `public/fonts/aliyun-wind-icons.woff2`。SHA-256：`bb783e1d6743cde45793129d670804ef0ba1177fcba22dc2688d34bfc240be0c`。该字体与 NextIcon 不可相互替代，主题的下拉、关闭等控件使用它。
- MIT 许可见 `ALIYUN-LICENSE`；保留原文件版权头，不替换为知华版权。

Vite 只把字体声明改为同源图标字体，移除 Roboto 远程字体并使用系统字体回退，防止内网部署和 CSP 加载失败。没有修改官方按钮、输入框、表格、分页、Tag、Dialog 的颜色、边框、圆角和尺寸。

业务布局由 `../style.css` 适配：白色控制台顶栏、紧凑左侧菜单、列表工具栏、响应式表单及详情抽屉。它不代表阿里云全站所有产品页面的逐像素复制，也不使用阿里云商标。品牌和业务文案为知华科技。
