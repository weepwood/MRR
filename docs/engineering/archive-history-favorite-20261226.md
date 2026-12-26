# 查询历史编号与收藏并发保存

2026-12-26，P1。关联 [#469](https://github.com/weepwood/MRR/issues/469) 和 [#480](https://github.com/weepwood/MRR/issues/480)。Codex 在 integration/local-development 从 bde4ae63 串行开发，AI 自审。范围限于有 record:read 权限的用户保存自己的病案查询历史与收藏。未推送、合并或部署。

## 问题与修复

- 42f41ad5。ArchiveSearchHistoryController 从当前会话取用户，ArchiveSearchHistoryService 在事务内校验新增恰好一行并取得正数编号，否则抛出业务错误 409。旧版在 PostgreSQL 16 临时触发器取消插入时仍返回成功。修复后验证记录数不变、他人不能更新收藏、本人可更新。缺失生成编号由单测模拟，集成测试在测试事务内直接构造服务，未单独模拟驱动丢失编号后的 Spring 事务回滚。
- 9bbaaff0。原先创建回包前收藏会再次新增，重复查询可能修改上一次的编号。useArchiveSearchHistory 现在按会话和查询键串行写入，每次查询等待自己的编号，缺失编号时不重建或借用旧编号。连续切换只提交仍有效的排队收藏，末次保存失败时恢复到最后确认值。换号后停止排队更新，权限拒绝沿用原清空逻辑。保留在途记录时允许其他记录刷新。原版四个竞争用例失败，初版保护又阻塞其他记录刷新，均已补测。
- Mock 曾为重复请求返回相同编号，新增 Playwright 请求测试先失败，随后按数据库每次插入新行的行为修正。保留原有分页、内存上限、权限和响应字段。无表结构、历史数据、审计或部署配置变动。

## 本地回归

仅用隔离合成数据。复核了控制器、服务、Mapper 的用户条件、前端会话切换和失败恢复，以及相关测试的请求次数、目标编号和持久化副作用。

- python3 scripts/local_backend_verify.py --scope all 通过，Java 21 单测 1865 项、PostgreSQL 16 集成 617 项，均无跳过。python3 -m scripts.run_live_e2e 使用构建 JAR 与原生 PostgreSQL 16，6 项通过。联调覆盖既有流程，收藏竞态由可控回包单测验证。
- pnpm lint、pnpm exec vitest run --maxWorkers=3（246 文件 2046 项，含历史专项 38 项）、pnpm build、pnpm test:compat:chrome86 通过。
- pnpm exec playwright test --workers=4 --reporter=list 使用隔离端口 19932，首轮中断前 744 项通过。按 --list 清单在 19934 补跑缺项涉及的 65 个文件，309 项通过。按项目、文件、位置与标题去重，重叠 4 项，完整覆盖清单 1049 项（含预热）。分两次执行，日志未见 ResizeObserver 循环或未处理错误。
- 工程文档、架构边界、测试清单、发布基线、git diff --check 与反向补丁检查通过。Python 治理测试 363 项通过，8 项因平台条件跳过。

## 现场验收与决策

- [#350](https://github.com/weepwood/MRR/issues/350) 在院内隔离终端使用合成账号，模拟代理延迟、同一病案重复查询、快速收藏与取消、退出换号和撤权，重新登录后核对最新记录及归属。实机 Chrome 86 核对历史列表、收藏控件及构建提示的 7 处 CSS 选择器，Windows 补跑 PowerShell、CMD 和 NTFS 权限测试。
- 暂无阻塞决策。保留同一账号跨终端并发更新的现有规则。未对旧记录去重或改写，若有追溯修复需求，需另行确定范围和恢复方案。
- 回退依次执行 git revert 9bbaaff0 和 git revert 42f41ad5。可分别回退，原竞争及未确认写入风险将重新出现。无需回退数据库。
