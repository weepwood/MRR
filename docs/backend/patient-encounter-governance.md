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
