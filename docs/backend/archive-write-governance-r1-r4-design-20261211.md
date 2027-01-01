# 路线03：R1/R4 统一写入治理盘点与设计

2026-12-11，源码基线 f99fb18a，integration/local-development。风险 P1（错病案关联、错误披露、不可恢复删除可达 P0 影响）。本文件为高风险设计提案，不是上线授权。只读仓库调查；不访问数据库、业务数据、生产配置、医院服务器；不执行迁移、脚本或写入测试，不开放新写入、不改业务代码。沿用 [ADR-0011](../adr/0011-archive-identity-core.md)、[R1 准备契约](archive-write-entry-convergence.md)、[R4 生命周期](archive-link-lifecycle.md)、[75列所有权](archive-field-ownership.md)、[患者专项](patient-encounter-governance.md)、[R3隔离门禁](archive-read-r3-d2-integration-design.md)。R1.1–1.3准备与患者专用执行已有证据，不重复实现；R1.3-B3/R1.4–1.5、R4通用执行保持冻结。

## 1. 入口盘点与口径

静态检索后逐组核对 Controller 方法、Mapper SQL/XML、Service、调度注解、Flyway 及运维手册。计数单位明确区分 handler、底层 SQL 位置、调度注解、触发器与维护脚本，不相加为独立业务入口；参数分支、重试、内部调用不会重复记为HTTP入口。核心范围为五表、身份登记、关系治理、分类和存储副作用，不把所有认证/设置/日志写入冒充身份写入。HTTP POST 查询、导出、预演、规则测试排除核心计数。

### 1.1 核心与相邻 HTTP 写入入口（49个 handler，按方法名可复查）

路径前缀见各 Controller 的 RequestMapping；下列每行给出全部纳入的 handler，方法重载/动态动作按 Java handler 一次计数。直接来源类13，治理/存储/衍生类36。

| Controller | 数 | 方法 | 写入对象/风险 |
|---|---:|---|---|
| ScanController | 3 | create、update、deleteById | 扫描原值、有效标志；关联触发器；软删除非物理删除 |
| ArchiveBoxRecordController | 3 | create、update、delete | 箱事实、编号、关联触发器；物理删除 |
| PatientEditController | 1 | updatePatient | 未关联患者原值；已有患者关联禁止普通修改 |
| DataExchangeController | 4 | importPatients、importStatistics、importArchiveBoxes、importScan | 四类 staging/预演/提交；统计覆盖主档、扫描/箱建档 |
| PatientController | 1 | importPatients | 同患者导入服务的旧入口，非新写入器 |
| ImageController | 1 | updateImageType | 影像类型、版本、分类审计 |
| DataQualityRepairOrderController | 6 | propose、approve、apply、verify、cancel、compensate | 工单及关联/补偿，患者分支独立冻结 |
| CensusCommandController | 6 | createScan、createShelf、advanceScan、advanceShelf、transitionScan、transitionShelf | 普查任务/游标/状态，诊断事实非身份授权 |
| CensusRepairController | 1 | propose | 从普查证据提工单，非直接关联 |
| CensusReviewController | 1 | decide | 追加复核事件 |
| QualityCaseReviewController | 1 | decide | 质量案件人工结论 |
| DataQualityController | 3 | submit、cancel、run | 质量任务与问题状态，不应隐式修复 |
| ClassificationController | 5 | review、create、save、publish、restore | 分类决策、规则版本与影像类型 |
| OcrController | 2 | create、cancel | OCR任务/事实/取消 |
| OcrBatchController | 3 | create、action、rollback | 批次；action含pause/resume/cancel三值；回滚可改类型 |
| OssController | 8 | upload、uploadByBah、deleteOssFile、createMigrationJob、cancelMigrationJob、pauseMigrationJob、resumeMigrationJob、retryFailedScans | 存储定位/迁移状态/对象副作用，不能重定身份 |
| 合计 | 49 | 16个Controller | 按handler，不是实际部署可用URL数 |

另列直接相关下游8个handler，不纳入49：ArchiveManifestController start/resume/cancel（3）；ArchiveExportJobController create/cancel（2）；ExternalArchiveController createTicket/exchangeTicket/logout（3）。影响快照、文件交付、外部凭证，必须纳入变更后失效和审计测试。ArchiveSearchHistoryController create/updateFavorite、UserController 13个账号/角色/会话写handler、SystemSettingController 3个配置写handler、OssCredentialController update、OperationsDiagnosticsController维护与诊断、BackendRestartController restart、AccessLogPartitionController 5个维护动作、LogController retention cleanup、SystemErrorController updateStatus、ResponseMetricController saveFrontendMetrics、DocumentationController createSession、WindowsGatewayObservationController observe 等属于横向治理，不计入49或8。GET读取也可能触发访问日志、票据状态或派生缓存，不能以HTTP动词作为唯一检测手段；导出本身有独立披露账本。不是全系统所有HTTP操作数量。

### 1.2 底层实际写入链路（五表SQL文本命中）

静态正则匹配主源码中 INSERT INTO/UPDATE/DELETE FROM/COPY/TRUNCATE 紧接五表名：9个Java文件28处、1个Mapper XML 1处，合计29处字面位置；动态拼接、调用数据库函数及SQL存储过程需另查，非运行时SQL语句计数。

| 文件 | 字面命中 | 职责 |
|---|---:|---|
| mapper/ArchiveBoxRecordMapper.java | 3 | 箱insert/update/delete |
| mapper/ClassificationMapper.java | 1 | 类型CAS |
| mapper/ScanMapper.java | 11 | 扫描create/soft-delete、旧类型setter及迁移领取/完成/失败/重试/恢复 |
| mapper/SearchMapper.java | 1 | 患者普通编辑 |
| service/ArchiveBoxDataExchangeService.java | 4 | 旧建档+箱更新/插入 |
| service/DataQualityRepairOrderService.java | 2 | 患者专用apply/compensate |
| service/PatientImportService.java | 1 | 插入去重 |
| service/ScanDataExchangeService.java | 3 | 旧建档+扫描更新/插入 |
| service/StatisticsDataExchangeService.java | 2 | 统计更新/插入 |
| resources Mapper ScanMapper.xml | 1 | 普通扫描动态更新 |

另有 DataQualityRepairOrderService 按固定scope拼接更新SQL，非上表字面计数；ArchiveRecordMapper/ArchiveRecordServiceImpl 保留 resolve_archive_id(...,createWhenSjhPresent) 创建能力，读取调用传false；ScanMapper旧读取解析路径同样须查实参。ShelfRegistrationService内部追加登记事件、材料绑定、修订比较（未在主源码找到Controller调用），患者材料与撤销走既有受限内部机制，不据此认为现场可用。所有5表字段清单见R3-A，写入治理层不得新增第六套独立数据源。

### 1.3 定时、后台、恢复入口

全站源码检出30处 @Scheduled，逐组列出（不是30个身份写入任务）：
- 审计/日志8：DurableAuditLogService.flush、MedicalAuditAdmission.flush/monitorUnpaired、MedicalAuditGapMonitor.scheduledSweep、LogRetentionCleaner两处、AsyncLogServiceImpl.flushPendingLogs、SystemErrorEventService.flushPending。
- 影像派生7：OcrInput.cleanup、OcrLoadGuard.sample、OcrScheduler.dispatch、OcrBatchService.dispatch、AutomaticClassificationService.dispatch、ArchiveManifestService.pruneHistory/tick。
- 导出/存储4：ArchiveExportJobService.continueStartupRecovery/cleanupExpiredFiles、TempZipCleaner.cleanUpTempZips、StorageCircuitHistoryService.collect。
- 治理2：DataQualityServiceImpl.scheduledRun/processPending。
- 运维与安全9：TokenBlacklist.cleanExpired、AccessLogPartitionService.scheduledMaintenance/scheduledCopy、DeploymentReadinessService.refreshScheduled、ExternalArchiveRetentionService.cleanExpiredCredentials、IntegrityDiagnosticsService.refreshScheduled、OperationsHistoryService.sample、SystemAvailabilityService.heartbeat/cleanupHistory。

另行核对无@Scheduled后台入口：MigrationServiceImpl uploadSingleScan/uploadLoadedScan/uploadByBah、createMigrationJob、pause/resume/cancel/retry及recoverInterruptedMigrationState，领取/上传/发布/失败/源变化/重启恢复分支，独立线程及启动恢复不按HTTP计数；OCR工作者、自动分类和回滚，导出/manifest后台消费、启动恢复与清理，SeedBootstrapStartup启动种子及运维状态事件。任务创建时权限不替代实际运行时授权；当前单实例约束是关键，现场进程/cron/Windows任务不可由源码证明。

### 1.4 数据库隐式、历史及外部写入口

