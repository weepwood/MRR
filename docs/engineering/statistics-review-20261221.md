# 统计查询与页面请求审查

2026-12-21，P2，基线 `ae4a3617`，本地分支 `integration/local-development`。本次为 AI 自审，面向具备 `statistics:read` 的用户。静态扫描前后端源码后，深入检查首页类型图、统计概览、病案列表与统计明细的接口调用、查询、状态更新和失败恢复。未逐文件核验全库。

## 已修复

| 场景 | 旧行为与影响 | 变更及验收 |
|---|---|---|
| 概览与仪表盘 | 总量与去重病案号分别读取，同一次请求的总量可能来自不同快照 | `cbdf137e` 在同一 SQL 计算记录数、页数及规范化去重数。摘要查询从 3 条降至 2 条，仪表盘从 4 条降至 3 条。类型、近期趋势等仍是独立查询。 |
| 趋势图 | 同一天的斜杠与短横线日期各占一行，影响日均和峰值 | 复用条件统计 SQL，两行合成数据从各 3、7 页归并为同一天 2 条 10 页。只统一分隔符，未清洗历史日期。 |
| 首页类型图 | PostgreSQL 实际返回 recordcount、totalpages，首页过滤掉没有 recordCount 的记录 | 保留两个小写键并补齐 recordCount、totalPages。空库与 20,001 条合成记录分别验证。短号和补零号合并后共 20,000 个病案号、510,099 页。 |
| 病案列表的类型选择器 | 仅使用 byType 却计算全库总量和去重数 | `928acd2f` 调用已有 type-summary。该部分由 3 条 SQL 降至 1 条，不含分页与计数。类型重试不会重载列表。 |
| 连续筛选与离页 | 旧请求仍占用浏览器连接 | 概览两项请求共享取消信号，列表与类型或摘要分别取消。保持会话和权限检查，忽略未响应取消的迟到结果。浏览器取消不保证已提交的 SQL 停止。 |

查询数量按 Controller、Service、Mapper 调用路径计算。未测医院数据下的延迟、并发容量或磁盘临时文件，不能据此推算响应时间降幅。未更改表结构、授权、审计、导出流程或真实数据。

## 验证与回退

- 旧实现先复现合并计数缺失、字段大小写与同日拆分，前端 6 个新增或增强断言失败。修复后用 `scripts.local_backend_verify` 的临时 stats 范围运行 Maven clean verify，Java 21 和隔离 PostgreSQL 16，30 项单测、9 项集成测试均通过，无跳过。单测选择 StatisticsControllerTest、StatisticsServiceImplTest、ControllerAccessPolicyTest，集成选择 StatisticsDashboardPostgresqlIT、NumericCodeLookupPostgresqlIT。
- 前端 `pnpm lint:tsc`、变更文件 ESLint 与提交钩子 Stylelint 通过。Vitest 覆盖 statistics、statistics-detail、home、API 基础测试与 statistics-system-contract，54 文件 424 项通过。覆盖撤权、会话变化、卸载、反序返回及重试。
- `MRR_E2E_PORT=19459 pnpm exec playwright test e2e/statistics-*.spec.ts --workers=2` 通过 5 个业务用例和 1 个预热。原等待旧响应的断言在取消后超时，改为验证被替换请求的 ERR_ABORTED，保留最新列表和导出筛选断言。Mock 启动有 public-config.ts 加载警告，未验证该模块。未做全量 CI、Chrome 86、Windows 或现场验收。
- 回退时从干净工作树执行 `git revert 928acd2f` 和 `git revert cbdf137e`，按上述范围复测。两端兼容旧路由，无数据回迁。

## 进一步审查

1. `StatisticsMapper.getBAHStatistics` 仍返回全部分组。合成测试已有 20,000 组，仪表盘已走限量接口。全量路由在当前前端仅见 API 封装和契约测试，须先盘点其他调用方，再决定分页兼容方案，避免静默截断。
2. `MigrationBatchExecutor` 在上传前逐项读取任务，承担停止与取消检查。若现场观测到数据库耗时高，先评估仅读取必要状态字段，保留逐项检查和执行租约，验证取消及恢复后再改。
3. `useArchiveImages` 的影像查询使用版本号过滤迟到结果。进一步节省带宽前，需隔离验证内外部调阅、切换病案及审计完整性，本轮未改动该高风险路径。
