# R3-A 病案字段所有权与读取模型迁移清单

2026-12-10，P1，基线 d4d6e480；单工作区 integration/local-development。承接 ADR-0011、A1–A4、患者住院专项及 R1/R2 候选。本阶段细化既有架构决策，不重复建设统计候选或患者精确读取。以下为仓库迁移源码定义，不是现场数据库目录实测；实际版本、历史列、约束验证状态、行数与基数待核对。未读取真实数据。

## 1. 全量物理字段清单

类型按当前仓库新建/前向迁移推导。字段分组不代表合并列。T=文本，V(n)=varchar(n)，I=integer，L=bigint，D=date，TS=timestamp without time zone，TZ=timestamptz。每个物理列仅在所属表清单列一次。

### mr_archive（15）

| 字段 | 类型 | 归属与处理 |
| --- | --- | --- |
| `id` | L | 系统稳定病案身份；永久保留 |
| `bah`, `sjh` | V(64) | 系统维护的病案身份；原值保留，规范键用于比较 |
| `created_at`, `updated_at` | TZ | 主档生命周期；保留，旧updated_at会被统计更新改变，不是纯身份版本 |
| `source_statistics_id` | I | 旧无SJH统计行回填锚点，非正式来源选择；保留至依赖迁移 |
| `patient_id` | V(64) | 统计登记患者编号兼容副本 |
| `patient_name`, `inpatient_department` | V(100) | 归档姓名/科室兼容副本，非当前患者事实 |
| `device_id`, `operator_no`, `archive_type` | V(64) | 统计登记兼容副本 |
| `archive_date`, `discharge_date` | D | 统计日期解析后的兼容副本 |
| `page_count` | I | 登记页数兼容副本，非影像文件数或实测页数 |

### mr_patient（11）

| 字段 | 类型 | 归属与处理 |
| --- | --- | --- |
| `id` | I | 住院来源行ID，不是跨住院患者主键 |
| `archive_id` | L | 系统确认的住院关联；可空 |
| `bah`, `sjh` | T | 来源实际编号，不从候选推断写回 |
| `idcard`, `name` | T | 住院患者来源属性；身份证敏感，不默认投影 |
| `ruyuan` | D | 入院日期 |
| `admissiontime` | T | 原始入院时间；不假定与ruyuan等价 |
| `department`, `bingqu`, `chuangwei` | T | 住院科室、病区、床位来源事实 |

### mr_statistics（13）

| 字段 | 类型 | 归属与处理 |
| --- | --- | --- |
| `id` | I | 稳定统计来源行ID（Java Statistics.id为Long，历史库需核对） |
| `archive_id` | L | 系统关联；可空 |
| `bah`, `sjh` | T | 原始编号证据 |
| `cid`, `openerno`, `type`, `date` | T | 设备、操作员、归档类型与原始归档日期 |
| `pages` | I | 登记页数 |
| `patientname`, `inpatientdepartment` | V(100) | 归档登记姓名与科室快照 |
| `patientid` | V(64) | 原登记患者编号，非mr_patient.id或身份证 |
| `dischargedate` | V(32) | 原始出院日期 |

### mr_scan（26）

| 字段 | 类型 | 归属与处理 |
| --- | --- | --- |
| `id` | I | 影像行ID，稳定文件访问标识 |
| `archive_id` | L | 系统关联；可空 |
| `bah`, `sjh`, `brxh` | T | 来源病案号、上架号、病人序号原值；brxh非患者表外键 |
| `filename`, `folder` | T | 原始文件及存储路径事实 |
| `btype`, `pages`, `uploadflag` | I | 影像分类、页值、上传/有效状态；pages语义需现场核实 |
| `openerno`, `uploaddate` | T | 来源操作员、原上传时间（Java Date映射，非SQL时间列） |
| `source_type` | V(16) | 受控存储来源类型 |
| `source_node` | V(64) | 受控来源节点标识 |
| `source_ref`, `oss_url` | T | 来源定位符、对象key；不能仅因存在而确认内容完好 |
| `file_size` | L | 文件大小元数据，不是实际读取证明 |
| `checksum_md5` | V(32) | 文件校验元数据 |
| `migration_status` | V(20) | OSS迁移状态 |
| `migration_attempts` | I | 迁移尝试计数 |
| `migration_error_code` | V(64) | 迁移错误类型 |
| `migration_next_retry_at`, `migration_updated_at`, `migrated_at` | TS | 迁移重试、更新及完成时间 |
| `migration_claim_id` | V(36) | 迁移在途领取标识，内部状态，不默认披露 |
| `type_version` | L | 分类并发版本，内部治理状态 |

### mr_archive_box_record（10）

