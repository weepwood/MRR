# 患者住院身份治理（P1 本地变更提案）

维护者确认 mr_patient 的业务粒度是一次住院病案一条患者记录；目标与 mr_archive 0..1 : 1（历史缺失允许为空）。不将 mr_patient.id 当作跨住院患者主键。依据 ADR-0011，mr_archive 持有稳定身份，患者姓名/身份证、入院信息、病区床位由住院来源维护；统计仍保留归档快照。权威来源及历史唯一性需现场验证。

## P1.1 / P1.2 本批范围

- 复用既有身份解析和主数据对账入口；新增 PATIENT 分页诊断。只返回内部行ID、状态与观测数量，不返回患者原始字段。
- 前向迁移增加可空 sjh（来源实际上架号，不自动推断并写回）、archive_id（系统关联，外键 NO ACTION）、查询索引；不回填、不强制唯一/非空、不修改旧业务字段和旧导入编辑/查询授权。只有后续受控确认服务才能启用正式关联。
- 同一低位 BAH 的多个来源、同一显式 SJH 的不同来源、现有关联到同一主档的记录均阻止自动候选；高位 BAH 多次住院可使用可信 SJH 区分，但缺号或冲突的同 BAH 记录仍需复核。每一证据分支最多观察51条，达到上限保守阻断；不能以 BAH、身份证、姓名、时间接近、记录ID决定高位住院。
- 当前 PatientImportService 仅整行去重；SearchMapper.updatePatient 可修改原始编号；DataRelationRepository.relatedPatients 按 BAH 取候选，不是正式单次病案关系。患者搜索和影像访问逻辑暂不切换。正式写入前必须统一这些入口并使过期关联失效；真实关联未开放。
- 先用隔离 PG16 测试缺少契约失败，再迁移并验证唯一、歧义、编号冲突、错链、缺失、上限、外键及原始记录不变；前端复用既有双权限/审计/no-store/分页与请求隔离。不能用候选授权医疗访问。真实数据规模、患者来源 SJH 可获得性、历史版本保留和编号重用待确认。
- 回滚：未部署撤销本地提交；部署后退回旧读取，新增可空字段不影响旧接口；后续已写入关系时不得直接删除字段，需前向治理。正式发布前补远端 P1 Issue 及现场验收。

## 本地实施与验证（2026-12-09）

基线 70c7b293；单活跃工作区 ~/Documents/MRR，integration/local-development。新增 V20261210100000__patient_encounter_identity.sql：可空 sjh、archive_id 外键（默认 NO ACTION）、sjh 规范化索引、archive_id 索引；不修改旧行、不回填。唯一约束延后。新增 archive_patient_reconciliation_v1，复用 M1 解析，每页最多1000行（API最大100，额外一行判断游标）；按 BAH、SJH、已有 archive_id 三分支分别有界观察51条，联合去重。高位同BAH但有效且不同SJH可区分，缺号/冲突阻断；同上架号跨BAH或现有关联占用也阻断。检查当前编号登记空号/冲突和上限。分支上限不是物理I/O保证；只检查编号与患者来源及编号登记，不比较患者姓名/身份证，不含统计/装箱/扫描跨来源全证据，不能作为权威确认。错误关联不返回可执行候选。

既有 /rows?kind=PATIENT 增加患者分页状态、候选主档ID及同案竞争来源数下界，不返回姓名、身份证、原始编号或日期。保留 system:manage + record:manage、审计、private/no-store、4秒语句和1秒锁超时、会话及请求隔离。原工作台增加患者住院来源，不提供融合/写入操作。旧业务患者查询、导入、编辑、访问授权、触发器不改变；新的 sjh 尚未接入用户录入和导入，archive_id 尚未开放正式写入。

### 证据

