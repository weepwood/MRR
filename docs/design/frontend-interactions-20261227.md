# 前端逐页设计复核续篇 · 窄屏、键盘与操作结果

2026-12-27 · P2 · `integration/local-development` · 本地实施与 AI 自审

从 `9604f660` 继续[首轮逐页复核](page-review-20261227.md)。本轮按维护者要求优先 Chrome，限制 CPU 负载。复看已有 43 个浅色窄屏场景，按页面入口、共用组件和交互路径选取增量检查。以下结果只覆盖本次列出的检查，首轮全量记录保留原来的基线。未新建 Issue 或 PR。

## 发现、修复与证据

| 任务 | 修改前怎样复现 | 现在应看到什么 |
| --- | --- | --- |
| [表格操作](../../frontend-fantastic-admin/TABLE_ACTIONS.md) · `32c105d6` | 从第二行按 Enter 打开详情，改变窗口宽度再关闭。原入口被替换，焦点落到页面根节点或已隐藏的菜单。 | 接口访问审计、影像审计、运行错误和记录详情在 1440 与 768 像素之间双向切换后，焦点回到同一行，下一次 Enter 可继续使用。菜单项可用后不再显示禁用原因。 |
| [人工决策历史](../../frontend-fantastic-admin/src/views/data-relations/components/QualityCaseReview.vue) · `32c105d6` | 只能用鼠标点行。增加按钮后，窄屏菜单退出还会把焦点从历史标题抢回。 | 保留行点击，新增固定列操作。等选中命令的菜单关闭再定位到历史标题。回车与点击均只读取目标案件，Esc 取消菜单不查询，Tab 可到只读复验。 |
| [筛选栏](../../frontend-fantastic-admin/src/components/MrrFilterBar/index.vue) · `3750f70d` | 390 像素下展开日志高级筛选，7 个字段的左边缘相差 26.47 像素，标签中心偏高 4 像素。迁移预检的方向规则作用在网格外层。 | 实测两侧边缘和标签中心偏差均为 0。检查日志、影像审计和迁移管理。320 与 390 像素下 4 条预检结果在各自标签下方，数值不截断。 |
| [指标卡](../../frontend-fantastic-admin/src/assets/styles/components/metric-card.css) · `3750f70d` | 数据关系首排、统计明细次排因标题折行让数值错开 8 像素。“登记页数合计”的“合计”被拆开。 | 同排图标和数值分别对齐，390 像素实测偏差为 0。标题优先在括号前换行，极窄时允许断行。移除数据关系页对第一张卡片单独限宽的规则。 |
| [数据交换](../../frontend-fantastic-admin/src/views/data-exchange/components/DatasetImportPanel.vue) · `21dc3208` | 说明图标重复，扫描导出提示混进上传规则。预检通过再以 HTTP 200 返回业务码 400，旧凭证已失效，但页面没有修正提示。正式写入后仍只显示“校验通过”。 | 4 个导入页签分别保留一个说明入口，校验和 Excel 编号建议常显。文件级错误留在按钮旁，只有仍在操作区时才将回执滚动到可见位置。行级错误提示首个行号和原因，表格与报告保留。正式回执显示“导入完成”和实际计数。 |
| [响应分析](../../frontend-fantastic-admin/src/features/monitoring/ResponseAnalysis.vue) · `27d525e1` | 延迟加载趋势图模块并使其失败，已取得的年度数据缺少局部加载与恢复入口。 | 有可读的加载状态和“重新加载趋势图”按钮。重试只重建图表，摘要和慢接口排行保留，年度接口只请求一次。持续加载失败提示用户刷新。 |

## 代码和测试复核

- 详情弹窗优先沿用 Element Plus 还焦。仅当原按钮已被替换、同一行仍在且只有一个可用入口时补位。关闭过程中用户已切走、撤权、换行、组件停用或重新打开均不得抢焦点。测试覆盖表格第二行、真实菜单退出、首帧隐藏弹窗、当前行消失及多按钮歧义。
- 信息按钮保留真实的 `aria-expanded`，展开时通过 `aria-describedby` 连接到说明内容。用真实 Element Plus 复查键盘、悬停、触摸和外部关闭，避免仅用替身掩盖属性被覆盖的问题。
- 数据交换按 [Controller](../../backend-repo/src/main/java/com/weepwood/imgapi/controller/DataExchangeController.java) 与[返回结构测试](../../backend-repo/src/test/java/com/weepwood/imgapi/integration/service/DataExchangeValidationPostgresqlIT.java)核对。仅当前文件的 400 业务错误在面板显示，换文件、切页、切换会话或权限失效后清空，迟到错误不覆盖新状态。断网和未知异常仍交给原有异常处理。核对预检与正式提交次数、文件归属和失败后不可重复提交。浏览器验证使用合成回执，未向后端上传文件或写入数据。
- 共用组件不读取业务权限或路由，由页面提供可用条件。保留现有请求、会话、权限、审计、确认、导入导出和部署契约，无表结构、数据迁移或 CI 门禁变化。

