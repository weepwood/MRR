# 模块依赖边界渐进治理

关联 #362；风险 P1（用户身份隔离的兼容重构）。

## 历史批次

本批将 `ArchiveSearchHistoryController` 的数据访问与计数归一化移入 `ArchiveSearchHistoryService`，Controller 保留参数、协议、权限注解和当前会话身份提取。请求与响应使用 DTO，客户端旧的 id/userId/数据库时间字段被忽略；主键由数据库生成，userId 由真实会话提供。路径、响应字段、失败消息、已有收藏归属 SQL 均保持兼容。未修改 Mapper、SQL、事务或 Flyway。

验证覆盖空查询拒绝、失败查询计数、默认时间、负数归一化、可信用户归属、未登录拒绝、旧客户端伪造身份字段被忽略及收藏更新限定用户。

`scripts/check_architecture_boundaries.py` 检查 Controller 不能新增 Mapper 依赖，公共 UI 不能导入 api/views/store（含别名和相对路径）。现有 PatientController、ClassificationController 的直接依赖，以及 OcrBatchController 暴露 Mapper 内部结果类型各保留显式类型集合；即使沿用 `mapper.*`，新增 Mapper 字段/构造参数也会被拒绝。减少依赖时必须同步缩小集合，不能悄悄扩大允许范围。治理单元测试会对实际仓库执行检查，因此已有 Quality gate 的必需 release-baseline-gate 会阻断新增问题。

这是可执行的有限规则，不是完整 Java/TypeScript 语义分析；不声称能检测反射、动态拼接或所有间接依赖。暂不改造剩余复杂 Controller、大表查询、审计、OCR 和既有接口，以独立问题继续处理，避免本批扩大。

回滚可独立撤销本批，恢复原 Controller；不需要数据库回滚。Java DTO 保持现有 JSON 结构，测试直接验证旧请求字段与可信身份边界。

## 2026-12-12 第一阶段，控制器与数据访问分离

P1，#362，统一开发分支 `integration/local-development`，从 `ca1d54c2` 到 `b442ccaa`。本机 Codex AI 自审，未推送。以上历史 Mapper 例外已全部撤销。沿用现有服务和静态检查，不引入框架，不改变事务、权限注解、操作审计、数据库或部署。

| 入口 | 职责与兼容边界 |
| --- | --- |
| PatientController | PatientService 负责分页、编号和身份证查询、导出上限与行数复核。病案号复用 SearchMapper 已有默认方法。患者列表、缺身份证、病案号及身份证查询经 PatientResponse 返回原有十个字段，排除内部 archiveId。Excel 输出、响应头仍由控制器处理。 |
| ClassificationController | OcrJobService 先按当前会话复核权限和任务归属，再由 ClassificationService 查询并映射建议。ClassificationCatalogService 负责规则版本转换和规则试算所需 OCR 读取。 |
| OcrBatchController | AutomaticClassificationService 复核任务归属和权限后返回回退预览 DTO。回退执行和正式类型修改不变。 |

旧路由和 JSON 字段保持兼容。Java 构造函数、响应泛型和可能生成的 OpenAPI 类型名有变化，未验证外部自动生成客户端。服务层仍有 Mapper 类型，患者 Excel 导出仍有最多 100001 条的有界读取，未在本批改为流式查询。

### 第一批保留的依赖（第二批已处理）

检查脚本禁止控制器直接引用 Mapper，增加仓库包和常用 JDBC 类型的静态检查。既有 Repository 例外限定到文件和类型，减少后须同步删除。检查基于源码文本，无法代替 Java 语义分析或验证同一类型上新增的方法调用。

- ArchiveExportJobListController 直接查询当前用户任务。ArchiveExportJobController 通过 recordDownload 记录下载。迁移前验证用户归属、格式权限、下载计数和审计时点。
- ArchiveManifestController 的 Comparison、Report 及 DataRelationController 的 ScanPage 仍为仓库内嵌类型。后续用独立响应类型替换，保留分页和兼容字段。

### 验收与回撤

- 旧实现无例外扫描准确报告三个控制器。原脚本未拦截四个新增 Repository 和 JDBC 反例。执行 `python3 -B scripts/check_architecture_boundaries.py` 通过，`python3 -B -m unittest scripts.tests.test_architecture_boundaries scripts.tests.test_local_backend_verify` 通过 15 项。
- Java 21、隔离 PostgreSQL 16 合成数据，`python3 scripts/local_backend_verify.py --scope controller-boundaries` 重构前对照 23 单测、35 集成，最终扩充至 26 单测、39 集成，全部通过无跳过。覆盖分页溢出、401/403、患者响应字段与禁缓存、导出 409/413 且无文件输出、访问审计、数字编号、跨用户任务拒绝、分类建议及版本和回退预览 JSON、权限与查询顺序。未执行全量后端、浏览器、Windows 或医院现场验收。
- `git diff ca1d54c2 b442ccaa | git apply -R --check` 通过。在干净开发分支执行 `git revert --no-edit b442ccaa` 可撤回代码、测试和检查规则，恢复历史例外，无需回退数据库。回撤后新专项入口同时移除。

