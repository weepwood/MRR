# 数据治理专项：R0 复核与 R1 首批只读普查
日期：2026-12-09。风险：P1（大表数据诊断）；本地变更提案，未提交远程 Issue，未获生产执行授权。

## R1.1 导入文件内身份冲突复验（2026-12-11）

扫描和装箱导入在暂存前核对同一文件内的身份声明，预演和提交使用同一规则。扫描文件同一上架号声明不同病案号、装箱文件同一规范上架号使用不同原值时，两种模式均拒绝整批，主档、扫描及装箱表保持原行数，新增错误内容不回显编号。允许高位病案号配两个不同的显式上架号，真实写入后分别关联到不同主档。

两项隔离 PostgreSQL 16.16 新用例在基线均因错误接受冲突文件而失败。独立提交树上的 Maven `clean verify` 最终通过 21 项单测及 9 项集成测试，包含导入授权撤销和扫描缓存回归。复核范围限文件内部及现有导入链路。不同文件之间、旧触发器并发与权威来源仍属主档写入收口事项。AI 已分别复核规格、代码与用例。可撤销本次提交恢复原预检行为，现有迁移及历史数据无需回滚。

## R5-B 历史质量观察展示复核（2026-12-11）

质量工作台区分成功批次的零计数、未完成批次的未知值与已经保存的部分样本。普查工作台将规则匹配行及失效标志行标明为历史观测。未知规则代码及与 JavaScript 原型属性同名的代码统一显示口径未知。原型同名测试在候选上失败，修复后通过。

独立提交内容通过 7 个文件的 59 项前端单测、ESLint、Stylelint、`vue-tsc` 及 11 项合成 Mock Chromium 用例（含 1 项预热）。复核覆盖样本读取失败与恢复、权限撤销、历史复核和当前观测。浏览器预热记录了既有外部调阅调试页的 Mock 渲染异常。工单绑定事件追溯和正式关联执行各自待验收。

## R5-C 普查工单只读来源复核（2026-12-11）

工单审计保留精确的普查任务、影像记录和绑定复核事件引用。可定位时复用已有只读普查接口，展示对应观测的最新复核和分页历史。现有返回没有事件主键，精确定位绑定事件需要另行评估服务端投影。引用缺失、编号溢出、数字精度不足或实体不一致时停止跳转。会话和工单切换清除旧弹窗。

独立提交内容通过 61 项前端单测、ESLint、Stylelint、`vue-tsc` 与 4 项 Mock Chromium 用例（含 1 项预热）。即使 Mock 返回可写，来源弹窗仍隐藏写入操作，自动化记录零 POST。既有人工复核和普通工单用例通过。当前证据覆盖合成浏览器与已有接口契约，现场权限和精确绑定事件投影仍待验收。

## 现状、范围与决策

- 复用 DataRelationRepository / DataRelationService / 现有数据关联工作台；后续接入现有质量任务、人工复核及修复工单，不新建通用调度平台。
- DataQualityCheckCatalog 近期检查只覆盖最大 ID 减 50 万范围；缺失关联估算包含全部 NULL 关联、近期样本过滤有效扫描，两者口径不等同；每条规则默认仅持久化 200 样本，不能作为全量待处理清单。
- 当前已存在 app.numeric_code_key 比较键和主档表达式索引。保留原始编号；高位病案号须有上架号，唯一候选不是自动修复授权。
- 首批仅提交可独立测试的只读 SQL 探针；不是新的运行时服务、Flyway 迁移或生产批处理任务。未接真实医院数据库。
- 病案缺失需独立权威目录，不能从现有主档反推；扫描行数不等于病案数量。患者、住院、病案及页的基数待核实。
- 既有候选规则允许低位病案号唯一匹配；高位编号的上架号长度等条件沿用修复工单当前规则。非数字或不足证据的编号不得擅自关联。

## 执行与结果

`mrr-db/diagnostics/scan-link-census.sql` 每次仅处理固定上界内的一个主键游标页（1–10000行），事务只读，语句超时10秒、锁等待1秒。只返回内部扫描ID及两个分类；不输出姓名、证件号、病案号或文件路径。内部ID仍属于受控医疗数据，禁止上传或公开。
- link_state 表示当前外键/关系；candidate_state 表示基于当前主档的候选证据，独立分类。
- NO_CANDIDATE 仅表示已知主档中没有匹配，不等于病案或文件实际缺失。
- LINKED_MATCH 表示编号及唯一候选一致，不代表已确认患者身份或文件完好。
- INACTIVE 与 ACTIVITY_UNKNOWN 分开，不得将未知上传状态视为正常。
- 实际执行前由授权人员确认数据源、只读账号、表索引有效性、负载预算和上界；固定 upper_id，按实际最后返回的 scan_id 推进 after_id。仅空页表示该范围遍历结束；超时不推进游标。各页为独立快照，不承诺全局时间点一致性，后续须补变更对账。探针不持久化检查点，断点需调用方管理；尚未接入 API 或 UI。
- 禁止用此探针直接触发回填；后续仅将证据交给现有受控工单。回滚本轮只需撤销新增诊断文件，不涉及数据库迁移。

## 验证

本地隔离 PostgreSQL 16（临时 Unix socket、无 TCP、合成数据）：
`PGBIN=/opt/homebrew/opt/postgresql@16/bin bash mrr-db/diagnostics/tests/test-scan-link-census.sh`
测试覆盖20条分类、多个游标页、固定上界、空页、限制、恶意输入拒绝、只读角色和原始记录不变；使用仓库真实编号比较键迁移及索引。未运行完整后端门禁、真实大表 EXPLAIN、生产负载和跨库验证。

## 后续（不得据此宣称完成）
R1：检查批次持久化、断点及证据分页，按实际权限、维护状态与任务预算接入现有任务；补充并发写入、取消、重启和负载测试。
R2：登记权威数据源与应有病案目录、源范围和时效。
R3：扩展统计/患者/装箱/旧库对账、业务基数和未匹配证据。
R4及以后：异常稳定键、历史复查、覆盖投影、修复预演及复用工作台。

## 2026-12-09 业务规则修订（维护者补充）

- 低位数字病案号（<10000000）：病案号等于上架号且唯一。未录入 sjh 时使用 bah 作为有效上架号，仅用于比较；显式 sjh 与 bah 不同是编号冲突，不自动改写原值。
- 高位病案号（暂按既有边界 >=10000000，恰好等于阈值待确认）：病案号为同一患者多次住院共用的编号，上架号定位单份病案，二者均需校验。不得把高位 bah 重复当成重复病案，不能只凭 bah 自动关联。普查不以既有修复工单的四位长度限制判为无效；正式写入规则仍保留，待现场核对。
- 有效上架号在两个编号模式之间统一检查。低位 bah 与另一条主档显式 sjh 发生碰撞时，作为多候选或冲突处理；不得自动选择。
- 数字比较沿用 numeric_code_key，不补零、不修改原始编号。非数字或信息不足的数据单独复核。
- 修订仅影响只读诊断探针；现有 Java 解析、数据库触发器、主档唯一约束、人工修复工单尚未迁移。后续必须统一规则，测试前不得批量回填。

### 上架号连续性与证据

连续性针对有效上架号，而非高位病案号。只在明确的编号段/已知分配边界内查找断号，不将未来尚未分配的编号计为缺失。来源覆盖、时间范围、检查结果和登记依据必须分别记录。

| 分配证据 | 数据存在证据 | 判定 |
|---|---|---|
| 已分配 | 病案在目标源存在且身份一致 | 正常（相应来源） |
| 已分配 | 完整检查后目标源不存在 | 确认缺失（相应来源） |
| 已分配 | 来源不可用或检查未完成 | 未知/未检查 |
| 已确认空号 | 无病案记录 | 确认空号，不计入应有病案分母 |
| 已确认空号 | 找到病案记录 | 空号登记冲突，待核实 |
| 无分配证据 | 连续区间内找不到记录 | 断号待核实，不计入确认缺失 |
| 无分配证据 | 存在记录 | 已观测，分配证据待补 |

空号登记需来源/证明、确认人、时间、版本及撤销/复核历史，禁止仅凭断号自动登记为空号。缺失需记录具体数据源（主档、统计、扫描元数据、文件、实体病案等）而非一个全局布尔值。若登记和实际数据冲突，不覆盖历史事实。权威分配台账与已有空号清单的实际位置尚未确认；本轮不创建虚构登记，不运行真实编号段检查。

测试更新：原规则对低位矛盾编号和跨模式重复上架号存在误判，新增失败样例后修正；隔离 PostgreSQL 16 合成分类扩展至30条，包含边界、短上架号、跨模式碰撞、低位隐式上架号和明确冲突，游标、只读角色及原数据不变测试继续通过。