- 组合工具调用一次被安全检查拒绝且工作区未变化；随后用正常文件编辑工具建立本地提案和测试。RED=/tmp/mrr-patient-red.KEKQtm/maven.log，缺少 archive_patient_reconciliation_v1(bigint,bigint,integer) 失败。GREEN=/tmp/mrr-patient-green.SNNo1n/maven.log，19/19，PG16.16/Java21。
- 最终隔离 PG16 / Java21 /tmp/mrr-patient-final.gTH74H/maven.log：./mvnw -B -ntp -Dtest=DiagnosticEndpointPermissionsTest -Dit.test=FlywayFreshDatabasePostgresqlIT,DataRelationOverviewPostgresqlIT,DataQualityRepairOrderPostgresqlIT,InternalDisclosureAuditPostgresqlIT verify，18单测+48集成=66/66，零失败/错误/跳过；集群已停止。验证升级前后历史患者原字段完整快照，新增字段为空；规范化低位唯一、多来源、不同SJH高位多次住院、缺SJH竞争来源、错链、显式空号、跨BAH冲突、无主档、无效代码、超限、分页、FK拒绝无效目标及删除被引用主档、权限拒绝和实际SQL不泄露患者值。精确升级清单增加新迁移及计数，保留原快照和迁移checksum校验。既有真实账本审计测试新增PATIENT路由，拒绝/INTENT/OUTCOME/no-store均检查。
- 前端 lint:tsc、变更范围ESLint/Stylelint、mock:check dev/pages 263/263、data-relations单测6文件51/51。MRR_E2E_PORT=9179 pnpm exec playwright test e2e/archive-reconciliation.spec.ts --project=chromium --workers=1，6/6（5业务+1预热），/tmp/mrr-patient-e2e.log，新增候选/缺号/重复来源/无写入口/403清理用例。Vite旧配置警告及单测组件警告保留。无关生成env.d.ts已恢复。
- 额外患者导入/编辑/分析兼容测试组合命令被安全检查拒绝，未算作完成；正式写入前补该专项、真实角色和HTTP端到端、代表性规模执行计划、索引构建锁窗口及现场验证。AI自审不是独立审批。新增索引和FK有迁移锁/扫描成本，未测试实际医院规模。无生产访问、无历史回填、无发布。远端P1 Issue待关联。

### 下一步

P1.3 患者来源SJH可选录入/导入，保留旧文件格式兼容，核实真实来源字段；统一编号修改的关联失效契约。P1.4 复用修复工单及证据版本，受控确认一对一候选，检查所有来源、并发重复、旧关联、权限及恢复；只有完成后才开启正式关联并增加唯一约束（并发竞争必须由DB约束兜底）。P1.5 将旧 BAH 模糊患者查询区分候选/确认，切换按 archive_id 精确读取并验证授权、历史缺失和统计快照。无权威SJH或可信住院流水的高位数据不自动匹配。

## P1.3 本地 P1 变更提案

仅补来源SJH编辑/导入/导出，不推断或写入 archive_id。旧编辑请求未提供SJH（含null）保留既有来源号，显式空字符串清空；编辑事务锁定患者行，已关联行拒绝普通编辑，后续受控工单才允许更正。SQL更新也限制 archive_id IS NULL。旧导入缺SJH不覆盖已存来源，整行其他值相同视作旧格式重复；显式不同SJH不去重；有同一SJH而其他字段不同的来源不自动合并，保留冲突治理。新增SJH正整数/long上限校验，保留原始前导零，身份冲突由既有对账判断。旧CSV八列仍可导入；导出和模板增加可选列，不导出内部关联ID。测试合成数据、旧客户端、无关联写入、拒绝已关联编辑、权限与审计。回滚为本地撤销提交，已录入SJH保留，旧读写入口不得用于已关联数据。生产规模与权威来源待确认。

### P1.3 实施证据（2026-12-09）

基线14aa4ad0。复用现有 PatientService、SearchMapper、PatientImportService、DataExchangeExportService、PatientController 及数据交换入口，不另建服务或接口。普通编辑事务在既有授权围栏内 SELECT FOR UPDATE，已关联行拒绝编辑；Mapper UPDATE 亦有 archive_id IS NULL 谓词。当前保护仅覆盖受控普通业务入口，不是数据库角色级禁止任意SQL写入；后续确认服务必须遵循同一锁顺序并保证唯一约束。内部 archiveId 不序列化，不进入普通患者更新请求。可选来源 sjh 格式使用 MedicalRecordCodeUtils，共用格式校验，不确定权威或推断缺失值。来源字段未提供/null保留原值，空字符串明确清空；旧客户端/旧响应不自动清空。导入保留旧八列，可选第九列sjh，去重比较含显式SJH；缺SJH且其余字段相同跳过已有行，不能区分完全相同的历史住院事实，待治理；不同来源格式不强制合并。同案其他字段差异继续保留来源，暂不实现按确认住院身份更新。无主档/关联写入。CSV及患者Excel导出追加SJH，列表展示不改变原BAH查询跳转或授权。更新数据交换模板、Mock及用户指南。

