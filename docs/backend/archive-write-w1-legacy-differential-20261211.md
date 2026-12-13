# W1 旧写差分隔离实测（第一批）

2026-12-11；基线6a245156，工具1c528682；P1、潜在P0影响。仅原生PG16独立合成库、Java21，执行 `python3 scripts/local_backend_verify.py --scope w1-legacy`。PID83428退出0，28.60秒，66/66单测、146/146集成（新增实验4、既有142），零失败/错误/跳过；/tmp/mrr-w1.JLPjBJ/verify.exit、/tmp/mrr-it-e4m6_vth/maven.log。隔离集群已停止清理。没有真实病案、外部医院访问、生产逻辑修改或开关开启。实验通过表示已验证预期或复现风险，非安全通过。

## LC14 同夹具差分及三源真实触发器

每例独立事务回滚，原约束/触发器保留；实际旧resolve_archive_id(create=false)、实际工单私有uniqueCandidate方法（反射构造合成Source，以真实JDBC查询，不代表完整工单审批/执行）、实际M1解析；每源独立重建夹具后INSERT RETURNING FK，统计新建主档数量与插入后M1状态。A/B为合成既有ID，NEW为新增，NONE无关联，REJECT为工单候选冲突；三源格为最终关联/新主档数/插入后解析状态。42组真实触发器均执行成功；不是42项安全通过。逐组记录实际结果如下。

| 用例 | 旧解析 | 工单候选 | M1/目标 | scan | box | statistics | 风险 |
|---|---|---|---|---|---|---|---|
| LC01 | A | A | UNIQUE_MATCH/A | A/0/UNIQUE_MATCH | A/0/UNIQUE_MATCH | NEW/1/AMBIGUOUS | P0潜在：统计无SJH新建导致歧义；扫描/箱正常 |
| LC02 | NONE | A | UNIQUE_MATCH/A | NONE/0/UNIQUE_MATCH | NONE/0/UNIQUE_MATCH | NEW/1/AMBIGUOUS | P0潜在：统计新建规范重复；扫描/箱漏关联P1 |
| LC03 | NONE | REJECT | UNIQUE_MATCH/A | NEW/1/AMBIGUOUS | NEW/1/AMBIGUOUS | NEW/1/AMBIGUOUS | P0潜在：三源均新建重复 |
| LC04 | A | A | CODE_CONFLICT/NONE | A/0/CODE_CONFLICT | A/0/CODE_CONFLICT | A/0/CODE_CONFLICT | P0潜在：三源接受非法低位身份 |
| LC05 | A | A | CODE_CONFLICT/NONE | A/0/CODE_CONFLICT | A/0/CODE_CONFLICT | NEW/1/AMBIGUOUS | P0潜在：扫描/箱接受矛盾身份，统计新建 |
| LC06 | A | A | AMBIGUOUS/NONE | A/0/AMBIGUOUS | A/0/AMBIGUOUS | NEW/1/AMBIGUOUS | P0潜在：跨模式歧义仍关联/建档 |
| LC07 | B | B | AMBIGUOUS/NONE | B/0/AMBIGUOUS | B/0/AMBIGUOUS | B/0/AMBIGUOUS | P0潜在：三源接受歧义目标 |
| LC08 | A | A | AMBIGUOUS/NONE | A/0/AMBIGUOUS | A/0/AMBIGUOUS | A/0/AMBIGUOUS | P0潜在：跨模式歧义仍关联 |
| LC09 | A | REJECT | UNIQUE_MATCH/A | A/0/UNIQUE_MATCH | A/0/UNIQUE_MATCH | A/0/UNIQUE_MATCH | P1：工单短号拒绝，是否允许由医院决定 |
| LC10 | NONE | A | UNIQUE_MATCH/A | NEW/1/AMBIGUOUS | NEW/1/AMBIGUOUS | NEW/1/AMBIGUOUS | P0潜在：三源补零别名重复建档 |
| LC11 | A | REJECT | CODE_CONFLICT/NONE | NONE/0/CODE_CONFLICT | A/0/CODE_CONFLICT | A/0/UNIQUE_MATCH | P0潜在：箱错关联、统计覆盖身份；扫描/工单拒绝保护实证 |
| LC12 | A | A | INVALID_CODE/NONE | A/0/INVALID_CODE | A/0/INVALID_CODE | NEW/1/INVALID_CODE | P1：零值非法仍接受；身份风险需阻断 |
| LC13 | A | A | INVALID_CODE/NONE | A/0/INVALID_CODE | A/0/INVALID_CODE | A/0/INVALID_CODE | P1：超bigint仍接受；身份风险需阻断 |
| LC14 | A | REJECT | SHELF_ONLY_CANDIDATE/NONE | A/0/SHELF_ONLY_CANDIDATE | A/0/SHELF_ONLY_CANDIDATE | A/0/SHELF_ONLY_CANDIDATE | P1：仅上架号仍自动关联，未证明错患者 |

LC01–14静态旧候选预期均一致14/14。42次写入新增11个主档（scan2、box2、statistics7），其中10次产生AMBIGUOUS（LC01/02/03/05/06/10合计10），另LC12统计新建非法零值主档。LC11真实统计写使原CODE_CONFLICT转UNIQUE_MATCH，原因是覆盖主档BAH而非纠正来源；box接受错BAH，scan拒绝；不能把新唯一当安全。LC09候选保守拒绝不是错误归属。上述为隔离DML可达风险，HTTP及材料权限条件尚需另证。

