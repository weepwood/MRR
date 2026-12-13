# 病案数据生命周期复核

本地 P1 Issue，基线 19b71ab9，integration/local-development。概览两次选最新批次可能串批，旧页码差额不足以判断清理对象。要求独立验证批次切换、空页码与同页多行、旧字段兼容和授权核对入口。遵守 ADR-0011，禁止推断归属、自动清理及切换生产写入。仅合成数据，按提交回退。

独立本地 P1 Issue。合成预热发现外部调阅测试页面把不完整响应当作集成配置，读取 clients.find 时报错。仅校验测试台响应并进入原有失败状态，保持票据、权限和后端接口不变。

## 范围与实际发现

2026-12-12，本机 Java 21、隔离 PostgreSQL 16。按 Git 文件名统计 89 份迁移、23 份 Mapper 接口、60 份 Controller，controller 目录中五类 HTTP 方法映射注解命中 312 行。这是范围清点，不能替代每个接口逐项验收。专项沿 DataRelationController → DataRelationServiceImpl → DataRelationRepository 检查概览、主档查询、扫描分页和病案详情，同时回归导入校验及修复事务。

- 概览历史上分别选两次最新任务。插入新批次时，旧批次应有的 7 条异常被显示成空。现在先取批次，再按同一 ID 查规则。无批次跳过第二次查询。两个请求不保证同一事务快照，概览和质量汇总批次不同则隐藏旧表，提示刷新。未取得有效批次 ID 时不把无范围样本当成该批结果。
- `scanSummary` 保留 `duplicatePageCount` 的 MT10 差额。只计有效关联行。空页值单列为 `missingPageValueCount`，非空相同页值从第二行起计入 `repeatedPageValueExcess`。例如 NULL、NULL、3、3、3、0 得出空值 2、多出 2、兼容差额 4。0 仍是非空值。不能由页码推断文件重复或缺页。详情无 BAH 和 SJH 时不再查最近 100 万 ID 窗口，合成测试确认该查询从一次减为零。有键时保持原窗口与精确计数，窗口之外仍需普查。未量化现场延迟或吞吐改善。
- 病案工作台 → 查找病案 → 页码复核 → 逐张核对。没有分项数据时显示未知。复用已有影像检查器、权限与焦点处理、Element Plus 标签和按钮，不增加依赖。数据关系工作台 → 关联检查结果、检查与异常 → 样本、当前复验及工单。不同批次重新刷新，不混合历史和当前观察。

## 生命周期管理与清理条件

| 环节 | 入口及数据 | 处理与停止条件 |
|---|---|---|
| 导入 | 数据交换、统计、扫描、装箱 | 先预演，保留原始编号及前导零。文件内冲突、身份不唯一、覆盖旧值或写入数量异常即停止。不得用最大值挑选来源。 |
| 历史盘点 | [元数据](../../mrr-db/diagnostics/relation-inventory.sql)、[扫描普查](../../mrr-db/diagnostics/scan-link-census.sql)、[主档覆盖](../../mrr-db/diagnostics/archive-link-coverage.sql) | 在授权只读副本固定截止 ID，以主键分页，记录快照、范围、末游标、已读行数及分类。失败从已核对游标重试。历史快照不能和当前样本相加。 |
| 主档归属 | mr_archive.id ← mr_scan、mr_statistics、mr_archive_box_record、mr_patient 的 archive_id | 一次住院为主档身份。患者目标 0..1，扫描 0..N，统计与装箱不擅自去重。按外键、双方原始编号、来源证据分别判定。缺失、歧义、孤立和冲突分开复核。 |
| 清理与纠偏 | [历史治理](archive-historical-governance.md)、[关联生命周期](archive-link-lifecycle.md) | 历史观察确认后仍须当前复验。仅满足原规则的来源进入工单，按申请、审批、执行、复验、事件核对推进。未执行可取消，已执行只能按原条件补偿。不得直接更新 archive_id 或删除重建主档。 |
| 文件管理 | 文件完整性、迁移记录、OCR 历史 | 对照清单和实际读取、校验结果。对象冲突、未确认领取或校验失败时停止。OCR 建议不能直接覆盖正式类型。 |
| 留存与退出 | 审计、导出、日志、历史样本 | 临时产物按现有过期任务回收。病案、原件和追溯材料按院方留存授权及恢复验证处理。本批不新增删除或归档期限。 |

## 隔离库结构快照

[只读 SQL](../../mrr-db/diagnostics/relation-inventory.sql) 仅查系统目录和统计。以下为合成库一次运行结果。分区子表独立列出，不相加估算行数。76 个表对象含 4 个分区子表，42 条外键，318 个索引对象，未就绪或无效索引 0。访问日志分区父表未声明主键，与原 access_log 分开核对，不能凭元数据直接补键。估算、死元组和统计时间仅用于运维参考。