- RED /tmp/mrr-patient-sjh-red.log：新契约测试编译失败（缺少SJH与行锁Mapper方法）；最终隔离PG16.16/Java21 /tmp/mrr-patient-sjh.hOxVor/maven.log：./mvnw -B -ntp -Dtest=PatientServiceTest,PatientImportServiceTest,PatientEditControllerTest,PatientControllerTest,DiagnosticEndpointPermissionsTest -Dit.test=DataExchangeValidationPostgresqlIT,CsvExportConnectionPostgresqlIT,MedicalImportAuthorizationPostgresqlIT,FlywayFreshDatabasePostgresqlIT verify，43单测+37集成=80/80，0失败/错误/跳过，集群已关闭。实际Mapper验证保留/修改/清空SJH、long溢出拒绝、已关联记录拒绝、直接Mapper更新0行及完整行快照不变；导入验证不同SJH、旧格式重复、不建档不关联、无效SJH拒绝、CSV前导零；原导入授权、连接释放及Flyway回归通过。JaCoCo旧执行数据与DataExchangeController类不匹配警告；不声明覆盖率验收。
- 前端类型检查、变更范围ESLint/Stylelint通过；患者及Mock单测最终5文件25/25（/tmp/mrr-patient-sjh-unit-final.log），新增旧响应省略及显式清空用例；Chromium demo-completeness 2业务+1预热=3/3（/tmp/mrr-patient-sjh-e2e.log），实际下载模板及合成CSV，未使用真实数据。保留既有Vite配置与Vue测试警告；无关生成env.d.ts恢复。
- 无新增迁移、无生产连接、无历史回填、无推送发布。此次未单独测试含SJH的真实Excel导入/导出往返、患者分析和真实角色端到端；需补并发确认与普通编辑竞争、来源权威/真实数据分布及索引性能、Chrome86/现场验收；原BAH查询与访问规则未切换。P1.4 优先实现正式确认的证据快照、状态机及数据库唯一约束后再开放写入；确认机制完成后逐步替代目前已关联行全部普通编辑拒绝的保守门禁。远端P1 Issue关联与独立审查待发布阶段。

## P1.4-A 唯一约束与内部证据快照（P1 本地提案）

现有修复工单 Scope、origin CHECK、补偿契约仅覆盖 SCAN/BOX 和普查扫描，不直接套用。先建立数据库一对一不变量（唯一非空 archive_id，仍允许任意未关联来源）和内部只读版本快照；重复正式关联导致迁移失败，不删除或挑选历史记录。后续 P1.4-B 在既有工单扩展明确患者 origin/类型、双人审批、版本重检、并发围栏和补偿，不另建工单系统。

内部快照仅对当前未关联且唯一患者候选生成；复用 P1.2/M1，核对统计和装箱的 BAH/SJH/已关联主档证据与登记来源最近事件（包括撤销）。每个分支最多51，触顶阻断；不扫描全量影像，不匹配姓名、身份证，不确认权威。版本绑定患者/主档、相关统计/装箱整行及 MVCC 版本、登记最新事件、规则版本。仅供服务端存储比较，不传给浏览器、不记录原值或摘要到日志。没有候选、冲突、超限均无摘要。摘要不是授权、不是持久单调版本号，后续必须在事务围栏内重读，验证来源权威、扫描/HIS证据、真实权限、审批时效及回滚。无正式关联写入口，无历史回填，不改旧读写路径。测试先行，隔离PG16。回滚未部署撤销提交；已部署保留唯一约束与数据，必要时前向移除未用函数；生产索引构建锁窗口需单独评估。

### P1.4-A 实施证据（2026-12-09）

