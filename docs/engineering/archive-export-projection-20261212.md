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