## 并发与统计覆盖

- 6轮、12次真实独立连接事务，scan+box同一时刻放行；相同原始SJH 3轮均同一主档（原值唯一索引保护），前导零别名3轮均产生两个不同主档、M1歧义3/3。证明W02规范键竞争风险存在，反驳“同一原始SJH必重复”的过宽表述；未执行真实四导入跨服务staging锁矩阵。并发事务真实提交后逐轮清理合成记录。
- 统计触发器覆盖实验：显式同一FK的第二统计行修改BAH、SJH两列，兼容姓名和页数来自新行、科室来自旧行（跨行拼接）；旧扫描及患者各1仍指向已更号主档，旧编号NO_MATCH、新编号指向原主档ID。W01潜在P0影响已复现；不等于已发生临床错误披露。
- LD12：四源均引用主档时DELETE实际被拒绝，回滚到savepoint后四源各1及主档1保持；仅覆盖有患者NO ACTION保护的情景，未覆盖无患者三源SET NULL/触发器重建、保留审批或备份恢复。

## LD01–LD12 消费者证据矩阵（本轮实际回归，未冒充完整专项）

| ID | 本轮执行证据 | 判定/未覆盖 |
|---|---|---|
| LD01 | ExternalArchiveAccessPostgresqlIT 14/14，ExternalArchiveAccessServiceTest 9/9；实际scan重关联本地文件拒绝、旧scope不能兑换/恢复 | P1保留；同编号对重新分配、旧票据绑定主档版本未专项 |
| LD02 | 同上；票据并发一次消费、会话撤销、真实流审计、准入不可用拒绝 | 部分保护通过；关系变化与已兑换会话/在途响应组合待验 |
| LD03 | ArchiveExportJobPreflightTest 9/9、ArchiveExportJobStatePostgresqlIT 32/32 | 创建到prepare间关系变更专属对账未验 |
| LD04 | 同上；写入阶段取消、当前owner授权、迟到完成拒绝 | 取消/授权保护通过；关系变化与发布组合待验 |
| LD05 | ArchiveExportJobDownloadTest 2/2、State 32/32；内容校验、lease释放、长度变化拒绝 | 内容/权限保护通过；已SUCCESS文件关联更正/删除后下载拒绝未专项 |
| LD06 | ArchiveManifestPostgresqlIT 10/10；changed scan不验证、固定成员、过期lease拒绝发布、真实死锁回退 | 部分保护通过；仅主档身份更正及历史摘要归属未验 |
| LD07 | OcrExecutionPostgresqlIT 16/16；当前fact需匹配archive/有效影像、过期lease/取消拒绝、旧OCR不授权过期分类 | 部分保护通过；读取后关系变化到fact发布完整worker联动仍待补证 |
| LD08 | ClassificationAuditPostgresqlIT 9/9、AutomaticClassificationPostgresqlIT 8/8、OCR 16/16；版本、源变化、撤权、审计回滚 | 部分保护通过；关系变更且type_version不变须按人工/自动各做完整链路 |
| LD09 | OssMigrationManagementMapperPostgresqlIT 34/34、MigrationServiceImplTest 36/36；实际对象副作用后源变化不发布、重关联旧claim拒绝、旧claim重用失败 | 核心CAS风险反例通过；外部真实OSS及残留对象现场审批仍待 |
| LD10 | ScanImportCacheInvalidationPostgresqlIT 7/7、ArchiveIdentityCacheInvalidationTest 10/10；导入/普通写提交后失效、回滚保留 | 应用内部分通过；裸SQL、旧实例、已签发URL待验 |
| LD11 | RepairOrderTransactionPostgresqlIT 6/6；过期/撤销材料、证据变化、真实事务竞争及审计故障 | 患者专用/普通工单部分保护通过；普查确认后关系变更综合场景未验 |
| LD12 | 新增实验1组；四源回滚4/4、主档保留1/1 | 患者FK保护证实；无患者删除、历史任务和恢复未验 |

CoreDataExchangePostgresqlIT 6/6为既有导入回归。上表复用同套件数字不重复累计；LD12是新增4实验之一。没有将相关既有回归认定为LD12/12完整通过。实际W03现场直接SQL授权及日志覆盖仍未查；W04部分保护实证，错关联路径仍存在；W05–W10仍保留。新增测试以实际日志和断言为证：触发器表中的最终状态为观察记录，断言有界主档增量及有效FK，并非每格行为冻结断言。

## 结论及下一步

本轮核心旧写差分、跨来源触发器并发、统计覆盖及LD部分消费者证据完成；W1尚未完整关闭。确认的W01/W02潜在P0影响跨越旧触发器、导入staging、规范键及字段所有权，**不能安全地做局部补丁**（直接拦截会改变合法历史导入和工单语义，仍留下其他旁路）。不改业务逻辑。下一步补齐LD01–12真实关系变更专项及四导入跨服务事务矩阵；在医院编号/权威材料决策后进入W2/W3统一约束与事务候选。维持R1/R4所有新写入冻结，不部署、不发布、不合并main。
