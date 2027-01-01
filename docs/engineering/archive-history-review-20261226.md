# 档案袋查询历史修复与备份差异复核

2026-12-26，integration/local-development，基线 feb474ec，修复 f7c59e2a。关联 #469、#480。P1 修复已本地提交，本清单为 P3 复核记录。AI 自审，未推送。

## 查询历史

内部查询以 requestSjh 为实际提交值。原来低号查询省略上架号，但历史在影像缺号、未命中或请求异常时会写入输入框草稿。历史模块按编号生成键并提交，后端直接接收上架号。现在命中优先采用经过住院身份校验的首张影像编号，其他情况只使用实际提交值。保留高号补全规则、权限拒绝清理及外部票据不写内部历史的边界。未改已存记录、数据库、接口及收藏写入流程。

- RED：旧版 useArchiveImagesConcurrency 三项失败，Chromium 捕获影像请求未带 sjh 而历史 POST 带草稿值。
- GREEN：pnpm exec vitest run useArchiveImagesConcurrency useArchiveSearchHistory medical-record-code encounter-read-identity HomeArchiveLookup 共 107 项通过。变更文件 ESLint、pnpm lint:tsc 通过。
- MRR_E2E_PORT=19372 下运行 archive-code-input、archive-history-privacy、archive-search-and-actions 三个 Playwright 文件，Chromium Mock 共 16 项通过（含预热）。之后仅增加了高号边界单测。未连接真实数据库，未验 Chrome 86、医院终端或存量数据。回退时单独 revert f7c59e2a，会重新引入草稿误记。

## 36 个差异文件

逐个核对归档文件 SHA-256、当前实现及相关测试。以下按旧文件名列出，对应路径为当前文件或替代实现。额外通过前端首页、面包屑与统计详情相关测试 40 项、Windows 脚本静态测试 23 项、本地后端验证器测试 12 项。未运行旧程序、数据库迁移、加密协议或 Windows 实机。后续外部协议如需立项，应独立核对调用方与现行安全和兼容要求。

