# 统计快照与明细访问拒绝

2026-12-26，P1。Codex 在 integration/local-development 基于 4d1a44ac 串行开发。接续[统计审查](statistics-review-20261221.md)，关联 [#349 查询正确性及隐私](https://github.com/weepwood/MRR/issues/349) 和 [#350 现场验收](https://github.com/weepwood/MRR/issues/350)。本地 AI 自审，仅合成数据，未发布。

## 修复与复现

- 4eac5f1a。StatisticsController 的 summary 和 dashboard 原先先查总量，再独立读取类型、近期趋势或病案号分组。隔离 PG16 中在总量查询后通过独立事务提交一条 7 页记录，旧版两项测试分别读到额外类型和趋势。现由 StatisticsServiceImpl 在各自只读 REPEATABLE READ 事务内组合原查询。新测试验证并发提交确实可见，但当次组合结果仍与写入前相同。测试结束仅按随机标记清理合成行。控制器测试把模拟边界移至 Mapper，保留响应键、去重病案号数及仅查前十组的断言。
- 79c2b1c5。可选的首页统计明细卡刷新收到 401 或 403 后曾保留旧快照和时间。复用权限拒绝判断清除旧数据，503 保留上次结果，允许再次读取。未启用默认首页统计或健康轮询。
- cd80f72e。明细页摘要拒绝后旧列表仍可回填，列表拒绝后摘要仍显示，导出拒绝后仍有记录。三项旧版测试均失败。现复用失效处理清空摘要、列表、筛选和导出条件，中止读取并使迟到下载失效。主动重试同时恢复摘要、列表与尺寸观察。取消输出摘要异常原文。权限仍为 statistics:read，未改导出额度、日期范围、数据表及迁移。

## 验证

- python3 scripts/local_backend_verify.py --scope all 通过，Java 21 单测 1864，PostgreSQL 16 集成 616，均无跳过。python3 -m scripts.run_live_e2e 使用构建 JAR 和原生 PostgreSQL 16，6 项通过。
- 最终 pnpm lint、pnpm exec vitest run --maxWorkers=3（246 文件 2039 项）、pnpm build、pnpm test:compat:chrome86 均通过。MRR_E2E_PORT=19932 pnpm exec playwright test --workers=4 --reporter=list 全量 1048 项通过。全量启动后补改了明细页，在 cd80f72e 另用独立端口复测首页和统计 16 项、分页与布局等关联用例 39 项，全过，含预热，不与全量累计。日志未见 ResizeObserver 循环及未处理异常。
- 工程文档、架构边界、测试清单、发布基线及 git diff --check 通过。Python 治理测试 363 通过、8 项跳过。反向补丁检查通过。代码可分别 git revert，整体依次回退 cd80f72e、79c2b1c5、4eac5f1a，回退会恢复旧行为。

## 现场验收

用院内等量合成数据验证并发导入期间查询耗时、只读事务时长和连接占用。经实际代理验证统计权限撤回、导出中断、重新授权与重试。补跑 Windows、PowerShell、NTFS 相关 8 项，Chrome 86 实机核对 7 处 CSS 选择器提示及分页布局。

## 人工决策

没有新增阻塞决策。事务只保证单次组合接口内部一致。统计概览另行请求每日汇总、明细页另行请求列表，跨请求仍可能遇到并发提交。若业务要求严格同一时点展示，需先确定哪些区域必须联动，再评估接口契约。