mr_scan、mr_statistics、mr_archive_box_record 各有一条指向 mr_archive 的外键为 NOT VALID，迁移 V20260715232228 设定 ON DELETE SET NULL。未验证历史行不代表发现孤立数据，新写入仍受约束。删除主档可能解除关联。现场应先分批核对非空孤立、空外键、跨源冲突，再单独评估验证锁、复制延迟与恢复演练。本次没有执行 ALTER、回填、清除或生产切换。

| 表 | 分区子表 | 主键 | 外键 | 待验外键 | 索引 |
|---|---|---|---:|---:|---:|
| `access_log` | 否 | 有 | 0 | 0 | 14 |
| `access_log_default` | 是 | 无 | 0 | 0 | 14 |
| `access_log_partition_state` | 否 | 有 | 0 | 0 | 1 |
| `access_log_partitioned` | 否 | 无 | 0 | 0 | 14 |
| `access_log_y2026m12` | 是 | 无 | 0 | 0 | 14 |
| `access_log_y2027m01` | 是 | 无 | 0 | 0 | 14 |
| `access_log_y2027m02` | 是 | 无 | 0 | 0 | 14 |
| `archive_export_job` | 否 | 有 | 0 | 0 | 8 |
| `flyway_schema_history` | 否 | 有 | 0 | 0 | 2 |
| `frontend_response_metric` | 否 | 有 | 0 | 0 | 3 |
| `image_migration_log` | 否 | 有 | 1 | 0 | 6 |
| `medical_audit_event` | 否 | 有 | 0 | 0 | 3 |
| `medical_audit_gap` | 否 | 有 | 0 | 0 | 2 |
| `migration_archive_record` | 否 | 有 | 1 | 0 | 8 |
| `migration_execution_fence` | 否 | 有 | 0 | 0 | 1 |
| `migration_job` | 否 | 有 | 0 | 0 | 4 |
| `mr_archive` | 否 | 有 | 1 | 0 | 8 |
| `mr_archive_box_record` | 否 | 有 | 1 | 1 | 10 |
| `mr_archive_ip_binding` | 否 | 有 | 0 | 0 | 3 |
| `mr_archive_search_history` | 否 | 有 | 0 | 0 | 3 |
| `mr_auth_role` | 否 | 有 | 0 | 0 | 1 |
| `mr_auth_user` | 否 | 有 | 1 | 0 | 5 |
| `mr_classification_rule_entry` | 否 | 有 | 1 | 0 | 3 |
| `mr_classification_rule_set` | 否 | 有 | 0 | 0 | 3 |
| `mr_external_archive_access_log` | 否 | 有 | 0 | 0 | 3 |
| `mr_external_archive_nonce` | 否 | 有 | 0 | 0 | 1 |
| `mr_external_archive_session` | 否 | 有 | 0 | 0 | 3 |
| `mr_external_archive_ticket` | 否 | 有 | 0 | 0 | 3 |
| `mr_image_classification_suggestion` | 否 | 有 | 2 | 0 | 4 |
| `mr_image_type_audit` | 否 | 有 | 3 | 0 | 6 |
| `mr_ocr_batch` | 否 | 有 | 0 | 0 | 3 |
| `mr_ocr_lexicon_entry` | 否 | 有 | 1 | 0 | 3 |
| `mr_ocr_lexicon_set` | 否 | 有 | 0 | 0 | 3 |
| `mr_patient` | 否 | 有 | 1 | 0 | 6 |
| `mr_scan` | 否 | 有 | 1 | 1 | 16 |
| `mr_scan_ocr` | 否 | 有 | 1 | 0 | 3 |
| `mr_scan_ocr_history` | 否 | 有 | 0 | 0 | 2 |
| `mr_security_change_audit` | 否 | 有 | 0 | 0 | 2 |
| `mr_smart_classification_job` | 否 | 有 | 1 | 0 | 6 |
| `mr_smart_classification_job_item` | 否 | 有 | 2 | 0 | 2 |
| `mr_statistics` | 否 | 有 | 1 | 1 | 14 |
| `mr_system_settings` | 否 | 有 | 0 | 0 | 2 |
| `mrr_archive_manifest` | 否 | 有 | 0 | 0 | 4 |
| `mrr_archive_manifest_anomaly` | 否 | 有 | 1 | 0 | 1 |
| `mrr_archive_manifest_member` | 否 | 有 | 1 | 0 | 2 |
| `mrr_archive_manifest_recovery` | 否 | 有 | 1 | 0 | 1 |
| `mrr_backend_restart_audit` | 否 | 有 | 1 | 0 | 1 |
| `mrr_census_execution_budget` | 否 | 有 | 0 | 0 | 1 |
| `mrr_census_review_event` | 否 | 有 | 2 | 0 | 4 |
| `mrr_data_quality_check_result` | 否 | 有 | 1 | 0 | 3 |
| `mrr_data_quality_issue` | 否 | 有 | 1 | 0 | 3 |
| `mrr_data_quality_repair_event` | 否 | 有 | 1 | 0 | 2 |
| `mrr_data_quality_repair_order` | 否 | 有 | 4 | 0 | 6 |
| `mrr_data_quality_run` | 否 | 有 | 0 | 0 | 4 |
| `mrr_operations_sample` | 否 | 有 | 0 | 0 | 1 |
| `mrr_oss_credential` | 否 | 有 | 1 | 0 | 1 |
| `mrr_oss_credential_audit` | 否 | 有 | 1 | 0 | 1 |
| `mrr_patient_execution_attempt` | 否 | 有 | 0 | 0 | 2 |
| `mrr_patient_review_material` | 否 | 有 | 0 | 0 | 2 |
| `mrr_patient_review_revocation` | 否 | 有 | 1 | 0 | 1 |
| `mrr_quality_case_review` | 否 | 有 | 0 | 0 | 2 |
| `mrr_quality_case_review_event` | 否 | 有 | 1 | 0 | 1 |
| `mrr_scan_census_category` | 否 | 有 | 1 | 0 | 1 |
| `mrr_scan_census_issue` | 否 | 有 | 1 | 0 | 4 |
| `mrr_scan_census_job` | 否 | 有 | 0 | 0 | 3 |
| `mrr_scan_census_shelf` | 否 | 有 | 1 | 0 | 1 |
| `mrr_shelf_census_job` | 否 | 有 | 0 | 0 | 3 |
| `mrr_shelf_census_observation` | 否 | 有 | 1 | 0 | 1 |
| `mrr_shelf_evidence` | 否 | 有 | 0 | 0 | 2 |
| `mrr_shelf_registration_event` | 否 | 有 | 2 | 0 | 2 |
| `mrr_storage_circuit_event` | 否 | 有 | 0 | 0 | 2 |
| `permission_matrix_snapshot` | 否 | 有 | 0 | 0 | 2 |
| `runtime_error_projection_receipt` | 否 | 有 | 0 | 0 | 1 |
| `system_availability_period` | 否 | 有 | 0 | 0 | 3 |
| `system_error_event` | 否 | 有 | 0 | 0 | 8 |
| `token_revocation` | 否 | 有 | 0 | 0 | 2 |