| 序号 | 旧文件与当前对照 | 结论 |
|---|---|---|
| 1 | [AccessLogPartitionController.java](../../backend-repo/src/main/java/com/weepwood/imgapi/controller/AccessLogPartitionController.java) | 保留现行说明。锁等待上限不代表整个切换耗时，当前回退使用持续同步表。 |
| 2 | [SearchController.java](../../backend-repo/src/main/java/com/weepwood/imgapi/controller/SearchController.java) | 另案评估。备份新增 V2 外部查询及兼容配置，需先明确调用方、协议和停用计划，不直接开放入口。 |
| 3 | [RateLimitInterceptor.java](../../backend-repo/src/main/java/com/weepwood/imgapi/interceptors/RateLimitInterceptor.java) | 保留当前限流与日志模板。备份多出的路径依赖未启用的 V2 接口。 |
| 4 | [AccessLogPartitionService.java](../../backend-repo/src/main/java/com/weepwood/imgapi/service/AccessLogPartitionService.java) | 保留现行中断检查、批次回执和游标校验，避免回退到无效计数归零及详细异常输出。 |
| 5 | [ArchiveReadAssemblyService.java](../../backend-repo/src/main/java/com/weepwood/imgapi/service/ArchiveReadAssemblyService.java) | 保留 REPEATABLE_READ 和连接隔离校验。旧实验改用 READ_COMMITTED，不能保证跨语句快照一致。 |
| 6 | [DeveloperModeService.java](../../backend-repo/src/main/java/com/weepwood/imgapi/service/DeveloperModeService.java) | 保留当前网关模式判断和代理地址处理，旧构造器缺少影像交付配置。 |
| 7 | [AuthServiceImpl.java](../../backend-repo/src/main/java/com/weepwood/imgapi/service/impl/AuthServiceImpl.java) | 保留当前账号版本冲突检查、安全变更审计和分页实现，旧登录逻辑不整段覆盖。 |
| 8 | [AESUtil.java](../../backend-repo/src/main/java/com/weepwood/imgapi/utils/AESUtil.java) | 另案评估。旧 V2 工具与外部协议绑定，未做协议验收，不导入自定义实现。 |
| 9 | [V20261123170000__access_log_monthly_partitions.sql](../../backend-repo/src/main/resources/db/migration/V20261123170000__access_log_monthly_partitions.sql) | 保留已入主线的 Flyway 文件。旧触发器、分区回退和锁处理与当前同步流程不同，禁止覆盖。 |
| 10 | [LogMapper.xml](../../backend-repo/src/main/resources/mapper/LogMapper.xml) | 保留当前精确请求编号检索和统计口径，不恢复旧的宽泛匹配。 |
| 11 | [AccessLogPartitionPostgresqlIT.java](../../backend-repo/src/test/java/com/weepwood/imgapi/integration/database/AccessLogPartitionPostgresqlIT.java) | 现有测试已覆盖过期月、相邻月和默认分区，并验证旧表退役前拒绝清理及事务回滚。 |
| 12 | [ArchiveGovernancePostgresqlIT.java](../../backend-repo/src/test/java/com/weepwood/imgapi/integration/database/ArchiveGovernancePostgresqlIT.java) | 保留当前合成身份冲突、患者信息隐藏、不可覆盖停用扫描等断言。旧夹具会缩减覆盖。 |
| 13 | [AccessLogPartitionServiceTest.java](../../backend-repo/src/test/java/com/weepwood/imgapi/service/AccessLogPartitionServiceTest.java) | 现有测试已覆盖保留期开关、1095 天、零天和复制异常，旧设置读取接口已演进。 |
| 14 | [DeveloperModeServiceTest.java](../../backend-repo/src/test/java/com/weepwood/imgapi/service/DeveloperModeServiceTest.java) | 保留当前网关模式用例和构造参数，旧版仅用旧构造器。 |
| 15 | [SearchControllerTest.java](../../backend-repo/src/test/java/com/weepwood/imgapi/unit/controller/SearchControllerTest.java) | 另案评估。V2 成功、拒绝和兼容开关测试可作为未来验收场景，当前接口没有对应入口。 |
| 16 | [AuthServiceImplTest.java](../../backend-repo/src/test/java/com/weepwood/imgapi/unit/service/AuthServiceImplTest.java) | 保留当前账户限流、审计和分页测试，不恢复旧全量用户列表调用。 |
| 17 | [AESUtilTest.java](../../backend-repo/src/test/java/com/weepwood/imgapi/unit/utils/AESUtilTest.java) | 另案评估。旧协议工具专用用例依赖未采用的 V2 实现，不增加无法执行的测试。 |
| 18 | [JwtUtilTest.java](../../backend-repo/src/test/java/com/weepwood/imgapi/unit/utils/JwtUtilTest.java) | 无新增实质性断言，保留现版。 |
| 19 | [install.ps1](../../deploy/windows/install.ps1) | 保留安装时已有配置保护、统一私有目录权限和日志轮转，旧脚本直接配置目录权限。 |
| 20 | [mrrctl.ps1](../../deploy/windows/mrrctl.ps1) | 保留用户文档和内部文档两套授权检查，旧版仅查一个入口。 |
| 21 | [mrr-backend.xml](../../deploy/windows/services/mrr-backend.xml) | 保留当前 80 秒停机预算和生产模板目录配置，不回退到 75 秒或在服务文件写死目录。 |
| 22 | [busy-indicator.css](../../frontend-fantastic-admin/src/assets/styles/components/busy-indicator.css) | 保留现行 color-mix 支持检测，旧样式缺少兼容保护。 |
| 23 | [index.vue](../../frontend-fantastic-admin/src/components/ScanQueryDiagnostics/index.vue) | 保留 MrrDialog 和缓存绕过状态，旧版只区分命中和未命中。 |
| 24 | [MrrRequestHeatmap.vue](../../frontend-fantastic-admin/src/components/charts/MrrRequestHeatmap.vue) | 保留当前热力图生命周期、格式化和样式兼容处理。 |
| 25 | [item.test.ts](../../frontend-fantastic-admin/src/layouts/components/Breadcrumb/__tests__/item.test.ts) | 现版显式测试当前页和无 aria-current 状态，不改回空链接模拟。 |
| 26 | [DashboardWorkspace.vue](../../frontend-fantastic-admin/src/views/home/DashboardWorkspace.vue) | 保留现有工作台数据源、拖拽预览和布局逻辑，旧组件不整体覆盖。 |
| 27 | [HomeArchiveLookup.test.ts](../../frontend-fantastic-admin/src/views/home/__tests__/HomeArchiveLookup.test.ts) | 保留当前表单交互、空列表文案和会话切换清理验证。 |
| 28 | [ArchiveDetailContent.vue](../../frontend-fantastic-admin/src/views/statistics-detail/ArchiveDetailContent.vue) | 保留当前响应式档案详情与过滤条件。旧版卡片选择交互与当前独立操作不匹配。 |
| 29 | [index.test.ts](../../frontend-fantastic-admin/src/views/statistics-detail/__tests__/index.test.ts) | 保留当前无持久选中状态、独立复制和影像按钮测试。旧选择按钮已移除。 |
| 30 | [archive-layout.ts](../../frontend-fantastic-admin/src/views/statistics-detail/archive-layout.ts) | 保留当前 300px 最小卡宽与 12px 间距，旧 340px 与 16px 组合不匹配当前布局。 |
| 31 | [identityAudit.test.ts](../../frontend-fantastic-admin/src/views/statistics/archive/composables/__tests__/useArchiveImagesConcurrency.test.ts) | 已整合。把低号误记的复现改为正确结果断言，补充高号缺上架号拒绝及补全重试、空结果、异常和真实请求检查。 |
| 32 | [dualverify.py](../../scripts/local_backend_verify.py) | 复用 scripts/local_backend_verify.py 的第二实例、目录核验和清理路径，不并入独立运行器。 |
| 33 | [test_windows_backend_shutdown_budget.py](../../scripts/tests/test_windows_backend_shutdown_budget.py) | 保留包含其他执行器等待时间的停机预算测试。 |
| 34 | [test_windows_bundled_nginx.py](../../scripts/tests/test_windows_bundled_nginx.py) | 保留当前 Nginx 版本门槛、双文档入口和不传完整请求 URI 的断言。 |
| 35 | [test_windows_export_directory.py](../../scripts/tests/test_windows_export_directory.py) | 保留生产模板默认目录、安装脚本 ACL 和服务文件不覆盖目录的契约。 |
| 36 | [test_windows_secret_bootstrap.py](../../scripts/tests/test_windows_secret_bootstrap.py) | 保留现有密钥初始化及私有路径权限保护测试，旧版无新增覆盖。 |