基线0a9bf4e9，单工作区。新迁移 V20261210110000__patient_link_evidence.sql：先建非空 archive_id 唯一索引、再移除旧普通索引，不强制非空；重复正式关联时事务迁移失败，不删除或择优改写。内部 archive_patient_link_evidence_v1 只为当前未关联唯一候选生成 SHA-256 证据指纹；复用患者/病案身份解析，四分支（同BAH、低位隐式上架号、显式SJH、现有关联）有界观察统计和装箱，分别最多51条；核查编号、关联冲突与登记最新事件（含REVOKED）。快照绑定患者/主档和相关统计、装箱整行及xmin、登记最新事件与规则版本，UTC序列化；不是持久单调版本号或授权，不包含扫描/HIS全证据，缺少权威来源仍须核实。撤销PUBLIC执行权限，未来按运行角色最小授权；未接入API、工单或正式写入。旧患者对账函数通过新前向迁移修复高位显式SJH与低位隐式BAH竞争来源漏检，rule_version=2；未改动旧迁移文件。快照拒绝冲突和上限，结果计数不保证物理I/O上限。
- RED /tmp/mrr-patient-evidence-red.oXX5Mi/maven.log：新函数缺失；首轮GREEN /tmp/mrr-patient-evidence-green.UUueuH/maven.log通过。
- 扩展回归 /tmp/mrr-patient-evidence-final.iOhU9u/maven.log：33单测+59集成=92/92（权限、患者编辑/导入、Flyway、原修复工单、审计、数据关系、数据交换）。包括两连接竞争：未提交时第二连接lock_timeout，提交后唯一违反；空值可多行、释放后可关联；重复正式关联升级拒绝，原始行快照和旧索引不变；证据稳定/变化、统计及装箱冲突、登记撤销、超限、无PUBLIC执行权限。所有写入均为隔离PG16合成测试数据。
- 自审新增隐式上架号碰撞修正及UTC序列化后，组合测试启动命令被安全检查拒绝，核查未执行；重新使用已核实的隔离测试集群运行Flyway及权限专项：/tmp/mrr-patient-evidence-final.iOhU9u/review.log，18单测+24集成=42/42，零失败/错误/跳过，BUILD SUCCESS，集群已停止。包含新增隐式竞争用例；92项完整回归是在最终修订之前，未声称完整最终回归。无前端变更，未重复前端测试。
- P1.4-B 尚未实现。正式写入前须扩展既有工单类型与来源契约，绑定快照版本及人工权威证据，审批、执行、复验和补偿在统一事务围栏内重读并处理并发、撤权、异常及审计；不能把本函数输出当作完整证据或授权。待核实真实角色及摘要执行授权、统计/装箱/扫描/HIS权威语义、实际索引构建锁窗口、代表性性能及现场验收；未访问生产、未历史回填、未发布。

## P1.4-B1 患者关联工单申请与独立复核（P1 本地提案）

扩展原工单而不是新增工单系统。患者来源独立 origin：内部外部复核引用 UUID（仅不透明引用，不证明材料真实）、候选证据指纹及规则版本；保留原 source/target 指纹、事件审计与活跃实体唯一性。不伪造质检运行或普查来源。申请必须指定当前候选目标及复核引用；审批人必须不同且明确提交相同引用和目标，重新检查完整有限证据。禁止走普通质检申请/审批路径，默认关闭 app.data-quality.patient-review-enabled（同时受原开关、双权限、只读维护保护）。内部服务方法暂不开放HTTP或UI。审批仅表示技术复核，不等于临床权威或可执行授权。取消复用原状态机，数据库约束禁止患者工单进入 APPLIED/VERIFIED/COMPENSATED 等状态；本批绝不修改医疗表数据。

申请/审批使用事务READ COMMITTED、短 NOWAIT SHARE 锁（主档、患者、统计、装箱、登记事件）冻结有限证据的写入域后读取；锁前检查权限，保持与原工单一致的工单行/主档顺序。会阻塞冲突的批量导入或登记，失败则重新查询；仅短事务，不跨人工等待。未来执行需要独立检查并使用合适的写锁级别及版本策略。所有原始患者字段与指纹不返回客户端或日志。真实运行角色、原始材料验证、扫描/HIS证据与权威规则仍未解决。前向迁移与旧工单兼容，回滚禁用开关、保留审计；未部署可撤销提交。仅隔离PG16合成测试；发布前补P1 Issue及现场验证。