## 2026-12-12 第一阶段第二批，移除控制器仓储引用

P1，#362，统一开发分支 `integration/local-development`，基线 `2f0febd1`，实现 `85cd9e9f`。本地 Codex AI 自审，未推送。架构检查默认不再保留 Mapper 或 Repository 例外。静态规则仅覆盖可识别的源码依赖，不证明所有间接调用均已审查。

| 入口 | 验收口径 |
| --- | --- |
| ArchiveExportJobListController | 仍由请求上下文获取会话。ArchiveExportJobService 复用会话、格式和权限校验，按当前用户读取，限制 1 至 20 条。 |
| ArchiveExportJobController | 可写时通过服务记录已接受的下载请求。范围无效或配额拒绝不计数。计数发生在流交付前，客户端断开或异步拒绝时可能已计数。计数失败继续传输，独立审计不变。 |
| ArchiveManifestController | 服务转换比较结果、分段报告和异常计数，保留 JSON 与原参数、缺失版本错误。 |
| DataRelationController | 服务返回独立分页与游标类型，保留空页码、空游标和排序。仅输出 id、archiveId、pages、btype、uploadFlag、migrationStatus。 |

未改 SQL、迁移、路由、权限注解或审计策略。内部构造参数及返回类型有变化。未验证外部代码生成客户端、Windows、浏览器、现场数据或全量套件。

### 证据与回撤

- 无例外检查在原实现准确报告 4 个控制器。新增回归测试把此前允许的引用逐一放回临时目录，4 个均被拒绝。执行 `python3 -B scripts/check_architecture_boundaries.py` 及 `python3 -B -m unittest scripts.tests.test_architecture_boundaries scripts.tests.test_local_backend_verify` 通过，后者 15 项。
- Java 21 和隔离 PG16 合成库执行 `python3 scripts/local_backend_verify.py --scope controller-repositories`。重构前后同组 51 单测、69 集成通过。增加额外列透传反例后定向单测 13 项中 1 项失败，限定字段后最终 52 单测、69 集成全过无跳过。复核 401/403、格式、计数异常与只读、HTTP 206 审计、断连释放、报告 JSON、56 行分页无重漏与空页码游标。
- `git diff 2f0febd1 85cd9e9f | git apply -R --check` 通过。在干净开发分支执行 `git revert --no-edit 85cd9e9f` 可恢复旧实现和原有四项例外，无数据库回退。下一批聚焦 MigrationServiceImpl 的历史列表与汇总查询，保留现有缓存、执行锁和迁移写入流程。

## 迁移历史查询与汇总

2026-12-12，P2，本地架构优化，未另建远端 Issue 或 PR。Codex 在统一分支 `integration/local-development` 从 `3cc2e446` 继续，代码与测试 `e47db6ca`，本机 AI 自审，未推送。

- `OssController` 的历史列表和汇总保持 `record:read`。原 `MigrationService` 接口、构造方式、编号预处理和 JSON 不变。包内 `MigrationArchiveHistoryQuery` 负责状态与长度校验、分页、计数、七日趋势及病案汇总失效。沿用 MigrationJobMapper 的 SQL，不变更迁移执行锁、写入、事务、表结构或存储。
- 从影像统计和待迁移目录提取 `MigrationSummaryCache`，各自独立加载，继续共用原失效版本，有效期分别为 15 秒、60 秒。病案历史汇总使用同一实现，独立版本和 15 秒有效期。自动任务退出时更新版本，无需等待正在读取的汇总。单张影像重试不清除病案汇总。趋势行与列表复制为只读快照。
- 已启动的请求仍可得到加载时的结果，失效后新请求不会复用过期版本。总量与趋势仍是两次查询，不保证同一数据库快照。运行中的自动任务仍按有效期刷新，无跨进程缓存同步。未拆任务执行、上传或恢复流程。

### 专项验收和回撤

旧实现运行 `./mvnw -B -ntp -Dtest=MigrationServiceImplTest test`，40 项中 2 项失败。用闩锁让汇总查询跨过自动任务暂停，下一请求仍看到旧计数 1，预期为 2。改变来源趋势行后，旧缓存的 2 变为 99。修复后两个用例均通过，复核失败后重查、有效期边界、时钟回拨、编号前导零、分页溢出、401/403 和刷新范围。

Java 21、隔离 PostgreSQL 16 合成库执行 `python3 scripts/local_backend_verify.py --scope migration-history`，最终 59 单测、34 集成通过，零跳过。含真实历史筛选、102 条完成记录与 1 条不完整记录的汇总、七日趋势和重试历史。执行 `python3 -B scripts/check_architecture_boundaries.py` 和 `python3 -B -m unittest scripts.tests.test_architecture_boundaries scripts.tests.test_local_backend_verify` 通过，后者 15 项。未做全量、真实 OSS、医院数据、Windows 或大规模性能验收。

`git diff 3cc2e446 e47db6ca | git apply -R --check` 通过。在干净开发分支运行 `git revert --no-edit e47db6ca` 可撤回本批，恢复旧缓存风险及原验证入口，无数据库回退。下一批先盘点任务创建的参数、执行锁获取与释放、提交被拒时的任务状态，再拆分职责。