## R2 首批：编号连续性与主档对账探针

新增 `mrr-db/diagnostics/shelf-number-census.sql`。本轮仍为只读诊断，不创建正式登记台账、API 或任务。
- 输入明确的正整数上架号闭区间（最多10000个编号）和已核实的分配登记 JSON（最多10000条、2MB）；空数组代表无登记依据。允许跨批次重复传入相同证据，按比较键归并；分配与空号同时出现时保留冲突。正式系统不得把无来源的 JSON 当作已确认事实，此输入仅为诊断契约。
- 独立返回 allocation_state（ALLOCATED/VACANT/UNKNOWN/CONFLICT）与 master_state（PRESENT/ABSENT/CONFLICT），再派生 census_state。仅检查当前 mr_archive；MASTER_MISSING 意为已分配但主档缺失，不是所有数据源均缺失。VACANT_REGISTERED 仅说明登记为空号且当前主档未发现，不代表扫描、统计、旧库、文件均无病案。
- 以有效上架号查主档，复用已有 bah/sjh 比较键索引；每条分支最多取2个候选以识别歧义；合并同一主档避免低位 bah/sjh 同时存在被重复计数。无有效 bah 的主档或低位 bah/sjh 不一致算冲突；绝不自动修复。
- 参数非法直接失败；每批为独立只读事务（10秒语句超时、1秒锁等待），失败不是缺失证据；不推断区间分配边界、不修改编号、不自动扩大区间，不访问实际医院库。
- 复用隔离 PostgreSQL 16 测试脚本，新增13个编号分类、前导零相同/相反登记、无登记、主档冲突、短号/高位号、bigint 边界、非法范围/证据、10000号批次及主档指纹不变测试。真实大表计划、负载、权威登记来源和其他数据库仍待验证。
- 回滚：撤销本批诊断代码即可，无 Flyway 迁移或生产数据变更。后续建立受权限/审计保护的登记持久化和来源证据版本，再接入正式工作台和任务；禁止把此探针直接用于生产批量写入。

## R2 第二批：上架号登记证据持久化

P1 本地变更提案：新增 Flyway 迁移 `V20261209190000__shelf_registration_evidence.sql`，不修改历史迁移、不变更原病案表、不自动登记历史编号。暂未接真实台账，不启用生产写入入口。

- 每个上架号、稳定来源键有独立递增修订链；分配/空号确认必须附证据引用、操作者及时间。来源之间不互相覆盖；对同一来源的改判必须先撤销再确认。撤销只结束当前有效证据，不删除历史。
- 主键禁止同一修订并发覆盖，生成列和自引用外键要求前序修订及状态一致；约束禁止跳版、初始撤销、重复撤销和直接改判。普通 DML 更新/删除/清空通过触发器拒绝；不声称可阻止数据库所有者执行 DDL。
- 当前视图先选各来源最新修订，再过滤撤销；相反来源仍同时保留。专项验证把视图中的有效证据传入现有编号普查，确认撤销后变为未知或剩余来源状态，冲突不会被抹平。
- 来源键和证据引用暂为受控标识符；正式服务必须使用已登记可信来源、授权会话 actor、受限证据访问和审计，不能接受任意客户端伪造值。字段格式约束不等同于真实性或完整的隐私控制。尚无真实证据存储、区间台账、来源管理 API、确认审批或前端。
- 隔离 PostgreSQL 16：原30条扫描及13条编号分类继续通过；新增登记/撤销/重新确认、历史不变、非法转换与前序拒绝、只读账号拒绝写入、UPDATE/DELETE/TRUNCATE拒绝、两连接竞争修订单胜者、视图到普查的证据验证。所有测试使用合成数据。
- Flyway 生命周期测试新增空台账断言，并精确更新 v1.2.0 升级迁移清单（原8个 OSS 迁移 + 新增1个登记迁移），保留既有业务快照和校验和验证。首次测试因旧固定数量断言失败，已修订为明确版本序列，不放宽数据保护断言。
- 回滚：未部署的本地提交可撤销；部署后遵循前向迁移策略，停用写入入口并保留证据表及历史，禁止删除已应用迁移或清空台账。生产变更、性能及安全门禁需另行验证。
- 最终 Flyway 定向复验：Java 21、隔离 PostgreSQL 16、`mvn -o -B -ntp -Dtest=FlywayFreshDatabasePostgresqlIT test`，5项全部通过、0失败、0跳过；完整应用测试与生产验收仍未执行。

## R2 第三批：上架号登记内部 Java 服务

P1 本地变更：新增 ShelfRegistrationService，复用 MedicalAccess.requireCurrentWrite 和已有维护/降级状态；不新增 HTTP 入口或数据库迁移。
- 配置 app.data-quality.shelf-registration-enabled 默认 false；app.data-quality.shelf-registration-sources 默认空白，逗号分隔的受控来源键。仅部署方可配置，不等同于已验证的外部数据源。登记为人工证据声明，UUID 引用格式不代表证据真实存在。
- 写入必须在事务中执行，检查双权限、当前授权账号与版本，授权后再检查维护状态。操作者由会话授权返回值决定。单次写入仅追加登记事件，事件本身保留审计字段；不更新病案主档或影像。数据库唯一约束拒绝竞争版本。撤销后才可重新确认；历史通过版本游标每页最多50条读取，允许读取已停用来源的历史。
- 暂不开放 Controller、前端、外部证据导入、自动空号推断；HTTP 路径的敏感字段脱敏、披露审计和来源/证据真实性验证须在接入前完成。维护状态检查复用既有机制，不声称已实现跨事务维护模式围栏。
- 测试：Java 21，隔离 PostgreSQL 16，mvn -o -B -ntp -Dtest=FlywayFreshDatabasePostgresqlIT,ShelfRegistrationServiceTest test，12项通过、0失败、0跳过（6单元+6数据库生命周期/服务测试）。真实 JDBC 测试包含编号规范化、操作者、陈旧版本、非法直接改判、撤销、独立来源冲突及53条历史的分页；授权服务使用 Mock，不等同于真实 HTTP 撤权并发验收。未访问医院数据库。
- 回滚：撤销本地提交或保持默认关闭；已迁移登记历史必须保留。待完成 HTTP 安全评审和正式证据管理后才开放写入口。

## R2 第四批：登记证据绑定与可追溯性

P1 本地变更：新增前向 Flyway 迁移 V20261209200000__shelf_evidence_binding.sql 和 mrr_shelf_evidence，登记事件通过组合外键绑定证据引用、上架号、来源、修订及动作。内部服务先登记证据元数据再执行状态变更，服务端生成 UUID；证据记录不可通过普通 UPDATE/DELETE/TRUNCATE 修改。证据记录包含受控原件引用、SHA-256 摘要、声明人及时间；不保存医疗文档内容。
- 证据仅代表授权人员对原件元数据的声明，并非系统实际读取或验证原件；尚未接入外部台账、原件存储或独立复核，禁止开放 HTTP 证据创建及写入接口。写入仍默认关闭。
- 不存在、编号/来源/版本/状态不一致的证据不能登记；数据库外键同时防止直接 SQL 绕过业务检查。不同来源矛盾继续保留，已使用证据不得用于其他修订。未使用的声明仍保留，未来需独立治理存量，不自动清理。
- 上一登记迁移仅在本地开发，未正式部署。新外键全量验证；若实验库已有无证据记录，迁移会失败并回滚，而非擅自补造证据、删除记录或把旧声明认定为事实。真实部署前应确认无此类记录；如存在须受控核实后前向处理。
- 测试：Java 21 + 隔离 PG16，mvn -o -B -ntp -Dtest=FlywayFreshDatabasePostgresqlIT,ShelfRegistrationServiceTest test，15项通过（8单元+7数据库），0失败/跳过；验证不存在或错配证据、数据库直接写入拒绝、证据不可删除、旧实验库失败回滚及既有数据保留。原30影像、13编号分类与登记/竞争版本脚本继续通过（脚本登记部分验证上一迁移，最新完整迁移由 Java 集成测试验证）。
- 回滚：未部署提交可撤销，部署后保留证据和登记历史并禁用写入口，前向修复。完整后端/HTTP/真实来源/现场验证仍未完成。

## R3 首批：上架号跨表证据投影

