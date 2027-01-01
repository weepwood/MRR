# 统一验收基线审查（2026-12-11，路线 01）

本轮仅审查、合成/Mock 单测及记录；未改业务代码、未访问病案数据、未连接数据库、未提交/推送/发布/部署，未改生产配置。以下区分历史证据、本轮实测和待验收；不是正式候选放行。

## 1. Git 与发行边界

- 唯一仓库 ~/Documents/MRR，integration/local-development，HEAD 7d69368c1598901c010551c894b0c293dca40a33，注册 worktree 1。local main、origin/main、git ls-remote 实际 main 均 7eae10d6f8ee168ee090cc745263cf46e871f981。
- main...HEAD 与 origin/main...HEAD 均 0/135；已提交净差异 548 文件、+25794/-3784。前端353、后端151、docs22、mrr-db11、其他11（根文件4、.github1、scripts3、vitepress-doc3）。文件按目录互斥计数，业务专题交叉不可相加。
- 原工作树未暂存28、未跟踪18、已暂存0；不是干净候选。附录为本轮测试前实际清单，测试后及写文档前再次逐字节比较一致。未跟踪日志不读、不提交。
- git ls-remote 查询退出0，返回 main，无 integration/local-development；refspec +refs/heads/*:refs/remotes/origin/*，不存在相应 remote-tracking ref。分支当前仅本地存在；是否曾推送后删除不明，禁止未经授权创建远端分支。
- main VERSION 1.2.4，2026-12-09 10:00:50 +0800 #927，提交同 main；远端无匹配 1.2.4 标签，gh release view v1.2.4 退出1（release not found）。正式最新 v1.2.3，tag b5d13a1248b35e43859fb9d4f12eb081e8aa9e5d，发布 2026-12-07T14:11:49Z，非草稿/预发行；本地 tag 至 main 2 个提交。1.2.4 是已合入主线版本，不是已核实正式发行，部署状态未知。
- 工作树和已提交累计 diff --check 均退出0。尚未逐文件完成135提交语义审查。

## 2. 本地累计范围与证据等级

| 模块 | 既有记录 | 未验证/停止条件 |
|---|---|---|
| UI与工程 | a19eb614 等组件归一、CSS/生命周期，历史全量 Vitest 1474/1474；本轮共享确认、页签、CRUD子集 | 全量浏览器、真实Chrome86、Docker及release/integration替代门禁 |
| R1 写入 | 导入冲突预检及 Mock 写入准备，373408cc等；另有未提交身份写入类/测试 | 扫描/HIS完整材料、真实事务、R1.3-B3/R1.4-R1.5；不切换旧SQL触发器 |
| R2 影像/缓存 | c9e18672、0d11715d、1b0219ed等；本机PG缓存与导出身份复验历史记录 | 累计真实HTTP、现场/性能门禁；不把应用内限额当I/O硬上限 |
| R3 读取 | fa0ef91f、6e738230、0b6c3753、7d69368c；本机PG只读快照及最小投影 | R3-D2未接入；真实角色、披露审计、调用方、计划/连接池、旧字段迁移 |
| R4 关联 | 本地静态LC14例、LD12例/G01–G08设计；文档尚未跟踪 | 未专项实跑；冻结正式写入/发布 |
| R5 历史治理 | f173b793、bffd0527等；工作台证据及历史101.4万合成扫描普查 | 现场等量普查、权威来源、历史修复及HD01–HD08实测 |
| R6 指标/查询 | c2c670ba、4c38861a、706b392d等；历史23计划、315 HTTP零失败、两份8000扫描并发 | 代表性分布/现场等量/接收端；本轮不重复性能 |
| 患者住院/P0 | 809e96f4、9745dd0a、d4d6e480等及独立未提交患者执行迁移/审计/查询 | 权威材料、P1.4-B2-B真实PG、外部票据事务及真实角色/HIS验证 |
| 其他 | 双仓库整合、文档、Mock、构建工具与CI | 历史归档未全面逐文件审查；全量候选门禁尚未运行 |

证据来源：ROADMAP.md、docs/design/component-normalization-20261209.md、docs/backend/archive-field-ownership.md §13、docs/backend/external-archive-encounter-scope.md、docs/engineering/local-postgresql-verification.md。模块归类是审查视图而非正式任务完成率。

## 3. 历史测试证据与本轮实测

历史：
- 1474/1474：2026-12-09 a19eb614 记录（提交 19:16:23 +0800，前置基线 64cbc653），本地 Node 26.12.0、Vitest 218 文件；同期 Chromium 11 spec/54 项，Python 317通过8跳过，lint/生产构建/Chrome86静态门禁。不是当前HEAD或完整E2E证据；CI Node24.15.0与本机不同。
- R3 2026-12-11：本机隔离 PostgreSQL 16.16、合成样本、88项已发布迁移。0b6c3753 的34单测+26 PG，7d69368c 的37单测+26 PG及11 Vitest。历史验证真实REQUIRES_NEW/read-only/REPEATABLE READ及降隔离反例；内部读取准入使用替身，非真实角色/审计验收。未重新核对历史原始报告，不作为当前整树通过依据。

本轮：2026-12-11 16:51:13–16:51:29 +0800，mini.local，OpenJDK21.0.13.1、Node26.12.0、pnpm11.15.1，使用已有依赖、不安装、不访问业务服务。基线为HEAD加原46项未提交工作树，而非干净HEAD。

- 后端 Maven offline clean test，指定9类：ArchiveReadModelTest、ArchiveReadAssemblyServiceTest、ArchiveReadObservationRepositoryTest、ArchiveReadSummaryV1Test、ArchivePatientObservationTest、EncounterReadIdentityTest、ExternalArchiveAccessServiceTest、ExternalArchiveControllerDownloadAuditTest、ExternalArchiveControllerImageTest。58/58，失败0、错误0、跳过0，退出0。Mock/纯规则，Maven test不进入Failsafe。
- 前端本地Vitest/jsdom 11文件71/71，退出0：最小投影、病案选择、住院身份、外部授权API/统计页面、影像并发、PatientCard、共享滑动指示器、CRUD、ActionDialog host/panel。选择理由：覆盖近期R3/P0身份披露边界和累计UI会话生命周期，且不启动服务、不依赖数据库。
- 脚本退出0；测试前后HEAD、状态清单、tracked diff SHA256一致（cmp均退出0），diff --check 0；未改代码。既有前端Vue替身警告仍见日志。
- 原始可核验证据：/tmp/mrr-baseline-20261211.EL2kP4/{run.sh,result,backend.log,frontend.log,status.before,status.after,head.before,head.after,diff.before,diff.after}；累计文件/提交清单 /tmp/mrr-audit-20261211-{files,commits}.txt。日志留本地，不提交。
- 本轮明确不重跑PG：现有原生runner只提供all与patient-link范围，并记录此前远程安全检查拒绝启动；不通过改runner或临时脚本绕过。已有两个PG16实例运行，未接触。R3真实PG子集需监督方确认独立、获准的测试入口（新私有集群、随机回环端口、校验data_directory、合成数据、关闭验证）；不能将Mock冒充PG通过。

## 4. P0 身份边界及下一批建议

P0过渡方案（809e96f4）：外部非空身份证选择器整单400，明确编号返回需满足全部输入规范键且单一BAH/SJH组合；新授权JSON version=2，旧格式401而非自动恢复；旧票据事务回滚/会话失效、真实HTTP/PG及HIS调用方尚未完整验收。内部身份证候选不等于外部访问授权，外部签名也不证明具体住院归属。不得恢复身份证外部选择器，不混跑新旧版本，不接触生产。当前仅本地过渡修复，本轮相关单测通过，不代表P0已关闭或已发行。

R3-D2下一批只做选型/契约核对：优先既有内部数据关系工作台的主档身份状态摘要、IDENTITY_ONLY，先核实真实调用方需求与现有角色/逐资源权限及审计INTENT/OUTCOME；不得直接暴露内部ReadView，scope不是用户可自行授权的开关。仅允许字符串ID、无敏感来源/患者字段、private,no-store，旧接口兼容。若无实际消费者需求则停止，不增加无调用者层。正式接入前须单独授权并通过真实隔离PG/HTTP、审计失败不披露、撤权、请求目标绑定、查询预算/执行计划和回滚验收；P0及旧写路径保持冻结。全量测试、CI和发行/部署另批。

## 5. 原有未提交清单（写本文件之前）

```text
 M ROADMAP.md
 M backend-repo/ENGINEERING_GUIDE.md
 M backend-repo/src/main/java/com/weepwood/imgapi/audit/MedicalAuditAdmissionInterceptor.java
 M backend-repo/src/main/java/com/weepwood/imgapi/controller/SearchController.java
 M backend-repo/src/main/java/com/weepwood/imgapi/repository/ArchiveIdentityObservationRepository.java
 M backend-repo/src/main/java/com/weepwood/imgapi/service/DataQualityRepairOrderService.java
 M backend-repo/src/main/java/com/weepwood/imgapi/service/ShelfRegistrationService.java
 M backend-repo/src/main/java/com/weepwood/imgapi/service/impl/SearchServiceImpl.java
 M backend-repo/src/test/java/com/weepwood/imgapi/integration/database/FlywayFreshDatabasePostgresqlIT.java
 M backend-repo/src/test/java/com/weepwood/imgapi/integration/database/RepairOrderTransactionPostgresqlIT.java
 M backend-repo/src/test/java/com/weepwood/imgapi/unit/service/MigrationServiceImplTest.java
 M backend-repo/src/test/java/com/weepwood/imgapi/unit/service/ShelfRegistrationServiceTest.java
 M docs/backend/patient-encounter-governance.md
 M docs/engineering/mrr-data-operations-runbook.md
 M frontend-fantastic-admin/e2e/scan-img-keyboard.spec.ts
 M frontend-fantastic-admin/src/api/modules/search.ts
 M frontend-fantastic-admin/src/mock/scan-img.ts
 M frontend-fantastic-admin/src/types/env.d.ts
 M frontend-fantastic-admin/src/utils/__tests__/archive-case-selection.test.ts
 M frontend-fantastic-admin/src/utils/archive-case-selection.ts
 M frontend-fantastic-admin/src/views/scan-img/__tests__/index.test.ts
 M frontend-fantastic-admin/src/views/scan-img/index.vue
 M frontend-fantastic-admin/src/views/statistics/archive.vue
 M frontend-fantastic-admin/src/views/statistics/archive/components/PatientCard.vue
 M frontend-fantastic-admin/src/views/statistics/archive/composables/__tests__/useArchiveImagesConcurrency.test.ts
 M frontend-fantastic-admin/src/views/statistics/archive/composables/__tests__/useArchiveZipDownload.test.ts
 M frontend-fantastic-admin/src/views/statistics/archive/composables/useArchiveImages.ts
 M frontend-fantastic-admin/src/views/statistics/archive/types.ts
?? backend-repo/img-api.log.2026-12-09.0
?? backend-repo/src/main/java/com/weepwood/imgapi/entity/ArchiveIdentitySource.java
?? backend-repo/src/main/java/com/weepwood/imgapi/repository/ArchiveIdentityPeerObservation.java
?? backend-repo/src/main/java/com/weepwood/imgapi/service/ArchiveIdentityWritePreparation.java
?? backend-repo/src/main/resources/db/migration/V20261210140000__patient_repair_execution.sql
?? backend-repo/src/test/java/com/weepwood/imgapi/repository/ArchiveIdentityObservationRepositoryTest.java
?? backend-repo/src/test/java/com/weepwood/imgapi/repository/ArchiveIdentityPeerObservationTest.java
?? backend-repo/src/test/java/com/weepwood/imgapi/unit/service/ArchiveIdentityWritePreparationTest.java
?? backend-repo/src/test/java/com/weepwood/imgapi/unit/service/PatientLinkExecutionGuardTest.java
?? docs/backend/archive-historical-governance.md
?? docs/backend/archive-image-query-convergence.md
?? docs/backend/archive-link-lifecycle.md
?? docs/backend/archive-write-entry-convergence.md
?? docs/backend/patient-encounter-image-header.md
?? docs/engineering/local-postgresql-verification.md
?? frontend-fantastic-admin/src/views/statistics/archive/components/__tests__/PatientCard.test.ts
?? scripts/local_backend_verify.py
?? scripts/tests/test_local_backend_verify.py

```

## 6. 资产保护检查点（2026-12-11）

历史扫描：135提交、1148新增blob、46个非日志工作区文件；无私钥/典型令牌/带凭据URI命中。5个身份证形态测试文件均校验位无效，27个凭据形态文件经脱敏上下文复核为测试/Mock/演示值；正则扫描非完整DLP。日志不读不提交，滚动日志已加入忽略。
R4文档第69行只清除尾随空白，未改代码。分组检查点不等于发布；R1仍冻结正式写入，本机工具仅单测及--check，不启动数据库。R2缓存回归与独立候选选择单测通过才提交。患者关联执行/迁移/专用事务测试、患者精确读取API与影像前端依赖、医疗审计一并保留，须真实隔离PG、角色、审计INTENT/OUTCOME、事务补偿及浏览器验收；ROADMAP及患者专项文档含混合未验收状态，保留原工作区。env.d.ts为生成漂移，保留不提交。

已完成分组提交（完整SHA）：

```text
ae620067ea47cc490da39c84303f7edcbdf8af4b feat(病案治理): 保存身份写入准备与冻结门禁检查点 [skip ci]
27e538e8ac1deb6e589465ccb6b9e4229a522211 chore(验收): 保存本机隔离数据库测试入口 [skip ci]
2fc159b89c8a89d2ab33e5ec5eff4e11723b27ae test(影像治理): 收口缓存快照断言与治理证据 [skip ci]
7950fd931c01f3a1824ead35d5ffbb9eac433e51 fix(影像身份): 统一独立病案候选选择契约 [skip ci]
46fba1bd8c46f42da2b1ca2b93c95cd83ccca5b7 chore(git): 排除后端滚动日志 [skip ci]
```

仍隔离的原工作区文件（不含本基线文档）：

```text
 M ROADMAP.md
 M backend-repo/src/main/java/com/weepwood/imgapi/audit/MedicalAuditAdmissionInterceptor.java
 M backend-repo/src/main/java/com/weepwood/imgapi/controller/SearchController.java
 M backend-repo/src/main/java/com/weepwood/imgapi/service/DataQualityRepairOrderService.java
 M backend-repo/src/main/java/com/weepwood/imgapi/service/impl/SearchServiceImpl.java
 M backend-repo/src/test/java/com/weepwood/imgapi/integration/database/FlywayFreshDatabasePostgresqlIT.java
 M backend-repo/src/test/java/com/weepwood/imgapi/integration/database/RepairOrderTransactionPostgresqlIT.java
 M docs/backend/patient-encounter-governance.md
 M frontend-fantastic-admin/e2e/scan-img-keyboard.spec.ts
 M frontend-fantastic-admin/src/api/modules/search.ts
 M frontend-fantastic-admin/src/mock/scan-img.ts
 M frontend-fantastic-admin/src/types/env.d.ts
 M frontend-fantastic-admin/src/views/scan-img/__tests__/index.test.ts
 M frontend-fantastic-admin/src/views/scan-img/index.vue
 M frontend-fantastic-admin/src/views/statistics/archive.vue
 M frontend-fantastic-admin/src/views/statistics/archive/components/PatientCard.vue
 M frontend-fantastic-admin/src/views/statistics/archive/composables/__tests__/useArchiveImagesConcurrency.test.ts
 M frontend-fantastic-admin/src/views/statistics/archive/composables/__tests__/useArchiveZipDownload.test.ts
 M frontend-fantastic-admin/src/views/statistics/archive/composables/useArchiveImages.ts
 M frontend-fantastic-admin/src/views/statistics/archive/types.ts
?? backend-repo/src/main/resources/db/migration/V20261210140000__patient_repair_execution.sql
?? backend-repo/src/test/java/com/weepwood/imgapi/unit/service/PatientLinkExecutionGuardTest.java
?? docs/backend/patient-encounter-image-header.md
?? frontend-fantastic-admin/src/views/statistics/archive/components/__tests__/PatientCard.test.ts
```

测试日志与扫描复核留本机 /tmp/mrr-checkpoint-20261211.Rq9mR4；未触及生产、未发布、未部署。

## 7. P0 精确患者读取及医疗审计隔离验收（2026-12-11）

基线 139e6172642159e23bce7e7c74546ef156ee615b，原24个隔离文件保留且内容哈希逐一核对一致。新增隔离回归 ExactPatientDisclosurePostgresqlIT 与 runner exact-patient 专项范围，两文件保留未提交，禁止把当前失败测试伪装成通过。

- 本机原生PG16隔离工具新建私有合成集群 /tmp/mrr-it-900s2ovi，随机回环端口、独立数据目录验证、清洁环境；只使用合成主档、患者、用户和角色，未连接已有实例。专项测试通过 Flyway target=20261210130000 并逐例断言候选患者执行迁移未执行；退出时已确认新实例停止。失败实验目录仅保留本机。
- runner单测6/6及PG16/Java21前置检查退出0；Maven单测33/33，PG集成14项中13通过、1失败、0错误/跳过，最终退出1。证据 /tmp/mrr-p0-read-20261211.Zr2q5Q/pg-run.{log,exit}、/tmp/mrr-it-900s2ovi/maven.log、stop.log、target/failsafe-reports/TEST-com.weepwood.imgapi.integration.database.ExactPatientDisclosurePostgresqlIT.xml；日志不提交。
- 使用真实MyBatis、PostgreSQL、JWT验签、LoginInterceptor、AuthorizationInterceptor、SearchServiceImpl及MedicalAuditAdmissionInterceptor；MockMvc独立装配真实控制器/拦截器，开发者兼容服务为拒绝默认的替身，不宣称完整Spring Boot服务器或真实现场验收。
- 角色9/9符合预期：ADMIN/DOCTOR/NURSE、自定义record:read+search:read、record:manage+search:read均200；READER、仅record:read、仅search:read、仅system:read均403且无披露审计入场。正确主档最小头部、错主档/错BAH/不存在主档拒绝、已提交角色撤权后复用同JWT拒绝、INTENT故障503且无患者内容、OUTCOME故障保留唯一INTENT及错误日志均通过。OUTCOME失败后的HTTP完成不代表审计成功。未测请求在途撤权或真实现场角色。
- P0阻断：normalizedDuplicateMasterMustNotDisclose 失败，期望 REVIEW_REQUIRED，实际 LINKED。当前精确读取只校验目标主档及患者外键，未执行跨主档规范化唯一性判断。拒绝放宽断言；SearchController、SearchServiceImpl、MedicalAuditAdmissionInterceptor及依赖前端整组仍隔离，不能因审计用例通过而单独推出未验收端点。下一批复用M1身份规则，在同一受控快照内核对唯一主档及最小头部、身份冲突失败关闭，补回归后重新运行完整P0专项；再决定提交。
- 原24项加新增测试与runner共26个未提交文件；患者写入、迁移、前端、env.d.ts均保持原状。仅本基线记录作为文档检查点提交，不发布、不部署、不合并main。

## 8. P0 精确患者身份歧义修复复验（2026-12-11）

业务及专项测试提交：d193b8ed7ae96f265a5da46b3d349350ec7ea3d0。

- 精确读取复用 M1 resolve_archive_identity_v1，在同一条 SQL 的物化 identity CTE 与 LEFT JOIN 内完成主档唯一性与最小患者头部读取；仅 UNIQUE_MATCH、目标ID一致、候选数1及规则版本1允许患者侧匹配。服务层再次检查证据，拒绝未知/冲突状态，不伪装UNLINKED。禁用该Mapper二级缓存、设置4秒语句超时。未改迁移或写入。
- 新增单测对6种错误解析证据逐项拒绝患者内容；原规范化竞争主档负例保留且通过。两个新增真实双连接事务用例分别验证：REPEATABLE READ已建立旧快照，独立连接提交竞争主档与患者更名后仍只读旧身份及旧头部；READ COMMITTED在竞争写入尚未提交时看到旧事实，提交后新HTTP请求均拒绝。该保证是快照一致性而非跨响应全局锁，不保证阻断快照建立后所有提交；未测在途撤权。
- 新建私有合成PG16集群 /tmp/mrr-it-_4cq2oau，专项 runner 使用 Flyway target=20261210130000，未执行候选患者写入迁移。真实MyBatis与PG、真实登录/授权/医疗审计拦截器、MockMvc；34/34单测，16/16精确披露集成（含9/9角色矩阵、两项新增并发、撤权、INTENT/OUTCOME故障）及4/4 R3模型集成，全部零失败/错误/跳过，Maven verify及报告校验退出0；runner自身6/6。隔离实例停止且成功实验数据目录清理。日志 /tmp/mrr-it-_4cq2oau/{maven.log,stop.log}；运行记录 /tmp/mrr-p0-fix-20261211.9gIcfX/pg-run.log。
- 本机P0精确读取身份歧义专项关闭，未宣称生产放行或外部档案袋P0整体关闭。前端影像身份链、真实服务器端到端、现场角色与在途撤权仍须验收；患者关联写入保持冻结。只提交已通过后端及专项测试范围，未发布、部署、合并main。剩余21个隔离文件哈希与修复前一致。

剩余隔离清单：

```text
 M ROADMAP.md
 M backend-repo/src/main/java/com/weepwood/imgapi/service/DataQualityRepairOrderService.java
 M backend-repo/src/test/java/com/weepwood/imgapi/integration/database/FlywayFreshDatabasePostgresqlIT.java
 M backend-repo/src/test/java/com/weepwood/imgapi/integration/database/RepairOrderTransactionPostgresqlIT.java
 M docs/backend/patient-encounter-governance.md
 M frontend-fantastic-admin/e2e/scan-img-keyboard.spec.ts
 M frontend-fantastic-admin/src/api/modules/search.ts
 M frontend-fantastic-admin/src/mock/scan-img.ts
 M frontend-fantastic-admin/src/types/env.d.ts
 M frontend-fantastic-admin/src/views/scan-img/__tests__/index.test.ts
 M frontend-fantastic-admin/src/views/scan-img/index.vue
 M frontend-fantastic-admin/src/views/statistics/archive.vue
 M frontend-fantastic-admin/src/views/statistics/archive/components/PatientCard.vue
 M frontend-fantastic-admin/src/views/statistics/archive/composables/__tests__/useArchiveImagesConcurrency.test.ts
 M frontend-fantastic-admin/src/views/statistics/archive/composables/__tests__/useArchiveZipDownload.test.ts
 M frontend-fantastic-admin/src/views/statistics/archive/composables/useArchiveImages.ts
 M frontend-fantastic-admin/src/views/statistics/archive/types.ts
?? backend-repo/src/main/resources/db/migration/V20261210140000__patient_repair_execution.sql
?? backend-repo/src/test/java/com/weepwood/imgapi/unit/service/PatientLinkExecutionGuardTest.java
?? docs/backend/patient-encounter-image-header.md
?? frontend-fantastic-admin/src/views/statistics/archive/components/__tests__/PatientCard.test.ts
```

## 9. P0 影像前端身份链路隔离验收（2026-12-11）

前端业务及测试提交：0189b3926a2f82c94277b34c6c0436c5fa855420。

- 普通编号影像身份校验提前到渲染前，混杂住院影像整组拒绝；新查询同步清空旧影像、患者数据与状态，queryVersion丢弃迟到响应。精确头部请求使用字符串archiveId、BAH及SJH，错主档/REVIEW_REQUIRED不展示患者残留；独立头部不可用不否定已通过身份校验的影像。旧身份证查看器重复规范化候选、混杂影像均拒绝。
- 原落盘进程退出0：48文件341/341 Vitest、TypeScript、Mock dev/pages各264/264、生产构建、Chrome86静态门禁及检查器11/11均退出0。Chrome86无实际浏览器实测，既有CSS警告保留（1处容器区间语法、39处选择器、50处color-mix声明）。
- 隔离回环端口、Mock服务、Chromium/WebKit各14/14，合计28/28（每端6项新身份专项及8项旧查看器回归）；浏览器实际核对大于JS安全整数的字符串主档ID、BAH/SJH及渲染/拒绝状态。新增浏览器用例使用SPA popstate切换而非重新挂载；独立患者响应与影像响应设阻塞门。退出0。范围ESLint初次6处测试格式问题，修复后ESLint及Stylelint均0，受影响22/22单测及6+6浏览器用例复验退出0。生产代码无变化，复用先前构建与静态检查。
- 证据目录 /tmp/mrr-front-p0-20261211.9icp9E（result、各环节日志、browser.json、browser.exit、browser-final.json、browser-final.exit）。仅合成/Mock数据，不访问生产、不发布部署、不启用患者写入。真实Chrome86、完整前后端HTTP与现场HIS仍未验，不等于正式发布放行。
- 本轮剩余9个隔离文件（下列清单含即将随文档提交的专项说明，因此最终剩余8个）。原文件内容哈希核验一致，env.d.ts生成漂移保留。

剩余隔离清单（排除本次随文档提交的专项说明）：

```text
 M ROADMAP.md
 M backend-repo/src/main/java/com/weepwood/imgapi/service/DataQualityRepairOrderService.java
 M backend-repo/src/test/java/com/weepwood/imgapi/integration/database/FlywayFreshDatabasePostgresqlIT.java
 M backend-repo/src/test/java/com/weepwood/imgapi/integration/database/RepairOrderTransactionPostgresqlIT.java
 M docs/backend/patient-encounter-governance.md
 M frontend-fantastic-admin/src/types/env.d.ts
?? backend-repo/src/main/resources/db/migration/V20261210140000__patient_repair_execution.sql
?? backend-repo/src/test/java/com/weepwood/imgapi/unit/service/PatientLinkExecutionGuardTest.java
```

## 10. P1 患者关联执行与迁移隔离验收（2026-12-11）

冻结执行机制提交：bfe1d3e44daead281c5bf8aa6494f2b26d5aed2f。

- 初轮独立合成PG16专项43/43单测、71/71集成，退出0；最终新增尝试账本与三项集成用例后，43/43单测、74/74集成，117/117，无失败/错误/跳过，退出0，36.87秒。Flyway26、工单11、事务6、披露审计13、关系9、交换9。
- 候选V20261210140000后段真实表冲突故障，迁移历史/原约束/合成探针逐项不变，新增列与触发器回滚；去除冲突后重跑1次、再跑0次。双线程同工单一成一拒、无双写，错误目标与规范化竞争主档拒绝；真实签发验签JWT、数据库MedicalAccess（测试代理委托真实实现），角色撤权和token撤销提交后旧会话均403且无写入。
- 执行/复验/补偿独立INTENT/OUTCOME尝试账本与原同事务工单事件分离。INTENT故障503且零业务写；4次执行尝试4对账本，1 COMMITTED、3 ROLLED_BACK，唯一APPLIED事件。OUTCOME约束故障时真实补偿提交，保留INTENT及关联ID错误日志，未伪造成功审计或重放。入场前权限拒绝不记录尝试；缺口自动修复及告警闭环未实现。
- 证据 /tmp/mrr-it-g4se2ixh/{maven.log,stop.log}、/tmp/mrr-p1-close-20261211.seLIfl/verify.{log,exit}。只用新建隔离合成集群，已停止。患者生产写入独立开关仍默认false，无新HTTP/UI入口，不部署、不发布、不合并main。
- 剩余原工作区3个文件哈希一致，其中患者治理说明随本次文档提交；最终仅ROADMAP.md（混合历史状态）及env.d.ts（生成漂移）2文件继续隔离。现场权威材料、数据库运行角色、负载/锁成本及全量候选验收仍待办。

## 11. 累计验收基线（2026-12-11）

起始检查点 08e588ff5c0ef151ceb474018786c214a52009a7；UI 修复 9c2008086f3191f6eee75ba259da362b34964bb7；最终业务基线 40a8771e754b3e1c271b6f0ba397d6248d06c7fc。

- 本机 Node26.12.0、pnpm11.15.1、OpenJDK21.0.13.1，已安装依赖；全量 Vitest 225文件1524/1524（历史1474增加50）；Maven offline clean test 1626/1626，零失败/错误/跳过（Surefire排除integration）；TypeScript、定向ESLint、生产构建、Chrome86静态门禁均退出0。没有连接数据库，未重跑全量PG集成或全量E2E。
- 首轮Vitest 1523/1524、Java1624/1626。修复三处普通单值分段选择回归，改为el-segmented且保留原选项/禁用/业务行为，组件归属断言不变；8处普查写方法补原类级双权限的显式方法注解；临时目录安全测试显式chmod并断言实际0755，消除umask077导致的错误夹具，拒绝宽权限/符号链接断言不变。
- 共享Mock双浏览器首轮18/20，WebKit两项被Chromium写入的任务#3和人工复核版本3污染（error-context有证据）。不改变断言或产品代码，按浏览器新建独立Mock服务、各单worker复验 Chromium10/10、WebKit10/10，均退出0。原脚本55976退出1（浏览器污染）；隔离复验脚本退出0。所有最终门禁逐项绿，不把首轮失败脚本说成通过。隔离复验脚本为本机实验记录，尚未持久化为通用仓库测试入口。
- 原始证据 /tmp/mrr-cumulative-20261211.EcnxcQ/（results、final.results、各环节日志、browser.json、isolated-{chromium,webkit}.json、isolated.results、isolated.exit）。env.d.ts由vite-plugin-env-parse按模式生成；Mock漂移缺少生产类型，保留已跟踪版本并恢复，不忽略、不提交漂移。ROADMAP保留历史并增当前状态索引。
- 未验证：真实Chrome86浏览器（静态CSS警告1处容器、39处选择器、50处color-mix）；三千万扫描等量代表性数据、执行计划/P95/缓冲/连接池；医院现场Windows/HIS/真实角色、外部票据完整HTTP及在途撤权；执行尝试审计缺口告警闭环与自动修复；当前整树全量PG、全量浏览器及正式发布门禁。上一轮P1 117/117及P0隔离证据仍为历史专项，不能冒充当前全量集成复验。
- R3-D2开工仅限新建隔离合成PG、同快照单主档身份双读影子验证；不新增正式API、不改变旧响应、不逐行完整装配。样本至少10000，错主档/错误唯一/未解释差异/新增敏感字段/权限审计负例失败/新增超时均0；先建立真实角色及审计测试条件、查询次数/计划/连接池成本，正式接入另行审批。患者写入、R1/R4正式写路径和R3-E/F继续冻结；不发布部署、不合并main。

## 12. R3-D2 首轮影子验证（2026-12-11）

工具提交 740d89cd42b963e8acff3afd9867322203ed8281；[万级实验报告](../backend/archive-identity-shadow-20261211.md)。隔离合成10000主档、200页，三项计数门禁为0，已解释八位读取限制200，旧/新业务查询201/200，p95 1.951/2.083ms，runner7/7、Java16/16、PG1/1，退出0。仅允许正式接入设计，原始编号新增披露、真实权限审计、游标兼容、并发与现场规模待验；未启用正式API或生产写入。

## 13. W4–W6 后累计整树回归（2026-12-12）

基线 0f524d728411e113008e6341d42d85c0b5191e3f，integration/local-development，唯一 worktree ~/Documents/MRR，起始干净。P3 验收与文档收口；与上一完整Chromium基线 e81d93eb 比较，前端及后端主源码无差异，净差异34文件（隔离实验、runner及文档）。本轮不改生产源码、配置、迁移、版本、默认OFF或生产写入冻结。使用已有本机工具及依赖、合成测试/独立回环Mock，不连接真实病案。

| 门禁 | 本轮实测及退出码 |
| --- | --- |
| 前端 `pnpm test:run` | 225文件1524/1524，27.19秒，0 |
| 后端 `python3 /tmp/mrr-route05-dual-pg.py` | Java21、双原生PG16，clean verify，Surefire1626/1626、Failsafe437/437（含既有H2审计4项）；失败/错误/跳过0，Maven 3分27秒，0 |
| Chromium关键集 | 78业务+1预热=79/79，10个spec、2 worker、零重试，123.589秒，失败/跳过/不稳定0，0 |
| `pnpm build` | vue-tsc与生产模式本地构建，0（不部署） |
| `pnpm test:compat:chrome86` | 静态校验器11/11及产物检查，0；既有CSS警告1/39/50，非真实Chrome86 |
| Python工程测试 | `python3 -m unittest discover -s scripts/tests -p 'test_*.py'`，333项：325通过、8跳过，0 |
| `python3 scripts/test_inventory.py --fail-on-focused` | 739文件（235/94/225/185），未发现focused/disabled，0 |

浏览器命令：`MRR_E2E_PORT=54621 CI=1 pnpm exec playwright test --workers=2 --retries=0 archive-encounter-identity.spec.ts archive-reconciliation.spec.ts archive-exports-demo.spec.ts archive-pagination-contract.spec.ts archive-manifest-layout.spec.ts archive-type-select-layer.spec.ts mock-archive-integrity.spec.ts v11-entry-quality.spec.ts v11-repair-workbench.spec.ts query-diagnostics.spec.ts`。覆盖身份/权限拒绝、对账、导出、分页、查看器、独立Mock、入口和工单等关键场景。并非全量E2E，历史871/871（e81d93eb）仍为上一全量证据，不能与79相加；本轮未重跑WebKit/Firefox或实际Chrome86。后端沿用此前核对过的临时双PG入口：两独立新目录及回环端口，核验实际data_directory后执行，两个集群均已停止清理。入口仍为本地临时文件，非通用持久化CI方案。原始证据 `/tmp/mrr-cumulative-0f524d72-*.{log,exit}`、`/tmp/mrr-it-pkm88p_f/maven.log`、第二集群 `/tmp/mrr-it-g9tk03f3`、`frontend-fantastic-admin/test-results/e2e-results.json`；生成的env.d.ts漂移已按起始跟踪版本恢复。日志只留本机。

默认Failsafe不自动执行显式Experiment；以下单列W4–W6关键候选复验，不与全量基线数字累计。

| 独立专项 scope | 单测 / 集成 | Maven耗时 | 实验目录 |
| --- | --- | --- | --- |
| w4-shadow | 36/36 / 13/13 | 17.305秒 | /tmp/mrr-it-l3hb1235 |
| w4-bypass | 51/51 / 1/1 | 16.729秒 | /tmp/mrr-it-glsya5nr |
| w5-extended | 29/29 / 25/25 | 29.156秒 | /tmp/mrr-it-xx74ha4s |
| w6-compatibility | 40/40 / 17/17 | 16.929秒 | /tmp/mrr-it-2damg0aa |

四个scope均通过 `python3 scripts/local_backend_verify.py --scope <scope>` 串行clean verify，退出0，失败/错误/跳过0；四个新合成集群均停止清理。专项集成合计56次通过（跨scope可能重复，非新增56条独立用例）；单测与默认全量重复，不累计。其他显式Experiment、600秒soak及等量规模实验沿用历史证据，本轮未重跑。详见[写入专项](../backend/archive-write-governance-r1-r4-design-20261211.md)第16–24节。

结论：本轮约定的累计默认基线和四个关键候选scope通过；AI自审，非独立审批。正式G0/8、完整W0/7，D1–D8及现场门禁不变。优先医院权威证据和真实角色/旧实例盘点，完整LD关系生命周期、生产命令接入/消费者迁移、真实Chrome86/Windows/HIS、三千万扫描及备份恢复待验；正式停同步/退役禁止。文档分组提交可独立回退，不涉及生产数据/代码；不发布、不部署、不合并main。

## 14. LD及HTTP竞争后累计整树复验（2026-12-12）

基线7fb111c434ac93b1bd3bf306b6ef8a4c6f1e931d，integration/local-development唯一worktree，起始干净。相较0f524d72净差异32文件，生产后端主源码及整个前端无差异；P3验收和文档，未修改生产代码、配置、迁移、开关或版本。

| 门禁 | 本轮实测 |
| --- | --- |
| Vitest全量 | 225文件1524/1524，27.13秒（Vitest25.81秒），退出0 |
| 双PG16原生clean verify | Surefire1626/1626、Failsafe437/437（含既有H2审计4项），Maven3分27秒，墙钟209.68秒，退出0 |
| Chromium关键集 | 10个spec、78业务+1预热=79/79，2 worker、零重试、失败/跳过/flaky 0，墙钟120.25秒，退出0 |
| 生产构建 | pnpm build含vue-tsc，退出0 |
| Chrome86静态门禁 | 校验器11/11及产物检查，退出0；既有CSS警告1/39/50，非真实浏览器 |
| Python工程测试 | 333项：325通过、8既有跳过，退出0 |
| 测试资产清单 | 752文件（235/107/225/185，较739新增13），无focused/disabled，退出0 |

执行命令沿用§13，双PG入口 `python3 /tmp/mrr-route05-dual-pg.py`，两个独立回环PG16集群均核验实际data_directory；Chromium使用同一关键集清单及独立Mock端口54621，不复用已有服务。JSON报告expected79、unexpected/skipped/flaky均0。前端生成型env.d.ts漂移已恢复起始跟踪版本。本轮非全量浏览器，不将79与历史871相加。

默认Failsafe不执行显式Experiment，另串行复验以下四scope，全部退出0，失败/错误/跳过0，不累计重叠用例：

| scope | 单测 / 集成 | Maven耗时 | 实验目录 |
| --- | --- | --- | --- |
| ld-external-fence | 18/18 / 62/62 | 25.021秒 | /tmp/mrr-it-iwi3uw4k |
| ld-export-fence | 18/18 / 99/99 | 25.645秒 | /tmp/mrr-it-qs8fp3_p |
| ld-consumer-fence | 62/62 / 131/131 | 26.476秒 | /tmp/mrr-it-t5_g96d3 |
| http-toctou | 28/28 / 1/1 | 25.034秒 | /tmp/mrr-it-5uoy2eas |

四scope墙钟107.78秒；集成293次通过（含继承及重叠，不代表293独立新增用例）。40MiB大文件专项SHA-256 d378509679c7d13333a90bd3bd2574a7db9e2be2f221192dddf621a276c3aa02，7组独立拒绝配对、OPEN 0；HTTP 111请求、34组68事件，旧测试前置围栏错误披露复现1是预期负例，非正式通过。其他显式scope、600秒soak及等量实验沿用历史证据，不宣称本轮重跑。

隔离核对：本轮6个新PG集群（双PG2+专项4）全部停止，6/6 data目录和临时密码文件已清理，socket目录为空、仅留日志；本轮Mock端口54621无监听、无匹配实验PG/DrainWorker/DrainSupervisor/Playwright测试进程；工作区干净、diff检查通过。另有34个既有停止的历史失败诊断PG数据目录，按原runner保留策略不擅自删除；零残留仅指本轮活跃资源、业务实验数据及工作区，不等于全历史日志/诊断目录清空。原始证据 /tmp/mrr-cumulative-7fb111c4-*.{log,exit}（11项退出码均0）、/tmp/mrr-cumulative-7fb111c4-browser.json、/tmp/mrr-it-i3reya9p/maven.log、第二集群/tmp/mrr-it-16xl2rmf及上述四目录。

结论：约定累计默认基线及四个关键候选scope通过。AI自审非独立审批；旧HTTP前置围栏禁启，真实HTTP原子版本绑定/排空、单调对象世代、Windows/NAS/OSS、拒绝审计崩溃恢复、正式写入及医院现场门禁仍待。G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO。生产写入冻结、默认OFF，不发布、不部署、不合并main。文档分组可独立回退。

## 15. PG高可用、PITR及选择性补偿后累计整树复验（2026-12-12）

固定基线 `2dd3775e3ee72aa8c519225f5185be5e73da6a66`，`integration/local-development`。相较上轮累计基线生产前后端源码无变更；本轮不改业务、迁移或生产配置，不启用写入，不接触真实病案。

| 门禁 | 实测 | 退出码 |
| --- | --- | --- |
| 前端 Vitest 全量 | 225文件、1524/1524 | 0 |
| Java 单测 | 1626/1626 | 0 |
| 双独立 PG16 集成 | 437/437；全量 Maven verify 墙钟211.25秒 | 0 |
| Chromium 关键集 | 79/79，120.36秒，失败/重试/跳过0 | 0 |
| 前端生产构建 | 通过 | 0 |
| Chrome86 静态校验 | 11/11，生产产物校验通过 | 0 |
| Python 工程测试 | 325通过、8既有跳过 | 0 |
| 测试资产清单 | 762文件，focused/disabled 0 | 0 |
| W3 审计链专项 | 16单测、31集成，均通过 | 0 |
| LD 存储世代专项 | 22单测、65集成，均通过 | 0 |

后两专项独立运行，不与默认套件相加。Chrome86为静态产物校验，仍有1处容器区间、39处Selectors Level 4、50处color-mix声明兼容提示，未宣称真实Chrome86浏览器验收。浏览器关键集不是全量E2E。高可用/PITR/选择性补偿独立演练沿用各专项历史证据，本轮未重跑其独立故障注入脚本。

隔离清理：本轮4个PG实验目录（双PG主套件及两个专项）全部无data、init-password、socket残留；54621端口无监听，无本轮匹配实验进程；生成的env.d.ts仅测试漂移，已恢复基线。既有34个历史诊断data目录未删除，不计入本轮残留。9个分段退出文件均为0；原始日志 `/tmp/mrr-cumulative-2dd3775e-*.log`、退出码 `/tmp/mrr-cumulative-2dd3775e-*.exit` 及浏览器JSON保留本机。git diff --check通过。

正式门禁仍为 G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO。生产写入默认OFF且冻结；不发布、不部署、不合并main。