- 三个身份触发器：trg_mr_statistics_sync_archive（sync_archive_from_statistics）、trg_mr_scan_resolve_archive（resolve_scan_archive_reference）、trg_archive_box_resolve_archive（resolve_box_archive_reference）。V20260715232228及后续 V20260715232620 / 15232837 / 16163000 / 20261018100000 为版本链；旧 resolve_archive_id 是可写函数，原SJH精确优先/低位BAH匹配，不是M1。
- 其他同域触发器：trg_scan_type_version；登记/材料/复核事件不可变、患者材料必需及执行历史防护（V20261209190000、09200000、10040000、10130000、10140000）；它们约束事实而非通用身份写入许可。三源FK SET NULL / 患者NO ACTION / 非空患者唯一索引，旧FK实际validated状态尚需现场目录。
- 手工功能：backfill_scan_archive_ids（V20260715233205修订）及 backend-repo/scripts/backfill-archive-links.ps1；遗留 update_migration_status / init_migration_logs 函数（baseline），不能假设与当前claim围栏等价。Flyway旧迁移的回填、seed、恢复为独立管理权限，不重写已发布迁移。
- 4份裸SQL导入说明：vitepress-doc/internal/data-import/mr-patient.md、mr-statistics.md、mr-scan.md、mr-archive-box-record.md（实际 INSERT/UPDATE/COPY 示例，扫描文档有按原SJH建档及ON CONFLICT，可能绕过Java、文件预检及审计）。历史/非官方调用方是否仍在使用必须核对，未来迁移至受控入口，不能仅修改文档便宣告禁用。
- 其他维护：backend-repo/scripts/build-code-key-indexes.sql（DDL，非业务DML）；mrr-db/schema.sql（历史schema）、diagnostics/*.sql（诊断函数/查询）、diagnostics/tests/*（合成fixture不纳入生产入口）；scripts/generate_test_data.py、seed_dev_data.py、benchmark_synthetic_scan.py（开发合成）；deploy/windows/database-recovery.ps1（恢复可替换整库，单独审批）；外部HIS、原扫描程序、运维直接SQL、COPY、数据库owner、旧实例、多进程、恢复副本是现场待核实名单，不凭源码宣称已穷尽实际入口。

## 2. 所有权矩阵（当前75列与目标边界）

| 字段域（列数） | 权威事实所有者 | 现在的写入冲突 | 目标唯一写入口 |
|---|---|---|---|
| 主档id/bah/sjh/created_at/updated_at (5) | 系统身份核心+经核实医院登记 | 统计触发器、旧解析器、scan/box导入自动建档；updated_at混合 | 受控身份事务；id不复用、不删重建，原编号与规范比较键分离 |
| 主档source_statistics_id (1) | 旧回填锚点 | 误当正式统计引用、删除源后SET NULL | 冻结新写，保留至兼容迁移 |
| 主档9兼容列 (9) | 统计来源整行的登记事实 | COALESCE逐列覆盖、旧MAX拼接；非当前患者属性 | 兼容投影，仅批准过渡同步；R3-E/F前不删 |
| 患者id、bah/sjh、idcard/name、ruyuan/admissiontime、department/bingqu/chuangwei (10) | 患者/住院来源 | 未关联普通编辑与导入、科学计数法/重复，可能和统计姓名/科室不同 | 患者源命令，原值保留、已关联更正走工单，禁止拿统计值覆盖 |
| 患者archive_id (1) | 受控住院关系 | 普通写已保护；裸SQL/旧导入待核查 | 既有患者执行材料/复验/补偿，默认冻结，0..1 |
| 统计id、bah/sjh、cid/openerno/type/date/pages、patientname/inpatientdepartment/patientid/dischargedate (12) | 统计登记整行 | 原值键upsert、触发器覆盖主档及跨行拼接 | 统计源命令；不能覆盖身份，不选MAX或静默补空 |
| 统计archive_id (1) | 系统确认关系 | 触发器自动解析 | 身份/关联命令，候选非权威 |
| 扫描id、bah/sjh/brxh、filename/folder、pages、openerno/uploaddate/uploadflag (10) | 扫描来源及生命周期 | 普通CRUD/导入/软删除，编号变化牵动关联，路径原值 | 扫描源命令，身份/路径变更分开，软删除保留事实 |
| 扫描archive_id (1) | 受控关系 | 扫描触发器、工单、回填、导入 | 统一身份命令，0..N，不把活动状态当身份 |
| 扫描btype/type_version (2) | 正式分类 | ImageTypeService、导入初值/旧mapper/SQL旁路 | 现有ImageTypeService及CAS审计；初始值另定义 |
| 扫描source_type/source_node/source_ref/oss_url/file_size/checksum_md5/migration_status/migration_attempts/migration_error_code/migration_next_retry_at/migration_updated_at/migrated_at/migration_claim_id (13) | 存储事实与迁移过程 | 源更新/claim发布/恢复、对象删除 | MigrationService及对象发布围栏；业务普通DTO不得改claim |
| 箱id、bah/sjh、box_no/expected_box_no/status/remark/created_at/updated_at (9) | 装箱盘点事实 | 普通CRUD、文件导入、自动关联、物理删除 | 箱源命令；实际/预期/缺失分别存储 |
| 箱archive_id (1) | 受控实体关系 | 旧触发器及工单 | 关系命令；未观察到箱不代表病案不存在 |

合计75列（15/11/13/26/10）。编号的原值、规范键、身份版本是不同概念；M1只观察、不是建档授权；真实归属取决于医院材料，禁止自动覆盖/合并。登记台账、证据、工单、分类审计、OCR/OSS任务为辅助所有者，不允许反向制造身份事实。

## 3. 风险分级与现状

| ID/级别 | 可核查问题（静态，不是已确认现场事故） | 已有保护/缺口 |
|---|---|---|
| W01 P0潜在 | sync_archive_from_statistics 可由显式FK或旧解析器写主档编号及九列 | 原始SJH唯一，规范跨模式仍可歧义；G06已有合成错关系证据 |
| W02 P0潜在 | scan/box staging按原SJH建档，scan有MAX(BAH)，旧写解析和M1不一致 | ArchiveImportClaimCheck只验文件内冲突；四导入各自advisory xact lock，跨源无共同身份围栏 |
| W03 P0潜在 | 直接SQL/旧客户端/恢复绕过Java授权、审计和统一锁 | DB约束/触发器仍在，但不保证全部业务不变量；实际账号grant待核查 |
| W04 P0潜在 | 普通编号/FK编辑、主档物理删除/解绑导致错误关联或历史外部授权仍有效 | 患者已关联普通编辑禁止；scan/box仍依赖触发器；FK SET NULL/NO ACTION差异，正式merge/split未实现 |
| W05 P1 | 普通工单指纹ABA、审批时间/角色独立性与患者专项差异 | 现有FOR UPDATE NOWAIT/状态、源/目标指纹/审计；患者专项独立材料与事务围栏；不能平推通用执行 |
| W06 P1 | HTTP日志、披露审计、业务提交事实语义不同，导入/触发器/后台/脚本缺统一关联 | LogInterceptor一般日志；医疗DISCLOSURE是明确handler白名单，不覆盖所有普通写入，实验 admission/gap默认关闭；患者执行有独立尝试账本，分类有同事务业务审计 |
| W07 P1 | 无统一持久化请求幂等键，重复提交/重试可能产生重复源或更新覆盖 | 四导入staging去重/upsert、患者重复检查、扫描软删除条件、工单状态、类型CAS、迁移claim；均非全域幂等协议 |
| W08 P1 | 跨库对象上传成功但DB发布失败、删除对象与并发导出/读取竞态 | migration_claim_id/源快照/attempt条件、任务状态与授权围栏；物理对象不可与PG原子提交，孤儿保留待审，禁止自动清理 |
| W09 P1 | 关系写入与分类/缓存/manifest/导出/HIS在途读取相互作用 | ScanQueryCacheInvalidation.afterCommit、分类版本锁、现有外部票据治理；外部写不触发进程缓存回调，需持久版本及恢复协议 |
| W10 P1 | 归一化约束建索引、历史数据修复、三千万扫描锁与磁盘成本 | 表达式索引、普查游标已有；不得无界全表回填或直接CREATE唯一索引覆盖旧冲突；G07未验正式规模 |

四项P0潜在影响、六项P1；非新增漏洞实证，优先级按影响。真实审计覆盖不能按handler数量算比例：需要逐条实测业务事务、HTTP请求、后台任务、直接SQL和拒绝/失败/崩溃结果。当前 MedicalAccess.requireCurrentWrite 在事务中锁授权并重读当前账号/角色，后台 requireExecutionWrite 以当前任务owner授权；分类建议→scan→OCR fact锁顺序及type_version CAS，患者行FOR UPDATE，普通箱/扫描缺统一客户端预期版本；修复工单有状态和来源/目标重检。导入 advisory 锁名分别 mrr.scan.import、mrr.archive.box.import、mrr.statistics.import、mrr.patient.import，不是共同身份锁。锁域不同不能推断跨源一致。不得新增第二套授权、审计引擎或通用任务平台。

## 4. 统一写入设计（候选）

### 4.1 命令、校验层与数据库不变量

在现有服务/工单上收口，不建设平行API：输入保留原值；命令显式区分 SOURCE_CREATE/UPDATE/DEACTIVATE、CREATE_MASTER、ATTACH、CORRECT_IDENTITY、DETACH、RELINK、COMPENSATE；MERGE/SPLIT/RETIRE需独立产品批准。客户端不得直接提交任意archive_id、候选状态或revision指纹作为授权。每条命令绑定来源类型/行ID、操作ID、预期版本、目标ID、原/新规范身份、材料版本、操作者、规则版本及批次。普通源字段修改不跨所有权；编号/关联更正由专用命令承接，源缺失、材料缺失、冲突、超预算、未知版本一律拒绝或待复核。

校验链：协议格式和大小预算→权限/角色/操作域→原值及规范键→M1/登记/四源证据（含尚缺的完整scan与HIS）→审批材料真实性与撤销→锁后重读、版本/目标/状态/约束→单事务业务变更+事实审计→提交后缓存/衍生失效。复用ArchiveIdentityObservationRepository、ArchiveIdentityWritePreparation、ArchiveIdentityPeerObservation、ShelfRegistrationService、DataQualityRepairOrderService与MedicalAccess。预演只读不授予执行许可；执行不信任预演结果，重检实际来源行、权威材料及当前授权；旧ID不得静默重定向到另一住院。NO_MATCH不自动创建；不完整、仅SJH、冲突不自动补值。超预算产生明确待核实，不猜测。

数据库候选：先证明规范有效键及医院编号复用规则，再建立受控唯一claim/注册约束（现有登记账本是否可承载需实测），不直接对历史冲突建强制唯一索引；FK依赖清理及validate逐步审批；患者非空一对一保留。身份版本采用持久单调revision（旧xmin/摘要仅证据，不当永久版本），旧/新规范键锁按固定排序；先统一授权域，再锁身份键/主档，再源表固定顺序+行ID，再工单/证据域的具体排序必须对照现有R4-D锁图实测，避免擅改分类/患者既有锁顺序。必要时使用有界事务advisory key lock并依靠DB唯一约束最终判定；同一命令覆盖所有写入器及旧触发器，不能仅Java加锁。死锁/序列化失败回滚并返回冲突或有界明确重试，禁止无约束自动重放。用最少权限角色区分运行时命令、迁移、只读、恢复；现场owner/SECURITY DEFINER/GRANT清单先审批。

### 4.2 幂等、审计与失败恢复

推荐最小持久命令登记（优先扩展已有工单/尝试机制，而非新增通用引擎）：唯一(operation_id,scope)并绑定actor/命令内容摘要、目标与预期版本；相同ID同内容返回已确认终态，不重做；同ID不同内容409；状态IN_PROGRESS/COMMITTED/ROLLED_BACK/UNKNOWN，崩溃时以真实事务事实恢复，UNKNOWN须人工核实，不凭HTTP200重放。大批导入使用文件摘要+明确来源/操作语义+分块ID及逐行决策，幂等与业务去重分开，禁止未授权静默覆盖。批次是否全有或全无由产品确定，默认身份更正原子。

审计复用三类账本并关联operation/correlation而非合并语义：1. 独立持久INTENT（准入失败拒绝，无业务变更）及独立真实OUTCOME（提交/回滚/未知，HTTP状态仅传输观察）；2. 同业务事务内不可变变更事实（命令类型、源/目标内部ID、前后版本、字段变更掩码、规则/材料引用、审批及补偿链，必要的敏感前后值仅受控独立保护存储，禁止普通日志原始编号/身份证/完整行）；3. 运营缺口告警/确认/恢复，复用G04思路，覆盖患者尝试账本、脚本和后台；告警未恢复不能伪造OUTCOME。缺口、审计写失败、不可证实提交状态阻断新的候选写入，不自动重放。批量审计关联父命令与逐行事实，保留最小粒度且有容量预算。保留期限、查阅、材料访问、加密密钥/恢复由医院批准。患者专用表和分类现有审计保留，不双记成功事实。

外部对象：先受控领取和版本，事务外上传/校验，锁内重新验证授权/源/claim并提交定位，提交失败保留待核实孤儿；物理删除必须引用检查、保留期限及审批，与不可逆对象清理分离。不把数据库补偿当物理文件已还原。提交后先失效缓存，再以持久版本/事件触发manifest/导出/外部票据复核；失效失败按已知R2安全绕过，禁止缓存冒充事实。

### 4.3 灰度开关

不复用读侧ADAPTER作为写授权。候选默认 OFF（禁止新命令执行，现行旧接口不擅改）；SHADOW（同快照生成计划，只读、无第二次写入/审计成功事实）；ENFORCE（仅经批准的命令族/来源/医院账号、批量上限、版本与材料，单一写入器）。不允许随机将同一身份分到两个写入协议：切换单位为命令族/受控写入域，先阻断旧旁路、同一数据库锁域再切；任何未知配置/权限、审计缺口、错归属、违反约束、并发冲突率或资源超预算即停止新候选，保留在途真实账本。回滚为禁止新写、停止后台领取、等待/明确终止事务，按命令查询已提交状态；已提交关系须走经批准补偿，禁止切回旧可自动建档触发器来绕过拒绝。医院现场有单实例/旧客户端隔离、签名配置、持久变更审计、明确人工恢复审批后方可启用。此处是设计，无实际开关代码或配置变更。

## 5. 分阶段实施清单与验收

| 阶段 | 实施内容 | 停止/验收门禁 |
|---|---|---|
| W0 盘点与决策（本轮） | 锁定49+8 handler清单、源码SQL/调度/触发器/脚本；复用R1/R4文档 | 静态已完成；运行时角色/HIS/直接SQL/旧实例待现场授权 |
| W1 隔离旧写差分 | LC14、LD12、四导入×跨源冲突、普通编辑、回填、触发器前后状态、PG16/18及故障注入 | 实测，不降断言；源/主档/FK/审计逐行对账；冻结生产 |
| W2 权威证据与统一预检 | 补完整扫描/HIS证据、登记/材料、同快照与版本、所有权DTO及命令计划 | 医院材料与编号规则审批；缺失/未知/过期一律拒绝 |
| W3 事务不变量与幂等审计 | 跨源锁顺序/唯一claim候选、状态与版本、真实提交事实、重复/并发/崩溃/撤权/审计失败及恢复 | 0错归属/重复提交/无审计成功；两连接与多实例压力、锁等待及容量实测 |
| W4 单来源受控切换 | 先scan/box staging受控候选，再统计触发器解耦、普通编辑/工单统一；患者专用执行独立批准 | SHADOW逐行对账、旧调用者/旁路隔离；禁止双写；每族独立回滚 |
| W5 关系生命周期 | 受控更正/解绑/重关联/补偿及消费者失效；MERGE/SPLIT/RETIRE另议 | LC/LD全部实际PG+HTTP/角色/外部票据/缓存/导出回归；无授权不开放 |
| W6 历史与现场收口 | 有界普查、工单去重、按主键续跑；三千万扫描/二十万统计、真实分布、备份恢复、Windows/Chrome86、HIS、维护脚本移交 | 仅代表性隔离实测及医院签字后申请启用；R3-E/F字段迁移独立批准 |

需医院/产品决策（8项）：D1 权威登记来源/HIS签发、材料真实性与撤销；D2 低/高位阈值、短号、编号复用/跨年及空号策略；D3 患者住院记录与统计登记整行的冲突责任人；D4 身份更正/合并/拆分/注销/历史编号及外部票据语义；D5 双人审批角色、有效期、撤权线性化、普通编辑范围；D6 导入重复、覆盖、部分成功或整批失败及源稳定键；D7 证据/审计/影像/患者数据保留、物理删除、备份和恢复权限；D8 现场维护账号、旧系统兼容、停机窗口、灰度名单与回滚批准。缺少决策即保持相关命令冻结。

## 6. 调查证据与完成边界

检索范围 backend-repo/src/main/java/com/weepwood/imgapi/{controller,service,mapper,audit,ocr,scheduler,security}、resources mapper/XML、db/migration、backend-repo/scripts、mrr-db、scripts、deploy/windows、vitepress-doc/internal/data-import；关键定位 ScanMapper 128/131/136/202/318–355、ScanDataExchangeService 241/333–411、ArchiveBoxDataExchangeService 252/325–396、StatisticsDataExchangeService 232/300–319、PatientImportService 257/306–308、DataQualityRepairOrderService 436/455/528/574/674/704/754、PatientService.update、ImageTypeService.apply、MedicalAuditAdmissionInterceptor、MigrationServiceImpl、ShelfRegistrationService。以基线Git源码静态调查；正则定位存在动态SQL/多行注解/反射及外部调用限制，按上表人工复核核心分组；不声称运行时数据库审计覆盖完整，不读取现场pg_catalog/生产样本。G02–G08隔离读取证据不能替代R1/R4真实写入验收。仅文档、git diff --check及提交核对，新增运行时测试0，不登记任何新写入门禁通过。AI自审非独立安全审批；正式实施高风险Issue及医院审批另行办理。


## 7. W1 第一批证据

[实测差分及LD覆盖矩阵](archive-write-w1-legacy-differential-20261211.md)，工具1c528682。66单测+146集成通过；LC14、42组触发器、6轮跨源并发、统计覆盖及四源删除拒绝实测。W01/W02潜在P0影响复现，未修复；LD完整专项、四导入跨服务并发与现场角色仍待，W1不登记完整通过。生产写入冻结。


## 8. W2 受控建档隔离候选（第一批，2026-12-11）

代码及工具提交 `55b3bd47`，基线 `3bf21ddf`。仅新增未注册Bean的 ArchiveIdentityCommandCandidate、隔离测试资源 w2-isolated-command-schema.sql 和专项入口 w2-command；没有生产Flyway迁移、Controller、导入/触发器修改或生产配置。默认构造OFF；显式启用构造仅用于合成试验，真实权威材料验证器尚未实现。

- 仅CREATE_MASTER_V1；只允许bah/sjh，拒绝自带ID/FK、兼容属性、影像及存储字段；复用M1规范键及解析，COMPLETE且NO_MATCH才可继续，其他状态拒绝，已有主档不更新。权限使用MedicalAccess.requireCurrentWrite(system:manage,record:manage)，准入和执行各自独立事务重检；原始输入与材料UUID绑定长度前缀SHA-256摘要。仅合成Authority替身，不是医院证据验真，完整scan/HIS、跨源证据及准备版本绑定尚待。
- READ COMMITTED下事务内SHARE ROW EXCLUSIVE表锁覆盖既有主档写入竞争，再解析及占用规范shelf_key唯一claim，插入后重检唯一且ID正确。不是已验生产规模锁方案；全表锁会串行化主档写入，旧路径不遵循claim，候选提交后的旧写入仍可破坏不变量，禁止混跑启用。不得将隔离claim当作全库规范唯一约束。
- 操作UUID唯一、绑定当前actor及请求摘要，重复同内容返回持久状态，异内容拒绝；独立INTENT/命令准入原子提交，业务、claim、命令COMMITTED/REJECTED及真实OUTCOME在同一事务提交。故障留下IN_PROGRESS，不自动重放。输入不合法/关闭时在准入前拒绝，尚非完整拒绝审计；未接G04监测、未实现UNKNOWN人工结案、不可变数据库权限、跨调用者幂等和恢复版本策略。
- 验收 `python3 scripts/local_backend_verify.py --scope w2-command`，合成独立PG16/Java21，PID84264退出0、19.34秒；单测31/31（准备11、观察17、peer3），集成8/8（W1旧差分4、W2新候选4），无失败/错误/跳过。证据 /tmp/mrr-w2.EqsSwY/verify.exit、/tmp/mrr-it-s_i9rlpi/maven.log；集群停止清理。
- LC14：14/14拒绝，EXISTING_MASTER 5、CODE_CONFLICT 3、AMBIGUOUS 3、INVALID_CODE 2、SHELF_ONLY 1；全量主档前后逐行一致14/14、重复请求14次零新增账本/业务写，14个命令28条审计事件、claim0。旧W1 14例/42组触发器及6轮跨源竞争保持原实测行为；没有声称消除旧路径风险。
- 所有权8/8拒绝、OFF不写1/1、未获材料许可拒绝1/1、授权合成建档1/1、重新构造服务重放返回原结果1/1、异内容同UUID拒绝1/1。并发3轮6请求（含跨隐式/显式身份1轮），每轮提交1拒绝1，3个主档/claim、12条事件；两个线程同一授权账号，现有授权锁也可能串行化，未证明不同角色与直接SQL并发的独立锁成本。
- 两类真实PG审计CHECK故障：INTENT失败无准入/主档；OUTCOME失败业务及claim均回滚，保留1条INTENT/IN_PROGRESS，重试不写。不是完整现场故障恢复演练。

W2第一批隔离子项通过，W2整体未关闭；待医院材料与规则审批、接入既有证据重检、不同账号/四导入跨服务竞争及锁图、持久版本、W3统一执行/审计恢复和代表性容量验收。W1完整LD仍待。生产写入、正式接入、R1/R4执行及R3-E/F继续冻结。


## 9. W3 规范键锁域、版本及缺口恢复隔离验收（2026-12-11）

代码提交 `8047922d`，基线 `ea64f8e6`。仅候选使用 mrr_w3_key 规范shelf_key主键行锁（INSERT ON CONFLICT DO NOTHING、SELECT FOR UPDATE），取代W2主档表锁；同规范键及低位隐式/高位显式冲突共享锁域。准入保存持久revision，执行锁内重检、成功后原子递增；明确expectedRevision支持拒绝过期计划，未提供时使用准入观察版本。候选专用MedicalAccess.requireCandidateWrite使用ADMIN角色FOR SHARE与账号FOR NO KEY UPDATE，兼容既有管理变更的排他围栏；旧requireWrite/requireExecutionWrite锁语义不变。锁顺序为授权→命令行→规范键行→写入事实/claim/审计。不是全系统锁域，旧触发器/裸SQL不参与，严禁混跑。角色撤权与密码/令牌变更综合并发、不同角色权限、持久材料/源版本绑定待补，不能将规范键revision当全域版本。

- 验收 `python3 scripts/local_backend_verify.py --scope w2-command`，PG16隔离合成库/Java21，PID85203退出0，26.95秒，单测31/31、集成11/11（旧差分4、候选7），零失败/错误/跳过。证据 /tmp/mrr-w3.58ygXC/verify.exit、/tmp/mrr-it-gim8jycd/maven.log；集群已停止清理。
- 不同账号不同键两个执行者在持有各自规范键锁时同时进入合成权限验证屏障，重叠2/2；不同账号同键（低位隐式/高位显式补零）竞争提交1拒绝1；明确旧revision拒绝1/1，三个成功键revision合计3。W2 LC14拒绝、8字段所有权、3轮同账号竞争及故障注入全部复验；W1旧行为保持。
- 缺口恢复：真实OUTCOME CHECK故障后业务、claim均回滚，近期INTENT不告警；11分钟合成老化后检测1、重复新增0，未认证恢复拒绝1；授权人工恢复1、重复关闭0、重试返回RECOVERED_NO_COMMIT，主档及claim均0。恢复锁定命令行排斥候选执行，仅在IN_PROGRESS且无claim/OUTCOME的原子协议下记录REJECTED终态并确认关闭；不是伪造业务提交成功，也不自动重放。若执行先被恢复终态封存，后续执行不再写。外部审计缺口、真实崩溃重启、在途恢复竞争、扫描积压/告警投递及账本不可变权限仍未专项验收。
- 万级容量：10账号/10线程，10000个不同低位键，10000/10000成功，错误0；墙钟4.958s、2016.84命令/s，P50 3.702ms、P95 12.531ms。主档/claim/命令各10000，revision=1键10000，INTENT+OUTCOME事件20000，逐项计数断言。包含两次事务、真实授权、M1解析、幂等及审计，不含HTTP、真实医院材料验证或生产存储；短时本机合成负载，不是稳态SLA，未做旧表锁基准同条件对照，也未拆分锁等待、磁盘及连接池时间。

W3第一批隔离子项通过，完整W3仍未关闭。需补不同权限/撤权及恢复竞争专项、跨四导入与旧写域隔离、权威材料与版本绑定、审计不可变权限及积压监控、代表性持续压力和现场审批；W1完整LD及W2完整证据亦未关闭。无生产迁移或正式入口，默认OFF，不部署、不发布、不合并main。

## 10. W3 撤权与在途恢复补证（2026-12-11）

P1 隔离候选修复 `2bd83ebc`。RED：/tmp/mrr-w3-auth.id1vsF/verify.exit=1，/tmp/mrr-it-eygsfn45/maven.log，缺口 INSERT 外键检查与执行器命令 FOR UPDATE 冲突，55P03 锁超时；GREEN：命令行改 FOR NO KEY UPDATE，允许外键 KEY SHARE，仍排斥执行器/恢复者相互更新；operation_id 不修改，规范键锁不变。无生产迁移或入口。回滚为独立 revert（候选保持 OFF）。

- 上轮 GREEN /tmp/mrr-w3-auth-final.2IFx8u/verify.exit=0；本轮独立复验 `python3 scripts/local_backend_verify.py --scope w2-command`，PID87002 退出0、30.58秒，/tmp/mrr-it-ccza179i/maven.log，PG16/Java21，隔离集群停止；单测31/31、集成13/13（旧差分4、候选9），失败/错误/跳过0。
- 撤权先于准入：角色权限、账号禁用、密码版本、令牌撤销4/4，实际PG锁等待后拒绝，主档与事件0；执行围栏后角色撤权1/1，先提交1、下一请求拒绝1。测试使用合成直接SQL模拟管理变更围栏，并非真实HTTP全链路。
- 在途恢复1/1：执行暂停时老化INTENT，检测缺口1；恢复实际等待命令锁，执行提交后只关闭真实COMMITTED结果，重复恢复0，主档/claim各1、审计配对。原回滚恢复、同键/异键竞争、版本拒绝、LC14均复验。
- 万级复验10000/10000，10线程，5.861秒，1706.26/s，P50 4.709ms、P95 14.605ms，错误0。短时合成容量，不是生产SLA。
- 四导入（scan/box/statistics/patient）跨服务锁域矩阵仍未实际完成：上一窗口工具受限，本轮不将旧差分或候选建档替代真实跨服务证据，四源组合验收未计入通过。禁止旧写与候选混跑。仍需独立合成事务矩阵、真实服务入口/锁顺序、源与材料版本、审计不可变权限、积压监控、持续压力与医院D1–D8决策。W1完整LD、W2完整权威材料同样未关闭。
- AI 自审：命令PK不变，锁模式与FK相容而保留执行/恢复互斥；测试有实际锁等待及副作用断言，旧锁失败、新锁两次通过。无独立安全审批，真实崩溃/HTTP及现场权限仍待。W3本批补证收口，完整W3 NO-GO；默认OFF、生产写入冻结，不部署、不发布、不合并main。

## 11. W3 四导入候选共享规范键锁域补证（2026-12-11）

P1隔离试验 e5d9b4fd，基线e7ca0631。实际 ScanDataExchangeService、ArchiveBoxDataExchangeService、StatisticsDataExchangeService、PatientImportService 的单行CSV dryRun 预检分别执行并验证通过，再由测试专用桥接将同一文件的BAH/SJH、独立合成actor/材料UUID送入各自未注册的 ArchiveIdentityCommandCandidate 实例。不是生产服务写入接入：旧四导入仍各自持advisory锁，禁止调用import(false)或与候选混跑。预检通过不代表权威材料批准；源版本及批次事务仍待设计。无生产配置、入口、迁移或源码变化。

命令 `python3 scripts/local_backend_verify.py --scope w3-import-lock`，PID5255退出0、18.76秒，PG16/Java21，日志/tmp/mrr-it-qfudchap/maven.log。隔离集群停止并清理数据；单测37/37、集成8/8（3.622秒）、脚本单测8/8；失败/错误/跳过0。各轮独立空库逻辑清理，最多四并发命令、池上限8，四来源轮换获胜者。

|矩阵|轮次|预检|实际锁等待|建档|旧版本拒绝|当前版本业务拒绝|审计配对/事件|幂等重放|
|---|---:|---:|---:|---:|---:|---:|---:|---:|
|同键低位/高位前导零别名|4|16|12|4|12|12 EXISTING_MASTER|28/56|28|
|同一上架号异BAH含低高位冲突|4|16|12|4|12|12 CODE_CONFLICT|28/56|28|
|合计|8|32|24|8|24|24|56/112|56|

每轮先暂停获胜者于持锁后权威校验处，另三独立命令实际等待同一mrr_w3_key INSERT（pg_stat_activity证实）；释放后恰一COMMITTED、三REVISION_CHANGED。随后三个失败来源以当前revision=1新操作重试，分别验证EXISTING_MASTER/CODE_CONFLICT，避免仅以版本拒绝代替语义冲突证据；每个已登记操作INTENT/OUTCOME配对且与actor、状态、原因、archive_id对账，重复重放不添事件，规范键revision=1、claim=1，主档全字段不变、缺口0。8轮源表持久写入均0，不宣称源行FK关联、真实导入事务原子性或跨进程节点已经通过。

AI自审：真实预检和候选事务分别取证，未用源名标签代替CSV入口；锁等待实测而非仅同时启动；无生产变更，可独立revert测试及文档。W3四来源候选锁域矩阵子项通过，真实四导入写入接入/旧域隔离、源材料版本、批次原子性、W1完整LD、审计不可变权限与积压、医院D1–D8仍待。完整W3仍NO-GO，保持默认OFF、生产写入冻结、不部署、不发布、不合并main。

## 12. W3/G04 审计追加权限与哈希链隔离补证（2026-12-11）

P1隔离实验7b1deba8，基线228bb18f。覆盖W2候选命令事件账本mrr_w2_event和现有医疗事件账本medical_audit_event；不涉及access_log、其他专用审计或实际生产账号。现有账本无哈希链，本轮仅在测试资源中增加每账本独立head及链旁表、AFTER INSERT SECURITY DEFINER触发器（固定search_path/UTC/DateStyle、撤销PUBLIC执行），不进入Flyway，不修改现有写入服务或生产授权。真实独立登录的非超级用户APP仅有事件SELECT及INSERT，独立READER仅有SELECT；无对象所有权/角色继承/建库建角色/绕过RLS权限。管理员只用于隔离夹具和故障注入。

链序列、前序摘要、账本标识和原始行全部字段，以带版本的PG16 JSONB文本UTF-8规范化做SHA-256；head行锁串行化同账本追加，事件/旁表/head同事务提交；AFTER INSERT保证ON CONFLICT DO NOTHING不推进链。独立只读角色在REPEATABLE READ快照用Java SHA-256重算，先核对行与链覆盖，再验连续序号、前序、内容摘要、head及可信锚点。锚点为测试进程内存保存的序号+摘要，不是已部署的外部持久可信存储。

命令`python3 scripts/local_backend_verify.py --scope w3-audit-chain`；首轮PID10563退出1（19.53秒，18/20），两例删除链中段均检测失败但错误归类为LINK，调整校验顺序优先COVERAGE，不改断言。最终PID11392退出0（19.55秒），PG16.16/Java21，单测16/16、PG集成20/20（5.021秒）、脚本单测8/8；失败/错误/跳过0。日志/tmp/mrr-it-7_sh526c/maven.log、/tmp/mrr-it-jdpdndj8/maven.log；成功隔离集群停止并清理数据，首轮失败私有目录保留。

|验证|实际结果|
|---|---|
|真实登录与正常追加|2角色，2账本，4条正常追加|
|权限负例|24/24拒绝，SQLSTATE 42501；APP 19项（各账本UPDATE/DELETE/TRUNCATE/禁触发器/DDL及旁表/head写、schema建表、切owner），READER 5项（两账本INSERT/DELETE、head UPDATE）|
|重复和回滚|4次重复无新增、2次事务回滚无新增，head不变|
|并发|4线程，两账本共160事件/80组INTENT-OUTCOME，链校验160/160|
|篡改|2账本×9种真实提交篡改，18/18检出|

每账本九类：改正文(DIGEST)、删中段事件(COVERAGE)、绕触发器追加(COVERAGE)、改摘要(DIGEST)、改前序(LINK)、删链行(COVERAGE)、改head(HEAD)、协调删除尾部(ANCHOR)、协调改尾并重算(ANCHOR)。独立连接读取已提交篡改，非仅内存Mock。后两类共4项故意验证不带锚点会通过、带锚点拒绝，证明单库自洽哈希不能防管理员重写或截断。角色保护不等于事件真实性：合法追加账号仍可能伪造新的语义事件；W2命令状态、医疗HTTP准入/真实终态、所有调用者约束另验。现有生产账号最小权限、迁移/运行角色分离、实际应用数据源/服务集成、外部可信锚点持久化与恢复/保留、分段/有界校验和链头竞争容量、审计积压与告警闭环仍待医院D7审批及实测。AI自审，回滚独立revert实验及文档；完整G04/W3仍NO-GO，默认OFF、生产写入冻结、不部署、不发布、不合并main。

## 13. W3 四导入真实服务批次事务原子性隔离补证（2026-12-12）

基线72a9e4fd，实验07c9eee0。P1隔离实验：实际Spring事务代理的ScanDataExchangeService、ArchiveBoxDataExchangeService、StatisticsDataExchangeService、PatientImportService，真实CSV解析、写入及授权围栏，在独立PG16合成库运行。测试专用批次事务外壳及审计表（非Flyway迁移）按actor/来源/文件SHA-256/操作UUID绑定，独立持久INTENT；同事务执行源表、主档、终态及成功OUTCOME。失败在已确认回滚且SQLSTATE符合注入预期后才独立登记REJECTED OUTCOME；不伪造成功，不自动重放IN_PROGRESS。不与W3候选命令混跑，不接生产入口。

命令`python3 scripts/local_backend_verify.py --scope w3-import-atomic`，PID21443退出0、22.17秒，PG16/Java21；Java单测37/37、PG集成4/4（3.896秒）、脚本单测8/8，零失败/错误/跳过。日志/tmp/mrr-it-dvse77gq/maven.log，成功隔离集群停止并清理数据。

|来源|批次成功|提交源行/主档|第二行故障回滚|成功OUTCOME故障回滚|审计配对|重放|异内容同UUID拒绝|
|---|---:|---:|---:|---:|---:|---:|---:|
|扫描|1|2/2|1|1|3|3|1|
|装箱|1|2/2|1|1|3|3|1|
|统计|1|2/2|1|1|3|3|1|
|患者|1|2/2*|1|1|3|3|1|
|合计|4|8/8|4|4|12|12|4|

四类预检4/4不写数据；实际批次写调用12次。第二行AFTER INSERT触发器先验证第一行存在于当前事务，再抛P0001；审计约束拒绝COMMITTED OUTCOME（23514），证明业务写入完成后仍整体回滚。独立REQUIRES_NEW连接在业务及终态写入后均验证旧快照、INTENT可见而OUTCOME不可见；提交后验源、主档、唯一解析及配对；全部故障前已提交的全字段JSON快照保持不变，失败批次源/主档零残留、成功OUTCOME零残留，12对24事件（4 COMMITTED、8 REJECTED）。成功与失败重放均不重新调用导入服务，异内容同UUID拒绝，失败/重放无缓存清除调用。扫描/装箱/统计共6条真实archive_id关联对账。

*患者原生服务独立执行2源行，实测主档0、正式archive_id关联0（该探针回滚，额外实际写调用1）。患者组合实验主档2条由独立合成权威夹具在批次事务内显式创建，患者2行保持archive_id NULL；不能称为真实患者自动建档或绑定通过。生产现行导入器没有该批次审计外壳，且旧锁域风险仍存在。实验验证真实服务可参与同一事务，不等于实际生产W3统一写入接入完成；仍需权威材料/源版本、真实患者关系审批、四导入共享锁域写入实现、更新/覆盖及大批次故障、真实崩溃与未知提交结果恢复、实际生产账号及医院D1–D8。AI自审，独立revert测试及文档，生产无影响。完整W3/W4仍NO-GO，默认OFF、生产写入冻结，不部署、不发布、不合并main。

## 14. W4 扫描/装箱 staging 影子对账第一批隔离证据（2026-12-12）

基线9a1c18b7，实验3db6a18d，P1隔离。仅测试源码新增 ArchiveWriteShadowProbe（默认OFF）及实验外壳，不注册Bean、不增加生产配置/迁移/接口、不修改现有导入器及触发器。真实Spring代理的扫描、装箱服务在独立PG16 REPEATABLE READ事务中执行：先用真实dryRun获取规范化staging，再用现有ArchiveIdentityObservationRepository取得逐行M1观察，旧服务正式写调用一次；之后逐行比较实际源行、staging FK、预期M1目标及导入字段，不运行W2/W3候选写入。MATCH_REVIEW_ONLY仅表示目标/源一致，不代表登记、材料、权限或执行批准。差异表仅实验事务内创建，记录批次UUID、来源族、CSV行号、原因，禁止保存编号、FK及原始内容；一个行可有多种独立差异，唯一键防重复登记。探针预设100行预算（不是生产吞吐承诺）。

命令 `python3 scripts/local_backend_verify.py --scope w4-shadow`。首轮PID26502实际Maven退出1（4/6通过），扫描冲突触发器清除实际FK，原分类遗漏同时存在的身份冲突；修正为独立差异证据、增加实际FK断言，不改旧行为。最终PID26839退出0、24.64秒，PG16.16/Java21，Java单测36/36、PG集成6/6（4.123秒），脚本单测8/8，失败/错误/跳过0。日志 /tmp/mrr-it-w8ngkp95/maven.log、/tmp/mrr-it-d0pffmep/maven.log；成功集群停止并清理数据，失败实验私有日志目录保留。

|来源|OFF/SHADOW对照行|匹配（仅复核）|差异行|登记原因条数|拒绝批次/回滚行|故障注入|
|---|---:|---:|---:|---:|---:|---:|
|扫描|4|1|3|4|1/4|2|
|装箱|4|1|3|3|1/4|2|
|合计|8|2|6|7|2/8|4|

两族均实测精确匹配、上架号前导零别名目标分歧、无主档旧路径自动建档、同上架号不同BAH冲突。原因条数为TARGET_DIVERGED 2、CREATION_REVIEW_REQUIRED 2、IDENTITY_REVIEW_REQUIRED 2、SOURCE_MISMATCH 1；扫描冲突实际FK为空但staging非空，装箱冲突仍保留FK。不能将这些差异视为已修复。每族OFF回滚、SHADOW提交，导入结果对象及五表逐行投影相等（排除生成ID/时间戳，以关联主档原始身份替代FK），且SHADOW登记前后投影不变；两族拒绝批次无业务/登记，成功写入后强制回滚共8源行无残留、差异登记无残留、缓存无调用。每族额外实际staging FK变异检出1及重复登记SQL拒绝1，savepoint回退后业务投影不变，整个实验回滚，不能声称真实生产异常隔离或跨进程持久化已验。独立AI自审非独立审批。

未覆盖更新/重放、预算溢出实测、影子查询/登记故障后的正式提交、批量规模与耗时开销、跨源并发、统计触发器解耦、普通编辑/工单、患者专项、旧调用者隔离、医院权威证据、实际生产账号与D1–D8。W4仅首批隔离证据通过，正式切换仍NO-GO；回滚为独立revert实验与文档；默认OFF、生产写入冻结，不部署、不发布、不合并main。

## 15. W4 更新、重放、预算、故障和跨源影子补证（2026-12-12）

基线13963dc7，实验4a2b94e1，P1隔离；仅修改测试探针和实验，不注册Bean、不改变正式写入。真实Spring扫描/装箱导入及M1，PG16 REPEATABLE READ；探针使用事务savepoint隔离已知SQL或预算异常，回滚影子副作用，失败状态单独登记（批次UUID、族、阶段、固定原因）。不捕获旧写入异常，不将连接丢失或不可恢复事务错误视为可继续提交。生产接入前必须单独验证事务、异常与可靠登记策略。

命令 `python3 scripts/local_backend_verify.py --scope w4-shadow`；首轮PID27534退出0，最终加强断言复验PID27852退出0、22.92秒，日志/tmp/mrr-it-mc0iwz8m/maven.log、/tmp/mrr-it-7oq_p0sx/maven.log。Java单测36/36、PG集成13/13（4.422秒，含原6及新增7），脚本单测8/8（0.023秒），零失败/错误/跳过；隔离集群停止清理。

- 更新/重放：两族各2源行更新及2行同文件重放，8次逐行影子比较均匹配，4个源ID/FK稳定，主档不增、五表业务投影等于OFF；扫描重放报告重复2、更新0，装箱旧upsert仍报告更新2（不宣称物理无写），差异0。
- 预算：两族各100行完整计划及比较通过，101行计划溢出2/2、比较结果溢出2/2（额外staging行注入），拒绝返回部分结果；两族超限旧导入实际提交202源行/202主档，2条预算失败状态、差异0。100行是隔离探针上限，不是生产吞吐门禁。
- 故障：两族分别真实SQL查询失败（临时表改名）及差异登记约束失败（首条插入成功、第二条约束拒绝）各1，savepoint回退后不重试失败计划，旧导入4个独立批次实际提交16源行，与OFF业务投影相等，部分差异残留0，失败状态4。未验证数据库连接断开、事务级不可恢复错误或独立账本不可写。
- 并发：扫描/装箱两线程、独立PG连接，4轮8个真实旧导入提交，两个事务的预检/影子观察先于任一写入，实际锁等待4/4；现有授权围栏串行化写入，不能据此证明独立写域并行吞吐。2轮不同规范键最终唯一匹配4行；2轮前导零别名各产生两个主档，最终M1歧义4行，8条建档复核差异加4条提交后身份复核差异=12条，按原批次关联登记。未修复旧自动建档及别名歧义。

本批指定四项隔离补证通过，AI自审；完整W4仍NO-GO。统计触发器解耦、普通编辑/工单、患者专项、旧调用者隔离、权威材料、生产代表性容量、真实现场验收和医院D1–D8仍待。默认OFF、生产写入冻结、不部署、不发布、不合并main。回滚为独立revert测试及文档。

## 16. W4 统计触发器解耦隔离候选（2026-12-12）

基线b235caad，实验3a070065，P1隔离。新增测试资源w4-statistics-source-only.sql及专项；不修改生产Flyway、Bean、配置或服务。仅在独立PG16事务内替换旧触发器，结束前恢复原定义或回滚DDL；不允许混跑。统计来源11个事实字段保留原值，新增行archive_id必须为空；已存在行id、archive_id、BAH/SJH禁止变更，其他统计事实可更新；删除一律冻结（含未关联及历史锚点），避免间接ON DELETE SET NULL。此为保守候选取舍，身份更正/删除范围待D4/D6审批。主档15列（身份5、锚点1、兼容投影9）全部不由统计写入，患者/扫描/装箱不回填。现有M1/M2仅产生复核候选，不自动关联、建档、迁移兼容属性；未授权历史关联保持不变而非认证正确。

命令 `python3 scripts/local_backend_verify.py --scope w4-statistics`。首轮PID28640退出0（22.17秒，集成9/9）；补无上架号锚点及15列目录断言后PID28957退出0，24.17秒，PG16/Java21，单测33/33、集成10/10（旧差分4、新专项6，新专项1.043秒）、脚本单测8/8，失败/错误/跳过0。日志/tmp/mrr-it-8xzqsqcx/maven.log、/tmp/mrr-it-ldax88xt/maven.log；隔离集群停止清理。

| 对照 | 旧路径 | 候选实测 |
|---|---|---|
| 真实CSV已有主档/无主档新增 | 2关联、1新主档、9兼容列覆盖 | 2来源行提交、0新关联、0主档变化，2条M1/M2复核候选 |
| 真实CSV无SJH | 1自动建档及历史锚点 | 1来源行提交、0主档、重放重复1，前导零原值保留 |
| 已关联更新及重放 | 旧COALESCE拼接新姓名/旧科室 | 2次来源更新调用、ID/FK稳定、空科室不回填、四表全字段不变 |
| 身份覆盖 | 显式FK导致BAH/SJH两列被覆盖，旧扫描仍指向原主档 | 9次触发器拒绝（23514），含身份/FK/ID/插入关联/删除，原始状态不变 |
| 字段所有权 | 旧触发器隐式跨表写 | 测试NOLOGIN非超级角色SET LOCAL ROLE实测2次来源写成功、12次权限拒绝42501、1次身份拒绝23514 |
| 真实导入拒绝 | 修改已有身份且含新增行的2行批次 | 整批拒绝、源/主档等四表快照不变、缓存调用0 |

旧触发器对照在隔离事务savepoint内真实执行再回滚，不是生产只读影子采集；序列消耗及事务同步注册不等于零副作用，绝不在生产执行。候选新增/更新对照源字段投影（排除生成ID及有意改变的FK）一致，主档/患者/扫描/箱全字段JSON对账；正常候选结果实际提交，恢复旧触发器仅用于隔离实验清理，不能作为生产回切设计。权限矩阵为SET ROLE而非独立登录或实际生产连接池角色；表owner/超级用户仍可旁路，旧裸SQL、批量COPY/TRUNCATE、实际跨域锁及灰度恢复未验。影子差异为专项断言/日志，不是生产持久差异账本。兼容九列冻结意味着旧读取可能过期、新行未关联可能不可见，R3消费者迁移、权威整行投影、审批材料及D1–D8先决；不宣称现场兼容。AI自审非独立审批。本批通过，完整W4仍NO-GO，普通编辑/工单统一及患者专项待处理；默认OFF、生产写入冻结，不部署、不发布、不合并main。独立revert测试及文档。

## 17. W4 普通编辑与工单统一命令隔离验收（2026-12-12）

基线d659db9a，实验53983180，P1。仅测试源码和隔离SQL，默认OFF，不注册Bean、不改旧写入、不增加生产迁移。测试统一外壳按族/来源ID/操作UUID/actor/版本/摘要绑定，复用真实MedicalAccess当前事务权限及DataQualityRepairOrderService代理的propose/approve/apply、原工单审批/指纹及业务审计。普通编辑仅以固定SQL修改扫描pages或装箱remark（含updated_at），非正式普通编辑服务接入；其余编号、FK、分类、存储、患者字段均冻结。工单只允许已审批的SCAN/BOX APPLY，禁止请求直接指定FK，锁工单→主档→来源，M1唯一候选必须与审批目标一致，再由真实旧工单服务执行。患者、补偿、撤销、批量及完整白名单尚不纳入。测试账本独立于仅适合建档的W2 claim语义，不是新生产引擎。

命令 `python3 scripts/local_backend_verify.py --scope w4-unified-edit`。首轮PID29753退出0，19.74秒，集成14/14；补同版本竞争、幂等冲突、外部ABA及准入审计故障后PID30052退出0，18.99秒。PG16/Java21，单测31/31、PG集成18/18（既有工单6、新增12，新专项0.774秒）、脚本单测8/8，零失败/错误/跳过。日志/tmp/mrr-it-pj1puuag/maven.log、/tmp/mrr-it-ecb2o558/maven.log。隔离集群停止清理。

| 指标 | 扫描 | 装箱 | 合计 |
|---|---:|---:|---:|
| 字段白名单拒绝 | 11 | 11 | 22 |
| 真实权限拒绝（医生工单、护士编辑、无登录） | 3 | 3 | 6 |
| 错审批人拒绝 | 1 | 1 | 2 |
| 旧版本/ABA拒绝（编辑后工单、工单后编辑、竞争、外部ABA） | 4 | 4 | 8 |
| 最新版本但原审批指纹冲突拒绝 | 1 | 1 | 2 |
| 正常命令提交（普通编辑、真实工单、竞争胜者） | 3 | 3 | 6 |
| 终态配对（含拒绝） | 9 | 9 | 18 |
| 幂等重放（已提交）/异内容或actor冲突 | 3/2 | 3/2 | 6/4 |
| INTENT/OUTCOME故障 | 1/1 | 1/1 | 2/2 |

版本为候选单调revision加来源全行及xmin摘要，源行锁后复核；2轮同版本竞争各2请求恰一提交一拒绝，现有全局授权锁也可能串行化，不能证明独立锁域性能。外部ABA两次独立提交恢复原值，摘要仍改变而拒绝；xmin不是永久版本，旧写入者不参与revision，不宣称全域围栏。普通编辑与工单成功后主档、非所属来源字段不变；工单旧业务事件保留，额外INTENT独立事务，成功OUTCOME与来源/版本/工单事实同事务。18组终态36事件；OUTCOME故障2次全部回滚、保留2条IN_PROGRESS INTENT，重放不执行；INTENT失败2次无准入残留，非已准入的白名单及授权拒绝不伪造配对。真实未知提交及在途缺口恢复、拒绝审计、现场Token/撤权、生产角色和旧写域旁路仍待；测试使用合成当前AuthContext而非HTTP，既有工单回归的Mock授权不计入本批真实角色拒绝。AI自审非独立审批。完整W4仍NO-GO，患者专项、完整命令族、D1–D8及现场验收未完成。独立revert测试及文档；生产写入冻结、不部署、不发布、不合并main。

## 18. W4 患者来源统一命令隔离验收（2026-12-12）

基线87946a4c，实验a8e38eed，P1。扩展上一批测试专用统一命令与同一账本/版本围栏，默认OFF，不注册Bean、不改生产源码/迁移/入口。新增来源走真实PatientImportService代理（单行CSV、原生解析/预检/正式写入），9个来源事实字段白名单，禁止id/FK及跨表属性；既有来源仅允许科室/病区/床位三项编辑，身份、姓名、身份证、住院日期时间更正与删除保守冻结待审批。患者APPLY禁止走普通工单适配器，继续保留专用患者审批及执行契约。新增不创建主档、不自动建立FK，既有关联不擅自更改。完整M1身份且NO_MATCH或UNIQUE_MATCH才可继续；规范键同一患者来源、缺失高位SJH的潜在同BAH来源、占用目标FK、同架异BAH均保守拒绝；不同完整高位住院号/上架号组合可独立保存。现有错误关联拒绝编辑。隔离使用原生患者advisory锁及主档SHARE/患者SHARE ROW EXCLUSIVE表围栏，现有授权锁亦可能串行化；不是高并发生产方案。

命令 `python3 scripts/local_backend_verify.py --scope w4-patient`。首轮PID30864退出0、19.06秒、集成23/23；补规范键并发新增和原生日期校验后PID31158退出0、19.25秒。PG16/Java21，单测27/27、集成24/24（患者新增6，2.695秒；上一批12、既有工单6）、脚本单测8/8，失败/错误/跳过0。日志/tmp/mrr-it-_dv7rlpk/maven.log、/tmp/mrr-it-2ioi9rx_/maven.log；成功隔离集群停止清理。

| 指标 | 患者新专项实测 |
|---|---:|
| 正常来源新增/编辑 | 5/1 |
| 自动建档/自动关联 | 0/0 |
| 字段白名单/权限拒绝 | 18/2 |
| 身份拒绝 | 9（主档歧义1、主档冲突1、患者peer4、身份不完整或矛盾2、错误FK1） |
| 版本过期/原生校验拒绝 | 1/1 |
| 已提交重放/异内容或actor冲突 | 4/2 |
| 正常终态配对 | 17组34事件（6 COMMITTED、11 REJECTED） |
| INTENT/OUTCOME故障 | 1/1，业务残留0 |

真实新增含已有主档唯一匹配、无主档、同高位BAH不同SJH及低位前导零；九字段事实对账、主档/其他源全字段快照不变。并发两请求使用同规范身份的不同原始SJH，恰一新增、一peer拒绝，最终1来源0主档0FK；未实际证明独立锁域并行吞吐。既有关联编辑三字段，ID/FK及其他字段不变，revision+1、重放不增加版本。原生非法日期拒绝。OUTCOME故障真实导入回滚，保留1个IN_PROGRESS INTENT缺口，重放不执行；INTENT失败无命令残留。预准入白名单/权限拒绝不伪造配对。患者字段摘要仅合成环境使用，未验证生产隐私、外部锚点、全域旁路、跨来源权威冲突/登记/HIS、批量导入和实际HTTP权限。此处peer围栏仅针对患者及主档，不代表跨统计/扫描/装箱权威证据充分，唯一编号不构成关联许可。人工审批/独立安全审查及D1–D8现场验收仍待。AI自审，完整W4仍NO-GO；独立revert实验与文档，生产写入冻结、不部署、不发布、不合并main。

## 19. W4 旧写入旁路隔离与拒绝审计（2026-12-12）

基线8fa54b54，实验01661d7e。仅测试源码/SQL及专用隔离runner，未修改生产角色/迁移/配置/入口。三个真实独立LOGIN角色（直连、旧客户端、调度器）及独立追加采集角色，非超级用户、无角色成员关系、无创建角色/库及绕过RLS权限；业务五表仅给三个旁路角色SELECT，不给写权限，撤销app函数PUBLIC执行及schema PUBLIC创建。采集角色仅追加隔离账本。该设计是拒绝路径验证，不是已实现的生产命令执行者与旧连接池切换。

命令 `python3 scripts/local_backend_verify.py --scope w4-bypass`。最终PID32835退出0，18.17秒；Java单测51/51、PG集成1/1（35个逐次拒绝场景，非35个JUnit测试，集成类3.039秒）、脚本单测8/8，失败/错误/跳过0。最终日志/tmp/mrr-it-97zxz0fw/maven.log及postgres.log，隔离集群停止，成功数据目录清理。首轮及诊断复跑因SpringManagedTransactionFactory不支持外部Connection，后因测试上下文缺少ScanMapper XML映射而失败；改为真实JdbcTransaction/DefaultSqlSession及等价SQL，最终完整通过，早期失败不计入通过数字。

| 旁路或证据 | 实测 |
|---|---:|
| 直连SQL（五表INSERT/UPDATE/DELETE各5，TRUNCATE、禁触发器、replication_role、角色切换、建表、旧函数及账本篡改） | 25/25 |
| 旧客户端（真实mapper 3次，等价SQL 3次） | 6/6 |
| 调度/后台写入路径（真实分类及迁移mapper 3次，旧回填函数1次） | 4/4 |
| SQLSTATE 42501 / 独立服务端日志检出 / 账本落地 | 35/35/35 |
| 采集重放重复 / 采集故障注入 | 0/1 |
| 采集角色越权拒绝 | 4/4（不计入35条账本） |
| 五表全字段变化 | 0 |

每次旁路请求使用独立真实登录连接，核对session_user/current_user/PID；由PostgreSQL日志角色/PID/session/SQLSTATE前缀独立检出，不依赖客户端自报或被回滚的业务触发器。只将固定角色、会话、PID、序号和42501落账，不存SQL/参数/错误正文；私有实验日志关闭语句记录，错误正文仍可能含对象名，不能作为生产脱敏证明。采集插入故障后五表仍未变，故障解除后重放独立已检出记录35条、再次重放新增0；不宣称日志持久化/fsync保证、重启恢复或全量日志采集已验。当前为逐尝试对照采集器，不是常驻采集器、未验证同连接多次尝试、日志轮转/丢失、伪造、积压、生产告警或不可篡改外部锚点。采集角色可追加伪造记录，owner/超级用户和共享命令写角色仍可旁路；生产须隔离凭据、命令最小权限、独立审计锚点及连接池切换。真实mapper路径不等于旧客户端完整HTTP或调度器端到端运行；尚需覆盖全部入口、正常命令角色正向验证与现场部署切换。AI自审，完整W4仍NO-GO，D1–D8及生产门禁未完成。生产写入冻结，不发布、不部署、不合并main。

## 20. W5 强制候选、OFF回退及熔断隔离演练（2026-12-12）

基线5e357aa9，实验514d102f。仅测试代码、隔离SQL及专用runner；W5此批为受控域开关演练，不是关系生命周期全量实现。默认OFF（构造器及数据库控制行双重默认），人工合成批准才ENFORCE；首域仅SCAN EDIT pages，其他族不开放。真实独立LOGIN命令角色仅获扫描pages列UPDATE、命令/版本账本所需权限与事件追加权限；真实MedicalAccess通过独立MyBatis/DataSource事务重读合成授权。PG行锁需要至少一列UPDATE，授权表仅给last_login_at/description更新权限而非权限字段；仍非正式最小权限矩阵。旧客户端、调度器角色业务五表只读，OFF/ENFORCE/熔断均不恢复旧路径。控制器使用隔离owner事务锁单行，跨统一命令的INTENT及业务事务持有锁，generation变更及模式审计同事务。正常OFF等待已获准在途调用结束，保留已提交事实，拒绝后续新命令；不做自动补偿。

命令 `python3 scripts/local_backend_verify.py --scope w5-enforce`，PID33737退出0，19.95秒，PG16/Java21。单测26/26、集成23/23（W5新增5、W4回归18；W5类0.813秒）、脚本8/8，失败/错误/跳过0。日志/tmp/mrr-it-ftqybse4/maven.log；隔离集群已停止清理。

| 验收项 | 实测 |
|---|---:|
| ENFORCE正常命令提交/幂等重放 | 3/1 |
| 旧角色写入拒绝（OFF/ENFORCE/熔断） | 15/15 |
| 命令角色越权SQL/当前护士授权/未开放族拒绝 | 3/1/1 |
| INTENT/OUTCOME故障及回滚 | 1/1，业务残留0 |
| 已存审计缺口/权限漂移熔断 | 1/1 |
| 总熔断 | 4 |
| 带缺口重试/新写阻断 | 2次调用均阻断 |
| 实际锁等待、在途提交后OFF | 1/1 |
| 健康恢复后的批准重置/重新启用 | 2/2 |

健康前置检查命令INTENT/OUTCOME一致性及两旧角色业务表写权限漂移；已存在IN_PROGRESS保守熔断，审计OUTCOME故障保留真实INTENT，重放不重执行；INTENT失败无准入残留，解除故障须明确批准reset，再批准enable。健康测试中的缺口终态为明确的合成管理员修复，不等价生产恢复协议。权限漂移启用拒绝1，运行时熔断1；检测仅在命令/启用检查点，不宣称持续监控或权限变更竞争无窗口。真实在途实验在控制锁下、命令执行前暂停，OFF线程pg_stat_activity观察到锁等待，命令提交后OFF；未验事务中断/锁等待超时与多进程公平排空。控制器与账本之间存在独立事务边界；控制数据库/状态审计写失败、连接断开、提交不确定、重启及跨进程恢复未验。受信命令角色凭据仍可直接UPDATE pages，角色owner/超级用户亦可旁路，必须独立保护凭据、建立数据库可验证执行围栏；权限检查不代表原子ACL切换，未测实际HTTP旧客户端、调度器端到端及全量域。保守OFF冻结全部候选写及旧路径，非恢复旧生产服务。其他命令族、关系生命周期、更正/解绑/补偿、实际缓存及消费者失效、容量阈值、现场D1–D8、独立审批仍未完成。完整W4/W5仍NO-GO，生产写入冻结、不发布、不部署、不合并main。

## 21. W5 扩展强制命令域及跨进程恢复（2026-12-12）

基线59afad09，实验911ab103。仅测试源码/隔离SQL/runner。控制行增加持久profile，默认SCAN_ONLY及OFF；合成管理员在OFF配置EXTENDED，进程配置与持久profile一致才通过健康检查。开放扫描页数、装箱备注、已审批扫描/装箱工单APPLY、患者来源CREATE_SOURCE及科室/病区/床位EDIT，仍不开放患者正式关联、补偿、身份更正。复用同一命令账本、真实MedicalAccess与事务代理DataQualityRepairOrderService/PatientImportService；合成账号，外部就绪/维护依赖mock。独立真实LOGIN命令角色，旧客户端/调度角色只读，扩展健康检查包含工单和统一命令账本。PG16表级锁要求表级权限：主档给UPDATE以支持SHARE锁但启用隔离RLS（只允许SELECT，UPDATE实际0行），患者给UPDATE以支持SHARE ROW EXCLUSIVE锁，测试触发器限制非所属字段，INSERT九字段列级授权。命令角色仅可写规定来源字段/工单执行及账本所需列；不是最终最小权限矩阵。主档RLS及患者触发器仅隔离实验中存在，验收后清理。

命令 `python3 scripts/local_backend_verify.py --scope w5-extended`。首轮编译失败（worker缺少IntegrationTestSupport导入），修正后PID34852退出0、24.88秒。PG16/Java21，单测29/29、集成24/24（W4及W5原有23、新增1端到端矩阵，5.293秒）、脚本8/8，最终失败/错误/跳过0。日志/tmp/mrr-it-4eqag657/maven.log及同目录5个worker日志，隔离集群已停止清理。

| 验收项 | 新专项实测 |
|---|---:|
| 正常提交 | 6（装箱备注1、扫描/装箱工单各1、患者编辑1/新增2） |
| 跨JVM已提交命令重放 | 5，业务/工单审计无重复 |
| 旧路径拒绝 | 18/18（默认OFF、ENFORCE、恢复后OFF各6） |
| 命令角色越权拒绝 | 4/4，另主档RLS更新0行 |
| 独立JVM进程 | 5（commit 35190/0；replay 35220/0；crash 35239/42；recover 35247/0；off 35276/0） |
| 强制退出/缺口熔断/批准恢复 | 1/1/1 |
| 终态配对 | 7组14事件（6 COMMITTED、1 RECOVERED_NO_COMMIT） |
| 模式变更审计 | 6 |
| 最终OFF写入拒绝 | 7/7 |
| 主档/统计全字段变化、患者自动建档/关联 | 0/0 |

crash通过测试注入在独立INTENT提交之后、业务事务开始之前Runtime.halt(42)，控制行锁随连接退出释放，保留1条IN_PROGRESS，五表快照未变。新JVM读取持久ENFORCE但健康检查发现缺口，先熔断OFF，拒绝新写/重放/启用/reset。仅在OFF且latched且持有与所有候选同一控制锁及命令锁时，经明确合成批准检查唯一INTENT、无OUTCOME、IN_PROGRESS；依赖业务与终态同事务、无旁路写入的前提，记录REJECTED/RECOVERED_NO_COMMIT及模式审计。恢复重复请求不写；再明确批准reset/enable后原命令重放仍拒绝，新患者来源可正常提交，随后OFF；第五JVM验证7条命令均被阻断，未复活旧路径。已提交的两张工单业务事件各恰1 APPLIED，患者故障来源未生成，主档/统计快照不变。

边界：5个JVM顺序执行，共用同一PG实例，非数据库重启/多进程竞争/提交未知/业务事务中途kill；未验证控制账本不可写、实际HTTP或调度器、原生生产缓存、生产凭据与权限切换。控制器与命令角色仍为受信执行域，凭据自身可直接修改获准列/工单/账本，RLS及触发器不能证明全域旁路安全；profile配置由合成owner设置，不是签名或医院授权，恢复审批为布尔测试桩，不能作为生产安全承诺。关系生命周期、更正/解绑/重关联/补偿、容量及消费者一致性、D1–D8仍待。AI自审，完整W4/W5仍NO-GO，生产写入冻结，不发布、不部署、不合并main。

## 22. W5 事务中途崩溃、数据库重启及提交未知对账（2026-12-12）

基线2a1672d8，实验e18d5e4b。仅修改测试专用统一命令的提交前注入点、隔离worker、集成矩阵及runner。候选默认OFF，沿用EXTENDED及真实受限命令角色、真实患者导入/工单事务代理、控制锁和已批准缺口恢复协议。runner仅向w5-extended提供新建隔离目录及解析后的PG16 pg_ctl路径；重启前校验实际数据目录、实验目录名，重启后核验同目录及postmaster启动时间变化。fsync与synchronous_commit均ON，不访问生产实例。

命令 `python3 scripts/local_backend_verify.py --scope w5-extended`，PID35846退出0、31.70秒，Java21/PG16。单测29/29、集成25/25（既有24、新增1组故障矩阵；扩展类2项共11.71秒）、脚本8/8，最终失败/错误/跳过0。日志/tmp/mrr-it-d1ui0edq/maven.log及w5-tx-*、w5-pg-restart-*、postgres.log，隔离集群停止清理。

| 故障验收 | 新矩阵实测 |
|---|---:|
| 事务中途子JVM强杀 | 2/2（装箱备注、扫描工单；PID36324/36371，均137） |
| PG immediate真实重启 | 2/2（患者INSERT未提交1、装箱工单已提交1） |
| 未提交完整回滚、缺口批准恢复 | 3/3、3/3 |
| 已实际提交后模拟JDBC确认丢失（08006） | 2/2（装箱工单、患者新增） |
| 已提交结果对账/幂等重放 | 2/2、2/2 |
| 最终审计配对 | 5组10事件（3 REJECTED、2 COMMITTED） |
| 未提交业务残留/重复业务或审计 | 0/0 |
| 最终OFF旧路径拒绝 | 6/6 |

提交前钩子在业务、版本（适用时）、工单事实及OUTCOME写入后、物理事务提交前执行；子进程在其事务内读到COMMITTED及两条事件，父进程通过pg_stat_activity确认真实活动事务且外部七张业务/工单表快照不可见改变。强杀仅针对该测试启动的子进程；重启为实际pg_ctl immediate而非重新构造连接。3次未提交故障全部恢复为仅INTENT的IN_PROGRESS，业务/工单审计及版本无残留，独立控制器检查缺口熔断、拒绝未批准恢复和提前reset；批准后记录REJECTED/RECOVERED_NO_COMMIT，重复恢复不写，批准重置及启用后旧命令重放仍拒绝。已提交场景在真实JDBC Connection.commit成功返回后代理抛出模拟08006，调用方得到UNAVAILABLE/OUTCOME_UNKNOWN且熔断；新连接核验COMMITTED及配对审计，禁止将已提交事实按缺口恢复为拒绝，批准重置/启用后重放不再写。装箱工单已提交后再次真实重启仍保持终态及业务快照。最终仅1个工单APPLIED/1条APPLIED业务审计、1个患者新增且无自动FK，扫描工单仍APPROVED，装箱备注保持旧值，主档/统计全字段不变，版本记录1条，OFF且旧路径仍拒绝。

边界：确认丢失为真实提交后的JDBC代理异常注入，不是实际网络COMMIT响应丢包或任意时刻断链；重启为单机PG16同目录崩溃恢复，非主备切换/WAL复制/宿主机断电。未验证仅控制连接丢失而业务连接仍活跃的并发窗口、控制账本写失败、受信角色旁路、连接池恢复性能及缓存回调遗漏（模拟提交确认丢失可能跳过afterCommit）、生产HTTP/消费者一致性。恢复依赖业务与OUTCOME同一事务且无旁路的前提，合成批准非正式医院审批。完整W4/W5仍NO-GO，关系生命周期、D1–D8及生产门禁待验。生产写入冻结，不发布、不部署、不合并main。

## 23. W6 旧代码退役清单与兼容列停同步读取对账（2026-12-12）

基线0e986987，实验493435b1。仅测试及文档；本批W6是退役准备，不是现场清理或完整W6验收。承接[字段所有权与读取迁移清单](archive-field-ownership.md)第1–13节。盘点以仓库源码为准，不冒充现场依赖普查。

### 23.1 待退役对象与阻断条件

| 类别 | 对象/现行消费者 | 顺序及处置 |
| --- | --- | --- |
| 旧统计同步 | trg_mr_statistics_sync_archive / sync_archive_from_statistics()；V20260715232228 | 首批候选停同步；须先完成统一写入、来源确认、旧读迁移及缺口恢复；此批仅隔离替换并恢复定义 |
| 旧扫描关联 | trg_mr_scan_resolve_archive / resolve_scan_archive_reference()；V20260715232228及V20261018100000 | 扫描导入/编辑与身份写入迁移后再停；不可让FK静默失效；本批保留 |
| 旧装箱关联 | trg_archive_box_resolve_archive / resolve_box_archive_reference()；V20260715232228及V20260715232837 | 装箱导入/编辑/工单、历史归属及关系生命周期验收后再停；本批保留 |
| 混合旧解析 | resolve_archive_id(BAH,SJH,create)；ArchiveRecordMapper/Service、ScanMapper/ScanServiceImpl、ScanDataExchangeService、ArchiveBoxDataExchangeService、DataQualityRepairOrderService | 先拆建档与只读调用；按调用者逐项迁移M1/命令接口；未迁移旧读取不可删除 |
| 历史回填 | backfill_scan_archive_ids(integer,integer)；backend-repo/scripts/backfill-archive-links.ps1、verify-archive-refactor.sql | 停止旧批量写入前核对运维使用、历史续跑、审计及新脚本；保留旧脚本供追溯，生产禁止执行 |
| 九兼容列 | patient_id、patient_name、inpatient_department、device_id、operator_no、archive_date、discharge_date、archive_type、page_count | 先保留冻结值/标签；版本化读取、筛选、导出并完成来源事实对账；最后独立批准前向删除，不改历史Flyway |
| 历史锚点 | source_statistics_id及唯一/FK（V20260723010000延迟约束） | 单独迁移证据与外键；不是第十个业务兼容属性，不可与九列一起直接删除 |
| 旧详情及影像 | ArchiveRecordMapper.DETAIL_SELECT、findById/findByCode，ArchiveRecordServiceImpl、ArchiveRecordController三旧路由 | 保留旧JSON/类型/元数据；新版本显式来源；影像列表仅身份/有效关联，不依赖九属性 |
| 关联工作台 | DataRelationRepository.findArchive/searchByArchiveId/searchByCode/relatedStatistics、DataRelationServiceImpl样本比较、data-relations.ts及页面 | 保留历史标签与样本关系模式；新来源单列显示，禁止候选当权威 |
| 导出 | DataExchangeExportService.exportArchives、DataExchangeController 13列及过滤、前端data-exchange/index.vue与mock | 旧CSV字段/顺序/过滤保留；新版本单独明确来源与筛选语义 |
| 旧视图 | v_archive_summary、v_archive_link_quality；verify-archive-refactor.sql | 迁移实际调用者及运维检查后再决定替换；影像COUNT/SUM不是登记页数 |
| 诊断与原表浏览 | DataQualityServiceImpl.findArchiveCandidates、RecordCatalog、ArchiveReconciliationService及M2/M3/A3字段差异/支持函数、前端ArchiveReconciliationWorkbench | 原表浏览与正式读取分离；M2/M3/A3仍比较九列，不能先删字段；迁移诊断基线并保持隐私 |
| 明确保留 | mr_archive id/bah/sjh/created_at/updated_at、各源ID/原编号/FK、trg_scan_type_version、规范键与身份观察函数、OCR/导出/manifest等独立状态 | 非本轮删除对象；已发布迁移永久保留 |

三旧触发器及其三函数、旧解析函数与回填函数、九列与一锚点是本批明确盘点对象，不等于全部现场依赖。V20260715232228历史MAX回填和COALESCE覆盖须保留历史证据；禁止将冻结兼容值自动回填为当前来源事实。

### 23.2 隔离实测

命令 `python3 scripts/local_backend_verify.py --scope w6-compatibility`。最终PID37705退出0、18.60秒，PG16/Java21。单测40/40、集成14/14（W4解耦6、R3读取6、新增2；新类2.673秒）、脚本8/8，最终失败/错误/跳过0。日志/tmp/mrr-it-3tr_8_zn/maven.log；隔离集群停止清理。首轮AssertJ Map断言API不兼容、次轮隔离MyBatis未配置生产一致的下划线映射，修正测试后完整复验；不修改生产Mapper。复用W4 source-only隔离触发器，实际提交来源更新并在停同步状态读，测试结束恢复原触发器定义，不删除生产迁移。

| 验收项 | 新专项实测 |
| --- | ---:|
| 停同步前九字段MATCH / 后DIFFERENT | 9/9、9/9 |
| 旧详情ID/编号、工作台详情/ID搜索/BAH搜索/SJH搜索、主档CSV | 7/7前后完全相同 |
| 旧影像读取 | 2/2有效影像不变；1失效排除，页值和3、登记页数5 |
| 旧CSV筛选保留／新事实筛选不命中 | 4/4、4/4（关键词、患者编号、类型、日期） |
| 统计来源整行CSV/工作台来源读取 | 1/1、1/1，新事实可见 |
| 来源空值/非法日期 | 2/1，旧值不回填来源 |
| 未关联已有主档/未关联无主档/多观察来源 | 1/1/1 |
| 不可用候选引用抑制 | 3（INVALID_STATISTICS、NO_LINKED_STATISTICS、MULTIPLE_OBSERVED_SOURCES） |
| 主档兼容快照、其余源变化／自动建档 | 0/0 |

已关联整行九属性从旧值更新到新值，主档全字段（含时间及锚点）和其他来源完全不变。M2九差异全部检出，support为NO_SINGLE_SOURCE_SUPPORT_OBSERVED，A3仍SINGLE_SOURCE_CANDIDATE（仅候选非权威），真实内部最小摘要不披露登记字段、前后相同。空字段与非法日期保留来源原状，已有主档未关联来源仅工作台LEGACY_CODE样本可见，正式观察不投影候选；无主档来源不自动建档。增加同规范身份未关联peer后候选抑制，不取首条或MAX作为权威。旧读兼容性通过不代表当前事实一致：四种新值筛选漏命中及九字段过时是**正式停同步阻断项**。尚未验证全部旧HTTP/外部客户端、物理列删除后的SQL依赖、真实规模/实际现场目录、RecordCatalog及质量候选全链路、版本化导出切换。先建立新读版本及双读对账、明确历史冻结语义、医院确认整行权威/过滤迁移，再独立批准停同步及最终退役；不得以CASCADE删除绕过依赖。完整W4/W5/W6仍NO-GO，生产写入冻结，不发布、不部署、不删生产代码、不合并main。

## 24. W6 版本化登记来源读取、筛选与导出隔离候选（2026-12-12）

基线90bfdfbe，实验49a2576a。仅测试代码，复用w6-compatibility专用runner及W4统计来源隔离触发器；ArchiveRegistrationReadV2Candidate默认OFF，无生产Bean/HTTP/迁移/调用者。V2为整行统计来源**候选**，不代表医院确认的权威事实。读取主档身份及A3候选状态，仅SINGLE_SOURCE_CANDIDATE且rule_version=1、来源ID及archive_id匹配时投影九属性；不从主档兼容列、患者来源或其他统计行补值。A3/M3仍依赖旧列进行诊断，此实现不是物理删列方案。日期复用try_parse_date，文本去首尾空格且空白为NULL，页数保持整数；字段顺序明确，主档ID/来源ID字符串。无可用候选仅返回状态及身份，无来源引用/九属性；有筛选则排除不可用记录，禁止先筛选后决定唯一来源。

每次独立只读REPEATABLE READ事务，5秒事务预算、4秒SQL、1秒锁；使用真实MedicalAccess重读合成账号权限system:manage、record:manage、record:read。默认OFF、未登录及护士拒绝。实际权限矩阵、token撤权、行级授权与医疗披露审计仍未验，不作为公开接口。分页正主键有界窗口1–50，额外观察1行判续页；按已观察主档推进游标，而非匹配数，允许空页带续游标；upperId固定范围不是跨页历史快照。先全窗计算整行候选再对九字段精确值、四字段不区分大小写字面关键词、归档日期闭区间筛选；日期/页数精确筛选采用规范字符串，组合条件AND。不复制旧CSV隐含模糊语义、不宣称全局搜索或性能已验。V2 CSV每页16列，含版本/来源语义/身份/候选状态/来源ID及九字段，导出返回与同次查询一致的Page，复用既有表格公式保护并转义引号、逗号及换行。旧13列CSV及其筛选不变；导出不是来源确认或可导入契约。

命令 `python3 scripts/local_backend_verify.py --scope w6-compatibility`，PID38487退出0，18.17秒，Java21/PG16。单测40/40、集成17/17（既有14、新增3，兼容实验类5项共2.789秒）、脚本8/8，失败/错误/跳过0。日志/tmp/mrr-it-hr7u5zg3/maven.log，隔离集群已停止。

| 新专项实测 | 结果 |
| --- | ---:|
| 九字段整行读取/CSV逐值对账 | 9/9 |
| 精确新值命中/旧值排除 | 9/9、9/9 |
| 四字段关键词新值命中/旧值排除 | 4/4、4/4 |
| 归档日期范围新值命中/旧值排除 | 1/1、1/1 |
| 读取/导出筛选成对断言 | 28组（14新值、14旧值） |
| NULL/空白不回填 | 4 |
| 无效日期/无关联/多观察来源抑制 | 3 |
| 稀疏游标分页/空页 | 3/2 |
| 默认OFF/匿名/护士拒绝 | 1/1/1 |
| CSV公式及引号逗号安全/非法输入拒绝 | 2/3 |
| 旧读取变更/自动建档 | 0/0 |

先停同步再更新来源九字段，V2从同一行读出新值（归档原字符串2026/1/1规范为2026-01-01），V1旧结果及主档/其他源全字段不变。无效日期整行候选抑制；无关联及同身份未关联竞争行不能靠筛选规避歧义；两个空页可继续至第三个匹配主档。测试为静态合成窗口内的跨调用对账，未证明跨请求同快照、并发更新稳定性、全库索引检索/全量导出、缺失或负主键覆盖、用户角色及正式披露审计。当前仅每页候选值可用性与过滤对账，正式接入须版本化API/前端、范围及性能验收、来源确认与独立审批；正式停同步/删列继续阻断。完整W4/W5/W6仍NO-GO，生产写入冻结，不发布、不部署、不合并main。

## W3/G04 独立审计锚点持久化补证（2026-12-12）

[独立审计锚点持久化补证](audit-anchor-persistence-20261212.md)：9fcdd493，16/16单测、22/22集成（新增2）、Runner8/8；2账本、10非创世检查点、协调重写/截断2/2检出、4子JVM崩溃、4事件覆盖补齐、6幂等重放、未锚定事件0；仅同宿主受控文件锚点，异地主机/独立权限/可信单调基准/真实断电与锚定前尾部仍待，正式门禁及NO-GO不变。

## W3/G04 异地锚点Mock隔离补证（2026-12-12）

[异地锚点Mock隔离补证](audit-remote-anchor-20261212.md)：fc1109c4，16/16单测、24/24集成（新增2）、Runner8/8；2账本，12权限拒绝、4 CAS冲突、2远端回滚/2分叉/2协同回滚/2错误扩展检出；2断网失败后8事件补锚、2确认丢失后4事件见证对账、未锚定0；同宿主回环Mock，真实异地权限、可信见证、签名/WORM、跨主机及长期积压仍待，正式门禁及NO-GO不变。

## W3/G04 签名/WORM锚点候选隔离补证（2026-12-12）

[签名/WORM锚点候选补证](audit-signed-worm-anchor-20261212.md)：de94d933，16/16单测、25/25集成（新增1）、Runner8/8；2账本6签名锚点、2授权轮换、旧2新4签名复验、4同名创建冲突、6幂等无新增、8文件/证书篡改或缺失拒绝、未锚定0；仅本机追加式Mock，真实WORM、签名HTTP接入、密钥托管/撤销及可信见证仍待，正式门禁及NO-GO不变。

## W3/G04 密钥泄漏恢复隔离补证（2026-12-12）

[密钥泄漏吊销与新信任根恢复补证](audit-key-recovery-20261212.md)：49683d6d，16/16单测、26/26集成（新增1）、Runner8/8；2账本2吊销、2历史可信/4隔离、8不确定历史事件不自动采信、2新根/2新锚点、6旧入口及2回退拒绝、6幂等无新增；仅本机候选，真实吊销传播/独立权限/HSM/WORM与授权根自身恢复仍待，正式门禁及NO-GO不变。

## W3/G04 跨节点吊销传播与失联隔离模拟补证（2026-12-12）

[跨节点吊销传播与失联隔离模拟补证](audit-node-revocation-20261212.md)：12419284，16/16单测、27/27集成（新增1）、Runner8/8；2账本6逻辑节点、2吊销/2恢复、12陈旧世代/8失联/6未同步拒绝、4权威重建拒绝、2新锚点、8幂等无新增；仅单JVM在线权威围栏Mock，真实跨主机、节点身份及权威高可用/恢复待验，正式门禁及NO-GO不变。

## W3/G04 节点双向认证与权威故障转移Mock补证（2026-12-12）

[节点双向认证与权威故障转移Mock补证](audit-node-identity-20261212.md)：d44a27a3，16/16单测、28/28集成（新增1）、Runner8/8；2账本4客户端/4权威逻辑身份、4故障转移、54拒绝（含8旧权威、4竞争、6节点撤销）、4幂等无新增；仅单JVM双向持钥证明及存活共享协调者围栏，真实TLS/PKI、跨进程共识、协调者灾难恢复仍待，正式门禁及NO-GO不变。

## W3/G04 多进程选主与持久任期崩溃恢复补证（2026-12-12）

[多进程选主与持久任期崩溃恢复补证](audit-term-election-20261212.md)：c6cb2d67，16/16单测、29/29集成（新增1）、Runner8/8；2账本16子JVM、2轮竞争/4败者、2强杀/2提交前回滚/2提交后确认丢失对账、两账本任期1→2→3、4旧任期拒绝、6效果及12事件对账；单PG权威模型，真实多副本共识、网络分区和PG高可用仍待，正式门禁及NO-GO不变。

## W3/G04 三副本多数派分区与恢复对账Mock补证（2026-12-12）

[三副本多数派分区与恢复对账Mock补证](audit-quorum-partition-20261212.md)：adb2938c，16/16单测、30/30集成（新增1）、Runner8/8；2账本6逻辑副本、4次2:1/2次全隔离、8无多数派拒绝、2确认丢失恢复、4分叉清除、8逻辑提交/24副本记录/16事件对账；单JVM确定性Mock，真实多副本持久共识、异步网络及故障恢复仍待，正式门禁及NO-GO不变。

## W3/G04 异步乱序与非对称分区Mock补证（2026-12-12）

[异步乱序与非对称分区Mock补证](audit-async-quorum-20261212.md)：b430c534，16/16单测、31/31集成（新增1）、Runner8/8；2账本6逻辑副本、4单向链路故障、8延迟检查/6丢弃/12陈旧消息拒绝、8重复追加/确认、2未达多数派提交阻断、18副本记录/12事件对账；首轮测试预期错误修正后复验通过，真实异步网络与持久共识仍待，正式门禁及NO-GO不变。


[PG16高可用隔离演练](postgres-ha-rehearsal-20261212.md)：0658784b，原生PG16两轮退出0（不累计），回放延迟171048字节/1000行、实际联锁4拒绝+未知围栏条件1拒绝、2备库写拒绝/1旧端点拒绝、1次提升时间线2、1100及1300行摘要一致、1次新备库重建、切换窗口0.439秒、最终数据目录/socket残留0；仅同宿主受控停机，真实分区/独立fencing/自动故障转移与业务连接池仍待，正式门禁及NO-GO不变。


[PG16强杀自动故障转移与RPO/RTO隔离演练](postgres-failover-rpo-rto-20261212.md)：256cf19f，两轮退出0（不累计），最终2次SIGKILL/2自动提升、2在线围栏拒绝、1零丢失/1超预算拒绝、2旧端点拒绝及2新主写入；追平200/200行无损、RTO代理0.409秒；断开WAL传输200→100行、丢10已确认事务/100行、18528字节、确认跨度0.787秒/故障时保留年龄0.913秒、RTO代理0.477秒；4实例目录清理、数据/socket残留0。仅同宿主已知LSN及显式合成容损策略，真实仲裁、独立fencing、未知提交与应用恢复仍待，正式NO-GO不变。


[PG16同步复制零丢失及备库降级隔离验收](postgres-sync-replication-20261212.md)：ca789747，两轮退出0（不累计），最终1严格SyncRep等待0.525秒、1显式local降级10行/潜在WAL差10800字节、恢复确认0.829秒；恢复同步49提交后1强杀/1提升，160行及1200计数更新零丢失，RTO代理0.398秒、残留0；pgbench local/on各600事务，中位平均延迟0.060→0.081ms（+35%），中位TPS16537→12321（-25.5%）。仅同宿主远端flush、显式事务降级，不代表生产RPO及吞吐，正式NO-GO不变。


[PG16降级双重故障与备份恢复隔离演练](postgres-double-fault-backup-20261212.md)：0e446a90，第四轮退出0/9.79秒（前三轮失败保留），8笔降级确认/80行，陈旧备库缺80行/23376字节且严格拒绝提升；1笔严格未确认事务经冷副本核实本地存在（181行），未自动纳入备份恢复；双备份恢复100/150行、缺80/30行，事件1/6对账、损坏拒绝1、新实例可写1，恢复对账0.051/0.050秒，演练2.279秒，残留0。SyncRep孤儿仅本机私有进程精确身份处置，非生产围栏；正式NO-GO。


[PG16 PITR及WAL归档隔离演练](postgres-pitr-20261212.md)：344bfecf，两轮退出0，最终4.22秒；5 WAL段80MiB、基础备份校验2/2、误操作前后恢复120/90主记录及120/90关联、2/3事件，恢复30主记录及30关联、纠正10字段、后续5正常新增不纳入两恢复点，耗时0.567/0.580秒，只读拒绝2、未来及缺段拒绝各1、归档摘要一致、残留0。单机受控归档与整库恢复非生产选择性回滚，正式NO-GO。