| 字段 | 类型 | 归属与处理 |
| --- | --- | --- |
| `id` | L | 实体装箱来源行ID |
| `archive_id` | L | 系统关联；可空 |
| `bah`, `sjh` | V(64) | 原始编号证据 |
| `box_no`, `expected_box_no` | V(64) | 实际及预期箱号，不能互相覆盖 |
| `status` | V(32) | 盘点状态NORMAL/MISSING/MISPLACED/CONFLICT/OTHER |
| `remark` | V(1000) | 盘点备注，受控访问 |
| `created_at`, `updated_at` | TS | 装箱记录生命周期 |

总计75列：身份核心15（目标5，旧锚点1、兼容属性9暂留），患者11、统计13、扫描26、装箱10。这里的“身份核心15”指当前主档表，而不是15列均属身份字段。数据库列与实体字段不同：Scan未直接映射type_version/migration_claim_id，分类/迁移使用独立状态映射；ArchiveBoxRecord未直接映射archive_id，不代表数据库无关联；ArchiveRecord.scanCount/scanPageCount为查询投影，非物理列。

## 2. 关系与约束

- mr_archive.id bigint主键，bah/sjh至少一个非空且非空值不可空白；原始sjh部分唯一索引不证明规范化或跨模式有效SJH唯一。低位有效SJH=BAH，高位需明确SJH；不改原始值。主档稳定ID不删除重建。
- 统计/扫描/装箱的archive_id为可空FK，原迁移ON DELETE SET NULL NOT VALID；未在仓库后续迁移发现相应VALIDATE CONSTRAINT，现场状态需查目录。不得用删除主档代替解除关系。
- 患者archive_id可空FK默认NO ACTION，V20261210110000部分唯一索引限制非空一对一。目标每个病案0..1患者住院来源，历史覆盖及编号正确性未验收。
- 统计、装箱archive_id无本表一对一唯一约束；装箱原始sjh唯一也不能推出规范身份唯一。扫描0..N。不得把多行统计/装箱自动MAX为单一权威来源。
- source_statistics_id唯一、外键ON DELETE SET NULL，后续改DEFERRABLE INITIALLY DEFERRED。保留原无SJH来源锚点，不将其解释为已确认统计所有权。

## 3. 九个重复属性的明确映射

| 主档兼容列 | 统计原始列 | 读取语义 |
| --- | --- | --- |
| patient_id | patientid | 归档登记患者编号 |
| patient_name | patientname | 归档时姓名；当前住院姓名单读patient.name |
| inpatient_department | inpatientdepartment | 归档科室；住院科室单读patient.department |
| device_id | cid | 登记设备 |
| operator_no | openerno | 登记操作员，区别扫描操作员 |
| archive_date | date | 归档日期，保留原字符串及解析状态 |
| discharge_date | dischargedate | 出院日期，保留原字符串及解析状态 |
| archive_type | type | 登记病案类型，区别影像btype |
| page_count | pages | 登记页数，区别扫描行数/页值/文件完好数 |

现有sync_archive_from_statistics按COALESCE逐列更新主档，旧回填按MAX聚合，不保证兼容列来自同一条统计行。唯一候选也不是已确认权威。正式读取应从一条已确认整行来源投影，不跨行拼接，不用兼容列填补该来源的空值。患者与统计分别显示，不互相回填。姓名、身份证、患者编号、住院来源行ID不可互换。日期解析失败不得替换为当前日期或静默宣称有效。

## 4. 消费者/写入依赖清单（静态检索）

| 入口 | 当前依赖 | 后续顺序 |
| --- | --- | --- |
| ArchiveRecordMapper / ArchiveRecordServiceImpl / ArchiveRecordController | 15列、旧解析器、两个扫描聚合，/id/scans先读详情再读扫描 | 优先独立核对身份与最小详情；保留旧契约直至版本迁移 |
| DataRelationRepository.findArchive / archive搜索 | 旧主档属性、v_archive_summary；已有精确患者读取及统计候选 | 优先分离各域的来源状态与历史兼容区，不另造患者查询 |
| v_archive_summary | 主档属性、COUNT(s.id)、SUM(s.pages) | 先明确口径及索引成本，保留兼容视图 |
| DataExchangeExportService.exportArchives / DataExchangeController | 13列导出及过滤、关键词、日期；前端字段选择与Mock | 版本化导出，不静默改变原列含义/筛选结果 |
| RecordCatalog | 15列数据库浏览目录、脱敏和过滤 | 保留受控原表浏览，和业务读取模型区分 |
| DataQualityServiceImpl.findArchiveCandidates | 兼容姓名、科室、页数、旧编号候选 | 仅诊断证据，不用兼容值确认关联 |
| ArchiveReconciliationService / M1-M4 | 九字段差异、统计整行候选、来源预演 | 复用现有候选函数；保持诊断与正式权威区分 |
| 统计触发器 / 旧建档回填 / 批量扫描与装箱导入 | 直接建档、同步兼容列、回填锚点 | R1冻结；写路径完成后才隔离兼容属性 |
| 外部调阅、影像导出、manifest、迁移、OCR | 编号/外键/影像状态与权限 | 保留独立读取、审计和资源边界，不增加属性披露 |

