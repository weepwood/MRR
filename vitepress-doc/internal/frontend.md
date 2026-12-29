<script setup>
import figure1 from './assets/export-modes.svg?url'
</script>

# 前端工程

## 技术基线

前端目录为 `frontend-fantastic-admin/`：

- Vue 3.5
- TypeScript 6
- Vite 8
- Vue Router 5
- Pinia 3
- Element Plus 2.14
- ECharts 6
- UnoCSS 66
- Vitest 与 Playwright
- pnpm 10.33.0

Node.js 必须满足 `^24.15.0 || >=26.0.0`。前端基准版本见 `frontend-fantastic-admin/.node-version`。

## 浏览器兼容

正式支持的最低浏览器版本：

| 浏览器 | 最低版本 |
|--------|----------|
| Microsoft Edge | 111 |
| Google Chrome | 86 |
| Firefox | 114 |
| Safari | 16.4 |

不支持 Internet Explorer、Edge IE 模式和旧版 EdgeHTML。生产环境优先使用医院统一维护的最新稳定版 Edge 或 Chrome。

Chrome 86 的兼容目标是保证系统可访问，并支持登录、菜单导航、查询、分页、详情、编辑、设置和影像档案袋基础浏览等核心操作。Chrome 86 不支持 `color-mix()`、容器查询和动态视口单位等部分视觉增强能力，相关效果通过兼容样式降级，不要求与最新版 Chrome 完全一致。

兼容目标同时声明在：

- `package.json` 的 `browserslist`，用于 Autoprefixer 等 CSS 工具。
- `vite/plugins.ts` 的 `modernTargets`，用于固定 JavaScript 构建目标并按实际用法注入运行时 polyfill。
- `vite.config.ts` 的 `build.cssTarget`，用于固定 CSS 构建目标并通过 Lightning CSS 降级兼容语法。

`index.html` 中的浏览器检测通知独立于 Vue 应用启动。检测到版本过低、IE、旧版 Edge，或未知浏览器缺少必要功能时，会显示置顶通知。视觉增强能力缺失不会阻断应用启动；通知不会自动消失，只能由用户手动关闭，关闭状态仅保留在当前浏览器会话中，下次重新打开浏览器仍会提示。

普通内网 HTTP 页面无法使用原生 Clipboard API 时，应用启动阶段会安装仅包含 `writeText` 的降级实现。HTTPS 或安全上下文仍使用浏览器原生 Clipboard API。

默认的 `playwright.config.ts` 包含预热和 Chromium 项目。只验证 Chromium 时运行 `pnpm exec playwright test --project=chromium`。其他引擎使用独立矩阵。排查偶发失败时应核对首次执行和重试记录，并保留同片并行用例的信息。

Chrome 86 发布回归至少检查：

- 生产构建页面可打开且不白屏。
- 登录、退出和错误提示正常。
- 菜单展开、路由切换、查询、重置、分页和排序正常。
- 表格、表单、弹窗、抽屉、下拉框和日期选择器可操作。
- 影像档案袋可查询档案、切换档案并浏览图片。
- 系统设置可读取和保存基础配置。
- 控制台没有阻断主流程的未捕获异常。

必须使用真实 Chrome 86 或固定版本虚拟机验证生产构建，不能只修改 User-Agent 或只测试 Vite 开发服务器。`pnpm test:compat:chrome86` 只校验构建产物、polyfill 加载顺序和关键 CSS 降级，不替代真实浏览器回归。

## 目录职责

| 目录 | 职责 |
|------|------|
| `src/views/` | 页面级业务模块 |
| `src/components/` | 通用组件和业务复用组件 |
| `src/router/` | 固定路由、权限路由和文件系统路由兼容 |
| `src/store/` | Pinia 状态管理 |
| `src/api/` | Axios 请求封装和接口定义 |
| `src/assets/styles/` | 设计令牌、全局基础样式和页面样式 |
| `src/utils/` | 格式化、导出、错误处理等工具 |
| `public/` | 静态资源和 `healthz.txt` |

## 路由体系

业务菜单分为：