## 验收与回退

- AI 自审规格、生产代码及测试。基线上的 PostgreSQL 交错批次、页码分项 2 项失败，页面分项和跨批次用例也先失败。两种查询的合成批次共用数据来源，修正三个旧浏览器夹具缺失批次 ID 的情况，保留失败刷新与拒绝访问断言。曾与已有测试范围重名，现将两者分开并测试各自的集成类集合。测试工具最初的编译或选错范围结果均不计入最终验收。
- `python3 scripts/local_backend_verify.py --scope relation-review` 最终 20 单测、53 项 PostgreSQL 16 集成通过，无跳过，隔离集群已停止。验证目录清点与 pg_tables 一致、外键指向、无键不查候选、空值与同页多行、导入和工单事务。原 relation-lifecycle 在实现前另跑 34 单测和 38 集成，不能替代此次专项。
- 前端 `pnpm exec vitest run src/views/data-relations/__tests__ src/utils/__tests__/external-archive-test-guide.test.ts` 68 项通过。Mock Chromium 运行 archive-reconciliation、archive-scan-navigation、v11-repair-workbench、integration-status，18 业务用例及预热 1 项通过，含 403 清理、窄屏、历史工单追溯和错误后重试。调阅测试台单独提交 d73b3ee4，未改票据实现。预热仍有 Element Plus 分页 small 弃用提醒。
- `pnpm lint:tsc`、变更文件 ESLint、Stylelint、`python3 -B scripts/check_architecture_boundaries.py`、`python3 -B -m unittest scripts.tests.test_architecture_boundaries scripts.tests.test_local_backend_verify`（16 项）及 diff 空白检查通过。
- 在干净开发分支按逆序执行 `git revert --no-edit <数据关系提交>` 和 `git revert --no-edit d73b3ee4`。无数据库回退，旧问题会重新出现。未执行全量 CI、逐接口安全验收、医院存量核对、真实存储、Windows、Chrome 86 或现场负载测试。公开集成、生产操作仍需单独授权。
