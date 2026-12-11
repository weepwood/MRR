# R5-A 历史异常治理覆盖盘点与后续收口

2026-12-10；integration/local-development，HEAD d4d6e480，含其他未提交候选。此处R5-A为主档统一治理路线，不是data-governance-census-20261209.md旧R5普查接口批次。承接R4-D G01–G08及LC/LD门禁。真实PG暂缓；仅静态核对，不启动普查或自动任务，不读取真实医疗数据，不改变执行条件。

## 1. 已有机制与真实覆盖边界

| 机制 | 当前覆盖 | 边界及处理 |
| --- | --- | --- |
| ScanCensusService / scan_link_census_v1 | 固定扫描PK上界、1..1000行批次、游标与异常分类/计数同事务推进；一项开放任务、暂停/恢复/取消、修订控制 | 规则1逐批观察，不是全库同一快照；只持久化异常明细，不保存每个正常/失效行的身份证据；不以COMPLETED证明当前全量正常 |
| ShelfCensusService | 指定正数上架号区间及7维证据、分批检查点 | 区间规模与行数不同；登记未知、未观察、确认空号分开，未观察到不等于遗失 |
| CensusExecutionGate / CensusAutoWorker | 已有统一批次准入、持久冷却、自动执行及失败退避 | 现场容量、实际开关及调度负荷未验收，不新建执行器 |
| CensusQueryService / CensusWorkbench / CensusShelfGroups | 两类任务、分类汇总、异常游标及上架号归集、当前候选定位 | observed_shelf=NULL为旧任务未归集，0为无法安全归集；归集非病案主键，不能跨任务相加或自动定位唯一病案 |
| CensusReviewService / CensusReviewDialog | 每项历史观测按job/entity独立追加版本事件，OPEN/CONFIRMED/DEFERRED，复核确认/暂缓/重开 | 不支持RESOLVE，不继承其他任务；确认仅历史观察。事件外键阻止普通清理已引用观测，保留策略待确认 |
| CensusRecheckService | 指定历史异常PK/上架号，当前单条只读复验，输出历史与当前对照 | SAME_SHELF_OBSERVED不证明完整住院身份；CURRENT_LINK_MATCH不等于修复完成；当前结果不持久化，不覆盖历史 |
| CensusRepairController / DataQualityRepairOrderService | 完成规则1扫描普查、历史UNLINKED、复核确认及正观测上架号、当前仍未关联、当前候选和确认令牌，复用原工单 | 只支持受限SCAN申请，非任意解绑、重关联、建档或统计修复；实际权限/执行门禁仍冻结；CensusReviewDialog和census.ts未发现申请预览/提交调用 |
| DataQualityServiceImpl / DataQualityCheckCatalog | 18项规则，分规则计数与有界样本存储，运行与失败/取消状态、指标 | 不同分母/计量单位/时间范围，非全量异常案件库；分规则count和sample不同语句，原子保存不是同一观察快照 |
| QualityCaseReviewService | 采样异常按entity_type/entity_id/check_code稳定键、版本与事件、当前复验 | 只针对既有支持的采样异常；新样本不自动继承已复核事实；与普查事件不同来源，不能伪造issue/run复用 |
| ArchiveReconciliationService / ArchiveReconciliationWorkbench | MASTER、STATISTICS、BOX、PATIENT按固定上界与PK游标逐页当前对账，已有M1/M2/P1规则、统计候选与融合预演 | 每页当前观察，不是持久化历史全量任务；无SCAN全量M1证据；不建立/确认权威关联 |

源码依据：上述Java类、V20261209220000__scan_census_checkpoint.sql及后续普查迁移、V20261210030000—V20261210110000相关迁移、前端data-relations组件及census.ts；既有文档data-governance-census-20261209.md记录历史隔离PG/Mock浏览器验收，仅对应当时版本，不视为当前树新通过。

## 2. 异常类型与治理入口