## 低负载验证

在前端目录使用单工作进程。只启动本地 Mock `127.0.0.1:19642`，保留常用预览 9138。主机忙时延后启动检查。沿用仓库 Playwright 的 Chromium 项目、断言和超时，临时配置指定本地 Google Chrome for Testing 159.0.8154.6，禁用录屏和自动重试，跳过多路由预热，不修改 CI。验证结束后已停止本轮服务并确认 19642 端口释放。

- Vitest 以 `node node_modules/vitest/vitest.mjs run --maxWorkers=1 --no-file-parallelism` 定向验证 7 个文件的 66 项。覆盖 `MrrTableActions`、`useTableDetailFocus`、`QualityCaseReview`、`MrrInfoTip`、`import-ownership`、`ResponseAnalysis` 和 `ResponseTrendChart`。
- Chrome 用例按文件与标题去重，22 项在分批检查与复查中通过。日志日期用例首次停在页面加载阶段，原 30 秒上限内定向复查用时 5.9 秒。人工决策历史测试在取消后对退场菜单使用 `locator.press` 能人工聚焦旧节点，改为先确认菜单实际展开和焦点，再发送真实键盘操作。新增关闭后迟到命令的失败测试，修正后同时复查重新展开、Tab、行点击及只读请求顺序。
- 定向 `tsc --noEmit` 检查 6 个改动的 E2E 文件。`vue-tsc --noEmit -p <临时配置>` 继承 `tsconfig.app.json`，选取 19 个改动的 Vue、TypeScript 源文件和组件测试以及声明。首次发现 Element Plus 默认行类型和测试组件方法推断问题，修正后通过。提交钩子检查 ESLint、Stylelint 和中文提交标题。
- 使用独立的合成页面观察 390 和 320 像素下的文件反馈，检查按钮、面板与页面无横向溢出。滚动到页首再收到拒绝时保留用户位置。两类提示在 390 像素窗口距底边分别约 61 和 64 像素，避开回到顶部按钮。另在动效开启时连续验证菜单重开、键盘、鼠标与取消，4 次都保留目标焦点。

| Playwright 文件 | 选择范围 | 通过数 |
| --- | --- | ---: |
| `log-detail-stable-geometry.spec.ts` | 4 项跨断点焦点，接口审计 1440 浅色和 390 深色下的失败、重试、滚动和还焦 | 6 |
| `metric-info.spec.ts` | 指标说明、错误中心整卡、触屏、统计明细换行、移动日期与大数值 | 5 |
| `query-page-consistency.spec.ts` | 迁移管理，日志浅色与影像审计深色的筛选、分页和详情 | 3 |
| `filter-range-labels.spec.ts` | 日志与影像审计的日期时间显示、查询和重置 | 2 |
| `import-ownership.spec.ts` | 患者合成确认与写入回执，重新校验、文件和行级错误及主动滚离 | 2 |
| `exchange-filter-labels.spec.ts` | 4 种导入说明、扫描导出说明与键盘操作 | 1 |
| `v11-repair-workbench.spec.ts` | 人工决策历史 | 1 |
| `user-filter-labels.spec.ts` | 本人账号禁用语义与用户操作菜单 | 1 |
| `ui-v12-deep.spec.ts` | 年度响应热力图三种宽度与内部滚动 | 1 |

以下示例复查键盘操作和导入异常，请先确认端口空闲。示例使用仓库的合成登录态和默认 Chromium 二进制，本轮额外指定了本地 Chrome for Testing 可执行文件。详见[前端工程指南](../../frontend-fantastic-admin/ENGINEERING.md)。

```sh
cd frontend-fantastic-admin
MRR_E2E_PORT=19642 MRR_E2E_REUSE_SERVER=false pnpm exec playwright test --project=chromium --workers=1 --no-deps --retries=0 \
  e2e/log-detail-stable-geometry.spec.ts e2e/v11-repair-workbench.spec.ts e2e/import-ownership.spec.ts \
  -g "跨断点关闭后回到第二行|人工决策历史支持键盘查阅|仅用合成回执"
```

仓库根目录执行 `python3 scripts/check_engineering_docs.py`、`python3 scripts/check_main_branch_references.py`、`python3 scripts/check_architecture_boundaries.py` 及 `git diff --check`，均通过。

## 回退和验收边界

本轮只需要前端代码回退。已按每个前端提交分别在仓库外临时索引中执行逆向补丁，逐个与对应父提交的 Git 树比对。实际回退前检查当前分支和后续依赖，按需从 `27d525e1`、`21dc3208`、`3750f70d`、`32c105d6` 中选择对应提交，依次执行 `git revert <提交>`，同步更新本记录并复查相关用例。开发分支穿插其他后端提交，不对整个区间执行回退。

本轮未跑全量单测、生产构建、全浏览器矩阵或现场验收。没有连接医院数据、外部调阅或真实存储。Windows 字体和缩放、Chrome 86、真实 Excel 文件与后台写入链路留给 #350 现场验收。未推送、发 PR、合并或发布。