直接旧详情接口GET /api/v1/archive-records/{id}、/resolve、/{id}/scans均record:read；按编号仍调用旧resolve_archive_id，/{id}/scans的两次独立服务读取并非同一快照。未发现前端主业务直接消费这些详情路由（OCR同前缀不同路由，非该契约），不能排除外部客户端；不直接删除或改响应。此处列为R3-B优先专项，真实权限/披露审计、M1查询与PG验收仍待处理。

## 5. R3-B/C候选读取模型契约

以archive_id为目标、各域独立有界读取，不做四源大表笛卡尔JOIN。主档身份、患者住院属性、统计登记快照、影像汇总、装箱盘点为五个模块。身份观察与关系事实独立于字段展示；每域来源ID和状态清晰标识，不直接用候选值充当权威。无权威时允许返回状态而不返回值。主档ID/源bigint以字符串传输，返回值按权限和数据最小化，默认不含身份证、文件位置、迁移领取标识、证据正文。

| 模块 | 读取依据 | 状态原则 |
| --- | --- | --- |
| Identity | mr_archive稳定ID + M1编号验证 | 歧义/冲突拒绝确认，禁止建档 |
| PatientEncounter | 已有精确archive_id、完整编号一致及最多2条观察 | LINKED/UNLINKED/REVIEW_REQUIRED，非已关联不显示住院事实 |
| RegistrationSnapshot | 已有统计整行候选 + 后续确认引用 | 候选/未确认/冲突/超限分开；未确认不投影正式登记值 |
| ImageCoverage | 按archive_id有界聚合或分页 | 已关联有效扫描行数、页值观察、完好性检查独立；无全量核实不能断言缺失 |
| PhysicalLocation | 装箱关联及独立盘点状态 | 无记录=未观察，MISSING仅来源盘点事实，不代表所有来源缺失 |

状态命名为设计草案，优先复用既有DTO/枚举，不另造一套。现有SUM(pages)是旧兼容指标：若pages为页码，1/2/3三行的SUM=6并非3页；实际语义待业务确认，保留旧响应并明确口径，禁止未核实改成准确页数。聚合/来源选择SQL采用单语句快照或受控只读事务，限制每域候选范围，实际I/O和执行计划需PG确认；不以一次查询结果证明跨请求原子性。

## 6. 实施门禁与收口

R3-B：逐一核对上述读取依赖和旧详情API，优先制定兼容字段标记与最小身份读取契约，不在旧API静默切换。R3-C：内部只读模型候选及Mock合约测试，复用患者观察、统计候选；不得确认或自动选择权威来源。R3-D：接入既有工作台、详情和数据交换，版本化过渡、权限/审计/前端验收。R3-E/F：确认R1正式写入及历史治理完成、消费者无依赖、数据库性能与真实权限通过后，才评估冗余字段隔离或前向删除。先保留原数据、可回滚兼容读取，不改已发布迁移。仍需医院确认统计来源粒度/患者快照时效/页值含义/装箱历史与实际分配边界，检查高位编号边界及重用。无外部写入、数据库访问、代码切换或生产操作。本阶段仅文档和静态覆盖复核，不能计入运行时单测验收。

依据：V20260715113552、V20260715232200、V20260715232228、V20260716235000、V20260717010000、V20260721193000、V20260722110000、V20260723010000、V20261018020000、V20261126221000、V20261210100000、V20261210110000 迁移，以及上述Java/前端消费者源码。静态提取目标表CREATE及ADD COLUMN字段，对照各表清单，实际现场schema目录待验收。未执行PG测试或任何数据库连接。


## 7. R3-B1 旧病案详情身份读取与兼容语义隔离（2026-12-10）

本地P1候选。ArchiveRecordMapper新增仅id/bah/sjh的IdentityRow及显式MyBatis构造映射；旧详情SQL和九个兼容属性保持不变。ArchiveRecordServiceImpl.findScans在同一readOnly REPEATABLE_READ事务（5秒事务预算）中先读最小身份，再读原业务影像投影；不再由控制器先读详情和两个聚合。无主档返回null并映射原404，已观察主档无有效关联影像返回空列表。逐条核对正数/唯一扫描ID、有效上传标志、archive_id、完整规范住院身份；允许低位隐式SJH和原值补零差异，不自动改写。冲突整批409，不返回部分影像。旧列表仍非分页，事务实际隔离与查询成本待验收。事务声明在服务边界，若未来加入外层不同隔离级别事务，不能假定自行升级快照。