| 异常类型 | 可复用入口 | 下一步 |
| --- | --- | --- |
| 有效扫描无FK | 扫描普查UNLINKED、估算规则及样本、历史复核/当前复验 | 受限工单候选；禁止自动关联 |
| 已关联但错误目标、编号冲突或孤立FK | LINKED_WRONG_TARGET / LINKED_CODE_CONFLICT / ORPHAN / LINKED_UNVERIFIED | 保留现有观察，交R4身份更正/解绑门禁 |
| 无候选、多个候选、编号不足 | 扫描candidate_state、M1主档对账 | 独立当前核实；不自动建档 |
| 主档重复及低位隐式冲突 | M1主档诊断、旧DUPLICATE_SJH规则 | M1覆盖跨模式；旧规则只显式SJH，不能替代 |
| 统计/装箱关联异常 | M2逐页对账、旧缺关联/错配规则 | 候选/字段差异与权威分开；仅既有正常BOX工单支持范围 |
| 患者住院关联不足或冲突 | P1患者对账、专用材料复核 | 不把同BAH多主档正常多次住院当错误；患者执行未验收 |
| 登记空号、未知及观察覆盖不足 | 上架号普查、登记事件 | 仅权威登记能确认分配或空号；不自动填号 |
| 影像页值、元数据、疑似重复 | 旧质量规则、Manifest | 页值语义、重复文件与实物缺失分别核实；不自动删图 |
| OSS状态、日志及文件验证异常 | 旧迁移质量规则、现有OSS诊断/Manifest | 迁移成功不等于验证成功；来源、文件及归属独立 |
| 历史复发/当前状态变化 | 普查复验、QualityCaseReviewService、工单复发 | 当前同号不足以合并历史；跨任务归并待证据合同，不新建案件引擎 |

## 3. 已有18项质量规则的计量口径

以下为DataQualityCheckCatalog当前源码分类，不改变code或历史结果。

| 规则 | 计数对象与范围 |
| --- | --- |
| SCAN_CODE_BLANK_RECENT | 最近50万ID窗口扫描行，BAH/SJH均空；未限制有效标志 |
| HIGH_BAH_WITHOUT_SJH | 主档行，高位且SJH空 |
| SCAN_PAGES_INVALID_RECENT | 最近50万ID窗口扫描行，pages空或非正；未限制有效标志 |
| SCAN_FILE_METADATA_MISSING_RECENT | 最近50万ID窗口扫描行，文件名/目录空；不代表文件缺失 |
| SCAN_ARCHIVE_LINK_MISSING_ESTIMATED | pg_class.reltuples×pg_stats.null_frac的所有扫描行估算，与最近窗口有效未关联行数取较大值；统计缺失返回NULL导致检查失败 |
| SCAN_ARCHIVE_LINK_MISMATCH_RECENT | 最近50万ID窗口有效关联扫描行，只比较双方非空编号，INNER JOIN不观察孤立FK |
| STATISTICS_ARCHIVE_LINK_MISSING | 未关联统计行 |
| STATISTICS_ARCHIVE_LINK_MISMATCH | 已匹配主档的统计行，双方非空编号差异 |
| STATISTICS_ARCHIVE_WITHOUT_SCAN | 已关联统计行对应主档无有效关联扫描；多条统计可能重复计同一主档 |
| BOX_ARCHIVE_LINK_MISSING | 未关联装箱行，包含不同盘点状态 |
| BOX_ARCHIVE_LINK_MISMATCH | 已匹配主档的装箱行，双方非空编号差异 |
| DUPLICATE_SJH | 规范显式SJH重复组中超出首条的行数之和；样本每组代表行；不含低位隐式键 |
| PATIENT_ARCHIVE_AMBIGUOUS | BAH比较键匹配多主档的患者行；不考虑当前患者SJH/外键，合法高位多住院也可能命中 |
| MIGRATED_WITHOUT_OSS_URL | 最近50万扫描ID窗口符合迁移状态集合且OSS地址为空 |
| MIGRATION_SUCCESS_UNVERIFIED | 最近50万迁移日志ID窗口成功类状态且verified_at为空的日志行 |
| MIGRATION_SCAN_ORPHAN | 最近50万迁移日志ID窗口找不到scan的日志行 |
| DUPLICATE_SCAN_PAGE_RECENT | 最近50万ID窗口有效关联扫描按archive_id/filename/pages分组的超额行数；样本每组代表行，疑似重复非同内容证明 |
| ARCHIVE_BOX_EXCEPTION | 非NORMAL装箱记录行；非物理病案缺失总量 |

