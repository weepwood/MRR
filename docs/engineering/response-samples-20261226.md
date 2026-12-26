# 接口响应分析的时间窗口与缺样处理

2026-12-26，P2。Codex 在 integration/local-development 从 8e36000a 接续[上次响应分析审查](auth-response-status-ui-20261222.md)。本地 AI 自审，合成数据，未发布。

## 实施与复核

- 后端 6c296a5c。ResponseMetricController 的分析入口继续要求 system:read。ResponseMetricServiceImpl 在只读事务内调用原有五条查询，按 PostgreSQL 事务时间统一窗口上限。默认隔离级别下并发提交仍可能造成不同语句读到的数据有差异。保留按 request_id 去重、上报和日志策略，不改表、不回写已有数据。慢接口 P95 同分时按模板和方法排序。
- 概览与趋势按 access_log.execute_time 非空计服务端耗时样本，排行按 frontend_response_metric.server_duration_ms 非空计数，新增 serverDurationSampleCount。趋势按浏览器实际记录数增加 frontendSampleCount。原响应字段保留。
- 前端 6fddcfc7。概览、折线、热力图和排行按各自计数判断缺样。缺样时显示破折号或折线断点，实测零值正常计入。日均仍为有样本日的均值。新字段可选，旧后端缺少计数时仍沿用旧判断，建议先升级后端。
- 旧 PostgreSQL 查询把明天的记录计入，期望 2 实得 3。新增集成测试用事务临时表复制真实列和默认值，验证时间上限、两侧单独有数据的日期、空耗时及零值。旧页面把 80 毫秒、缺样和 0 毫秒算成 26.7 毫秒，修复后为 40 毫秒。Vitest 验证图表输入和概览，Playwright 通过合成响应验证同表两行的缺样和零值。
- 回退时依次执行 git revert 6fddcfc7 和 git revert 6c296a5c。已验证补丁反向应用检查，未执行部署回退。

## 本地回归

- python3 scripts/local_backend_verify.py --scope all 通过，Java 21 单测 1862，PostgreSQL 16 集成 614，均无跳过。python3 -m scripts.run_live_e2e 使用构建 JAR 和原生 PostgreSQL 16，6 项通过。
- pnpm lint、pnpm exec vitest run --maxWorkers=3（245 文件 2034 项）、pnpm build、pnpm test:compat:chrome86 均通过。MRR_E2E_PORT=19932 pnpm exec playwright test --workers=4 --reporter=list 通过 1047 项，日志未见 ResizeObserver 循环和未处理异常。
- 工程文档、架构边界、测试清单、发布基线和 git diff --check 通过。Python 治理测试 363 通过、8 跳过。

## 现场验收

核对数据库时区和终端时钟，确认未来时间样本到达记录时间后才进入统计。用院内等量合成数据检查 365 天聚合延迟和连接占用。实机验证 Chrome 86 折线断点、提示及构建报告中 7 处 CSS 选择器，补跑 Windows、PowerShell 与 NTFS 相关 8 项。

## 人工决策

没有新增阻塞决策。终端时钟偏差治理与历史样本修正未纳入本轮。