findById核对返回主键，不把历史非标准主档当成权威身份，也不阻止仅按ID读取兼容属性。findByCode复用八位有效数字读取选择器规则并复核返回完整身份，拒绝低位矛盾SJH及返回BAH/SJH不一致；缺失编号/高位缺SJH保留旧未找到/参数拒绝逻辑；仅SJH仍要求显式匹配。现有旧SQL解析器未切换，返回身份一致并不能证明规范键唯一，规范歧义/M1切换仍为发布门禁；超出八位有效数字或非标准历史记录须核实，不扩大范围。旧resolveArchiveId写入方法完全不改。

详情/resolve成功响应沿用原data结构和字段值，通过现有Result.meta添加attributeSource=LEGACY_MASTER_PROJECTION、sourceStatisticsIdSemantics=LEGACY_BACKFILL_ANCHOR、scanPageCountSemantics=SUM_OF_STORED_PAGE_VALUES。ArchiveRecord注释明确非权威整行来源。三旧路由增加private,no-store响应钩子；既有record:read权限与医疗审计分类保留，未补强披露INTENT/OUTCOME或验证实际HTTP拦截器，仍列为旧接口接入正式读取模型前的独立安全门禁。未改变旧字段、数值ID序列化、导出格式、视图、统计触发器或源表权限。大整数传输和字段语义的正式版本化留待R3-C/D。

测试：RED /tmp/mrr-r3b-legacy-read-red.log 8项中新增4项失败；GREEN /tmp/mrr-r3b-legacy-read-final.log 7类59/59，零失败/错误/跳过，BUILD SUCCESS。累计新增11项（8服务、3控制器），验证错误主档ID、同SJH不同BAH、低位矛盾选择器、外键错配、缺失/空列表、低位隐式与原值、混合/失效/重复行、异常主档、兼容元数据与控制器不加载完整详情及响应钩子。原正常测试夹具改为高位BAH+显式SJH以符合已确认业务规则。使用Mock Mapper、直接控制器调用和Mock响应对象，不证明真实MyBatis映射、事务快照、HTTP权限/审计及性能；未执行PG或生产访问。git diff --check通过。未提交/推送/发布，保留其他候选。

下一阶段R3-B2检查数据关联工作台、导出及质量候选的兼容属性标记和来源状态（不改变原导出列/筛选、不新增重复患者/统计模型），然后R3-C内部只读模型候选。R1正式执行、M1真实解析切换及数据库验收冻结。


## 8. R3-B2 关联工作台、导出及质量候选的兼容语义（2026-12-10）

本地P1候选。复用R3-B1 Result.meta的三个语义标识，提取ArchiveCompatibilitySemantics常量；旧详情保持相同元数据，关联搜索追加meta，关系详情增加attributeSemantics。原data字段及值保留。未改变SQL、排序、过滤、CSV列、权限、正式来源选择或修复工单允许条件。

- DataRelationServiceImpl.buildComparisons原来只取统计、装箱、扫描各自首条返回记录，可能掩盖其他来源冲突。为每条原比较增加canonicalSource（MASTER_IDENTITY/LEGACY_MASTER_PROJECTION）及comparisonScope（FIRST_RETURNED_SAMPLE/CROSS_METRIC_REFERENCE）。保留原status供旧消费者兼容，不能解释为全量或权威判断。前端明确样本一致/差异/未观察值，页数对比以中性“跨指标参考”展示（旧响应也按mr_scan.activeCount识别），不把登记页数与有效扫描行数的差异直接宣称冲突。统计/装箱数量改标样本数量，现有查询最多50条，未新增全量普查或来源确认；首条可能是仅编号候选。既有患者外键观察保留，其LINKED只是外键观察，并非完整编号/权威证据确认。
- 质量预览增加candidateAttributeSource及candidateScope=DIAGNOSTIC_CANDIDATE，前端提示不作为写入授权；既有deterministic及canApply不变，不扩大工单执行条件。旧候选解析与真实身份规则的差异仍须后续独立处理。
- 数据交换页面明确九个属性为历史登记兼容副本、source_statistics_id为历史回填锚点。DataExchangeExportService仅注释，原CSV列/值、筛选、顺序、上限、权限/审计不变；不改RecordCatalog物理表浏览。脱离页面单独阅读旧CSV仍须了解兼容语义，未来版本化导出再提供明确来源字段。
- 后端7类63/63，新增1项关系语义测试（首样本一致但第二条不同的反例、登记页数/扫描行数差异），既有质量预览测试增强来源与候选范围断言；原旧接口、患者、比较工具回归。日志/tmp/mrr-r3b2-compat-unit.log。前端6文件54/54，既有页面测试增强兼容属性/样本说明断言；lint:tsc及变更范围ESLint通过，首次ESLint两条段落换行警告已修正；已有组件stub解析警告仍存在，未运行浏览器或真实HTTP验收。Git diff --check通过。无PG、生产写入、迁移、提交、推送、发布。
- R3-B本地候选收尾；进入R3-C1内部只读模型契约，先明确各域状态、来源引用、缺失/冲突/未确认区分及合成结果验证，复用患者与统计候选；暂不接HTTP、不切换旧查询或正式写入。真实PG及权限/审计验收继续冻结。