P1 本地变更：扩展既有 DataRelationRepository / DataRelationService，不新建调度器、控制器或迁移。reconcileShelves(from,to) 在5秒只读事务内通过单条 SQL 观测最多50个正整数编号，复用既有编号及 archive_id 索引。主档候选按低位 bah 和显式 sjh 分支查找并去重；歧义时不猜测主档。统计和装箱从有效编号与主档外键三条分支取证，每分支最多51条，汇合饱和明确返回 LIMIT_REACHED，不声明全量准确数量。
- 独立输出登记、主档、统计、装箱、患者、影像观察及观测时间。统计/装箱区分代码冲突、外键冲突、无外键候选、主档未解析及未观察到匹配。混合状态按冲突优先摘要，不替代完整异常清单。装箱非NORMAL状态另作观察标记，LINKED_MATCH 不表示实体病案在架；饱和时异常标记仅表示样本中观察到异常。
- 高位 bah 无 sjh 不进入单次住院的编号候选，不能从同患者其他住院记录推断其存在。患者仅检查唯一主档的 BAH 候选，不推断患者唯一身份或住院关联。影像仅按 archive_id 观察是否存在有效已关联行；NO_LINKED_ACTIVE_OBSERVED 不是缺失，也不验证编号或文件，未关联扫描仍须完整游标普查。登记状态仅反映本地已声明证据，不代表外部原件已核实。
- 尚无公共 HTTP、UI、全量任务、跨物理库连接、真实大表执行计划或历史数据修复；本轮只使用合成数据，不访问生产。后续需对照原有诊断 SQL 的编号逻辑及正式触发器统一语义，建立持久化批次与覆盖边界，并做真实索引/负载验证。
- 测试：Java21、隔离 PG16，mvn -o -B -ntp -Dtest=DataRelationOverviewPostgresqlIT,DataRelationServiceImplTest test，10项通过、0失败/跳过（4数据库+6单元）。新增两项数据库场景覆盖低位隐式编号、高位同一 BAH 多次住院、主档缺失仍可查统计、统计未关联、错误外键、编号冲突、装箱 MISSING、登记空号、患者级证据、影像未关联不等于缺失、51候选饱和、非法区间、bigint 上界及最小化字段投影。为模拟历史脏数据，仅在隔离回滚测试事务中临时绕过触发器，正常路径不绕过。
- 回滚：撤销本次只读服务提交即可，未变更业务数据或 schema。

## R4 首批：上架号普查任务与持久化检查点

P1 本地变更：新增 V20261209210000__shelf_census_checkpoint.sql、ShelfCensusService，复用既有 DataRelationRepository.reconcileShelves 和医疗写入授权，不修改采样型质量任务表，不新增定时器。独立任务模型用于逐批完整保存编号观测，避免将采样结果与覆盖记录混同。
- 任务固定正整数区间，每任务最多100000个编号，每批最多50个；processed 为已保存的连续编号数量，不是业务病案数。规则版本固定，版本不兼容时拒绝继续执行。READY/PAUSED/COMPLETED/CANCELLED 生命周期，数据库部分唯一索引限制一个未结束任务；取消保留已保存观测。
- 每次显式推进均要求事务、当前账号双管理权限、功能开关（app.data-quality.shelf-census-enabled 默认 false）及非维护/非降级状态；行锁与预期版本控制同一任务并发修改，1秒锁等待、4秒语句超时、5秒 Spring 事务预算。批次查询、连续性验证、结果写入及进度更新同事务；失败回滚，保持原检查点，可人工重试，不把失败计为缺失。暂停/取消作用于批次边界，不强制中断运行中的 SQL。
- 按任务和上架号存储每条观测及时间，内部查询使用主键游标每页最多100条，读写均需权限。没有开放 HTTP、自动调度或生产扫描；跨批次并非同一全局快照，不能宣称实时完整性，影像仅为已关联有效行的存在观察。尚未建立独立全量影像行普查的持久化任务、异常去重/复查、保留期限与容量治理。
- 验证：Java21 + 隔离 PG16，定向运行 FlywayFreshDatabasePostgresqlIT,DataRelationOverviewPostgresqlIT,DataRelationServiceImplTest,ShelfRegistrationServiceTest，26项全部通过，0失败/跳过。新增55号跨两批任务、在第25条插入时注入失败、整批回滚和检查点不变、重试、陈旧版本拒绝、暂停/恢复、新服务实例续查、逐号无重复遗漏、分页、最大 bigint 边界、取消及单开放任务约束。真实授权服务在此测试中使用 Mock；未测真实 HTTP 并发撤权、生产计划或资源竞争。
- 回滚：未部署提交可撤销；已部署须保持写入关闭并保留历史，通过前向迁移调整，禁止清空已观察事实。下一步优先接入受控执行入口、完整异常视图和影像分批普查。

## R4 第二批：影像行级普查检查点与完整异常存储

P1 本地变更：新增 V20261209220000__scan_census_checkpoint.sql、ScanCensusService、版本化只读函数 app.scan_link_census_v1。原诊断脚本改为调用同一函数（部署该迁移后才可使用新脚本）；不复制第二套编号规则，不新增自动调度器。函数为 invoker 权限，不授予额外医疗表权限；去掉候选分支不必要排序，仍保留最多2条候选的歧义判定。
- 创建任务时用主键倒序首行冻结 upper_id；游标从 integer 最小值之前开始，兼容负数、零、稀疏主键，空表直接完成。每批1至1000行，主键范围查询，不做 OFFSET 或全表计数；短批/空批耗尽当前观测范围。固定上界不等于 MVCC 全局快照，已扫范围内后续新增、修改、删除以及跨批变化需要后续增量复查。
- 每批分类、异常 INSERT、计数与游标更新通过同一条 SQL 在事务内提交；正常 LINKED_MATCH 和 INACTIVE 只累计计数，其他分类每行保留一条异常及两个状态、观测时间，包含 ACTIVITY_UNKNOWN。job_id+scan_id 唯一，计数校验 processed=anomaly+inactive+verified；不保存原始患者信息、编号或文件路径。保留异常不等于确认缺失或修复许可。
- 默认关闭 app.data-quality.scan-census-enabled；复用 MedicalAccess 当前双管理权限，维护/降级检查、行锁、版本、1秒锁等待/4秒语句/5秒事务预算。单个影像未结束任务限制独立于上架号任务，尚未实现两类任务/现有质量任务统一资源准入；暂停与取消在批次边界生效，失败可重试，取消保留历史。
- 内部状态查询和异常分页（每页最多100条）完成，未开放HTTP、前端、自动调度、病案级汇总或文件可读性检查；无真实三千万行扫描、执行计划、异常存储容量/保留政策、生产权限及资源竞争验证。只保存异常与累计计数，正常记录没有逐行历史快照。
- Java21 + 隔离 PG16：FlywayFreshDatabasePostgresqlIT,DataRelationOverviewPostgresqlIT,DataRelationServiceImplTest,ShelfRegistrationServiceTest 共27项全通过，0失败/跳过。真实数据库场景含空表、稀疏/负/零主键、冻结上界、后插入记录排除、全部4条异常、正常及无效分计数、注入异常回滚、陈旧版本、暂停、重建服务续查、分页及取消；授权使用 Mock。诊断脚本原30影像、13编号分类及登记历史/竞争版本全部通过。迁移测试明确追加版本，未改既有迁移。
- 回滚：未部署可撤销提交，部署后关闭执行并保留任务及异常历史，通过前向迁移修复。诊断脚本需要相应函数版本。下一阶段优先统一任务执行资源控制、异常摘要/筛选和只读接口，避免扩张登记子系统。

## R4 第三批：统一批次准入与持久化冷却

P1 本地变更：新增 CensusExecutionGate 和 V20261209230000__census_execution_budget.sql；影像、上架号普查的 advance 及原 DataQualityServiceImpl 的 managed run admit 共享双键 PostgreSQL 事务 advisory lock (1297240657,1)，未新增调度器或连接池。原质量任务 PENDING/RUNNING/CANCEL_REQUESTED 时禁止新普查批次，直到既有生命周期收口；历史 unmanaged 记录不参与准入。
- 普查在 READ COMMITTED 事务内非阻塞取锁，下一条语句读取已提交质量任务状态；质量任务通过 INSERT SELECT WHERE pg_try_advisory_xact_lock 在同一事务内完成准入。双向竞争失败返回409，不推进普查或生成质量任务。锁随事务提交/回滚释放，不需要会话清理。现有质量任务仍依赖已有执行预算、过期恢复和取消逻辑；如遗留活跃状态未恢复则普查保守拒绝，不能声称对旧版本进程、直接SQL或外部任务具全局互斥保证。
- 成功批次的共享冷却记录和普查结果同一事务提交；配置 app.data-quality.census-min-cooldown-ms 默认250，允许0（禁用冷却）、上限5000，非零时冷却=max(最小值,本批耗时ms)且不超过5000。冷却期间新普查返回429，质量任务仍可准入；失败不提交冷却，尚未接入自动失败退避。不是基于CPU/I/O/连接池实际压力的闭环限流。两个普查任务仍可分别创建/暂停，只限制实际推进；质量 cron 若恰遇普查批次会返回冲突，现有调度未增加重试。
- 专项验证：Java21 + 隔离PG16，FlywayFreshDatabasePostgresqlIT,DataRelationOverviewPostgresqlIT,DataRelationServiceImplTest,ShelfRegistrationServiceTest,DataQualityServiceImplTest,DataQualityQueryTimeoutPostgresqlIT 合计58项通过，0失败/跳过。新集成用独立数据库连接持锁，证明三类任务准入均拒绝、锁释放后可推进、冷却跨类型生效、质量任务可在冷却期间提交且其PENDING阻止普查、取消后可继续。既有超时、连接获取预算和任务生命周期回归通过；授权使用Mock，不代表真实生产资源/权限验收。首次编译发现测试指标对象不能用try-with-resources，改为finally关闭后通过。
- 当前仍无自动普查调度、HTTP接口、真实大表负载或生产操作，原开关保持默认关闭。下一步应在已有质量worker生命周期基础上设计受控单批调度、失败退避、任务所有者持续授权及接口，避免额外无限循环。
- 回滚：未部署可撤销提交，部署后停用普查并保留任务历史和冷却表，前向调整准入。未修改既有迁移或病案数据。

