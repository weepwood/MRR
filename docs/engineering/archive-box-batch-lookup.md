# 批量查档与取档清单

## 本地提案

基线为 `integration/local-development` 的 `29145ea6`。按 P1 处理装箱清单的读取与输出。范围限于档案装箱原页面。

- 装箱在原页弹窗粘贴上架号或病案号与上架号，使用有上限的只读 POST 按装箱行原值精确查找。仅返回必要字段。沿用装箱查阅、清单导出权限及操作审计。打印与 CSV 输出前重新查询，内容变化时先复核。关闭、切换会话、撤权时清空。无持久化、无数据库迁移、无身份推断或历史写入。
- 用合成样本先复现缺口，再验部分命中、编号前导零、冲突、无结果、过期响应、输出范围、窄屏及键盘。跨档、错配、越权或未通过回归时停止交付。

## 实现与自审

本地提交 `df0c3110`。已逐文件核对 20 个实现和测试文件的提交内容。旧版浏览器用例找不到「批量查档」入口。第一次后端策略检查发现两个 POST 方法缺少方法级权限声明，现已显式声明并复验。

- 规格自审覆盖单列上架号、双列原值、同号冲突、去重、排序、修改编号和原筛选保留。查询上限按去重后的上架号计 200 份，首版不提供单列病案号推断。
- 实现自审覆盖精确上架号的单次 SQL、错配时不披露候选、权限与审计失败时拒绝、在途结果失效、变更清单二次确认。清单只有实际箱号、病案号、上架号和状态。输出沿用装箱 CSV 的读取权限与表格转义。详见[接口约定](../../vitepress-doc/internal/api.md)和[取档步骤](../../vitepress-doc/user-guide/patients.md)。
- 测试自审覆盖异常响应、权限拒绝、换账号、关闭后旧响应、打印范围、输出前位置变化和键盘操作。以上为 AI 自审，未作独立审批。

## 验证记录

macOS 本地合成数据，保留原预览服务。仅使用隔离的 PostgreSQL 16。系统盘未达到临时库的空间门槛，临时调用项目 `scripts/local_backend_verify.py` 的建库与销毁流程，将临时目录移至数据盘，空间检查和隔离检查保留。测试服务及临时库均已停止。

| 目录 | 检查 | 结果 |
|---|---|---|
| backend-repo | Java 21，隔离库中运行 `./mvnw -o -Dtest=ArchiveBoxBatchLookupTest,ControllerAccessPolicyTest,ArchiveBoxStatusTest,OperationChangesTest -Dit.test=RecordPageSnapshotPostgresqlIT,InternalDisclosureAuditPostgresqlIT clean verify` | 11 项单元测试、28 项集成测试通过，无跳过。权限矩阵输出 319 条路由、1,297 次探测。 |
| frontend-fantastic-admin | `pnpm exec vitest run --maxWorkers=3`，`pnpm lint`，`pnpm mock:check:strict` | 260 个文件、2,267 项通过。开发及演示环境各 270 个接口静态匹配。 |
| frontend-fantastic-admin | `MRR_E2E_PORT=19723 pnpm exec playwright test --workers=2 --project=chromium --no-deps --timeout=60000 e2e/{archive-search-and-actions,archive-session-privacy,archive-workbench-search,list-workspace-ui,user-operation-audit,exchange-filter-labels,filter-field-labels}.spec.ts` | 52 项通过。为满足静态检查把两个请求路径改成字面量后，重跑列表 13 项及相关单元测试 44 项通过。 |
| frontend-fantastic-admin | `pnpm exec vite build --outDir "$build_path"`，`node scripts/verify-chrome86-build.mjs "$build_path"` | 构建和产物检查通过。保留 Vite 配置提示和 7 处较新 CSS 选择器提示。 |
| vitepress-doc 和根目录 | 分别以 user、internal 模式构建 VitePress 并核对生成页，`python3 scripts/check_engineering_docs.py`、`python3 scripts/check_architecture_boundaries.py`、`git diff --check` | 均通过。 |

在 320、390、768、1024、1366、1440 像素窗口检查结果弹窗及按钮，无横向溢出。Chromium 模拟打印按清单节点生成 8 页 A4 文件，回读 200 条合成上架号，未包含主表的筛选草稿。未验证现场 Windows、Chrome 86 真机、院内真实账号、实体档案和实际打印机。现场优先核对 Excel 是否保留前导零、编号与实物一致性及打印分页。

仅本地提交。未推送、开 PR、合并、发布或部署。若出现错配、权限或审计不符，停止使用清单，执行 `git revert df0c3110` 可整体撤回功能，前后端一起回退，无需数据修复。

## 装箱明细与档案列表筛选栏复查（45fc3d16）

本地 P3 界面调整，基线为 `1adc1e97`。原查档入口在页头。仅把它移到「新增装箱记录」左侧时，1280px 窗口下两页的按钮都需要另起一行。原装箱状态和聚焦的八位编号也会被截断。