- 系统：用户管理、权限管理、系统设置。
- 业务：记录、患者、统计、统计明细、病案统计、档案装箱、OSS 迁移、影像档案袋。
- 运维：日志、图片访问审计、系统监控、服务状态、接口响应分析。
- 帮助：帮助与文档。

特殊路由：

- `/status`：公开页面，不进入管理端布局。
- `/archive`：独立影像档案袋，不缓存页面实例。
- `/archive/embed`：管理端内嵌入口。

影像档案袋不进入 `KeepAlive`，用于确保离开页面时清理全局沉浸样式、键盘监听、水印定时器和图片状态。

## 权限控制

路由 `meta.auth` 声明访问权限：

```ts
meta: {
  title: '系统监控',
  auth: ['system:read'],
  cache: true,
}
```

前端权限只用于界面和路由控制，后端仍必须独立校验权限。

## 请求与错误处理

Axios 请求层负责设置 `baseURL`、携带认证信息、处理 401，并对未被页面处理的请求错误提供一次兜底提示。页面已经显示业务错误时，请求层不应再次弹出相同错误。

## 登录状态存储与迁移

认证数据统一由 `src/utils/auth-storage.ts` 管理，业务组件和 Store 不应直接解析或写入认证相关 `localStorage` 键。

当前存储结构版本为 `1`，使用以下命名空间：

```text
mrr:auth:schema-version
mrr:auth:token
mrr:auth:account
mrr:auth:avatar
mrr:auth:profile
mrr:auth:permissions
mrr:login:remembered-account
```

首次运行新版本时，会迁移旧键 `token`、`account`、`avatar`、`profile`、`permissions` 和 `login_account`。无效 JSON 或类型错误只清除对应认证字段，不调用 `localStorage.clear()`，因此不会删除系统设置、影像档案偏好或搜索历史。

浏览器恢复出的 Token 只是候选会话。进入受保护页面前，路由守卫必须调用 `/api/v1/auth/me` 获取服务端当前用户：

- 验证成功后，才允许本地角色、权限和 `mustChangePassword` 参与路由判断。
- 服务端返回 401 时，统一清理新旧认证键并进入登录页。
- 网络故障、认证服务 503 或其他暂时性错误不会删除 Token，而是进入可重新登录、后续可重试的恢复状态。
- 正常退出、401 自动退出和强制改密完成后使用相同的会话清理逻辑。
- “记住用户名”不属于认证会话，退出时默认保留。

排查旧登录数据问题时，只删除 `mrr:auth:*` 和历史认证键，不要清空整个站点存储。若需要同时取消记住用户名，再删除 `mrr:login:remembered-account`。

## 系统设置

运行时设置优先级：

1. 服务端 `mr_system_settings`。
2. 浏览器本地配置回退。
3. 代码默认值。

已经有实际消费方的设置包括：

- 系统名称。
- 影像栏默认模式。
- 单页或连续预览模式。
- 缩略图目标宽度和首批渲染数量。
- 普通单页适应窗口时的小图放大策略。保留 `archiveAutoFit` 的原有映射，开启时限制到 100%，关闭时允许放大。
- 记住影像选择状态。
- 水印开关与透明度。
- 页面标题风格。
- 全局圆角系数。
- 科室配色。
- 档案袋局部显示设置和本地浏览偏好。

禁止在设置页展示尚未接入业务逻辑的占位配置。

## 设计系统

全局样式入口为 `src/assets/styles/globals.css`，由其加载令牌、基础样式、公共组件和页面兼容层。页面应优先使用：

- `MrrPageHeader`
- `MrrMetricCard`
- `MrrSectionCard`
- `MrrFilterBar`
- `MrrDataTablePanel`
- `MrrStatusTag`

圆角应读取全局令牌，不继续硬编码多个互不一致的值。

## 图表体系

业务图表统一使用 ECharts 基础层：

- `useMrrChart`：实例生命周期和响应式管理。
- `MrrChart`：通用容器。
- `MrrChartCard`：标题、说明、加载、空状态和摘要。
- 折线、柱状、双轴柱线、环形、横向排行和迷你趋势组件。

图表必须支持明暗主题、ResizeObserver、KeepAlive 恢复、实例销毁、加载状态和空数据状态。不要在新页面重新实现手写 SVG 坐标计算。