## R4 第四批：自动执行与失败退避

P1 本地变更：新增 CensusAutoWorker 与 V20261210000000__census_auto_execution.sql，复用 DataQualityServiceImpl.processPending 的既有2秒调度入口，只有未取得原质量检查任务时才尝试推进一批普查；不新增定时线程、无限循环或连接池。两类普查按最近更新时间选择一个到期 READY 任务，仍经过共享事务准入。
- 默认关闭 app.data-quality.census-auto-enabled；同时依赖原 async-enabled、对应普查开关、非维护/非降级状态及任务创建时显式 auto_run=true。旧任务默认手动，迁移不自动开始扫描。自动影像批次默认250行，可配1至1000；上架号仍最多50个。
- 自动执行读取数据库的 requested_by，通过 MedicalAccess.requireExecutionWrite 在批次事务内重新检查所有者及权限，复用原授权锁顺序，不构造会话或保存JWT；再经共享准入、任务版本检查与原原子检查点。撤权、规则版本变更时暂停；资源竞争409、冷却429、不可用503不计连续失败。
- 真实批次失败回滚后，以独立短事务按原任务版本写入连续失败数、受控原因码、下次执行时间；5/10/20/40秒退避，第5次失败暂停（仍保留下一次时间字段）。成功批次或显式状态控制重置失败计数；现阶段保存当前连续失败状态，不是每次失败的永久历史。退避写入失败只记异常类型，不伪造进度，后续调度可重试。并发控制通过版本CAS防止旧失败覆盖新进度。控制与任务状态仍只保存观测，不自动修复病案。
- Java21 + 隔离PG16：FlywayFreshDatabasePostgresqlIT,DataRelationOverviewPostgresqlIT,DataRelationServiceImplTest,ShelfRegistrationServiceTest,DataQualityServiceImplTest 共48项通过，0失败/跳过。新增测试通过Spring事务代理、真实SQL与合成数据验证全局关闭、手动任务、维护模式、原调度入口、独立连接持锁竞争不计失败、轮流推进、所有者拒绝暂停、5次注入失败及退避、暂停保留检查点、恢复完成。授权层用Mock模拟撤权，尚未进行真实HTTP权限与全应用启动验收。
- 未接入HTTP、前端或生产，尚无实际三千万行吞吐、数据库压力反馈、自适应缩批、原质量cron冲突后的补偿重试及任务永久失败历史。新增默认关闭的开关只供后续集成，当前不应直接启用生产。下一步转向只读结果查询、异常统计与安全接口。
- 回滚：未部署可撤销提交；部署后关闭自动执行并保留历史，以前向迁移修复。未修改已有迁移或业务数据。

## R5 首批：普查只读查询与分类投影

新增 CensusQueryController / CensusQueryService，沿用 /api/v1/system/data-relations/census：
- GET /jobs?kind=SCAN|SHELF&before=&limit=，按任务ID降序游标分页，返回进度、状态、规则版本、失败原因及时间。
- GET /scan/{id}/summary 与 /shelf/{id}/summary，分别展示影像异常二维分类计数与上架号各数据维度观测统计；GET /scan/{id}/issues 支持 link/candidate 分类筛选；GET /shelf/{id}/matrix 支持明确的状态筛选与编号升序游标。分页上限100，ID及上架号等可能超JS精确范围的编号以字符串返回（影像ID为int）。缺失任务拒绝，不返回假空列表。
- V20261210010000__census_query_projection.sql 新增影像分类累积表和两种异常筛选索引。影像批次将异常明细、分类增量、计数与检查点一起提交，摘要不对百万异常或业务影像原表全量COUNT。旧任务若先前未累积分类，按分类总数和异常总数核对覆盖，明确 categoryCoverageComplete=false，不补造分类或当作零；未实现旧任务回填。新索引仅针对治理表，正式部署前确认表规模与迁移窗口。
- 上架号统计仅聚合固定任务最多10万观测行，5秒只读事务、4秒语句超时；摘要使用REPEATABLE READ保持计数一致。筛选为闭集，参数绑定；矩阵保留独立证据维度，GAP_UNVERIFIED只表示登记未知且主档未发现，VACANT_REGISTERED仅表示登记为空号，不代表其他来源已核实，ALLOCATED_MASTER_ABSENT仅表示分配声明与主档观测不一致。患者及影像状态仍为局部观察，未接入跨任务影像病案聚合。筛选可重叠，不能直接相加为唯一病案数。
- 所有5条GET要求 system:manage 和 record:manage，服务层重新检查授权，响应 private,no-store；纳入既有医疗披露审计强制 INTENT/OUTCOME，审计不可用拒绝披露。无新增写接口、无前端修改、无生产访问；查询仅持久化任务结果，并非实时扫描。
- Java21 + 隔离PG16：FlywayFreshDatabasePostgresqlIT,InternalDisclosureAuditPostgresqlIT,DiagnosticEndpointPermissionsTest,DataRelationOverviewPostgresqlIT,DataQualityServiceImplTest 共60项通过，0失败/跳过。新增真实数据库场景验证多批次分类累计、历史覆盖不足、两个游标方向、筛选、非法分类和匿名拒绝；新增MockMvc+真实审计表场景验证缺权限403、审计写失败503且不调用服务、成功先持久化INTENT后披露且OUTCOME保存、no-store。医疗授权及部分HTTP业务服务使用Mock，未完成全应用真实授权与性能验收。
- 下一步接入现有工作台，优先实现任务列表、摘要、矩阵及异常分页，并补齐受控操作API；不自动开启生产普查。

## R5 第二批：普查任务操作接口与创建幂等

新增 CensusCommandController，沿用 /api/v1/system/data-relations/census：
- POST /scan/jobs 接收 creationKey(UUID字符串)、automatic；POST /shelf/jobs 另接收 from/to（十进制字符串）。创建时明确选择自动执行，默认手动。原各执行开关保持默认关闭。
- POST /scan/{id}/advance 接收 revision（十进制字符串）和可选 batchSize（默认250）；POST /shelf/{id}/advance 接收 revision；POST /scan/{id}/transition/{operation} 与 /shelf/{id}/transition/{operation} 接收 revision，operation 仅 PAUSE/RESUME/CANCEL。继续复用已有批次锁、事务、授权、状态与版本约束，不新增修复或登记写入。
- 新增 V20261210020000__census_creation_idempotency.sql：两类任务独立保存 nullable creation_key UUID，按创建者+键唯一，既有内部任务不补造键。当前授权检查通过后重放原键返回原任务当前状态（包括已结束），不同范围或自动选项拒绝；不同创建者隔离。授权事务锁与唯一索引保护并发，竞争返回409时应原键重试或刷新，不更换键盲目重建。单批和状态转换使用预期版本拒绝重复执行，不承诺原响应重放。
- 所有6条POST要求 system:manage 与 record:manage，复用 MedicalAccess.requireCurrentWrite、医疗披露审计 INTENT/OUTCOME、private,no-store。审计准入失败时拒绝调用业务服务；不保存原始请求体。已提交业务结果遇到响应丢失应查询当前任务；审计结果写失败不撤销已提交的业务事务。关闭执行/维护模式时既有服务也拒绝状态写入，自动任务同时停止推进；恢复操作需满足原开关和授权。
- 测试：Java21 + 隔离PG16，FlywayFreshDatabasePostgresqlIT,InternalDisclosureAuditPostgresqlIT,DiagnosticEndpointPermissionsTest,DataRelationOverviewPostgresqlIT,DataQualityServiceImplTest 共62项通过，0失败/跳过。验证创建重放、完成后重放、参数变更冲突、创建者隔离、陈旧版本拒绝、权限403、审计失败503且业务未调用、成功INTENT/OUTCOME、非法版本400和no-store。首次测试编译的AssertJ泛型重载歧义已通过显式类型参数修复。服务授权Mock及部分HTTP服务Mock，未完成真实账号和并发HTTP端到端验收。
- 本轮未修改前端、未访问生产库、未开启自动执行。下一阶段直接接入现有数据关联工作台（任务列表、进度、创建及暂停/恢复/取消、异常矩阵和筛选），结合mock与本地实际页面验收；病案级影像聚合仍待实施。