### P1.4-B1 实施证据（2026-12-09）

基线7702821f，单工作区。新增 V20261210120000__patient_repair_review_origin.sql，扩展原工单 origin/实体约束，患者内部复核引用UUID（非零）、证据SHA-256与规则版本，禁止混用质检/普查来源；患者工单仅允许PROPOSED/APPROVED/CANCELLED，禁止已执行、复验、补偿及旧工单复发语义。既有原工单事件审计及活跃实体唯一索引保留。DataQualityRepairOrderService 新增内部 proposePatientReview/approvePatientReview，默认关闭独立开关，同时要求原权限与维护模式门禁；普通approve拒绝患者，apply明确拒绝患者正式关联。取消使用原流程。内部审批必须不同人员、同一目标及引用、当前快照版本相等。复用现有审批事件事务。READ COMMITTED与实际事务检查；五张证据表SHARE NOWAIT短锁防止同一时刻插入/修改候选及登记；无长期锁。未绑定可验证的权威材料对象、未覆盖扫描/HIS、未提供预览确认令牌或HTTP/UI；不能将内部UUID或APPROVED当作临床确认或可执行授权。后续须在展示/审批时绑定经核实材料及证据版本，重新设计执行后快照和补偿；现有仅预关联函数不能直接复用于执行后复验。表级锁会与导入及其他写入竞争，须现场评估并保持短锁或进一步收敛锁域。

- RED /tmp/mrr-patient-review-red.log，缺少内部工单方法导致编译失败；GREEN /tmp/mrr-patient-review.0VcQ4V/maven.log，18单测+34集成=52/52。
- 最终 /tmp/mrr-patient-review-final.2PPeyV/maven.log，隔离PG16.16/Java21，./mvnw -B -ntp -Dtest=DiagnosticEndpointPermissionsTest,PatientServiceTest,PatientImportServiceTest -Dit.test=DataQualityRepairOrderPostgresqlIT,RepairOrderTransactionPostgresqlIT,FlywayFreshDatabasePostgresqlIT,InternalDisclosureAuditPostgresqlIT,DataExchangeValidationPostgresqlIT,DataRelationOverviewPostgresqlIT verify，33单测+63集成=96/96，零失败/错误/跳过，BUILD SUCCESS，集群已停止。验证默认关闭、候选不一致、重复工单、同人审批、复核引用不一致、证据修改/竞争来源、取消、旧入口禁止患者审批/执行、DB禁止已执行状态和空指纹；真实Spring事务代理及独立连接对五表持有写锁，审批拒绝且原工单不变；模拟申请/审批审计失败事务整体回滚。既有迁移、扫描/装箱工单、数据交换、权限和披露审计回归均通过。角色依赖为Mock，非真实角色或独立临床审批。
- 本批未修改前端、未开放新的HTTP入口、未改患者/主档业务记录，未访问生产、未回填、未推送。P1.4-B2 仍需核实权威材料来源、请求身份与真实角色、执行/复验/补偿语义、并发性能、锁窗口、正式API审计及界面状态区分。远端P1 Issue和现场独立验收待补。

## P1.4-B2-A 复核材料绑定与撤销（P1 本地提案）

本批解决B1任意UUID无法核实材料的问题，沿用登记证据账本模式：只保存人工核实声明的材料UUID/SHA-256、来源行ID、目标主档ID、当前内部快照指纹及规则版本、核实人及时间。材料与撤销事件仅追加；不保存原始文档，不声称验证了外部文件真实性。材料登记人必须是工单申请人，独立审批人重新核对同一材料引用、来源目标、快照版本及未撤销状态。材料可被有权限人员撤销；已撤销的申请/复核不再有效，不自动修改历史工单状态或医疗记录。已批准但撤销的历史工单仍需取消，不能执行。采用复合外键确保工单绑定精确材料，历史无材料工单保留且只允许取消，拒绝新建未绑定工单。既有扫描/装箱/普查工单不变。