executeRun逐条执行count和sample查询，sample-limit默认200、约束1..1000，结果原子保存；issue_count=0时不取样。total_issues/critical_count/warning_count为规则计数之和，不是去重病案数或当前真实异常行数。窗口由MAX(id)-500000决定，不是最近50万条或自然时间；存在ID空洞及不同语句时点。估算指标不可计算时当前整次运行失败，不能把未知展示成零。重复组代表样本数不必等于超额行数。R5-B优先检查现有前后端对这些口径的说明与历史/当前状态隔离，R6再处理业务公式、成本和索引；不静默重定义旧检查或历史记录。

## 4. 普查规则版本差异与稳定案件边界

scan_link_census_v1用数字字符串及长度推导shelf_key，未完整限制正数与bigint上界，M1另有INVALID_CODE及完整身份/仅SJH状态。observed_shelf归集函数对正数/上界有额外限制，0表示不能安全归集，不能反向证明v1的LINKED_MATCH具备M1的完整身份。正常/失效行未保存明细，不能由历史聚合补出完整身份指纹。任务固定upper_id仅限制范围，各批次间源可变化；不把processed与当前总行数计算准确百分比，不能证明已遍历期间新增/移动/更新的全部行。保留v1及既有复核、工单来源，不在原函数或历史任务上静默重新分类。未来如确需规则2先走R1/R2真实PG、规则及负载门禁；当前不新增扫描任务版本。

跨任务只凭scan_id、observed_shelf或BAH/SJH归集均可能遇到编号重用、来源替换、身份变化、异常分类变化。稳定案件至少需要可验证的源身份/版本与异常规则、历史观察引用、当前复验、明确归并和重开规则；当前证据不足。QualityCaseReviewService既有稳定键适用于限定采样来源，不能直接把普查观测当作同一个issue/run。CONFIRMED/DEFERRED/OPEN、工单APPLIED/VERIFIED及当前复验状态分开；不自动标RESOLVED，不将缺少新样本当解决。历史记录和已交付披露不能靠删除事件抹除。复核引用的观测、工单及审计保留需医院授权政策，不制定任意保留时间。

## 5. 后续顺序与冻结

R5-B先做已有工作台的口径与状态语义核查（18规则、两类普查及历史复验，优先可独立测试的展示/说明修复），若源码已准确直接引用，不重复建设。R5-C梳理既有普查工单申请前端缺口与证据连续性：申请入口虽已在后端，但真实工单候选/M1差异与R4-G03/G04/G07仍未验收，不启用或提前接入可执行申请；优先设计安全导航/只读信息及既有复核与工单的验收清单。R5-D收口历史保留、容量及跨任务复发验收要求，然后R6口径/性能专项。若没有独立可安全改善的代码，完成静态清单后直接收口，不堆叠无调用层。R1/R3正式写入/读取切换、R4解绑/重关联/删除及R7实际发布继续冻结。

本轮仅源码与已有验收记录核对；未查询数据库、未确认当前真实异常数量、未运行单测或启动任务，未新增运行时代码/迁移、未提交/推送/发布。文档结构覆盖及git diff --check不是运行时验收。


## 6. R5-B 工作台规则计数、样本与历史状态语义治理（2026-12-10）

前端新增实际被工作台调用的quality-observation-semantics.ts，18项规则的计量说明与DataQualityCheckCatalog代码逐项核对一致。保留旧规则code/名称/SQL/历史结果，未知未来规则显示口径未确认，不推断计数单位。规则表及总览增加范围说明：50万ID窗口、行数与超额组计数、估算混合口径、合法同BAH多住院、元数据非文件缺失等。

- 顶部严重/警告规则计数只在SUCCESS批次且返回安全非负整数时显示实际数；PENDING/RUNNING/FAILED/CANCELLED等批次默认零不视为观测；缺失或非法计数显示未知。成功观察到零保持零。明确latestRun=null不回退旧概览结果；旧响应缺字段亦不猜测。刷新失败可保留已取得历史数并说明不代表当前结果。规则表保留未完成批次已保存的部分观察，不把它们当完整汇总。
- 样本数标记为保存样本数/已加载样本，说明客户端最多请求300项、无样本不等于无异常，保留筛选、失败重试及权限失效清理。未改变API、分页、样本查询及历史数据。旧规则计数与样本查询非同一快照仍待R6审查。
- 历史影像普查的verifiedCount改标规则匹配行，不称身份已验证；inactiveCount改标失效标志行，不表示文件损坏。异常观测行和任务完成均保留历史时间边界，LINKED_MATCH标规则关联匹配。当前复验说明沿用历史规则1、不能证明完整身份、不自动修改复核状态。未改变状态枚举、规则版本、任务或工单执行条件。

