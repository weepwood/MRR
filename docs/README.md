# MRR 文档索引

从[统一任务池](../ROADMAP.md)查看待办和阻塞，从[交接索引](engineering/ai-handoff.md)查验收证据。两者冲突时，先核对任务范围、提交和实际运行结果。

## 按问题查找

| 要确认的事情 | 维护位置 |
|---|---|
| 谁能操作，数据和组件边界在哪里 | [架构](../ARCHITECTURE.md)、[架构决策](adr/)、[后端工程规范](../backend-repo/ENGINEERING_GUIDE.md) |
| 页面应如何表现，已有组件能否复用 | [设计导航](design/README.md)、[前端规范](../frontend-fantastic-admin/ENGINEERING.md)、[设计语言](../frontend-fantastic-admin/DESIGN.md) |
| Agent 如何接手、选择技能、交付 | [项目规则](../AGENTS.md)、[研发治理](engineering/ai-assisted-development-governance.md)、[技能选择](product/AI-DEVELOPMENT.md) |
| 操作步骤或部署配置变更 | [用户手册](../vitepress-doc/user-guide/index.md)、[内部手册](../vitepress-doc/internal/index.md)、[文档构建](../vitepress-doc/README.md) |
| 版本包含什么，能否升级或恢复 | [版本源](../VERSION)、[更新日志](../CHANGELOG.md)、[发布说明](../release-notes/)、[兼容及恢复边界](../release-baseline.json)、[发布流程](../vitepress-doc/internal/release.md) |

## 按业务追踪代码

先按 [AGENTS.md](../AGENTS.md) 完成接手检查。下表列出查找起点。用实际请求路径核对 HTTP 方法、参数和返回类型，再从 Controller 注入字段追到服务、SQL 或存储适配器。一个页面可能同时调用多个接口。

- 前端从[路由](../frontend-fantastic-admin/src/router/routes.ts)、[守卫](../frontend-fantastic-admin/src/router/guards.ts)、[用户状态](../frontend-fantastic-admin/src/store/modules/user.ts)进入，核对[统一请求处理](../frontend-fantastic-admin/src/api/index.ts)和[业务接口](../frontend-fantastic-admin/src/api/modules/)。[Mock](../frontend-fantastic-admin/src/mock/) 可用于复现页面状态，权限判断须回到后端。
- 后端先查[拦截器注册](../backend-repo/src/main/java/com/weepwood/imgapi/config/WebConfig.java)、[访问策略](../backend-repo/src/main/java/com/weepwood/imgapi/security/ApiAccessPolicy.java)及[医疗审计注册](../backend-repo/src/main/java/com/weepwood/imgapi/config/MedicalAuditWebConfig.java)。再跟进[服务](../backend-repo/src/main/java/com/weepwood/imgapi/service/)、[仓储](../backend-repo/src/main/java/com/weepwood/imgapi/repository/)、[Mapper](../backend-repo/src/main/java/com/weepwood/imgapi/mapper/)、[SQL 映射](../backend-repo/src/main/resources/mapper/)与[迁移](../backend-repo/src/main/resources/db/migration/)。数据库现状不能只凭辅助脚本推断。
- 查变更原因时，从[架构决策](adr/README.md)核对提案状态，再查 `git log -- 路径` 与相邻测试。遇到历史文件移动可对单个文件使用 `git log --follow -- 路径`。

