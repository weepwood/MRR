# 统计明细的档案批量查询

## 本地变更提案

基线为 `integration/local-development` 的 `73ecd0ad`。按 P1 处理批量读取、审计和原有 CSV 导出范围。

- 问题与目标。档案列表原来只支持单个病案号与上架号的模糊筛选。增加「批量查询」，粘贴单列上架号、单列病案号或病案号与上架号两列，结果继续在档案袋或列表里查看。假设单列默认按上架号，保留同一病案号下的多条登记。
- 范围与约束。限统计明细与对应的模拟接口、后端查询和 CSV。沿用 statistics:read、医疗披露审计、原有导出限制和表格保护。无权限或审计失败时拒绝。只读 mr_statistics，不改主档、身份规则、影像权限、数据库结构、部署配置和全库统计。编号不进网址或持久存储。
- 方案与取舍。在现有 Vue 页面提交最多 200 项精确条件，用有界 POST 复用原筛选、排序和分页语义。两列须同一行配对。逐号调用会放大请求并导致分页和总数失真，只筛当前页会漏查。
- 验收与验证。先复现无入口，再以合成数据验证空输入、去重、前导零、错配、分页、编辑、重置、撤权、过期响应和导出范围。使用独立 PostgreSQL 16、前端单元测试、Chromium 与构建检查。目标环境需另验 Excel 和 Chrome 86。发现越权、串档或导出范围不符时停用，前后端一起回退本次功能提交，无业务数据修复。

## 交付与自审

本地实现提交 `237be626`。使用[批量查询档案](../../vitepress-doc/user-guide/statistics.md#批量查询档案)和[接口约定](../../vitepress-doc/internal/api.md#统计明细批量查询)核对以下行为。此处为 AI 自审，未做独立审批。

- 规格。原版 Chromium 用例在档案列表找不到「批量查询」。现在在原页弹窗粘贴并提交，结果使用原列表、档案袋和分页。再次打开可编辑已去重的编号。单独清除批次只保留已提交的其他筛选，重置则清空全部。
- 代码。列表、计数和 CSV 复用筛选条件与排序白名单。批量编号在服务端按原值使用参数化集合查询，不逐条请求。查询和导出都先检查统计权限和审计准入。两种统计 CSV 共用导出限流、数量预检、上限复查和表格转义。提交新批次后旧响应不能回填或触发下载。
- 测试。首次回归发现导出状态在页面挂载前被缓存，导致有效查询后仍禁用。改为先跟踪已加载条件再判断可导出状态，并核对实际 CSV 内容。复核空批、空列、混列、200 项与超限、错配、同号多条、草稿、分页、旧响应、撤权、审计拒绝等断言。

## 本地验证

使用 macOS 和合成数据。原有预览服务未改动。前端浏览器回归使用独立端口，后端集成测试仅连接项目脚本创建的 PostgreSQL 16 临时库。系统盘空间不足，临时调用 `scripts/local_backend_verify.py` 时将建库位置移至数据盘，保留可用空间与数据库身份检查。验证后已停止并清除临时库。

| 目录 | 检查 | 结果 |
| --- | --- | --- |
| backend-repo | Java 21，`./mvnw -o -Dtest=StatisticsControllerTest,StatisticsServiceImplTest,ControllerAccessPolicyTest,OperationChangesTest,RateLimitInterceptorAuthPathsTest,SensitiveRoutePrivacyTest -Dit.test=StatisticsDashboardPostgresqlIT,InternalDisclosureAuditPostgresqlIT clean verify` | 63 项单元测试和 31 项集成测试通过，无跳过。权限矩阵 321 条路由、1,305 次探测。 |
| frontend-fantastic-admin | `pnpm lint`、`pnpm exec vitest run --maxWorkers=3`、`pnpm mock:check:strict` | 261 个文件共 2,277 项通过。开发和演示环境各 272 个接口静态匹配。 |
| frontend-fantastic-admin | `MRR_E2E_PORT=19698 pnpm exec playwright test --project=chromium --no-deps --workers=2 --timeout=60000 e2e/{statistics-detail-review,archive-folder-density,archive-pagination-contract,statistics-mock-data,filter-range-labels,control-layout,metric-info,user-operation-audit}.spec.ts --grep 'statistics-detail\|统计明细\|档案袋\|病案号汇总\|操作审计'` | Chromium 23 项通过。另在当前本地模拟页核对 4 行上架号识别为 3 项并提示合并 1 行。 |
| frontend-fantastic-admin | `pnpm exec vite build --outDir "$build_path"`、`node scripts/verify-chrome86-build.mjs "$build_path"` | 通过。仍有 Vite 配置和 7 处较新 CSS 选择器提示。 |
| vitepress-doc 和根目录 | user 与 internal 两种模式的 VitePress 构建和生成页核对、`python3 scripts/check_engineering_docs.py`、`python3 scripts/check_architecture_boundaries.py`、`git diff --check` | 通过。 |

未验证院内账号、生产规模性能、Windows 工作站和实际 Chrome 86。到现场优先核对 Excel 是否保留前导零、同号多次登记和导出范围。出现错配、越权或导出不符时停止使用，执行 `git revert 237be626` 同时撤回前后端实现，无需数据库迁移。仅本地提交，未推送、合并、发布或部署。

## 筛选栏位置与按钮规格复查

以 `95983c2c` 为基线的 P3 调整。原入口在视图切换旁，使用小号按钮。默认主题下实测「批量查询」与「导出 CSV」高度均为 33px，字号分别为 12px 与 13px，圆角分别为 6px 与 8px。修改前按钮规格对比用例失败。

「批量查询」已移到筛选栏的「导出 CSV」左侧，沿用公共业务按钮样式。查询成功后，批次数量和清除入口在「档案列表」标题旁，操作按钮宽度保持不变。1366px 窗口中原搜索提示末字会被裁掉，已精简为「姓名、ID、科室」。未更改查询、导出、权限和装箱管理逻辑。

本地自审核对默认主题按钮字号、圆角、边距和排列，使用模拟数据检查 320 至 1920px 下两按钮相邻、输入提示与八位编号完整显示。前端执行 `pnpm exec vue-tsc -b`、变更文件 ESLint 与 Stylelint、统计明细和样式相关 Vitest 共 180 项、统计明细和档案相关 Chromium 共 20 项，均通过。用户指南构建和生成页回读通过。未在院内终端验收或部署。若出现遮挡，单独回退此次界面提交即可。