## 9. R3-C1 内部统一病案读取模型契约（2026-12-10）

新增service/ArchiveReadModel.java：纯类型化组合器，非Spring Bean、非HTTP DTO、无数据库访问、无正式调用者。输入复用ArchiveRecordMapper.IdentityRow、ArchiveIdentityObservationRepository.Observation、ArchivePatientReadResponse；统计观察状态复用archive_statistics_candidate_v1现有字符串域，并增加未观察状态；影像与装箱采用目标ID绑定的最小计数观察。输入不接收旧ArchiveRecord或兼容属性，不提供任意authoritative布尔值，不生成修复/写入授权。

| 模块 | 输出契约 |
| --- | --- |
| Identity | NOT_OBSERVED / MASTER_NOT_FOUND / REVIEW_REQUIRED / UNIQUE_OBSERVED；仅最后一种保留原始BAH/SJH及字符串ID；要求完整既有8位有效数字读规则、M1 rule=1、COMPLETE/UNIQUE_MATCH、候选数1且观察主档ID等于请求。登记未知与身份解析唯一独立；不将解析等同于医院权威或授权。 |
| PatientEncounter | 复用LINKED/UNLINKED/REVIEW_REQUIRED并加NOT_OBSERVED；检查既有精确患者响应ID、状态、header与当前完整规范编号一致性。只在LINKED保留最小header，不补历史主档姓名。当前DTO不含患者来源行ID，不能宣称已具备正式来源追溯；未来装配需复用精确读取规则并考虑来源ID的内部契约，而非另写查询算法。 |
| RegistrationSnapshot | 复用A3全部状态；只有合法SINGLE_SOURCE_CANDIDATE、计数1、正数int范围规范字符串ID时保留候选引用。不投影九个统计业务属性，不调用候选确认，不提供CONFIRMED状态。0仅表示无已关联统计；51或跨源超限可为LIMIT_REACHED。 |
| ImageCoverage | NOT_OBSERVED / REVIEW_REQUIRED / LINKED_ROWS_OBSERVED；仅返回明确的有效关联行计数（含0），不将文件数量、页数、完整性或全局覆盖从中推断。 |
| PhysicalLocation | NOT_OBSERVED / REVIEW_REQUIRED / NO_LINKED_ROWS / LINKED_ROWS_OBSERVED / LIMIT_REACHED；最多51条的下界计数，不显示未经确认箱号或推断MISSING。 |

主档未读取/不存在/身份冲突时其他域统一不投影；在主档唯一观察后单个域异常仅隔离该域，不自动补其他来源。校验未知版本、目标错配、无效计数、候选状态与ID组合；无来源观察不当成0或已确认缺失。大整数主档引用以规范字符串保留；内部ReadView各域和敏感引用加JsonIgnore，模型及敏感输入的toString按状态或固定词脱敏；并非已验证的HTTP序列化/日志安全边界，不应直接公开或接入控制器。

本组合器只检查传入观察结构，不能证明观察确实来自数据库、使用同一快照、或证明患者/统计外键权威、访问许可。现有M1观察与IdentityRow未在本类中重新读数据库，后续装配必须绑定同一目标及同一受控只读事务、预先权限与最小投影，处理缺行/异常/预算，不把组装器当授权检查。8位读取规则与M1更宽的诊断编号域保持区别；超出当前读取契约需核实。患者最小header当前依赖既有精确观察实现，不增开患者来源接口。

验证：6类58/58，零失败/错误/跳过，BUILD SUCCESS（/tmp/mrr-r3c1-read-model-unit.log）。新增10项纯规则测试，覆盖正常五域组合、超过JS安全整数的ID、未观察/主档不存在区别、错误ID/版本/歧义/无效主档时抑制各域、零与未知区分、患者头错配、统计候选引用和状态约束、跨域独立降级、日志字符串脱敏。既有身份观察17项、患者观察5项、身份规则3项、旧详情12项、关系工作台11项回归。Git diff --check通过。未测试实际数据库查询装配、真实事务、序列化、HTTP、权限/审计、现场数据及性能；没有实际PG连接、新增迁移、写路径切换、提交、推送、发布。