仅内部服务，默认关闭，保持既有双权限、READ COMMITTED及短NOWAIT锁；复核冻结撤销表以阻止并发撤销。材料登记及撤销为单一追加记录，不提供外部上传或HTTP。B2后续正式执行、复验、补偿、界面状态及真实权威核验仍待实施，当前数据库禁止正式关联。测试合成数据及真实代理事务；无生产、无回填、无发布。回滚先关闭开关，保留审计与材料元数据，未部署可撤销本地提交。

### P1.4-B2-A 实施证据（2026-12-09）

基线a0e376ef，单工作区。新增 V20261210130000__patient_review_material_binding.sql。材料登记/撤销两张窄表，仅保存不透明材料引用和摘要、核实人/撤销人、时间及目标与证据版本；不保存原始文档，不对外声明文件已实际鉴真。复合外键同时绑定材料ID、患者行、病案、指纹、规则版本、申请人；旧无材料工单历史不改写、只可取消，新增未绑定工单拒绝；患者工单证据来源不可改写，材料及撤销仅追加。服务端生成登记ID，申请人与登记人一致，审批人独立，批准前验证未撤销、目标及当前证据。撤销仍受原双权限/写入门禁，独立患者复核开关关闭后可撤销；不自动改变已批准工单状态，仍须取消。复核事务增加撤销表 SHARE NOWAIT 短锁，防止并发撤销；直接SQL角色隔离尚待部署验证，不宣称数据库可以核实人员或文档真实性。原HTTP/UI不新增写入口，数据库与服务继续禁止正式关联执行。

同一迁移引入内部 archive_patient_link_snapshot_v1(patient_id,expected_archive_id)，原 archive_patient_link_evidence_v1 委托新函数的未关联模式，保留原有指纹计算及规则版本。已关联模式仅接受当前唯一正确关联且无有限证据冲突/超限，产生关联后快照；含实际 archive_id 与 xmin，不能直接与关联前指纹比较。未来正式写入事务须保存关联后指纹、校验其他事实不变，后续复验比较后置快照。函数公共执行权限撤销；运行角色需要对两个内部函数最小执行权限。快照仍不覆盖扫描/HIS全部权威证据，不能单独授权。

- RED /tmp/mrr-patient-material-red.log，新契约方法缺失导致编译失败。首轮 /tmp/mrr-patient-material.89zDiD/maven.log，18单测+37集成=55/55。
- 最终 /tmp/mrr-patient-material-final.weuqiq/maven.log，隔离PG16.16/Java21：./mvnw -B -ntp -Dtest=DiagnosticEndpointPermissionsTest,PatientServiceTest,PatientImportServiceTest -Dit.test=DataQualityRepairOrderPostgresqlIT,RepairOrderTransactionPostgresqlIT,FlywayFreshDatabasePostgresqlIT,InternalDisclosureAuditPostgresqlIT,DataExchangeValidationPostgresqlIT,DataRelationOverviewPostgresqlIT verify，33单测+65集成=98/98，零失败/错误/跳过，BUILD SUCCESS，集群已停止。新增材料不存在/核实人错误/无效摘要/撤销/证据变化、旧工单升级前后完整快照、复合外键错误申请人/目标/指纹拒绝、材料及撤销不可覆盖、来源不可改写、关联前指纹迁移兼容、关联后快照稳定/目标错误/新竞争来源/主档变化测试。真实Spring事务代理及独立连接增加撤销表锁竞争测试；原审计事务回滚及扫描、装箱、患者编辑导入、数据库迁移回归通过。测试仅合成材料、模拟权限，未进行实际医院文档鉴真及真实角色验证。
- 本批未访问生产、未开放患者正式关联、未执行历史回填、未修改前端、未推送发布。下一步须先确认可核实权威材料来源及核验程序，完成预览到人工确认绑定、正式执行后快照、撤权与补偿、性能及真实角色验收；表级锁对导入并发的成本待验证。未部署可撤销提交，已部署禁用独立开关并保留材料、审计，不删除历史；远端P1 Issue及现场验收待补。

## P1.4-B2-B 内部单条执行、复验与补偿（P1 本地提案）