验证：18/18规则说明静态对照；前端7文件59/59（新增5项，纯语义3项、页面2项），变更范围ESLint、vue-tsc、git diff --check通过。首次ESLint导入排序和单测文案断言差异已修正，最终日志/tmp/mrr-r5b-semantics-final.log；既有组件stub警告仍存在。独立9179端口Mock Chromium共10/10（9业务+1预热，/tmp/mrr-r5b-semantics-e2e.log），覆盖普查筛选/批次、归集、历史复核、权限拒绝、当前复验、样本筛选、刷新失败/恢复/拒绝；同步更新两处空样本E2E断言。浏览器为合成Mock数据，不等于真实HTTP或现场视觉/性能验收。Vite旧配置兼容提示保留。无后端、SQL、迁移、真实数据库、执行开关修改，未提交/推送/发布。

下一阶段R5-C：复核与工单来源连续性、已有前端导航及历史证据衔接的审查；不提前接入可执行普查申请，不引入新的案件管理系统。R5-D保留、容量、跨任务复发验收收口，真实执行门禁保持冻结。


## 7. R5-C 历史复核与工单来源衔接（2026-12-10）

现有CensusRepairController及DataQualityRepairOrderService.previewCensus/proposeCensus按已完成规则1扫描普查、历史UNLINKED、正观测上架号、最新CONFIRMED事件、当前未关联与双重候选检查限定范围。确认令牌绑定job/scan/复核事件及版本/上架号/源版本与指纹/目标ID及指纹，申请重新核对，活动工单唯一性与申请审计保留。审批与执行的recheck比较当前最新确认事件ID与工单绑定ID，并重检候选；重新核实再确认也可能使原证据失效。不是完整M1身份、医院权威材料或正式关联授权；R4的竞争、来源完整性及实际执行门禁仍适用。未新增或调用普查申请预览/提交API。

RepairOrderPanel复用已有CensusReviewDialog提供只读来源追溯；审计详情展示原工单绑定的任务ID、影像行ID、复核事件ID，任务及事件保留正bigint规范字符串。仅完整一致的mr_scan来源、issueId=null、正int scanId与entityId一致、两项有效引用可定位；不完整或异常来源仅提示待核实，不生成跳转。普通质量工单和患者专用工单继续原逻辑。切换工单、刷新审计、会话变更或来源访问拒绝时清除旧弹窗，访问拒绝沿用工单清理。只读弹窗复用现有权限、历史读取及可选当前复验，不允许确认/暂缓/重开；即使服务端返回writable=true，前端也隐藏操作并拒绝写入方法。重新加载复核首屏时清除旧当前复验。既有普查入口的复核操作不变。

现有CensusReviewContext.Event仅含revision/status/actorId/occurredAt，未返回事件主键；因此追溯入口只能定位对应job/scan观测和最新复核及分页历史，不能声称已找到绑定event本身或证明原审批仍有效。原工单事件引用不被最新复核版本替换。正式精确事件追溯如有业务需要，再评估最小读取投影及权限审计；不为此增加接口。前端引用形状验证不是服务器授权检查；本轮不修改后端、SQL、权限、修复执行条件或历史数据。

验证：7文件61/61（新增2项，来源大整数/只读弹窗/切换关闭及异常引用拒绝）；Mock Chromium 4/4（3业务+1预热，独立9181端口），新增实际只读来源弹窗用例（服务端writable=true仍无写入按钮、零POST），原普通工单与普查当前复验回归；变更范围ESLint、vue-tsc、git diff --check通过。首次lint顺序/格式及测试stub布尔值传递断言已修正，显式传入true。日志/tmp/mrr-r5c-origin-final.log、/tmp/mrr-r5c-origin-e2e.log；旧Vite兼容提示和组件stub警告保留。没有真实HTTP、数据库或医疗权限实际验收，没有提交、推送、发布。

下一阶段R5-D收口历史保留、容量与跨任务复发边界，先核对既有清理、保留策略及外键约束，不新增自动删除或清洗任务。之后进入R6统计口径与查询性能，R1/R3正式切换、R4操作及R7发布继续冻结。


## 8. R5-D 历史保留、容量与复发治理收口（2026-12-10）