下一阶段R3-C2：内部只读装配层，优先复用最小主档身份、既有M1观察、精确患者观察和A3候选，评估最小有界影像/装箱计数查询，按共同快照及语句预算组合；先纯Mock契约，不接HTTP、不改变正式读写来源；真实PG/执行计划/授权和独立审查仍为接入门禁。


## 10. R3-C2 内部只读查询装配候选（2026-12-10）

新增ArchiveReadAssemblyService及ArchiveReadObservationRepository，复用R3-C1 ArchiveReadModel、ArchiveRecordMapper.findIdentityById、ArchiveIdentityObservationRepository.observe、SearchService.getPatientByArchive及A3 archive_statistics_candidate_v1。不再复制主档兼容属性，不新增患者身份判定算法或正式统计选择算法。不提供HTTP/导出/缓存/工单/正式业务调用入口，无写入语句或迁移。

- observe(id)声明REQUIRES_NEW/readOnly/REPEATABLE_READ/timeout=5，避免继承外层较弱隔离或未提交写快照；检查当前Spring事务状态、只读标志及隔离级别，否则拒绝。SET LOCAL statement_timeout=4s、lock_timeout=1s沿用既有对账限制，事务超时5s为配置预算而非端到端硬保证。实际Spring事务管理器、MyBatis/JDBC是否绑定同一连接/快照、连接池成本、取消和超时需真实验收；当前手动事务标志测试不能证明这些。
- 正数目标及当前登录actor检查后，使用MedicalAccess.require复查现有账号权限，保守采用对账管理与患者/工作台读取权限并集system:manage、record:manage、system:read、record:read、search:read。未扩大既有普通用户访问范围；该内部门禁不等于逐病案访问许可、请求token实时撤权验证或医疗披露审计。实际正式接入需独立评审权限最小化及INTENT/OUTCOME，不能直接暴露ReadView。
- 先最小主档3列，缺失/非法/错ID提前停止；随后既有M1观察并通过compose身份门禁，只有唯一完整且匹配才调用患者、统计、影像、装箱。按同一声明事务顺序读取，不并行或使用共享缓存。登记证据未知、冲突等与编号解析唯一性仍是不同观察，不将其当成授权或权威确认。
- 统计仅使用A3函数返回目标ID、候选ID、状态、计数下界、规则版本；不读取九个统计属性。患者复用现有最小header，仍没有来源行ID，不能声称完整来源追溯。影像从mr_scan按archive_id及uploadflag<>0取最多1001行后COUNT，未达上限为该快照内精确有效关联行数，达到上限仅下界>=1001（exact=null、LIMIT_REACHED）；大于1001的异常结果拒绝。装箱按archive_id不区分盘点状态取最多51行后COUNT，不读取箱号或备注，不推断实体病案缺失。影像1001上限为本轮内部设计值，后续按真实基数/计划评估，不能将LIMIT理解为索引读取/I/O硬上限。原有业务统计公式与API不改。
- 每个新增聚合点读带目标ID并要求恰一非空结果，缺失/重复拒绝，不冒充零；模型按域验证目标/状态/计数，错误值局部隔离。数据库异常（包括超时）直接失败，不在可能已中止的PG事务内继续查询或返回伪部分结果。未连接实际数据库。

验证：8类72/72，零失败/错误/跳过，BUILD SUCCESS（/tmp/mrr-r3c2-assembly-final.log）。新增14项（装配9、Repository4、影像边界1），覆盖权限前置与拒绝、无登录/非法目标、事务上下文标志及声明、无主档/错配/歧义早停、查询顺序、既有来源读取复用、超时中止、统计函数和绑定参数、有限计数SQL投影、缺行/多行异常、1000/1001/1002边界。Mock JDBC ResultSet/PreparedStatement/Mapper和事务上下文标志测试，未验证真实SQL、快照、权限审计或性能。git diff --check通过。无数据库访问、生产修改、新迁移、提交、推送、发布；保留其他未提交候选。

R3-C2本地候选完成。下一阶段R3-C3累计契约审查（来源引用、内部读取与披露边界、快照/预算验收清单及独立审查）；可继续设计R3-D版本化业务响应与前端映射，但在真实PG/M1/权限/审计验收冻结期间不接入正式接口，不替换现有读取源，不删兼容字段。R1写入冻结保持。


## 11. R3-C3 内部来源追溯及累计契约审查（2026-12-10）

复用SearchMapper.observeArchivePatient现有单语句LEFT JOIN及LIMIT 2；新增内部PatientReadObservation（目标archiveId、状态、来源行ID、最小header），SearchServiceImpl.observePatientByArchive成为原有精确读取规则的唯一实现。旧getPatientByArchive只投影原ArchivePatientReadResponse，保持原三个顶层字段、header及正常状态，不向旧API新增患者来源ID；不修改SQL或新增一次查询。正常LINKED必须为同条返回记录的正整数patient.id、匹配archive_id及完整规范编号；源ID使用规范字符串，表示住院来源行而非自然人主键或授权。没有关联时要求LEFT JOIN患者侧全部选出字段为空；NULL结果列表、NULL行、部分患者侧载荷等异常为REVIEW_REQUIRED，不伪装UNLINKED。