新增独立默认关闭 patient-link-execution-enabled 开关，仅内部服务，无 HTTP/UI。技术复核不自动成为执行授权：原审批人必须显式提交相同材料引用、外部材料摘要和预期目标，仍需在院方授权与原始材料真实性核实后才可启用。检查原双权限、真实事务 READ COMMITTED、24小时审批时限、当前未撤销材料与前置指纹。工单行 NOWAIT、主档 SHARE、患者 SHARE ROW EXCLUSIVE、统计/装箱/登记/撤销 SHARE NOWAIT，所有证据写入域冻结；避免两个执行者同时升级 SHARE 锁。只更新单条 mr_patient.archive_id IS NULL；前后对比患者非关联属性、检查后置快照，写入工单后置指纹与行版本及同事务事件，失败全回滚。不改变 mr_archive/其他源表。普通工单 API 不得处理患者执行/复验/补偿。

独立复验人（不是原执行审批人）核对后置快照与仍有效材料，原审批人可补偿 APPLIED/VERIFIED，包含材料撤销后的补偿；但关联、患者版本或其他快照变化时拒绝自动补偿，转人工异常治理。补偿仅解除原工单关联，保留患者字段与证据、后置指纹和审计；重新申请须重新核实。补偿在独立执行开关关闭后仍可用（原全局门禁及事务约束保留）。数据库允许患者执行状态仅在材料、后置指纹、已执行行版本完整时成立，禁止篡改后置指纹；不声称防御任意有权限SQL或原始材料鉴真。隔离合成测试，不上线、不回填；真实角色、证据权威、影像/HIS全量一致性、生产锁成本及读取授权迁移待现场验收。回滚关闭执行开关，保留已有关系与历史，必要时走受控补偿。

### P1.4-B2-B 本轮实现状态：待数据库验收，不提交

基线6e9ad3a4。已编写新迁移 V20261210140000__patient_repair_execution.sql、内部 executePatientLink/verifyPatientLink/compensatePatientLink、默认关闭独立执行开关及事务集成测试。原通用 apply/verify/compensate 路径不开放患者执行。新迁移限制状态转换、审批历史及执行后指纹/版本不可改写；执行只更新单条 archive_id，复验和补偿需后置快照一致。新增集成用例包含关闭开关、错误执行人/摘要、锁冲突、审计回滚、重复执行、历史篡改、独立复验、材料撤销、证据过期及变化、补偿；这些用例尚未执行。
- RED /tmp/mrr-patient-execution-red.log：缺少新方法导致测试编译失败，符合测试先行预期。
- 最终 ./mvnw -B -ntp -Dtest=DiagnosticEndpointPermissionsTest,PatientServiceTest,PatientImportServiceTest test，/tmp/mrr-patient-execution-unit.log，BUILD SUCCESS；主代码与测试代码编译成功。JaCoCo旧执行数据不匹配警告，不声明覆盖率验收。
- 隔离PostgreSQL完整回归启动命令被工具安全检查拦截，未执行数据库迁移、真实事务及新增集成测试。没有访问生产数据、没有回填或开放新HTTP/UI入口。现有修改保留在工作区，暂不提交，不宣称P1.4-B2-B验收完成。后续先完成数据库及原工单回归、审查跨来源不变量，再决定提交和下一阶段。外部材料真实性、真实授权及规模性能仍待现场核实。

### P1.4-B2-B 续轮入口加固（2026-12-10，仍待数据库验收）

基线仍为6e9ad3a4；原五项未提交修改存在，无其他工作区。已核实之前的隔离PG16集群停止，尝试启动该隔离集群进行完整回归再次被工具安全检查拒绝；未执行启动命令，不绕过检查，不使用医院库。新增 PatientLinkExecutionGuardTest（10项纯Mock单测），覆盖执行关闭、复核关闭、全局关闭、维护/只读、授权拒绝、无事务、错误隔离级别、非法摘要、原通用执行/复验/补偿拒绝患者类型。RED /tmp/mrr-patient-execution-guards-red.log，9通过1失败，关闭执行开关仍先查询事务隔离级别；将独立开关检查提前到业务事务隔离查询之前，保留原授权门禁；审批共用patientOrigin读取避免重复实现。GREEN /tmp/mrr-patient-execution-guards-green.log，./mvnw -B -ntp -Dtest=PatientLinkExecutionGuardTest,DiagnosticEndpointPermissionsTest,PatientServiceTest,PatientImportServiceTest test，43/43、零失败/错误/跳过、BUILD SUCCESS。新增测试不使用数据库，不能证明真实授权/SQL/事务回滚/锁/补偿成立。尚未执行新迁移和集成测试，保留未提交工作区、原功能默认关闭，不开放新HTTP，不回填、不访问生产、不推送。P1.4-B2-B不得标记完成，后续验收应使用授权的隔离测试环境运行完整既定回归，真实材料权威、实际角色和性能仍待确认。