| 业务 | 页面或接口入口 | 后端入口与需要核实的行为 |
|---|---|---|
| 登录、用户与角色 | [登录](../frontend-fantastic-admin/src/views/login.vue)、[权限](../frontend-fantastic-admin/src/views/permissions/)、[账号接口](../frontend-fantastic-admin/src/api/modules/user.ts) | [用户](../backend-repo/src/main/java/com/weepwood/imgapi/controller/UserController.java)、[授权拦截器](../backend-repo/src/main/java/com/weepwood/imgapi/interceptors/AuthorizationInterceptor.java)。检查会话失效、强制改密和撤权后的旧请求 |
| 患者、病案与扫描 | [患者](../frontend-fantastic-admin/src/views/patients/)、[病案](../frontend-fantastic-admin/src/views/records/)、[身份证影像查询](../frontend-fantastic-admin/src/views/idcard/) | [患者编辑](../backend-repo/src/main/java/com/weepwood/imgapi/controller/PatientEditController.java)、[病案](../backend-repo/src/main/java/com/weepwood/imgapi/controller/ArchiveRecordController.java)、[扫描](../backend-repo/src/main/java/com/weepwood/imgapi/controller/ScanController.java)。按[身份决策](adr/0011-archive-identity-core.md)区分候选匹配和正式写入 |
| 档案袋、影像与打印 | [共用检索](../frontend-fantastic-admin/src/features/archive/lookup/)、[档案袋](../frontend-fantastic-admin/src/views/statistics/archive.vue)、[打印工作台](../frontend-fantastic-admin/src/views/statistics/archive/components/print/PrintStudio.vue) | [目录](../backend-repo/src/main/java/com/weepwood/imgapi/controller/ArchiveManifestController.java)、[影像内容](../backend-repo/src/main/java/com/weepwood/imgapi/controller/ImageContentController.java)、[存储适配](../backend-repo/src/main/java/com/weepwood/imgapi/storage/)。核对就诊切换、内容授权、缓存和[打印冻结范围](engineering/print-development-roadmap-20261129.md) |
| 外部调阅 | [外部入口](../frontend-fantastic-admin/src/views/statistics/external-archive.vue)、[票据接口](../frontend-fantastic-admin/src/api/modules/external-archive.ts) | [外部调阅](../backend-repo/src/main/java/com/weepwood/imgapi/controller/ExternalArchiveController.java)、[接入约束](adr/0003-external-archive-secure-access.md)。复核过期、范围限制和拒绝审计 |
| OCR 与分类 | [识别面板](../frontend-fantastic-admin/src/features/archive/ocr/OcrPanel.vue)、[批次](../frontend-fantastic-admin/src/views/ocr-batches/) | [批次](../backend-repo/src/main/java/com/weepwood/imgapi/controller/OcrBatchController.java)、[分类](../backend-repo/src/main/java/com/weepwood/imgapi/controller/ClassificationController.java)、[分类决策](adr/0004-ocr-text-classification-separation.md)。分别验证文本、建议和正式类型，检查中断后重试 |
| ZIP 与 PDF | [整案 ZIP](../frontend-fantastic-admin/src/views/statistics/archive/composables/useArchiveZip.ts)、[任务](../frontend-fantastic-admin/src/views/statistics/archive/composables/useArchiveExportJob.ts)、[PDF](../frontend-fantastic-admin/src/views/statistics/archive/composables/useArchivePdfExport.ts)、[导出接口](../frontend-fantastic-admin/src/api/modules/archive-export.ts) | [规划](../backend-repo/src/main/java/com/weepwood/imgapi/controller/ArchiveExportController.java)、[列表](../backend-repo/src/main/java/com/weepwood/imgapi/controller/ArchiveExportJobListController.java)、[单个任务](../backend-repo/src/main/java/com/weepwood/imgapi/controller/ArchiveExportJobController.java)、[任务服务](../backend-repo/src/main/java/com/weepwood/imgapi/service/ArchiveExportJobService.java)。分别核对创建、查询、取消和下载的权限与任务归属 |
| 装箱、查询历史与统计 | [装箱](../frontend-fantastic-admin/src/views/archive-boxes/)、[历史](../frontend-fantastic-admin/src/api/modules/archive-search-history.ts)、[统计](../frontend-fantastic-admin/src/api/modules/statistics.ts) | [装箱明细](../backend-repo/src/main/java/com/weepwood/imgapi/controller/ArchiveBoxRecordController.java)、[历史](../backend-repo/src/main/java/com/weepwood/imgapi/controller/ArchiveSearchHistoryController.java)、[统计](../backend-repo/src/main/java/com/weepwood/imgapi/controller/StatisticsController.java)。核对过期写入、重复请求和统计口径 |
| 数据交换、关系与修复 | [交换](../frontend-fantastic-admin/src/views/data-exchange/)、[关系](../frontend-fantastic-admin/src/views/data-relations/)、[工单](../frontend-fantastic-admin/src/api/modules/repair-orders.ts) | [交换](../backend-repo/src/main/java/com/weepwood/imgapi/controller/DataExchangeController.java)、[修复工单](../backend-repo/src/main/java/com/weepwood/imgapi/controller/DataQualityRepairOrderController.java)、[大表策略](adr/0005-data-exchange-center-large-table-strategy.md)。检查分批、回滚和审计证据 |
| OSS、Nginx 与迁移 | [对象存储](../frontend-fantastic-admin/src/views/oss-browser/)、[迁移](../frontend-fantastic-admin/src/views/oss-migration/)、[Nginx](../frontend-fantastic-admin/src/views/nginx-browser/) | [凭据](../backend-repo/src/main/java/com/weepwood/imgapi/controller/OssCredentialController.java)、[迁移管理](../backend-repo/src/main/java/com/weepwood/imgapi/controller/OssMigrationManagementController.java)、[影像来源](../backend-repo/docs/image-source-setting.md)。核对凭据隔离、断点恢复和路径脱敏 |
| 首页、监控与设置 | [首页](../frontend-fantastic-admin/src/views/home/)、[监控](../frontend-fantastic-admin/src/features/monitoring/)、[外观](../frontend-fantastic-admin/src/features/settings/)、[系统设置](../frontend-fantastic-admin/src/views/settings/) | [响应分析](../backend-repo/src/main/java/com/weepwood/imgapi/controller/ResponseMetricController.java)、[系统设置](../backend-repo/src/main/java/com/weepwood/imgapi/controller/SystemSettingController.java)。核对停用恢复和设置保存基线，见[阶段 5 回归](engineering/frontend-workspaces-phase5.md) |
| 审计、运维与诊断 | [日志](../frontend-fantastic-admin/src/views/logs/)、[影像审计](../frontend-fantastic-admin/src/views/audit-images/)、[运维中心](../frontend-fantastic-admin/src/views/operations-center/)、[数据库浏览](../frontend-fantastic-admin/src/views/database-browse/) | [日志分区](../backend-repo/src/main/java/com/weepwood/imgapi/controller/AccessLogPartitionController.java)、[诊断](../backend-repo/src/main/java/com/weepwood/imgapi/controller/OperationsDiagnosticsController.java)、[只读浏览](adr/0007-controlled-readonly-database-browse.md)。复核保留范围、只读限制和错误信息 |
| 部署、升级与恢复 | [Windows 资产](../deploy/windows/)、[运行手册](../vitepress-doc/internal/runbook.md) | [发布基线](../release-baseline.json)、[发布流程](../vitepress-doc/internal/release.md)、[候选验证](../.github/workflows/release-validation.yml)。核对版本、SHA、产物身份和恢复证据 |