ArchiveReadAssemblyService改用上述内部观察，ArchiveReadModel.PatientEncounter在LINKED时保留来源ID及最小header；无有效正数int范围来源ID、ID/编号/状态错配时同时抑制引用与header；非LINKED不能保留引用。不新增医院确认状态、患者身份证、当前科室推断或跨记录融合。统计仍是候选引用，影像/装箱仍为有限计数观察。内部模型不是持久快照或历史版本证据。

实际Jackson 3默认JsonMapper测试确认：ReadView序列化为{}；Identity与PatientEncounter仅暴露状态；PatientReadObservation仅状态，RegistrationSnapshot不暴露候选ID；原患者API DTO JSON为archiveId/state/patient，患者头无新增sourceId。敏感引用及患者头JsonIgnore，内部toString按固定词/状态脱敏。此为防御性约束，不是完整HTTP安全边界：不能防止手写Map、其他序列化配置、直接header或调用方日志/缓存披露。静态检索确认当前无正式调用ArchiveReadAssemblyService，observePatientByArchive仅原患者DTO投影和内部装配调用。未引入路由、导出或工单使用内部模型。

### 正式R3-D接入验收门禁（当前未执行）

| 门禁 | 必须确认的证据 |
| --- | --- |
| 同一快照 | 独立REQUIRES_NEW真实代理、JDBC/MyBatis同一数据源连接及REPEATABLE_READ实际隔离；外层事务挂起/恢复、并发更新后旧快照、新请求新快照、异常中止和清理；不以线程标志代替实测 |
| 查询预算 | 检查SET LOCAL、事务剩余时间、既有M1 JDBC语句4秒超时是否覆盖更短剩余预算、MyBatis超时、连接池等待/取消及索引计划；5秒声明非硬总耗时，1001/51是输出观察上限而非I/O上限 |
| 身份与覆盖 | 真实M1规范化歧义、高低边界、补零、无主档、来源错配、重复/无效患者行、统计候选状态/限额、影像有效行数及装箱各状态；不得以唯一主档代替权威证据 |
| 授权与审计 | 现有管理/读取权限并集只是内部准入候选；正式按所需数据域最小授权，校验当前会话与撤权时序、资源范围、审计INTENT/OUTCOME及审计失败时无披露。需测试真实HTTP拦截器/失败响应、不依赖DTO注解 |
| 公开响应 | 显式版本化投影，默认不含来源内部ID/指纹/存储位置/身份证，按权限开放必要追溯；bigint引用字符串；不直接返回ReadView；验证真实Spring JSON配置、Cache-Control private,no-store、错误码、旧客户端兼容 |
| 性能及发布 | 合成/隔离PG和代表性数据分布执行计划、并发压力及池容量；真实现场外部写入/单实例约束；独立代码/权限审查及可回滚迁移方案。R1写入冻结和R2实际验收不得绕过 |

测试：8类77/77，零失败/错误/跳过，BUILD SUCCESS（/tmp/mrr-r3c3-trace-unit.log）。新增5项（患者3、模型2）：同一来源行引用与旧JSON保持、部分NULL关联、NULL列表/行、非法来源ID、默认Jackson 3序列化隔离。既有72项定向回归保持通过。合成数据/Mock Mapper/JDBC及模拟事务标志，实际JsonMapper但非完整Spring HTTP。git diff --check通过，未连接真实PG、未新增迁移、未提交/推送/发布。独立审查尚未完成，本轮为本地累计契约审查。

R3-C本地内部候选收尾；R3-D1可先做版本化公开响应契约、显式最小投影及纯合成前端映射，仍不开放HTTP或正式替换旧读取。R3-D正式接入、R3-E字段隔离/删除及R1正式写入继续受上述实际验收门禁约束；如不恢复PG，可转向R4/R5只读治理设计及离线审查，不继续堆叠无正式调用的运行时层。


## 12. R3-D1 版本化最小响应契约与前端解析候选（2026-12-10）

新增ArchiveReadSummaryV1纯投影、前端archive-read-summary-v1.ts及共享合成契约archive-read-summary-v1.json。固定schemaVersion=1，scope为IDENTITY_ONLY或RELATION_STATUS；由未来已授权调用方明确选择，不是请求方自行获得披露权限的开关。两种投影均不包含患者姓名/头部、患者来源ID、统计候选ID、统计业务属性、身份证、影像路径、箱号、指纹。仅身份投影不输出关系状态；关系观察投影仅增加患者/统计/影像/装箱状态与有界计数。非唯一观察主档不输出身份值或任何关系值。主档ID以规范字符串保留，原编号不重写。显式null区别于0与未授权范围，Jackson JsonInclude ALWAYS固定候选结构；未改旧接口的JSON设置。