## R8 第一批：历史普查工作台接入

在现有 /data-relations 页面加入仅双管理权限可见的「历史普查」页签，独立病案工作台不显示。CensusWorkbench 复用 MrrSectionCard、MrrMetricCard、MrrStatusTag、MrrFilterBar、MrrCursorPagination、MrrDialog；新增类型化 census API 客户端及中文状态映射。
- 两种任务列表、选择、摘要分类、上架号完整性矩阵、影像双维筛选、游标分页，创建/执行单批/暂停/恢复/取消确认。编号及任务版本采用字符串，创建区间 BigInt 校验，重试同一创建参数复用请求键（页面组件存活期间），状态操作提交已读取版本，不乐观修改状态；失败后重新读取服务端状态。换会话/撤权清空数据，离开页签取消读取并忽略过期响应。自动执行显式选择，成功创建后恢复默认手动。
- 显式刷新，无高频轮询；上架号按固定区间显示进度，影像只显示检查数量、固定主键上界与异常数，不用主键范围假冒记录总数。历史分类覆盖不足明确提示，未观察到不等于确认缺失，患者号匹配和影像已关联观察不代表完整性。执行开关仍由后端控制，目前前端尚无独立能力探测；关停时操作由后端拒绝并提示。
- 新增 Mock 合成任务及各接口，支持创建幂等、版本、状态转换及筛选分页，模拟写入仅在演示进程内存，不连接真实数据，不模拟后台自动扫描。严格Mock覆盖 dev/pages 均255/255。
- 验证：vue-tsc、变更范围 ESLint、Stylelint 通过；现有数据关联5个测试文件50项全部通过。Chromium 在独立9177端口实际跑通完整流程（1项专项通过）：待核实断号筛选、非法区间拒绝、创建60编号、暂停恢复、50+10分批、两页50/10观测、影像异常筛选、取消确认与撤销确认。首次测试暴露组件类型契约、样式检查、动态路由静态覆盖、父页面测试CSS导入与异步控件等待问题，已修复并复测。浏览器验收为Mock，不等同真实HTTP联调或全面视觉验收。
- 未启用生产开关、未访问生产数据、未发布。后续优先补真实HTTP与授权场景、影像异常病案级汇总、异常复核及修复闭环、真实负载与容量验证。

## R5.3：影像异常按观测上架号归集与定位

接续已有未提交的归集实现，新增 V20261210030000__scan_census_shelf_projection.sql，按批次同一SQL保存影像异常归集键、计数和检查点。低位病案号作为上架号，高位病案号使用明确上架号；编号冲突、歧义、无效状态及超出正bigint范围的编号不归集。observed_shelf=0 为无法安全归集，NULL 为历史未归集；两者不能混同。归集是历史源编号观测，不是已确认主档关系。旧任务不回读当前影像伪造历史归集。
- 新增两个只读接口 /scan/{id}/shelf-groups 与 /scan/{id}/shelf-groups/{shelf}/issues，沿用双管理权限、强制披露审计及游标分页；增量累计异常数量、未关联、无主档候选数，分类可以重叠；不扫全量异常表统计。任务未完成或历史未归集时明确提示覆盖不足。
- 修正原工作台 SJH 检索遗漏低位隐式上架号的问题；保留冲突候选，新增 IMPLICIT_SHELF 匹配标识。历史矩阵和归集视图定位时仅打开当前候选列表，不自动打开唯一候选；仍要求原 system:read/record:read 权限。前端无法归集组不提供病案定位。未跨任务聚合，不能据此推断实时缺失或文件完整性。
- 验证：隔离PG16、Java21，FlywayFreshDatabasePostgresqlIT,DataRelationOverviewPostgresqlIT,InternalDisclosureAuditPostgresqlIT,DiagnosticEndpointPermissionsTest,DataQualityServiceImplTest,DataRelationServiceImplTest 共71项通过，0失败/跳过。覆盖同一高位病案号多次住院、归集写入失败整批回滚、历史归集不可被当前编号改变、旧任务未归集、隐式编号与冲突候选检索、两个新GET的权限和审计失败拒绝。前端vue-tsc、变更范围ESLint/Stylelint、Mock dev/pages均257/257，原工作台50项单元测试通过；独立Mock Chromium两项E2E通过，包括无法归集组明细、按编号明细、定位仅查询候选而不自动读取病案详情。首次新增E2E因相对定位器使用错误失败，修正定位器后通过。
- 未访问生产库、未打开执行开关、未发布。真实账号端到端、生产索引计划和大规模异常容量仍待验收。后续优先异常复核与修复工单联动，不自动修改历史业务数据。

## R6.1 首批：历史普查观测的人工复核

P1 本地变更：新增 V20261210040000__census_review_events.sql、CensusReviewService、CensusReviewController。既有 QualityCaseReviewService 仅支持特定采样异常 issue/run，不能直接把普查观测冒充其样本；沿用其版本与决策历史模式，不新增修复工单引擎。
- 复核事件按需写入，复合外键严格绑定 (job_id,scan_id) 或 (job_id,shelf_number)，两种来源互斥，唯一索引确保同一证据版本不可重复；事件表拒绝 UPDATE/DELETE/TRUNCATE。未复核为虚拟 OPEN/revision=0，无需为数百万异常预生成案件。允许 CONFIRM/DEFER/REOPEN；只表示对该次历史观测的人工决策，不代表当前异常已证实仍存在或修复成功。不同任务不自动继承，不提供 RESOLVE；后续需增加当前身份复验及跨任务证据关联后才能标记已解决/重新出现。状态转换和版本连续性由服务控制，DB唯一及外键不单独验证所有转换，数据库所有者仍具DDL权限。
- 上架号观测按明确待核实/冲突/缺关联信号判断可复核性；正常登记空号且无其他冲突不允许确认。未知登记、未观察到匹配只能复核其观察事实，不等于确认缺失。影像复核只针对已保存异常。没有修改原始业务数据、覆盖历史观测或自动创建修复单。
- GET/POST /api/v1/system/data-relations/census/reviews/{kind}/{job}/{entity}，kind=SCAN/SHELF，读取当前状态及50条事件历史（before版本游标），写入显式 expectedRevision 与 action。默认关闭 app.data-quality.census-review-enabled，双管理权限，写入复用 MedicalAccess.requireCurrentWrite、维护/降级检查、证据行锁、版本校验、短事务超时；GET也重新校验当前账号权限。两接口纳入既有强制披露审计 INTENT/OUTCOME，private,no-store；不保存自由文本或任意医疗信息。
- Java21 + 隔离PG16：FlywayFreshDatabasePostgresqlIT,DataRelationOverviewPostgresqlIT,InternalDisclosureAuditPostgresqlIT,DiagnosticEndpointPermissionsTest,QualityCaseReviewPostgresqlIT 共53项通过，0失败/跳过。新增真实数据库测试验证禁用写入、缺失观测、禁止直接解决、确认/重开/暂缓、陈旧版本拒绝、正常空号不可复核、授权拒绝、历史顺序与游标、事件不可删除、外键、原数据不变、新任务不继承。新增MockMvc+真实审计表验证GET/POST双权限403、审计不可用503且不调用服务、成功INTENT/OUTCOME、缺版本400。授权服务/HTTP业务服务部分使用Mock，未完成真实用户并发HTTP与端到端撤权验收。
- 尚无前端复核操作、跨任务稳定案件去重、当前事实重新核查、工单联动、复核事件保留政策及生产容量验证。新增外键会阻止普通删除已被复核引用的观测，后续保留治理必须显式处理；禁止为清理历史绕过约束。未访问生产，未推送发布。下一步接入工作台复核入口和历史，再做当前记录复验及复用原修复工单的安全衔接。
- 回滚：未部署可撤销；部署后关闭复核写入，保留审计和事件，以前向迁移调整。

## R6.2：历史异常复核前端接入