## 按改动选择验证

从仓库根目录执行 `python3 scripts/engineering_preflight.py --scope frontend` 或 `--scope backend` 可检查开发环境。若预检找不到 Java，确认已安装 JDK 21，在当前终端将 `JAVA_HOME` 指向包含 `bin/java` 的 JDK 根目录，再重跑预检。只读预检不证明应用可运行。按改动选择下面的检查，完整范围再对照[分层验证](engineering/ci-tiered-verification.md)和[当前工作流](../.github/workflows/quality-gate.yml)。

| 改动 | 工作目录与示例 | 证据边界 |
|---|---|---|
| 页面状态、请求竞争 | 在 `frontend-fantastic-admin` 运行 `pnpm test:run src/views/statistics/archive/composables/__tests__/useArchiveExportJob.test.ts`，类型检查用 `pnpm lint:tsc` | 阅读[断言](../frontend-fantastic-admin/src/views/statistics/archive/composables/__tests__/useArchiveExportJob.test.ts)，核对迟到响应和界面副作用 |
| 浏览器交互 | 在 `frontend-fantastic-admin` 确认 19138 空闲后运行 `MRR_E2E_PORT=19138 MRR_E2E_REUSE_SERVER=false pnpm test:e2e e2e/archive-exports-demo.spec.ts`（Mac） | [Mock 用例](../frontend-fantastic-admin/e2e/archive-exports-demo.spec.ts)按[配置](../frontend-fantastic-admin/playwright.config.ts)启动独立服务。单独说明真实后端和 Chrome 86 是否验证 |
| 后端业务规则 | 在 `backend-repo` 运行 `./mvnw -B -ntp -Dtest=ArchiveExportJobOwnershipTest test` | 读[归属测试](../backend-repo/src/test/java/com/weepwood/imgapi/service/ArchiveExportJobOwnershipTest.java)，按改动补查[失败处理](../backend-repo/src/test/java/com/weepwood/imgapi/service/ArchiveExportJobFailureTest.java)和[下载](../backend-repo/src/test/java/com/weepwood/imgapi/unit/controller/ArchiveExportJobDownloadTest.java) |
| SQL、事务、锁或迁移 | **测试可能清表，只能使用可销毁的隔离库。** 先读[后端指南](../backend-repo/ENGINEERING_GUIDE.md)和[原生 PostgreSQL 16 验证](engineering/local-postgresql-verification.md) | 指明实际数据库版本、执行范围和跳过数。工具预检与 H2 结果均不能证明 PostgreSQL 行为 |
| 跨层依赖、文档与治理 | 根目录运行 `python3 scripts/check_architecture_boundaries.py` 和下方文档检查。治理脚本改动另查[对应测试](../scripts/tests/) | 静态检查只覆盖其规则。手册、发布和部署变更按各自流程验收 |