前端纯解析器复用既有编号契约，严格检查版本、请求scope、正数bigint字符串目标、完整编号、字段白名单、各域状态及计数组合；不接受额外来源字段、数字ID、冲突主档带关系信息、未知状态或超限冒充精确计数，不回退到旧主档属性。对于无唯一身份响应仅接受无标识的状态，无法用响应自身证明目标绑定，正式请求调用者还需使用请求生命周期/取消及目标版本门禁。解析器只验证传入JSON结构，不验证权限；投影只处理已组装观察，不验证来源权威或授权，不能直接将scope映射为用户输入。当前没有HTTP路由、业务调用者、前端请求或页面接入；不新增患者头部投影，避免无实际需求扩展披露。未来确有患者信息需求，应单独定义最小权限、会话/资源检查、医疗审计及授权投影。

共享8个合成样例：唯一主档两种scope、超限、观察到零、未知、主档不存在、身份冲突、未观察。后端9类80/80（新增3项）通过实际Jackson 3序列化与样例一致、范围隔离、无效身份拒绝；前端2文件11/11（新增4项）通过同一8样例及非法版本/目标/范围、额外字段、非法计数反例。变更范围ESLint、lint:tsc、git diff --check通过。首次ESLint导入顺序/includes规则已修正，Vitest存在既有Vite未来configLoader兼容提示。日志/tmp/mrr-r3d1-contract-unit.log、/tmp/mrr-r3d1-contract-front.log。未运行真实数据库、HTTP、浏览器、独立安全审查及性能验收。

R3-D1候选准备到此停止。R3-D2正式接入、R3-E冗余字段依赖隔离及R3-F真实验收保持冻结，继续遵守第11节门禁；不在缺少实际验收的情况下继续增加无调用者的运行时层。下一阶段R4-A优先盘点关联生命周期及已有工单/导入/触发器状态、删除/解除/重新关联边界，复用现有治理设施，先静态证据和设计，任何正式写路径或数据库变更继续冻结。

## 13. 2026-12-11 本机 PostgreSQL 复验与提交

本节为上述候选的最新验收状态。使用当前开发工作树，按提交的源树在本机 PostgreSQL 16.16 运行合成样本与 88 项已发布迁移。现场等量只读副本验收继续由 #350 跟踪，历史扫描归属与三千万级治理见[历史关联专项](archive-history-reconciliation.md)。

| 批次 | 验收结果 | 本地提交 |
| --- | --- | --- |
| R3-B1 旧详情和影像列表 | 原字段、私有禁止存储、匿名 401、缺权限 403、主档缺失、空列表和错配拒绝通过 | `fa0ef91f` |
| R3-B2 工作台与 CSV | 统计样本与历史主档字段独立，首条样本和跨口径标签准确，13 列旧 CSV 值与顺序保留。37 项 PostgreSQL 集成用例、16 项 Vitest、4 项 Chromium 工作台用例通过 | `6e738230` |
| R3-C 内部观察 | 34 项单测、26 项 PostgreSQL 集成测试通过。四项新增用例确认五域来源、编号歧义、只读快照、并发提交可见性和计数下界 | `0b6c3753` |
| R3-D1 最小投影 | Maven `clean verify` 通过 37 项单测、26 项 PostgreSQL 集成测试。Jackson 3 与前端解析器共用八个合成契约样例，11 项 Vitest、类型检查及变更文件 ESLint 通过 | 本节所在提交 |

R3-C 的 `REQUIRES_NEW` 在 PostgreSQL 实际使用只读 `REPEATABLE READ`。将隔离降为 `READ COMMITTED` 使两个集成断言失败，其中一个复现跨快照看到新住院行。影像 1,001 和装箱 51 是观察的行数上限。R3-D1 使用大于 JavaScript 安全整数的主档 ID，序列化为字符串。关系状态投影保留有界计数，并验证患者姓名、来源行 ID、统计候选引用及箱号均未进入 JSON。身份范围返回空关系域。

AI 分别复核规格、代码与测试。本机数据库用例以替身允许进入内部读取链，权限拒绝逻辑由单测验证。R3-D2 仍需确认现场调用方、实际角色与披露审计、代表性查询计划和连接池性能。R3-E 字段迁移及删除仍需逐一核对消费者，患者正式关联须取得可验证的权威材料和角色证据。上述提交均可独立撤销，公共路由及数据库迁移未纳入 R3-C/D1。
