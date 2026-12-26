# 系统监控隐私与拒绝恢复

2026-12-26，P1。Codex 在 integration/local-development 基于 3c31a84b 接续[监控页审查](operations-monitor-ui-20261222.md)。沿用 [#349 隐私治理](https://github.com/weepwood/MRR/issues/349) 与 ADR-0002 原则，现场归 [#350](https://github.com/weepwood/MRR/issues/350)。本地 AI 自审，仅用合成数据，未发布。

## 修复及兼容范围

- 98388a19。SystemInfoController 仍要求 system:read。SystemInfoServiceImpl 同时收窄单项和 overview 聚合响应。info 不再返回 jvm.javaHome，runtime 只保留 startTime、uptimeMillis 和 uptimeFormatted，删除含主机标识的 name、classPath 和 inputArguments。properties 不返回 java.home、user.name、user.dir、user.home。health 的数据库组件保留 DOWN 状态，省略驱动异常原文。顶层运行状态含义不变。无数据库、权限或部署变更。
- f87b5182。同步前端类型和 Mock。监控页六个基础读取中任一报告访问拒绝时立即清空本页快照、质量明细及时间，撤下响应分析和可用性组件，暂停轮询。拒绝前启动的同轮请求不能回填。仍有本地读取权限时可手动重试，新轮次没有读取拒绝且至少一项基础读取成功才恢复显示。单独的病案样本读取还要求 record:read，拒绝仅清空样本。普通 503 继续标记上次数据。
- 复核范围包括监控接口、首页健康卡、质量样本、轮询、手动刷新、前端类型及 Mock。仓库内未发现生产页面依赖取消的字段。旧客户端和院内脚本须核对。未更改独立诊断页、首页刷新逻辑或全局会话策略。

## 验收证据

- 旧版 SystemInfoServiceImplTest 两项新增断言失败，修复后 7 项通过。验证诊断字段集合和合成连接异常，未输出实际启动参数。旧浏览器用例在健康请求 403、数据库概览仍挂起时保留 17/100。修复后立即清空，放行迟到的 39/100 后仍保持空白，再次成功读取恢复。监控专项含预热 11 项通过，最终全量再次覆盖。
- python3 scripts/local_backend_verify.py --scope all 通过。Java 21 单测 1864、PostgreSQL 16 集成 614，均无跳过。python3 -m scripts.run_live_e2e 使用本地 JAR 和原生 PG16，6 项通过。
- pnpm lint、pnpm exec vitest run --maxWorkers=3（245 文件 2034 项）、pnpm build、pnpm test:compat:chrome86 通过。MRR_E2E_PORT=19932 pnpm exec playwright test --workers=4 --reporter=list 通过 1048 项。未见 ResizeObserver 循环或未处理异常。
- 工程文档、架构边界、测试清单、发布基线和 git diff --check 通过。Python 治理测试 363 通过、8 项跳过。已验证反向补丁可应用。如需本地回退依次 git revert f87b5182 和 git revert 98388a19。回退会恢复旧字段和旧快照行为，禁止用作院内恢复方案。

## 现场验收

核对独立脚本是否使用已移除字段。院内隔离环境用合成账号经代理验证 system:read 撤销、仅撤销 record:read、慢请求、重新登录与恢复。确认驱动故障只返回组件状态。补跑 Windows、PowerShell、NTFS 的 8 项及 Chrome 86 实机，复核构建的 7 处 CSS 选择器提示。

## 人工决策

没有新增阻塞决策。若现场有依赖旧字段的脚本，需由运维明确必要指标并调整采集方式，避免恢复原始参数或路径输出。
