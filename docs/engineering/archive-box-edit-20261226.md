# 实体病案装箱编辑并发与回执

2026-12-26，P1。Codex 在 `integration/local-development` 从 `f74e5214` 接续。关联 [#87 医疗数据完整性](https://github.com/weepwood/MRR/issues/87)、[#142 归属签核](https://github.com/weepwood/MRR/issues/142) 和 [#350 现场验收](https://github.com/weepwood/MRR/issues/350)。本轮为本地 AI 自审，未发布。

## 验收范围

- 病案室两份表单依次保存同一条记录，后保存者不得在不知情时覆盖已变更的明细。编辑页从详情接口读取原始值，不使用列表的统计提示。提交时保留既有 originalCodes，新增可选 originalDetails，逐项带回实际箱号、原计划箱号、状态和备注。表单修改和去空格操作不改写原值。新增时不带旧快照。
- ArchiveBoxRecordController 沿用 record:read 与 record:edit 检查。ArchiveBoxRecordServiceImpl 继续在事务中检查当前写权限。Mapper 按主键锁定 mr_archive_box_record 同一行，在原查询中增加四列，比较时保留空值差异。冲突返回 409，页面保留草稿，须重新打开记录核对。编号未变时仍只更新明细，不触发编号关联。
- 新增、更新要求恰好写入一行，新增须返回主键，回读须为相同 ID，核对通过后才安排提交后缓存失效。服务异常退出事务，页面对无 ID 或错位的成功回包提示先核对，不自动补写。
- 未改数据库结构、历史迁移、归属算法、导入、删除、权限或审计策略。未切换正式归属或回填数据。快照校验覆盖当前值有差异的编辑，无法识别内容改动后又恢复原值的历史。旧客户端只传编号的行为保持不变。

## 实测与自审

- PostgreSQL 16 顺序模拟两份编辑，旧服务在实际箱号、原计划箱号、状态和备注分别发生变化后均未拒绝。修复后四项均返回冲突，逐项检查数据库行不变，重新核对后可保存。此处未模拟两个独立事务同时等待锁。
- ArchiveIdentityCacheInvalidationTest 注入新增零行、缺失主键、更新零行、回读缺失和目标错位。旧服务 5 项失败，修复后验证异常、缓存保持和无失效回调。正常测试补齐生成键与回读，继续断言仅提交后失效。
- 前端原始明细与错位回包测试先失败，再通过。复核现有会话变化、编辑撤权、删除确认、重复提交和统计提示隔离。Vitest 装箱专项 15 项通过。
- `python3 scripts/local_backend_verify.py --scope all` 使用隔离 PostgreSQL 16、Java 21，1851 项单测和 610 项集成测试通过，无跳过。`python3 -m scripts.run_live_e2e` 使用本轮 JAR 通过 4 项，含真实浏览器编辑、另一请求修改、409 保留草稿、只读 403 和复查已保存值。只用临时合成库。
- 前端执行 `pnpm lint`、`pnpm exec vitest run --maxWorkers=3`、`pnpm build`、`pnpm test:compat:chrome86`，2025 项单测及各检查通过。生产 CSS 仍有 7 处选择器提示，未实测 Chrome 86。
- `MRR_E2E_PORT=19932 pnpm exec playwright test --workers=4 --reporter=list` 共 1046 项通过，耗时 13.6 分钟。含保留冲突草稿、重开后核对最新详情并提交。未见超时或 ResizeObserver 循环，影像用例期间有一条 Vite Unknown Error [object Event] 提示。
- 工程文档、架构边界、聚焦测试清单及 v1.2.14 基线检查通过。scripts/tests 共 371 项，363 项通过，8 项依赖 Windows 或 PowerShell 的检查跳过。未执行正式发布候选或现场操作。

## 现场验收

- 在获批演练环境用两台终端核验同一装箱记录的错箱、缺失、计划箱号为空和备注改动。核对冲突提示、重新打开、撤权及审计。对响应中断先查详情和审计，确认是否已提交，再决定是否补录。
- 核对 Windows、Nginx 与 Chrome 86，清点仍使用旧接口的内网工具。病案归属及三表差异按 #142 单独签核。

## 人工决策与回滚

旧客户端未提供原始明细时没有新增的防覆盖能力。由接口负责人确认升级窗口及何时强制传入快照。未批准前保留兼容。删除仍按既有 ID 接口执行，本轮未增加删除前置条件。

在统一分支执行 `git revert <本轮修复提交>`，同步重建前后端。回退前暂停多端编辑。代码回退不反写已提交的箱号和备注，不触碰归属或审计。
