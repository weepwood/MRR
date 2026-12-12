# 整档 ZIP/PDF 导出元数据预算

本地 P1 变更提案（导出链路，容量问题 P2），基线 `integration/local-development` @ `70ee984d`。延续 [#504 首轮输出预算](export-browser-budget.md)，不变更授权、审计、选页、通用浏览、表结构或部署配置。不是上线批准。

## 行为与限制

- 整档 ZIP/PDF、外部 ZIP 与无关联预检回退共用无缓存的导出查询。仅投影身份、页序和受控存储定位所需的 13 列。重复读快照内复用原主档解析、补零歧义、漏关联和住院一致性检查；高位病案号仍需上架号。外部授权继续按原始组合精确过滤。关联预检仍只返回一行聚合，不能代替执行时重查。
- `archive.export.max-whole-archive-items` 是独立的整档候选行预算，未设或 0 保持原张数行为，负数配置拒绝。医院未确认统一阈值，不把异步选页的 10,000 当成整档限额。配置为正数 N 后，关联及兼容明细查询各用 SQL LIMIT N+1（long 防溢出），先判预算再处理结果，包括外部精确过滤前的候选行。等于 N 仍须通过身份和字节配额。超出时整单拒绝，不返回前 N 张；同步准备、预检返回 HTTP 413，已建任务在执行阶段超限则标为失败并提示分批，不写输出。
- 明细 SQL 超时设置 3 秒、JDBC 抓取提示 256 行。LIMIT 控制返回行数，不保证总扫描或排序量；超时不是整条任务耗时上限。默认 0 仍会在内存中持有整档元数据，不能视为已实现恒定内存导出。现场需结合最大病案、并发与堆占用单独标定。将配置恢复为 0 并重启可关闭张数限制；整体回退可反向还原本次独立提交，无数据库回滚。

## 本地证据

- RED：Java 21 离线执行 `ArchiveExportSummaryServiceTest#fullExportsMustNotMaterializeGeneralPurposeScans`，旧版 1/1 预期失败，确认整档仍调用通用明细查询。
- GREEN：复用 `scripts/local_backend_verify.py` 的环境清理、独立临时 PG16、目录身份校验和报告检查，仅在本次进程注册以下定向范围，Maven Wrapper 离线 `clean verify` 退出 0。Java 单测 137/137；PG16 合成集成 45/45（查询边界 19、汇总 11、任务恢复 15），无跳过；集群已停、临时数据目录已删除。
- 覆盖等额预检通过与执行时增长、预检拒绝、兼容与外部候选超限、低位漏页和高位跨归属拒读、停用行、稳定页序、默认全量、负值及整数溢出边界、任务安全失败提示。未运行全量、真实存储、Windows、医院现场或生产规模测试。

单测范围：`ArchiveExportSummaryServiceTest,ArchiveExportServiceImplTest,ArchiveExportJobFailureTest,ArchiveExportJobPreflightTest,ScanServiceArchiveLookupTest,ScanServiceCacheTest,ArchiveExportOutputBudgetTest,ArchiveExportSelectionValidationTest,ArchiveExportControllerTest,ArchiveExportPlanLimitTest,ExternalArchiveControllerDownloadAuditTest,ArchiveExportJobServiceValidationTest,ArchiveExportJobOwnershipTest,ArchiveExportRecoveryTest`。

集成范围：`ArchiveLookupBoundaryPostgresqlIT,ArchiveExportSummaryPostgresqlIT,ArchiveExportRecoveryPostgresqlIT`。

## 交叉复核：旧版按数量规划（基线 52af43c4）

- 旧 `GET /api/v1/archive-exports/plan/pdf` 只有数量，没有选中 ID。其总数、来源顺序和字节估计依赖整档明细。开启正数预算时，即使只选一张，整档候选超限也会返回 413。仅有数量和字节的关联汇总不能证明逐张住院身份、还原来源或替代完整规划。保留 `WHOLE_ARCHIVE_ITEM_LIMIT`，仅对这一接口明确提示改用按影像 ID 选页，不关闭预算、不回退到无界明细。
- 现有前端选页使用 `POST /api/v1/archive-exports/plan/pdf/selection`，提交实际 ID，仍按选择范围验证。默认预算 0、整档导出、外部授权及其余错误响应不变。撤销本次控制器提示变更即可恢复旧文案，无数据库变更。
- RED：旧控制器下，关联和兼容路径 2 个用例都因缺少按数量规划及 ID 选页说明而失败。GREEN：控制器、业务层与全局异常处理器直接调用，确认 413、原因码、提示及 ID 规划结果；并在 PG16 真实查询上核对关联和兼容两种投影的 13 列与页序。未跑 HTTP 端到端。
- Java 21 离线 Maven `clean verify`，仍用上文 14 个单测类、3 个隔离集成类：单测 139/139，PG16 47/47（查询 19、汇总 11、[恢复 17](archive-export-runtime-recovery-20261213.md)），无跳过，退出 0。独立合成集群已停，数据目录已清除。不构成现场验收。