本轮静态核对现有清理、前向迁移外键、案件复验与工单复发。未连接数据库；以下为源码契约，不代表已部署配置、实际行数或实测容量。

### 8.1 保留依赖与现有清理行为

| 数据类别 | 现有保留边界 | 后续决策 |
| --- | --- | --- |
| mrr_data_quality_run / check_result / issue | DataQualityServiceImpl.cleanupExpiredRuns 在成功批次后尽力执行；默认90天、最小7天，按started_at取最多100批；排除受管理的PENDING/RUNNING/CANCEL_REQUESTED。子结果及样本ON DELETE CASCADE；清理预算最多3秒且受剩余任务预算限制 | 技术默认不是医院法定保留期限；100批不等于100行，评估级联规模和失败积压；是否保留被引用样本须独立批准 |
| mrr_quality_case_review / event | 案件稳定键entity_type/entity_id/check_code，事件FK引用案件；issue_id/run_id为逻辑引用，不阻止样本过期 | 原样本缺失可返回EVIDENCE_UNAVAILABLE，事件仍在；不得把失去证据当已解决；不声称历史完整可恢复 |
| mrr_data_quality_repair_order / event | 普通issue_id逻辑引用；event与reopened_from为工单FK；普查来源另有复合FK；患者材料另有专用绑定 | 普通工单可能在样本过期后保留指纹/审批及审计但失去原样本；当前recheck不重新查原普通issue。需明确继续执行/复验与长期证据保存合同，不能仅凭引用存在认定证据仍在 |
| mrr_scan_census_job / issue / category / shelf | 明细、分类及归集表均FK指向任务（默认NO ACTION）；每次任务保留自身观测；未发现普通自动清理入口 | 保留已确认/被引用观测与必要规则/汇总，先确认政策与容量；不按完成时间直接删除任务 |
| mrr_shelf_census_job / observation | 每个任务区间最多100000号；观察行FK指向任务 | 正常、未知及异常均是观察证据，不将未观察当缺失；重复区间任务不覆盖原记录 |
| mrr_census_review_event | 复合FK指向扫描异常或上架号观察；语句级触发器拒绝UPDATE/DELETE/TRUNCATE；普查工单再引用事件及观察 | 不能直接套用普通质量批次TTL或关闭不可变约束；保留政策需兼顾引用、审计及恢复 |
| 患者材料及撤销、登记事件 | 独立专用材料引用、撤销和追加历史；沿用R1/P1权威证据边界 | 不因任务结束或普通样本过期删除；实际保留由医院批准 |

证据：V20260715113552 baseline、V20261125101000/104000/112000、V20261209210000/220000、V20261210010000/030000/040000/050000、V20261210130000及后续患者执行迁移；DataQualityServiceImpl.cleanupExpiredRuns、QualityCaseReviewService、DataQualityRepairOrderService。其他访问日志、状态监控、外部会话和导出文件各有独立清理策略，不套用到医疗关联证据。application.properties默认关闭数据质量检查且cron为-，实际开关及保留配置未知。

重点风险：普通质量批次清理可使原样本逻辑引用不可解析，这与已有设计允许样本过期一致，并非已证明的生产故障。QualityCaseReviewService.evidence会返回404（异常不存在或样本已清理），recheck以LEFT JOIN明确返回EVIDENCE_UNAVAILABLE，前端已有对应说明，QualityCaseReviewPostgresqlIT已有原样本缺失反例。普通工单后续依赖保存的源/目标指纹与当前事实，不能宣称与原样本同等可追溯。未来在批准保留策略后评估选择性保留被引用批次或最小不可变证据归档；二者均需处理删除与申请/复核并发、敏感信息最小化、容量和恢复。现在不改变清理SQL、不加外键、不关闭既有保留机制、不补造原样本。

### 8.2 容量评估方法（仅数量模型）

