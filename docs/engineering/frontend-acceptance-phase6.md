# 前端架构升级阶段 6 验收与交接

2026-12-27，P2，Codex 本地实施与自审。分支 `integration/local-development`，阶段起点 `cd42b3c3`，代码终点 `1b7cdb74`。维护者授权本地收尾，无新增远端 Issue 或 PR。未修改授权、病案身份、存储、审计、服务端写入或部署。院内验收仍归 [#350](https://github.com/weepwood/MRR/issues/350)。

前序证据按 [阶段 0、1 存储与边界](frontend-storage-pilot.md)、[阶段 2 入口与权限](frontend-navigation-phase2.md)、[阶段 3 查询](frontend-query-phase3.md)、[阶段 4 档案袋](frontend-archive-phase4.md)、[阶段 5 工作区](frontend-workspaces-phase5.md) 追踪。

## 清理范围和审查

- `37479706` 修复测试选择和失效例外检测。旧规则漏选身份证查询入口、结果工作区和缩略图三个用例。即使登记的 Vue 目标已删除，只要导入文本还在，原检查也会通过。先复现，再让检查器核对目标，覆盖带后缀文件、无后缀模块及删除后的失败路径。依赖检查仍是静态文本扫描，不能推导运行时拼接路径。
- `1b7cdb74` 将 [ScanWorkspace](../../frontend-fantastic-admin/src/views/idcard/ScanWorkspace.vue) 和 ThumbWindow 收回唯一调用方 idcard。两文件分别与起点逐字节相同，保留组件名称、入参、拒绝事件和异步加载。两条路由本来就共用 idcard，旧链接仍先清理地址再发 POST。同步更新测试、设计检查配置、Mock 注释和业务索引。
- 用同一检查器对照升级前 `e9a36d8c` 的前端源码与 `43e9a4f7` 登记的初始清单，再查当前版本。[跨页清单](../../quality/frontend-page-imports.json) 由 15 项降至 1 项，仅保留首页组合 DashboardWorkspace。未发现新增未登记的跨页依赖、失效例外、OSS 互引或 features 反向引用页面。
- 按 [ADR-0012](../adr/0012-frontend-feature-boundaries.md) 复核路由、实际差异和测试断言。用浏览器监听工作区模块及查询请求，无效旧链接只清地址，输入有效合成号码后才加载模块且只查询一次。与旧链接刷新、会话更换、拒绝、乱序和键盘操作用例互补。审查由 AI 完成，无独立审批。

## 生产载入成本

沿用阶段 0 的构建和量法。对 index.html 和路由入口递归遍历 manifest 的 imports，按 JS 产物去重并逐文件 gzip 9 级压缩。初始列取阶段 0 实测记录，当前列取本次生产构建，单位为字节。动态导入另核对。没有调整分包，所有入口增幅均低于 5% 复审线。

| 入口 | 初始 | 当前 | JS 文件数变化 | 增幅 |
| --- | ---: | ---: | ---: | ---: |
| HTML 入口 | 208738 | 209005 | 11 → 11 | 0.13% |
| 登录 | 285627 | 285879 | 27 → 27 | 0.09% |
| 首页 | 303273 | 303552 | 49 → 49 | 0.09% |
| 档案袋 | 386982 | 387553 | 67 → 67 | 0.15% |
| OSS 浏览 | 299716 | 300068 | 53 → 53 | 0.12% |
| OSS 迁移 | 355630 | 358374 | 66 → 68 | 0.77% |

## 操作性能

同机 Chromium 159.0.8154.6，1440 × 900。用 git archive 提取 `e9a36d8c` 前端、VERSION 和 release-baseline.json，与候选使用相同依赖。Vite Mock 端口分别为 19602、19603，关闭演示自动登录。两个版本配对同时测量。每场景先预热一对，再取 30 对。冷样本使用新上下文，暖样本同页再次导航，登录重测前清除站点会话。每格为中位数 / P95，单位毫秒，P95 为第 29 个有序样本。只用合成账户和病案。

| 场景 | 基线冷 | 当前冷 | 基线暖 | 当前暖 |
| --- | ---: | ---: | ---: | ---: |
| 登录提交到首页模块网格可见 | 888 / 1005 | 888.5 / 1007 | 522 / 1010 | 524 / 1032 |
| 病案号回车到首张缩略图解码并显示 | 189 / 228 | 191 / 231 | 169 / 203 | 170 / 199 |
| 页内切换到另一病案的首图 | 163.5 / 179 | 164.5 / 185 | 147.5 / 162 | 148 / 160 |
| 扫描记录查询到响应结束、表格有行且按钮退出加载 | 294.5 / 357 | 279 / 345 | 241.5 / 321 | 245.5 / 380 |
| OSS 浏览导航到检测按钮可见 | 1033 / 2025 | 1025 / 1987 | 917.5 / 1071 | 916 / 1112 |
| OSS 迁移导航到检测按钮可见 | 1034 / 1086 | 1033.5 / 1080 | 918.5 / 958 | 922 / 974 |
| 同号不同就诊切换到新影像可见 | 151 / 157 | 150.5 / 157 | 140 / 146 | 141 / 145 |
| 扫描记录查询单独复测 | 257.5 / 269 | 258.5 / 269 | 226 / 238 | 228.5 / 237 |

扫描记录首轮暖 P95 升高 18.4%，超过方案的 10% 复审线。较慢两对样本分别为 321 / 507 和 395 / 380 毫秒。首轮部分时段与构建及回归重叠，记录页、扫描 API 和表格容器相对升级前未变。待其他任务结束后用相同脚本单独复测，冷 P95 持平，暖 P95 降低约 0.4%，未复现首轮升高。保留两轮数据。开发服务器编译、配对浏览器竞争及主机负载都可能影响结果，不能把异常直接归因于某个改动，也不能据此承诺现场时延。

档案袋首轮用 14 张与 6 张两份合成病案，输入查询后按回车，切换时使用同页面历史导航。另以相同病案号、不同上架号单独复测，确认图片源已替换、有显示宽度且已解码。扫描记录等待游标请求完成、表格有行且无加载中按钮。OSS 两页都以存储能力检测按钮为终点。

实际监听浏览器脚本请求，冷样本中位数从登录表单 168 → 167，提交后累计到首页 323 → 322，档案袋 306 → 307，OSS 浏览 307 → 306，OSS 迁移 324 → 328。登录至首页未观察到 PrintStudio、OssFileExplorer、OSS 页面入口或 ECharts 的请求。档案袋前后均加载 PrintStudio。OSS 两入口没有请求对方的页面模块。请求事件包含缓存命中，不能用来推算实际传输字节。

## 档案袋资源与拒绝路径

现有 archive-resource-window 用例在标准与全景两种布局各切换同号就诊 20 次，合成影像依次为 99、100、101、500 张。每次等新就诊首图解码后统计，表内为各组最大值。请求列是该时点已触发的合成图片请求，不能推断整次阅读流量。

| 张数 | 标准缩略图 / 连续阅读挂载 | 标准请求 | 全景挂载 / 请求 |
| --- | ---: | ---: | ---: |
| 99 | 20 / 99 | 20 | 60 / 60 |
| 100 | 5 / 2 | 5 | 48 / 48 |
| 101 | 5 / 2 | 5 | 48 / 48 |
| 500 | 5 / 2 | 5 | 48 / 48 |

100 张起保持窗口化，600 页往返与远距定位用例也通过。每四次切换主动 GC 采样，标准阅读 JS 堆从 14.62 MiB 到 16.62 MiB，静置五秒再回收为 16.45 MiB。全景墙从 13.17 MiB 到 16.21 MiB，静置回收后为 15.50 MiB。两组都出现阶段性回落，有限采样无法排除长期泄漏。

资源测试使用合成 SVG，Blob URL 回收由 resumable-export-download 单测验证。archive-job-download-lifecycle 和 export-download-lifecycle 覆盖过期下载不创建 URL、不打开写入、重复点击只发一次请求。浏览器另验注销、旧签名、切换后迟到响应、权限组合和拒绝清理。仅使用 Mock 下载数据，未读写真实存储。

## 验证与回退

- 根目录运行 `python3 -m unittest scripts.tests.test_architecture_boundaries scripts.tests.test_frontend_test_scope scripts.tests.test_ci_gate`，63 项通过。工程文档、主线引用、架构边界、测试清单与差异空白检查均通过。
- 迁移前后身份证与影像组件测试各 24 项通过。迁移前在 19601 运行 scan-workspace 和 scan-img-keyboard，22 项含预热通过。迁移后在 19604 执行下面的专项，85 项含预热通过，无跳过或重试通过。两轮重叠，不累计。
- 前端 `pnpm exec vitest run --maxWorkers=3` 共 250 个文件、2103 项通过。类型、相关 ESLint、Mock 工具测试 5 项和严格扫描通过，dev 与 Pages 各 265/265 静态匹配。生产和 Pages 构建通过。Chrome 86 校验器 11 项通过，产物检查通过，仍有 7 处 CSS 选择器兼容提示。
- 后端核对清单、受控读取、外部访问及导出接口的授权和审计路径。JDK 21 下复跑 [阶段 4 所列五个 Mockito 测试类](frontend-archive-phase4.md)，36 项通过，无跳过。没有连接数据库。

在前端目录执行以下命令，OUT 为新建的仓库外临时目录，端口使用前确认空闲。

```bash
pnpm lint:tsc
pnpm mock:check:test
pnpm mock:check:strict
pnpm exec vite build --manifest --outDir "$OUT/prod"
pnpm exec vite build --mode pages --outDir "$OUT/pages"
node --test scripts/verify-chrome86-build.test.mjs
node scripts/verify-chrome86-build.mjs "$OUT/prod"
MRR_E2E_PORT=19604 MRR_E2E_REUSE_SERVER=false PLAYWRIGHT_JSON_OUTPUT_FILE="$OUT/result.json" \
  pnpm exec playwright test --workers=2 --reporter=list,json --output="$OUT/browser" \
  e2e/{scan-workspace,scan-img-keyboard,archive-encounter-identity,archive-resource-window,archive-exports-demo,archive-session-privacy,archive-search-and-actions}.spec.ts \
  e2e/{oss-browser-recovery,oss-capability-probe,storage-inline-preview,migration-polling-performance,workspace-consolidation-routing,nav-search,external-logout,monitoring-polling-performance,settings-load-failure}.spec.ts
```

回退已在临时 Git 索引演练，逐提交逆向应用后与各父提交树对象一致。若只需还原影像入口，在核对后续依赖和工作区后执行 `git revert 1b7cdb74`，保留治理检查与阶段 0 至 5 的模块。若需同时撤回本轮检查，再执行 `git revert 37479706` 并重跑专项。同步更新文档，无数据回填。

尚未执行全量 E2E、PostgreSQL 集成、真实 Chrome 86、Windows、HIS、NAS/OSS 或等量院内数据验收。下一步在 #350 记录现场终端、资源峰值、首图时间及权限拒绝证据。未推送、合并、部署或发布。