「批量查档」现与新增共用筛选栏业务按钮样式。装箱明细与[统计明细的档案列表](statistics-detail-batch.md)按筛选栏可用宽度收紧间距，桌面综合搜索框最长 192px。空间有限时装箱状态和编号标签上移，继续缩窄时按钮整组换行。新增仍检查编辑权限，批量查档仍只需读取权限。未改查询、打印、导出和后端逻辑。

本地自审以合成数据核对。默认侧栏展开时，1280、1366、1440 和 1920px 窗口两页的默认筛选控件和按钮同排。验证了最长状态、八位编号、实际箱号、清除图标及只读用户在两种装箱视图打开查档窗口。首次复查发现宽屏切换时实际箱号少 2px，增加宽度后复测通过。

- 在 `frontend-fantastic-admin` 执行 `pnpm exec vue-tsc -b`、变更文件 ESLint 与 Stylelint、装箱和统计明细及公共样式相关 Vitest，214 项通过。
- Chromium 相关回归 26 项通过。另运行 `MRR_UI_MATRIX_ROUTES=archive-boxes,statistics-detail MRR_UI_MATRIX_PALETTES=mrr,gr8r node scripts/ui-filter-matrix.mjs`，使用独立端口及临时证据目录，两种配色、明暗模式共 32 组无筛选控件重叠或横向溢出。

仅本地验证，未在院内 Windows 终端验收或部署。现场可复核常用缩放比例与长箱号，出现遮挡可单独回退本次界面提交。

## 装箱明细标签恢复到框内（a586aa5a）

以 `45fc3d16` 为基线的 P3 调整。原版在 1280px 窗口下四个标签均超出控件边界。已删除标签上移样式，保留「批量查档」顺序及外观。默认侧栏展开时，1440px 和 1920px 下筛选与按钮同排，1280px 和 1366px 下五个条件同排、按钮整组换行。统计明细不受影响。

本地合成数据自审覆盖 320 至 1920px 的十种窗口宽度，核对标签边界、最长状态、编号和清除按钮。前端变更文件 ESLint、Stylelint、装箱和公共样式 Vitest 154 项、`list-workspace-ui.spec.ts` 装箱相关 Chromium 9 项均通过。`scripts/ui-filter-matrix.mjs` 针对装箱页的两种配色及明暗模式共 16 组未发现重叠或横向溢出。未部署或在院内终端验收。现场可核对常用缩放比例下的长箱号，遇到遮挡可单独回退本次提交。

## 1366px 装箱明细单行显示（983c96f1）

以 `a586aa5a` 为基线的 P3 调整。原版在 1366px 窗口下按钮比输入框低 45px。仅调整装箱明细紧凑布局的字段宽度、框内间距和按钮左右留白，保留字号、控件高度、框内标签与清除操作。侧栏展开的 1366 × 768 本地 Chromium 窗口中，筛选栏可用 1052px，五个条件和四个按钮同排。1280px 下按钮整组换行。

使用合成数据自审核对最长状态、两种八位编号、实际箱号、悬停时的清除图标和清空后的提示。前端变更文件 ESLint、Stylelint、装箱与公共样式 Vitest 154 项、`list-workspace-ui.spec.ts` 装箱相关 Chromium 9 项、装箱筛选栏矩阵 16 组均通过。未在院内工作站验收或部署。现场可复核系统缩放后的可用宽度，出现遮挡可单独回退此次样式提交。

## 1280px 单行与精简文案

以 `983c96f1` 为基线的 P3 调整。装箱明细只在综合搜索框显示放大镜，保留无障碍名称「综合搜索」。按钮改为「新增」，弹窗仍称「新增装箱记录」。筛选框、批量查档结果与打印清单显示「箱号」。需要区分原计划箱号的主表及表单、已有 CSV 表头均保留「实际箱号」。未改变查询逻辑、权限、数据和导出内容。

查询和重置按筛选栏的实际可用宽度切换。默认配色下图标和图文按钮两侧各留 11px，图标和文字间留 6px。图标模式保留悬停提示和无障碍名称。装箱明细在有新增权限时需 1028px 可用宽度才能显示按钮文字，少一个新增按钮时需 950px。箱号视图只有一个筛选条件，空间足够时显示文字。

本地使用合成数据自审。默认侧栏展开，1280px 和 1366px 窗口都能让五个条件和四个按钮同排，前者用图标，后者显示文字。验证了清空再输入、最长状态、八位编号、箱号、两侧留白、点击查询、键盘重置、视图切换及只读场景。

前端执行 `pnpm exec vue-tsc -b`、变更文件 ESLint 和 Stylelint、装箱及统计明细和公共样式相关 Vitest 214 项，均通过。Chromium 回归首轮通过 20 项。额外检查的统计明细按钮在 1366px 下出现一次换行，同一用例单独复跑两次均通过，原因未确定。未调整统计明细样式。`scripts/ui-filter-matrix.mjs` 核对装箱与统计明细两套配色、明暗模式共 32 组，无控件重叠或横向溢出。未部署或在院内终端验收。现场可检查浏览器缩放及统计明细换行，出现遮挡可单独回退本次界面提交。
