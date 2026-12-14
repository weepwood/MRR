# 架构、复用与交互审查 · 2026-12-14

本地分支 `integration/local-development`，基线 `9bea49a3`，代码及测试截至 `e4a9c590`。AI 自审。最高风险 P1，关联 [#171](https://github.com/weepwood/MRR/issues/171)。未修改授权、医疗数据、数据库、后端实现或发布配置。

## 扫描范围与取舍

基线跟踪 471 个后端主源码 Java 文件和 503 个前端 TS、TSX、Vue 文件（排除声明、测试目录和测试后缀）。以直接依赖扫描及重复片段筛查定位候选，再沿调用方、组件、测试核对。重复筛查比较去掉空行、导入和整行注释后的连续 12 行，长度超过 280 字符才检查。不能覆盖所有语义重复、运行时引用或页面组合。

62 个 Controller 源文件未触发直连 Mapper、Repository、JDBC 的既有规则。扫描和装箱导入的错误回执相似，但各自处理唯一性、暂存与事务后缓存失效。未合并写入流程。保留按二进制单位显示的迁移阶段指标、不同时间精度的专用页面，以及依赖游标的分页。

## 已修复

| 范围 | 旧行为与复现 | 修复和复验 |
|---|---|---|
| P1 客户端 PDF | 演示导出 API 动态导入阅片页面，原检查未发现 | `10b1fd33` 将取图和 PDF 工具及测试原样迁到 src/utils。保留延迟加载、资源预算和取消行为。扩展[直接依赖检查](../../scripts/check_architecture_boundaries.py)，拒绝生产 API、组件、Store 和工具直接依赖页面。新规则在迁移前检出该路径，迁移后通过。 |
| P2 日志、影像审计、运行错误 | 暂缓第 2 页响应时，下一页仍可点击 | `29dc5bfd` 复用[分页组件](../../frontend-fantastic-admin/src/components/MrrDataTablePanel/TablePagination.vue)和现有 useCrudList，加载时禁用页码与跳页，响应后恢复。检查了每页条数切换、跳页、窄屏和失败重试。 |
| P2 监控、运维与存储 | 数据库容量为 0 显示缺失，42 秒显示为零小时零分钟，多个页面回显非法日期 | `54f0eb74` 统一[容量、时长和日期](../../frontend-fantastic-admin/src/utils/display-format.ts)。数值零与未知分开，运行时长以秒为输入，JVM 毫秒先换算。容量沿用 1024 进位及项目既有单位标签。 |
| P2 登录展示 | 公开页面和内部设置各自维护同样的 16 项品牌字段及默认值 | `cb4d9643` 共享[品牌文案](../../frontend-fantastic-admin/src/utils/login-branding.ts)。公开字段筛选、联系人可见性、内部设置和解析逻辑仍分开，验证本地修改不会改变公开默认值。 |
| P3 冷启动测试 | 关闭预热后有一次仍停留在启动界面就开始检查数据库值 | `e4a9c590` 等待概览响应成功后再断言原有 0 B 与 42 秒，保留四秒内容断言。 |

## 验证与回退

- 前端 `pnpm exec vitest run --no-cache --maxWorkers=4` 全部 233 文件、1653 项通过。类型检查 `pnpm lint:tsc`、变更文件 ESLint、提交钩子与差异空白检查通过。
- Chromium Mock 端口 61484 执行 monitoring-current-panel、monitoring-status-summary、monitoring-layout、operations-dashboard、public-status-controls、storage-browser-explorer、pagination-spacing、query-page-consistency、oss-automatic-migration、users-query-feedback、log-detail-stable-geometry，共 82 项含预热通过。另在 61486 关闭预热重跑含登录、PDF、运维、分页及监控的 9 项，均通过。两组存在重叠。
- `python3 -B -m unittest discover -s scripts/tests -p 'test_*.py'` 运行 342 项，334 项通过、8 项跳过。`python3 -B scripts/check_architecture_boundaries.py` 和 `python3 -B scripts/test_inventory.py --fail-on-focused` 通过。
- 浏览器批次出现 5 条 ResizeObserver 通知未及时交付的错误。宽度和控件定位断言通过，当时尚未定位触发源，后续处理见下节。不屏蔽日志。未跑全量后端、完整 E2E、真实医院环境及 Chrome 86。
- 可在开发分支按提交逆序使用 git revert，监控测试与显示修改配套撤销。PDF 工具迁移与依赖检查同一提交回退。无需迁移数据。

## 12 月 14 日续查与修复（P1）

在 integration/local-development 从 167e30dc 开始，使用合成数据完成本地 AI 自审，未推送、合并或发布。

### 尺寸通知（02c27c24）

- 运维页在 768px 切换断点时筛选栏高度从 103 变为 182px。筛选栏和运维面板通过 useLayoutWidth 在下一动画帧应用最新宽度，卸载时取消待执行回调。
- 日志分页从 20 条切换为 100 条时，关闭中的选项面板宽度从 89 变为 97px。为分页弹层预留 10em 最小宽度。
- 日志和运行错误页首次渲染时，列宽变化导致单元格重新换行。等待列注册和 colgroup 渲染后，对仍挂载的原表格调用 doLayout。保留原轮询和查询逻辑。
- 旧实现的运维缩放、分页切换及两个轮询场景均触发新增错误断言。测试监听 window error，不阻止事件。原 82 项批次加四页连续缩放后，Playwright Chromium Mock 86 项通过，关闭预热另跑重叠的 7 项通过，两批日志均无 ResizeObserver loop。覆盖 320 至 1440px。
- pnpm exec vitest run --no-cache --maxWorkers=4 通过 234 文件、1655 项，包括帧合并、卸载清理和表格引用替换。pnpm lint:tsc、相关 E2E 类型检查和变更文件 ESLint 通过。

### 后端复用与安全边界

- 61e14316（#87）共用扫描、装箱和统计导入回执。保留各自校验、文件重复计数、数据库去重与缓存处理。拒绝时写入计数为零，错误列表不可变。覆盖非法表头、安全文件名、试运行、重复导入及失败无写入。
- 9b521a79（#230、#171）两条迁移路径和 ZIP 导出复用 PathDO.fromScan 的 11 字段映射。合并相同的迁移输入校验和后缀处理，保留仅 Nginx 与可回退来源的不同策略。扫描与上架盘点的身份和锁规则不同，未合并。七个生产文件净减少 208 行，未改 SQL、表结构、事务、权限或审计。
- Java 21 和隔离 PostgreSQL 16 下运行 python3 -B scripts/local_backend_verify.py --scope 各专项。scan-csv 重构前后各通过 18 单测和 46 集成测试。migration-history 通过 115 和 36 项，export-ownership 通过 49 和 66 项。另用 Maven 运行 MigrationSourceResolverTest、NginxOnlyMigrationSourceResolverTest、ArchiveExportServiceImplTest，重构前后各 30 项通过。各组可能重叠。
- 复跑上节治理命令，334 项通过、8 项跳过，架构边界与聚焦测试检查通过。未做全量后端、全量 E2E、Chrome 86、Windows、医院环境或真实存储验收。
- 可按问题单独 git revert 对应代码提交，整体撤销按 02c27c24、9b521a79、61e14316 顺序执行，无数据迁移。未执行实际回退。