## 影像档案袋

规范 URL：

```text
/archive?bah=00001234
/archive?sjh=00789123
/archive?bah=10000000&sjh=00789123
/archive?id=<opaque-token>&bah=00001234&sjh=00789123
```

病案号与上架号保留原始格式，去除首尾空格，不补零。病案号大于或等于 `10000000` 时必须同时提供上架号。低位病案号在档案袋表单中按病案号查询，不能把另填的上架号视为已核实。规范链接中的 `id` 只接受表单成功后返回的短期令牌，详见[身份证查询](./api.md#身份证查询)。

图片刷新应更新并持久化版本参数，避免浏览器继续复用旧缓存。档案列表、患者卡片、类型筛选和缩略图区域的显示项由当前档案袋显示设置统一控制。

## ZIP / PDF 导出：执行方式与请求归属

<p class="doc-figure"><a :href="figure1" target="_blank" rel="noopener noreferrer" aria-label="导出执行模式与归属（在新标签页查看原图）"><img :src="figure1" alt="导出执行模式与归属" loading="lazy"></a></p>

*图 · 内部 ZIP 与选中 PDF 的执行路径不同，后台任务成功、文件下载及本地保存是不同事实。*

当前内部整案 ZIP 与选中 ZIP 直接创建 BACKEND_JOB，不再为固定路由重复执行规划查询；两者各自持有任务状态。选中 PDF 使用实际影像 ID 请求计划，不以选中数量代替文件身份，再按计划选择执行方式。外部整案 ZIP 使用单独的受控下载路径。

| 执行模式 | 职责 |
| --- | --- |
| CLIENT_PDF | 浏览器取图、解码并构建 PDF；受 CORS 与资源预算约束 |
| BACKEND_STREAM | 后端直接返回生成的文件流 |
| BACKEND_JOB | 后台任务生成，轮询状态后下载有效文件 |

`useArchivePdfExport` 管理 PDF 生命周期，`useArchiveExportJob` 复用后台任务状态，`client-pdf.ts` 负责客户端合成。切换病案、修改选页或离页必须使旧请求失效；已失效的客户端取图会主动取消，不能保证正在解码的单张影像瞬间中断。

创建回执不明确时，同一页面和登录会话内，保持病案、导出类型和选择范围不变再重试。已取得任务号时只查原任务进度。切换账号、选页或病案后不复用旧回执。实际模式、限额和权限以服务端计划及对应接口为准。排查见[预览成功但导出失败](./runbook.md#预览成功但导出失败)。

## 开发命令

```bash
pnpm install --frozen-lockfile
pnpm dev
pnpm dev:mock
pnpm lint:tsc
pnpm lint:eslint
pnpm lint:stylelint
pnpm test:run
pnpm test:e2e
pnpm build
pnpm build:mock
```

PR 至少应保证新增和修改文件通过定向 ESLint、Stylelint，以及完整 TypeScript 检查和生产构建。

## 请求生命周期与兼容性验收

前端开发应复用统一 API 客户端及已有页面状态机制。不同业务请求的取消、结果归属、错误提示和加载结束必须与发起时的上下文匹配；旧响应不得覆盖新查询，旧 finally 不得结束新请求。对于服务端明确拒绝访问的当前请求，应按现有隐私契约清理受保护上下文；普通网络失败则可保留明确标记的上次成功结果。

| 场景 | 最小验收 |
| --- | --- |
| 列表分页、切换筛选 | 延迟旧响应，验证最新列表和行号 |
| 详情与弹窗 | 关闭、重开、切换目标后拒绝过期响应 |
| 导出 | 取消、状态轮询、内容身份及下载版本 |
| 影像取图 | 离页取消可取消的请求，完成解码后释放临时资源 |
| KeepAlive | 后台停轮询，返回后按需要恢复 |

Chrome 86 是兼容目标，不等于使用现代 Chromium 的测试已覆盖该版本。静态构建检查与目标实机验收分别记录。Linux 和 macOS 的滚动槽可能不同，几何测试应以实际布局边界为参照，不能删减业务或精度断言。