历史普查矩阵、单条影像异常、按上架号归集后的影像明细均提供复核入口。新增 CensusReviewDialog，复用 MrrDialog/MrrStatusTag、现有请求错误处理及权限机制；类型化 GET/POST 客户端与独立 Mock 事件历史。弹窗显示固定任务/观测身份、当前状态/版本、操作者ID与时间轴；按版本游标读取更早事件。只允许确认历史观测、暂缓、重新核实，不提供解决或修复按钮。
- 以服务端 writable/reviewable 控制写入，正常登记空号可查看但不能确认成异常。每次操作提交已读取版本，提交期间阻止重复操作，成功/冲突/不确定响应后重读服务端状态，不乐观修改业务状态。切换任务、页签、账号或撤权时清除复核上下文、取消读取、忽略过期响应；403清除父工作台。已发出的写请求不能靠关闭弹窗撤销，后端授权及版本围栏仍是最终保护。
- 验证：变更范围 ESLint、Stylelint、vue-tsc 通过，Mock dev/pages 均259/259；原工作台5文件50项单元回归通过；独立9177 Mock Chromium共4项E2E通过。新增场景覆盖正常空号禁止确认、确认/重开/暂缓、关闭后重开历史、无法归集影像独立复核、409冲突后读取新版本、403拒绝后清除页面。首轮ESLint暴露声明顺序，首轮E2E因共享Mock任务状态默认选中另一任务失败，修正显式任务选择后复测通过。未专项验证50条以上历史翻页或真实账号切换/并发HTTP。
- 无新增数据库迁移或后端改动；生产开关仍默认关闭，Mock写入仅进程内存。未访问生产库、未推送发布。下一阶段优先实现当前业务事实的只读复验及原修复工单安全衔接；跨任务案件去重及完整视觉验收仍待实施。

## R6.3：当前业务事实只读复验

新增 CensusRecheckService / CensusRecheckController，GET /api/v1/system/data-relations/census/rechecks/{kind}/{job}/{entity}，复用历史普查观测、原 scan_link_census_v1 和 DataRelationRepository.reconcileShelves。双管理权限、强制披露 INTENT/OUTCOME、private,no-store；默认关闭 app.data-quality.census-recheck-enabled，维护模式拒绝。独立短只读 REPEATABLE READ 事务，1秒锁等待、4秒SQL超时、5秒事务预算；只检查一条已保存异常对应的影像PK或一个已保存上架号，不启动全量普查，不改变人工复核或业务数据。
- 影像比较历史关联/候选状态与当前同PK分类，通过原有效编号规则计算当前声明上架号；分别返回 identityComparison 与 outcome。历史 NULL/0 不能证明身份，当前上架号变化、有效性未知/无效、候选歧义、记录不存在均不视为修复成功。CURRENT_LINK_MATCH 仅表示当前唯一候选与关联规则一致且观测上架号相同，不证明历史完整身份（同一上架号可能被重用，高位BAH可能改变）；不保存新的身份指纹，不自动确认解决，不触发工单。
- 上架号复验返回登记、主档、统计、装箱、患者、影像、装箱异常7维历史/当前对照，检查上限或缺失结果标记不完整，变化/不变均非完整性结论。仅支持规则版本1。查询失败不返回假正常结果；当前观测不持久化，审计仅记录调用；后续受控工单必须在写事务内重新验证完整当前身份、目标及授权，不能使用本接口结果直接修改数据。
- 前端在历史异常复核弹窗增加「检查当前数据」，显式触发、只读状态仍允许尝试复验，展示对照表、时间及证据边界；重试时清空旧结果，撤权/关闭时取消读取并忽略过期响应。执行开关由服务端控制。Mock使用合成数据，不执行真实检查。
- 测试：Java21+隔离PG16，FlywayFreshDatabasePostgresqlIT,DataRelationOverviewPostgresqlIT,InternalDisclosureAuditPostgresqlIT,DiagnosticEndpointPermissionsTest,QualityCaseReviewPostgresqlIT 共55项通过，0失败/跳过；覆盖关联恢复、编号变化、无效/有效性未知、历史证据不足、记录不存在、上架号状态变化、历史原值保留、权限拒绝、禁用开关及审计不可用拒绝披露。授权和部分HTTP业务服务采用Mock。前端类型/变更范围ESLint/Stylelint通过，50项单元回归，Mock覆盖dev/pages 260/260，独立9177 Chromium 5项E2E通过，含只读复验、对照显示、历史状态不改变和503清除旧结果。未单独覆盖真实权限撤销、候选歧义专项用例或生产性能。
- 无新增迁移，不访问生产库，不开启生产复验，未推送发布。下一步安全衔接原修复工单，先核查已有工单证据契约、建立可验证的当前记录身份及申请入口，避免重复修复引擎。

## R6.4 首批：普查证据接入原修复工单

新增 V20261210050000__repair_order_census_origin.sql、CensusRepairController，扩展 DataQualityRepairOrderService 原工单来源，不创建虚假质量检查样本、不增加修复引擎。旧工单 issue_id 来源不变；新来源 issue_id=NULL，census_job_id 与 scan_id 外键绑定原观测，复合外键绑定同一任务、影像的复核事件，来源互斥。事件状态及当前复核版本由服务校验。原活动工单唯一索引同时保护新旧来源，不允许普查自动重开或替换已验证工单。
- GET/POST /api/v1/system/data-relations/census/scan/{job}/issues/{scanId}/repair：仅支持完成的规则版本1普查、历史未关联影像、有正数观测上架号、当前仍未关联且历史复核已确认。预览在短只读 REPEATABLE READ 事务中重新检查原普查分类和原工单候选规则，返回字符串编号、目标主档ID、复核版本及绑定当前源行版本/指纹、目标指纹和复核事件的确认令牌；令牌用于并发证据校验，不是授权凭证。提交时在写事务内重新校验，不接受客户端指定目标，复用现有工单指纹及审计事件，申请不修改业务数据。
- 默认关闭 app.data-quality.census-repair-enabled，同时要求原 repair-enabled、非维护/非只读、双管理权限。新GET/POST纳入强制披露 INTENT/OUTCOME，private,no-store。审批与执行使用原独立审批人机制、记录锁/主档表短 NOWAIT 锁、原指纹校验，并额外重新核对当前复核事件、观测上架号及普查分类；执行后要求 LINKED_MATCH。复验仍校验来源；撤回复核后会阻止继续审批/执行/验证，取消及补偿沿用原限制。没有保证补偿总能成功，原关联触发器仍可能阻止补偿。工单 VERIFIED 不自动更改历史复核。
- 历史上架号不是完整身份指纹；当前预览只绑定新鲜的当前证据，不能证明历史记录未被替换。只支持安全候选交集，不自动修复编号冲突、已有错误关联、缺失主档、跨任务复发、统计/装箱普查异常。未实现申请前端、按普查来源筛选工单或自动关闭异常。原工单列表兼容 nullable issueId，增加证据来源列，并禁止把新来源误当旧采样复发。
- Java21+隔离PG16：FlywayFreshDatabasePostgresqlIT,DataQualityRepairOrderPostgresqlIT,RepairOrderTransactionPostgresqlIT,MedicalWriteAuthorizationPostgresqlIT,InternalDisclosureAuditPostgresqlIT,DiagnosticEndpointPermissionsTest 共61项通过，0失败/跳过。真实合成数据测试验证默认关闭、未复核拒绝、旧预览拒绝、重复工单、独立审批、撤回复核拒绝、重新申请、执行/复验、历史复核不变、无伪造样本、跨编号模式歧义拒绝。新接口MockMvc+真实审计表验证权限拒绝、审计失败拒绝、INTENT/OUTCOME及no-store；新增服务测试使用Mock授权，旧真实授权专项回归通过。前端vue-tsc、变更范围ESLint、5文件50项单元回归通过；未进行新入口浏览器端到端验收。初始组合测试命令被安全检查拦截，未执行；改用隔离测试库和独立合成记录后完成验证。
- 回滚：未部署可撤销；部署后先关闭普查工单申请和执行，保留工单来源及审计历史，前向迁移处理，不直接恢复 issue_id NOT NULL 而丢失新来源。未访问生产库、未推送发布。下一阶段优先接入复核弹窗的候选预览、显式确认、提交与原工单导航，补足真实账号授权/并发测试及修复后证据复验。

## M1.1：统一病案身份解析契约与有界主档诊断