- 扫描普查：每次异常明细数等于该任务anomaly_count；正常与失效标志行不逐行保存。以约3000万源行为规模假设，异常率0.1%/1%/5%分别产生约3万/30万/150万异常明细；如果重复10次且比例不变，分别约30万/300万/1500万历史明细。非当前实际异常率。还需计入PK、link/candidate/shelf索引、分类和上架号归集、复核事件、WAL、备份及临时空间。
- 上架号普查：每次最多10万观察行，实际为已处理号数；重复10次满区间最多100万观察行。不能与扫描行数或病案数相加解释。
- 普通质量检查：18规则×默认200样本上限=每次最多3600样本；若每天一次且90天均执行并清理及时，数量情景为约32.4万样本，另有1620规则结果和90批次。最大配置1000样本时每次最多18000样本；多次运行、失败积压、历史规则差异和被引用证据保留都会改变数量，90天不等于硬容量上限。一次清理100批的级联规模可能远大于100条，须测实际批次及锁/WAL成本。
- 已有DatabaseMonitorService.getLargestTables使用pg_total_relation_size、pg_relation_size、pg_indexes_size、n_live_tup/n_dead_tup、autovacuum/analyze；优先复用监控和获准的只读目录观察，记录每类表、索引、TOAST及增长趋势，避免新建全表COUNT采集器。n_live_tup等为统计估算；最大表列表有100项上限，未出现不代表不存在。
- 实测时按隔离库代表性夹具测量增量总空间/新增观测、索引比例、批次耗时和WAL，再估算保留周期；物理空间还受行宽、膨胀、并发和压缩影响，不将固定字节/行估计作为容量结论。清理后空间可复用，不保证文件立即缩小。先给容量与告警阈值验收，不自动清理或执行VACUUM FULL。

### 8.3 跨任务复发边界

普通SCAN/BOX工单已支持真正复发：当前源仍未关联，前工单VERIFIED，新异常来自复验后开始的成功批次，类型/源ID/规则吻合，旧工单SUPERSEDED及事件与新申请同事务，新工单独立审批。不能由单纯缺少样本、旧任务再次确认或工单已取消触发复发。普查工单明确不自动重开/替代已有活动工单；不同任务CONFIRMED不继承，当前复验不修改历史。患者材料继续独立，不用通用复发逻辑覆盖。

跨任务稳定来源ID并非完整版本证据；样本原值、规则版本、源替换和编号重用、当前外键及候选域可能变化。保留原证据、明确新观察与前序关系，不自动合并相同上架号/scan_id，不新增通用案件引擎。R5-C只读追溯入口不证明已经定位绑定复核事件，历史样本过期也不应自动跳转至其他任务的同号记录。

### 8.4 后续真实验收（HD01–HD08，设计，均未专项实跑）

| 编号 | 验收主题 | 必要证据 |
| --- | --- | --- |
| HD01 | 普通质量样本保留及过期 | 隔离环境中批次级联边界、仍有引用时的现有行为、404/EVIDENCE_UNAVAILABLE及历史审计；医院批准保留合同 |
| HD02 | 清理与申请/复核并发 | 独立连接检查样本引用变化、事务回滚、原工单继续/拒绝的批准策略；不伪造原证据 |
| HD03 | 普查引用与不可变事件 | 真实FK、复核事件不可变、工单复合引用、历史任务可追溯；不绕过约束 |
| HD04 | 规模与增长 | 代表性扫描异常率/上架号区间/任务频率下表和索引增长、WAL、备份恢复成本 |
| HD05 | 清理预算及运行压力 | 当前100批上限及3秒剩余预算、积压、锁、失败恢复、监控；不承诺硬I/O上限 |
| HD06 | 普通工单复发 | 新成功批次始于旧复验后、当前未关联、版本及新独立审批；原事件和前序保留 |
| HD07 | 跨普查任务与规则版本 | 同ID/同号但源或规则变化、重复任务不继承复核、当前观察与历史独立 |
| HD08 | 保留政策及发布 | 经批准的保存期限、法律/医疗审计、最小证据、备份恢复及权限、实际容量阈值、失败停步策略 |

复用QualityCaseReviewPostgresqlIT、DataQualityRepairOrderPostgresqlIT、既有普查与复核集成测试及R4 G01/G03/G07/G08门禁；当前不执行任何PG清理或测试、不增加数据库迁移或定时任务。R5-A—D本地治理收尾，R5-B/C界面已有定向测试通过，真实数据库及保留策略仍待验收。下一阶段R6-A先盘点统计指标所有权、计算粒度与查询路径、现有索引和监控，区分登记页数/有效扫描行/页值/已验证文件、估算与准确值；不直接改SQL公式或索引，避免未验收的性能回归。R7真实验收与字段精简继续冻结。

本轮只更新专项文档及ROADMAP，静态覆盖检查与git diff --check，不修改运行时代码、不运行测试、不执行真实数据查询、清理、提交、推送或发布。
