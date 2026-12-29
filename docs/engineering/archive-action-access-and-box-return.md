# 影像操作权限提示与装箱明细返回

## 本地变更提案

基线为 1.2.19 的 `fa8d1341`。按 P1 复核导出入口，范围限于现有前端。两项可独立回退。

- 病案查阅人员。仅读取账号能在首页输入证件号，提交才提示权限不足。标准阅片勾选后，选页 ZIP、PDF、整份下载都能点，随后被现有检查拒绝。保留控件位置，用共享查询栏与输出操作栏提前表达禁用原因。沿用现有权限判断、任务失效、后端拒绝、审计和外部调阅约定。
- 档案管理员。从明细点实际箱号会覆盖上次查询，重置只会回到全表。只在装箱页内暂存一次返回位置，保留已查条件、页码、每页条数和未提交输入。原有箱号视图返回路径独立。切换会话或撤权时清除。核对实际箱号的尾部可读性。
- 不改接口、授权模型、打印、数据写入、数据库及其他业务流程。使用合成数据对比授权与未授权时的几何位置，验证返回请求和焦点。权限提示与操作不一致、换账号后残留条件或请求串用时停止交付。

## 两条操作路径

| 入口 | 处理 | 保留的行为 |
|---|---|---|
| 首页及阅片查询栏 | 只有同时有 `record:read` 和 `search:read` 才可输入身份证号。无权限时在原框显示简短提示。 | 病案号和上架号沿用原校验。 |
| 标准和全景阅片的输出栏 | 选页 ZIP 与整份下载沿用 `record:download`，选页 PDF 沿用 `record:pdf:export`。无权限时原位置灰，用等大锁图标替换功能图标，标题提示原因。 | 始终沿用现有任务和权限检查。未勾选、忙碌等其他禁用原因不显示权限锁。 |
| 装箱明细的实际箱号 | 只按箱号查，按已有的包含规则匹配。点「返回原查询」重新加载原结果页，恢复输入，焦点回到原记录。加宽实际箱号列。 | 沿用箱号列表的独立返回入口。主动查询、重置、切回箱号视图、会话变更或失去读取权限后清除明细返回位置。 |

## 复现与自审

在基线页面先运行新增浏览器用例，仅读取角色勾选影像后 ZIP 仍可点，装箱明细点箱后找不到「返回原查询」。两项均失败。修复后另用合成数据检查首页和阅片侧栏，确认身份证号提示在原框内，输出栏保留打印位置。1366 × 768 下 `DEMO-BOX-001` 的文字宽度与可用宽度均为 108 像素。

- 规格自审覆盖原页布局、按能力分别禁用、单层返回。仅调整前端展示和操作反馈。
- 实现自审对照查询、输出及撤权处理。装箱只在组件内存保存条件，不持久化或复用明细行，返回请求沿用列表的请求失效机制。
- 测试自审覆盖权限分配、勾选后打印、禁用入口不发导出请求、返回第 2 页、每页数量、草稿与重试、键盘焦点、切换会话及撤权。以上为 AI 自审，未作独立审批。

## 本地验证与回退

`integration/local-development` 从 `fa8d1341` 起，权限改动 `538f9e97`，装箱改动 `9b8a4d8f`。已核对提交后的 10 个前端文件与测试时内容一致。macOS 本地使用合成账号、合成影像和模拟接口。以下命令在 `frontend-fantastic-admin` 执行，构建目录使用独立临时目录。

| 检查 | 结果 |
|---|---|
| `pnpm lint` 和 `pnpm exec vitest run --maxWorkers=2` | 类型、ESLint、Stylelint 通过。259 个文件，2,258 项通过。 |
| 下方 Chromium 回归 | 15 个文件，83 项通过。标准阅片的四种授权下，逐个比较 320、390、768、1024、1100、1366、1440 像素宽度的三个查询框、查询按钮与五个输出区按钮，外框坐标及尺寸取整后一致。 |
| 额外操作检查 | 在同样七种宽度对比全景阅片仅读取与完整授权的五个按钮，位置和尺寸一致。装箱从实际箱号按回车后聚焦「返回原查询」，再按回车回到原行。 |
| `pnpm exec vite build --outDir "$build_path"`、`node --test scripts/verify-chrome86-build.test.mjs`、`node scripts/verify-chrome86-build.mjs "$build_path"` | 构建成功，校验脚本 11 项通过，产物静态检查通过。仍有 Vite 配置迁移提示及 7 处较新 CSS 选择器提示。 |
| 在仓库根执行 `python3 scripts/check_engineering_docs.py` 和 `git diff --check` | 通过。 |

使用项目现有 Playwright 合成登录状态，在空闲端口运行下列用例。

```sh
MRR_E2E_PORT=19723 pnpm exec playwright test --workers=2 --project=chromium --no-deps --reporter=list --timeout=60000 \
  e2e/{archive-search-and-actions,archive-lookup-continuity,archive-lookup-surface,archive-next-lookup,archive-export-recovery,list-workspace-ui,archive-print-recovery,archive-workbench-controls,archive-workbench-panels,archive-selection-review,archive-encounter-identity,archive-session-privacy,archive-workbench-search,archive-code-input,archive-history-privacy}.spec.ts
```

仅本地提交。未推送、开 PR、合并、发布或部署。临时测试服务已停止。院内真实角色、Windows 和 Chrome 86 实机仍待现场验证。若出现权限提示不符或返回位置串用，可分别用 `git revert 538f9e97` 或 `git revert 9b8a4d8f` 撤回对应改动，并重跑以上回归，无数据库迁移。