## 患者关联权威来源与数据库角色复核（2026-12-10）

关联 #142、#350。现有 `archive_patient_link_snapshot_v1` 覆盖患者、主档、统计、装箱和上架号登记的有限证据。已登记的材料引用及 SHA-256 可校验同一份材料，不能独立证实材料源头或对应的住院归属。仓库现有材料及本机合成环境未提供经院方确认、可追溯到具体住院且能独立核验的权威记录。正式关联仍需明确权威来源、稳定住院标识、材料核验人和历史冲突处理规则。

应用部署模板使用 `mrr_app`。本轮在独立 PostgreSQL 16.16 合成库复验同所有者与独立角色。已发布迁移撤销了快照函数和旧兼容函数的 PUBLIC EXECUTE。仅有 app schema 使用权和表 SELECT 的角色直接调用两个函数均返回 SQLSTATE `42501`。仅授权旧兼容函数仍不能调用其内部快照。单独授权快照后直接调用成功，两函数均授权后兼容入口也成功。

对独立角色授予 SELECT 后，执行所需的 SHARE 表锁仍返回 `42501`；仅补 `mr_patient.archive_id` 的列级 UPDATE，SHARE ROW EXCLUSIVE 表锁仍被拒绝。同所有者测试角色的快照调用与相关表锁成功。以上为本机角色模型实测，院内迁移与运行角色的所有权和授权仍待核验。检查现场角色时逐项核对函数、底表和执行锁权限；沿用窄授权及现有审计边界。

结论保持 P1 执行待验收状态。候选执行代码及前向迁移留在工作区，独立开关维持默认关闭，临时验证角色与数据库已删除。

### P1.4-B2-B 隔离执行机制验收（2026-12-11）

历史未验收记录见上。当前已通过两轮新建隔离合成 PostgreSQL 16 专项：初轮43单测+71集成；新增独立尝试审计、候选迁移故障、并发与真实撤权后，最终43单测+74集成全部通过（Flyway26、工单11、真实事务6、披露审计13、关系9、交换9）。Maven verify及报告校验退出0，隔离实例停止。证据 /tmp/mrr-it-g4se2ixh/maven.log、/tmp/mrr-p1-close-20261211.seLIfl/verify.log。

候选迁移后段真实表名冲突触发回滚，原约束、历史及探针数据一致，候选列/触发器未残留；清除合成冲突后重跑执行1次，再跑0次。两执行线程同一工单一成一拒，唯一APPLIED状态事件；竞争主档/错目标拒绝。真实MedicalAccess委托及签发/验签合成JWT，提交角色撤权或令牌撤销后旧会话均403，未执行关联。

独立尝试账本 mrr_patient_execution_attempt 记录授权通过且进入执行/复验/补偿的尝试，INTENT 在独立事务持久化，失败503；OUTCOME 在业务事务完成后按COMMITTED/ROLLED_BACK/UNKNOWN写入，失败保留INTENT及带随机关联ID的错误日志，不伪造结果、不重放。工单事件仅记录同事务成功状态变更，非尝试审计。竞争/错误目标等四次执行尝试有4对记录，其中1提交3回滚；真实约束注入INTENT失败零写入，OUTCOME失败的补偿仍真实提交，保留INTENT及完整工单补偿事件。拒绝授权发生在入场前，不生成执行尝试INTENT。没有记录患者内容、材料摘要或令牌。尚未实现独立账本缺口自动修复/告警闭环、现场权限与并发负载验证。只验证隔离服务机制，独立开关默认false，无新增HTTP/UI入口，不放行生产写入或部署。