例如排查“切换账号后仍出现旧导出任务”，先用 `git grep -n -F '/api/v1/archive-exports/jobs' -- frontend-fantastic-admin/src/api backend-repo/src/main/java` 对照请求和映射。分别验证前端是否接受了旧响应、后端是否允许读取其他账号的任务。前端隐藏结果和后端拒绝访问需要两份证据。

## 哪些资料只用于追溯

- [旧产品需求](../PRD.md)、[自动生成资料](../vitepress-doc/ai-generation/ARCHIVED.md)和 [Superpowers 阶段方案](superpowers/)记录当时的设想。实现状态须比对目标版本源码、迁移和测试。
- [产品旧任务池](product/ROADMAP.md)、[后端旧任务池](backend/ROADMAP.md)和 [1.2.4 发布前快照](engineering/roadmap-history-20261214.md)保留原始决策与未验项。旧分支、路径、端口、命令和临时授权不沿用。
- [旧技能锁文件](engineering/archive/skills-lock-cacfc205.json)来自 `cacfc205`，含 Vercel、React 等九项历史记录。仓库技能以 [.agents/skills](../.agents/skills/) 中的实际文件为准。
- 带日期的验收报告只证明其所列环境和提交。保留历史原文，发现影响当前工作的差异时，在对应维护位置更正并链接证据。

## 更新时检查

菜单路径需同时核对[路由与权限](../frontend-fantastic-admin/src/router/routes.ts)和[菜单合并规则](../frontend-fantastic-admin/src/store/menu-workspaces.ts)。同一路由可能是独立入口，也可能只在工作区中显示为一个视图。

在根目录运行 `python3 -m scripts.check_repository` 和 `python3 scripts/check_main_branch_references.py`。前者包括入门版本、产品与用户更新说明的版本标题、分支示例和主要入口的本地文件链接。外部网址和页内锚点需另验。修改手册后在 `vitepress-doc` 运行 `npm test` 和 `npm run docs:build`，再检查两个站点的导航、搜索及图示。生成记录的处理见[文档构建说明](../vitepress-doc/README.md#更新日志)。