P1 本地前向迁移 V20261210060000__archive_identity_resolver.sql；新增只读函数，不改旧迁移、触发器或规则版本1普查结果。archive_identity_key_v1 复用 numeric_code_key，低位正数BAH自身为上架号，高位（含10000000，边界待业务确认）必须有有效SJH；有效SJH限定正bigint范围，非数字/零/超界不作为可信编号。低位BAH与显式SJH冲突时不返回有效键。仅SJH可提供候选但不能证明完整身份。
- resolve_archive_identity_v1 从规范化低位BAH与显式SJH两个已有表达式索引分支各取最多2条，UNION去重，不事先滤掉矛盾主档，防止伪唯一。返回 effective_sjh、resolution_state、candidate_ids、candidate_count_lower_bound、rule_version；只有编号完整且唯一一致时返回 archive_id。候选最多4个，数量是下界、歧义时不是完整或稳定候选名单；编号匹配不是权威身份确认或写入许可。保留所有原始编号；未增加物理effective_sjh字段、身份状态或唯一约束。
- archive_identity_census_v1 按主档ID有界游标检查，每页最多1000；mrr-db/diagnostics/archive-identity-census.sql 仅只读事务（10秒语句超时、1秒锁超时），返回主档ID、状态和候选数量下界，不返回患者或原始编号。需先确定ID上界及实际授权；不能通过ID区间推断记录总数。仍未对生产库执行。候选输出界限不等于物理I/O上限，执行计划与实际性能待验证。
- 采用独立版本化契约，避免将旧普查v1历史分类偷偷改变。现有resolve_archive_id、sync_archive_from_statistics、scan/box触发器与修复引擎暂不切换；因此不能宣称所有写入路径已统一。上线前需明确仅SJH装箱记录、编号全局唯一、权威来源与低位边界规则。
- 测试：Java21 + 隔离PG16，FlywayFreshDatabasePostgresqlIT、DataRelationOverviewPostgresqlIT、DataQualityRepairOrderPostgresqlIT 共31项通过、0失败/跳过。新增场景覆盖低位隐式号、前导零、高位同BAH两次住院、阈值、仅SJH、冲突、缺号、零/非数字/超界、跨模式重复、错误主档候选、多候选下界、主档分页及原数据保留；新增迁移版本及旧迁移校验回归通过。实际生产索引执行计划及并发写入切换未验收。
- 回滚：当前未部署可撤销提交；部署后不调用新函数即可保持原行为，若需移除则前向迁移按依赖顺序移除新增诊断/解析函数，不改业务记录。下一步优先基于新契约完成主档及各来源差异预览，审查统计触发器无条件覆盖的字段，制定安全写入切换与冲突保留方案。未开启生产操作、未推送发布。

## M2.1：统计/装箱来源差异预览与主档统计证据支持检查

P1 本地前向迁移 V20261210070000__archive_source_reconciliation.sql。目标是只读对账，复用 M1.1 的解析器，不重写已有触发器、历史迁移或普查规则，不改变业务数据，不新建主档，不自动修改关联或主档字段。
- archive_source_reconciliation_v1(kind,after_id,upper_id,batch_size)：仅 STATISTICS/BOX 两种固定来源，主键游标每页1..1000，参数无效拒绝；分别返回当前关联、唯一编号候选、身份状态、解析状态、关联状态及建议方向。完整编号无候选且未关联时仅 MASTER_CANDIDATE_REVIEW，不代表有权威建档证据；LINK_CANDIDATE仅代表编号候选，不意味着字段一致或修复授权。已有错误、孤立、未验证关联一律 REVIEW_REQUIRED；仅上架号不自动关联。对统计来源只比较独立解析出的唯一候选，不拿错误FK对应主档作目标；箱号/盘点不融合至主档。
- archive_statistics_field_states_v1：患者ID/姓名/住院科室/设备/操作员/归档类型/归档日期/出院日期/登记页数9维，MATCH、MASTER_EMPTY、SOURCE_EMPTY、BOTH_EMPTY、DIFFERENT、INVALID_SOURCE。文字只去首尾空格，保留患者ID原字符串及大小写；日期使用既有 try_parse_date，非空不可解析日期标无效；长度按主档容量检查，负页数无效。这些是格式/差异判定，不代表医学事实准确。结果不包含字段实际值。没有设置来源优先级或自动补齐。
- archive_statistics_support_v1：按单主档利用archive_id索引读取最多51条当前关联统计记录；独立解析确认编号一致后，判断是否至少一条统计记录支持全部当前非空主档元数据。未发现单一支持来源并非证明过去使用MAX拼接或主档错误（可能有人工修订、其他来源、来源删除或未关联）；支持也不是权威事实证明。达到51行返回LIMIT_REACHED、计数下界，不作完整性结论；未涵盖未关联来源。新增两个独立只读psql诊断脚本，10s语句/1s锁超时，不返回字段原值；内部ID仍需受控授权。无HTTP/前端入口。物理I/O与生产执行计划尚待验证。
- 验证：Java21+隔离PG16，FlywayFreshDatabasePostgresqlIT、DataRelationOverviewPostgresqlIT、DataQualityRepairOrderPostgresqlIT 共32项通过，0失败/跳过。新增合成测试使用正常写入及字段比较的独立合成值，覆盖日期格式匹配、差异、非法日期/负页数、单一来源不支持/支持、51条上限、游标、建档/关联候选、仅SJH、错误关联、非法参数、原数据保留及旧迁移兼容。首次组合命令被安全检查拦截，未执行；随后不绕过数据库触发器，使用正常合成数据验证。新对账ORPHAN、历史统计未关联、多来源权威冲突、真实业务只读角色权限及性能未单独验收。代码自审非独立审批。
- 回滚：未部署可撤销；部署后不调用新增函数即无行为变化；需要清理则前向迁移按依赖顺序移除新增函数。未访问生产数据库、未发布。下一阶段先建立主档候选及来源冲突清单的实际受控查询入口，再推进统计写入的字段融合预演；待医院确认权威来源、编号唯一性与阈值后才切换正式写入规则。

## M2.2：主数据对账工作台接入

P1 本地变更：新增 ArchiveReconciliationService/Controller，GET /api/v1/system/data-relations/reconciliation/rows 与 /master/{id}/support；复用 M1/M2 SQL 契约，不新增迁移、写入路径或自动融合。
- 双管理权限、当前权限复核、强制披露 INTENT/OUTCOME、private,no-store；只读 REPEATABLE READ 事务，5秒事务/4秒SQL/1秒锁超时。固定 MASTER/STATISTICS/BOX 三来源，1..100页大小，参数化游标。首次读取主键上下界，后续沿用上界；不把主键范围当记录总数。极小 bigint 主键无法由现有排他游标完整覆盖时首次读取明确拒绝，不静默漏读；不同页面是不同当前观测，不保证跨页快照一致。ID以字符串返回，字段比较仅返回九个状态，不披露原始患者属性。
- 现有数据关联增加仅双管理权限可见的「主数据对账」懒加载页签，复用 MrrSectionCard/MrrStatusTag/MrrCursorPagination/MrrDialog。当前/候选主档分别展示；主档来源证据按需查询，统计字段差异查看独立候选；仅SJH及建档候选不提供写入按钮。切换来源/页签/账号时取消读取与清理上下文；403清空当前结果，防止旧响应回填。Mock为独立合成数据，特意覆盖超过JS安全整数的ID和53条主档分页。
- 验证：Java21+隔离PG16，FlywayFreshDatabasePostgresqlIT、DataRelationOverviewPostgresqlIT、DataQualityRepairOrderPostgresqlIT、InternalDisclosureAuditPostgresqlIT、DiagnosticEndpointPermissionsTest 共63项通过，0失败/跳过。新增服务测试覆盖上界、游标、字符串ID、候选字段最小化、权限拒绝、支持查询；MockMvc结合真实审计账本验证两入口403/503、先INTENT后披露及no-store。部分权限与业务服务采用Mock。前端vue-tsc、变更范围ESLint/Stylelint通过，Mock dev/pages各262/262静态匹配，原工作台5文件50项单测通过，独立9177 Chromium新增2项通过，验证大整数显示、50+3条分页、返回上一页、来源证据、差异状态、候选缺失、装箱候选及403清空。初次类型检查发现readonly数组与表格契约不一致，另有样式缩进检查失败，修复后复验通过。测试生成的无关env声明已恢复。
- 自审范围：当前实现是逐页诊断，不是全量统计、任务化普查或跨页历史快照；尚无按异常分类的全局过滤/聚合、实际候选字段值核实入口、真实HTTP端到端/真实账号权限或生产执行计划验收。未新增迁移、不访问生产、不修改业务数据、不切换原写入触发器、不推送发布。下一步优先 M3/M4 建档/字段融合预演，明确权威来源、并发及证据契约，再考虑受控写入。回滚为移除新页签/API，已有只读SQL保留。

## M3.1 / M4.1：建档与字段融合只读预演（本地验收）

P1 本地变更提案及验收记录：基线 43217e02，唯一活跃工作区 ~/Documents/MRR、integration/local-development；承接六个未提交文件。目标仅为可追溯候选预演，不新建或修改主档、不修改业务关联、不切换原写入触发器、不启用生产、不推送。正式远端集成前仍需关联高风险 Issue/提案及生产性能专项。
- 新迁移 V20261210080000__archive_fusion_preview.sql（保留交接已有实现），archive_fusion_preview_v1(STATISTICS|BOX,id) 复用统一编号解析、统计字段状态及登记证据；每个来源按低位BAH、显式SJH、候选archive_id三个分支分别限51个ID，去重后每来源最多51条，登记当前有效来源最多51条。计数是观察下界，达到上限不作完整结论；身份不完整、编号歧义、关联/登记冲突均阻止字段建议。仅SJH证据单独计数，不作为完整身份；一致来源也不等于权威来源。九个字段仅返回状态与不同有效值数量下界，不返回字段原值。未检查影像/HIS、未决定字段权威或新增约束。
- GET /api/v1/system/data-relations/reconciliation/sources/{kind}/{id}/fusion-preview 复用双管理权限、只读REPEATABLE READ事务、5s事务/4s语句/1s锁超时、强制披露INTENT/OUTCOME及private,no-store。ID以字符串传输。复用原对账工作台：统计和装箱均提供融合预演，保留统计字段差异入口；显示当前候选、计划状态、登记、各证据数量下界、九维建议和超限告警。关闭、切换来源/页签/会话或403取消并清理；generation拒绝无视取消信号的过期结果。无建档/确认/写入入口。Mock为独立合成数据。
- Java21 (21.0.13.1) + 独立本机PG16 (16.16)，每轮新建可销毁测试集群，127.0.0.1:55489，测试结束停止。最终执行 ./mvnw -B -ntp -Dtest=DiagnosticEndpointPermissionsTest -Dit.test=FlywayFreshDatabasePostgresqlIT,DataRelationOverviewPostgresqlIT,DataQualityRepairOrderPostgresqlIT,InternalDisclosureAuditPostgresqlIT verify：18项单测+46项集成，64/64，0失败/错误/跳过。验证新旧库迁移、主档不变、建档候选、无效日期、负页数写入拒绝及只读格式判断、跨统计字段冲突、空号、仅SJH、跨表编号冲突、无效编号、多候选、51条上限、权限与审计。两次扩展夹具失败分别由原主档负页数约束、旧装箱插入触发器重解析导致，改用正常DML与只读合成记录后复验通过；未绕过触发器或约束。新增预演接口服务授权部分为Mock，审计测试为MockMvc+真实审计表。
- 前端 pnpm lint:tsc、变更范围ESLint、Stylelint通过；pnpm mock:check dev/pages各263/263，无缺失/重复；pnpm test:run src/views/data-relations/__tests__ 共6文件51/51；新增组件单测实际等待旧Promise完成，验证忽略AbortSignal且切换来源后同ID不能回填。MRR_E2E_PORT=9179 pnpm exec playwright test e2e/archive-reconciliation.spec.ts --project=chromium --workers=1：4个业务用例及1个预热全部通过，覆盖原工作台、建档候选、跨表冲突、上限、装箱身份不足、关闭/切换及403。初次新增单测因分页组件CSS导入失败，隔离无关布局后通过；两处测试格式lint错误修复后复验通过。Vite配置旧语法警告和既有单测组件解析警告仍存在，不影响本轮断言。
- 索引与性能自审：在独立PG合成空库执行只读EXPLAIN，核实统计与装箱的BAH/SJH表达式索引、archive_id索引及登记主键均存在；空表候选分支选择Seq Scan，登记视图使用Index Only Scan/Incremental Sort/Unique。返回上限并非物理I/O上限（各候选分支及同号登记历史仍有扫描/排序风险），尚未完成生产规模或代表性数据分布的整体执行计划、真实角色/真实HTTP端到端、Chrome86及现场性能验收。AI规格、代码及测试自审，非独立审批。
- 回滚：未部署可撤销此本地提交；部署后停止调用新预演入口即可，不影响原写入；若需移除数据库函数，使用前向迁移并先移除依赖。下一阶段 M3.2/M4.2：先设计建档证据与人工确认契约、字段权威及冲突决策、版本与审计，等待医院确认编号重用/阈值、权威来源等业务条件；不直接进入历史写入或归并。

## A1–A4 首批：身份核心与整行来源候选（ADR-0011）

P1 本地变更，基线 2f476fa1，唯一工作区 ~/Documents/MRR/integration/local-development（路径为仓库加分支说明）；维护者批准架构方向。参见 [ADR-0011](../adr/0011-archive-identity-core.md)。将目标从全字段同步调整为稳定身份核心、源表数据所有权、可信整行来源引用、按需读取；保留 M1–M4 现有只读诊断、登记与修复工单。本批仅为候选读取，不确认权威或改写源表、主档。
- 核对 mr_patient 历史表的行主键、身份证、BAH、入院时间、科室、姓名，不能假定一人一行；source_statistics_id 是旧无上架号统计来源锚点，不改变语义。审查两个 Java 导入服务仍直接 INSERT/UPSERT 主档，扫描批量按 sjh 取 MAX(bah)，装箱及扫描的暂存解析使用原始 sjh；旧触发器/回填仍在使用旧解析。ArchiveRecordMapper、DataRelationRepository、v_archive_summary 等依赖既有字段。后续逐一收敛，暂不改变实际业务读取/写入。
- 新迁移 V20261210090000__archive_statistics_candidate.sql：对指定主档用 M1 检查唯一身份，按 archive_id 最多观察51条统计；多条（含相同记录）不选主，只有唯一已关联来源才调用 M3 融合预演。要求同一候选主档、9字段、统计观测恰好一条、无编号/登记/装箱冲突或无效格式，返回 SINGLE_SOURCE_CANDIDATE 或待复核原因，候选统计 ID 否则为空。旧主档字段差异不直接否定来源；无已关联记录不等于无来源。此契约没有扫描或 HIS/患者权威证据，不能作为写入/医疗访问授权。未验证 MULTIPLE_OBSERVED_SOURCES 独立历史情形；所有返回计数仅观测下界。
- 原 /master/{id}/support 在同一只读事务联接两函数，新增 selection_state、candidate_statistics_id（字符串）、selection_rule_version；保留旧响应及双权限、审计、no-store、4s语句/1s锁超时。未新增 API；原工作台来源证据弹窗增加状态/候选ID及边界说明，无写入按钮；旧接口响应缺少字段时不展示新增区块。Mock 将单一来源与超限场景分离。
- 测试先行：第一次编辑脚本 Python 引号导致失败、未写文件，18项权限单测通过但0集成，不能视作验收。修正后新增测试实跑，RED=/tmp/mrr-identity-red.HVjTyK/maven.log，PG 明确缺少 archive_statistics_candidate_v1；一次组合命令被安全检查拒绝、未执行，独立文件写入工具完成新只读迁移。第一轮 GREEN 失败因旧装箱触发器在低位隐式上架号时产生另一主档导致身份歧义，改为明确已存在显式上架号的正常 DML 夹具并独立验证规范化重复，不改业务约束。扩大回归发现精确历史升级迁移列表缺新版本，追加迁移ID及数量，保留原快照/checksum断言。
- 最终隔离 PG16 / Java21，/tmp/mrr-identity-final.8V2vYY/maven.log，./mvnw -B -ntp -Dtest=DiagnosticEndpointPermissionsTest -Dit.test=FlywayFreshDatabasePostgresqlIT,DataRelationOverviewPostgresqlIT,DataQualityRepairOrderPostgresqlIT,InternalDisclosureAuditPostgresqlIT verify，18单测+47集成，65/65，0失败/错误/跳过，独立集群已停止。新增候选测试覆盖无主档、无来源、唯一候选及源/主档完整快照不变、无效日期、多条相同来源、装箱冲突、明确空号、规范化歧义、51条上限；服务使用实际SQL和只读事务模板，权限Mock验证拒绝。既有审计测试MockMvc+真实账本，未作真实HTTP角色端到端验收。
- 前端 lint:tsc、变更范围ESLint/Stylelint、mock:check dev/pages 263/263、data-relations 单测6文件51/51均通过。E2E 9179端口首轮5/5，分离Mock后再次 lint:tsc/ESLint及同一 Chromium E2E 最终5/5（4业务+1预热，/tmp/mrr-identity-e2e-final.log）；新断言覆盖候选/身份不足及无写按钮。既有 Vite 配置警告/单测组件警告保留。测试产生的无关 env.d.ts 已恢复。AI自审非独立审批。
- 无新增业务表/字段/索引、无生产连接、无原始数据迁移、无权限放宽、不推送。上线需远端 P1 Issue 关联及实际合并树、真实角色、代表性数据执行计划/读性能及 Windows/Chrome86 验收；旧主档冗余字段仍由旧触发器维护。回滚：未部署撤销本提交；部署后先退回旧API，新增函数可保留不用，必要时前向迁移移除。下一批 A3 正式来源引用证据及人工确认契约、A5 身份事务（先确认业务权威/编号重用/阈值），A4 真正业务读取迁移须在候选确认后推进，不改变旧 source_statistics_id 语义。
