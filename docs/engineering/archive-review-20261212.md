# 本地 P1 Issue 与复核记录

基线 integration/local-development @ 8ba2aa36，负责人 Codex。仅本地修复，远端集成前关联 GitHub Issue。

## 档案袋导出与选页

本地已完成（36b9cb5d）。打开 A 后输入 B 但不查询，整档 ZIP 仍须导出 A，A 的选择和 B 的历史选择均须保留。切换档案时不得覆盖新档案的历史选择。外部票据授权、导出协议和主动刷新清除选择的语义不变。

## 审计缺口

本地已完成（f1887e46）。超过十分钟的意图仅在关联编号、请求、操作者、方法、路由和目标全部一致时才视为已有结果。冲突须保持未恢复，重复巡检不重复登记。保留原有开关、限额和人工确认，不重放业务。

## 验收与回滚

2026-12-12，AI 自审规格、完整变更及测试，使用合成数据。未改授权、数据库结构、API 或部署配置。

- 旧实现低位和高位 ZIP 均采纳草稿编号，浏览器中 B 的选页从一项变成空数组。内部 ZIP 改用已验证影像的病案号与提交时的有效上架号，保留仅上架号查询限制。选页键保留成功加载时的原始查询组合，恢复不触发回写。外部下载沿用会话授权组合。
- 前端目录执行 `pnpm exec vitest run useArchiveZipDownload useArchiveImagesConcurrency useSelection --no-cache` 38/38，覆盖拒绝、失效会话、迟到响应及仅上架号查询。`pnpm lint:tsc`、提交钩子通过。隔离 Mock 端口 19438 执行 `pnpm exec playwright test e2e/archive-session-privacy.spec.ts --workers=1`，4 项及预热通过，验证编辑、提交切换、恢复和退出清理。提交钩子仅将测试响应属性分行。
- 旧审计实现对先到的冲突结果登记 0 条，预期 1 条。检测与恢复共用空值安全的匹配条件。执行 `python3 scripts/local_backend_verify.py --scope r3-gap`，Java 21 单测 23/23，隔离 PostgreSQL 16 集成 42/42。覆盖目标冲突早到与迟到、空目标一致、重复巡检、确认拒绝、真实延迟完成。已停止并清理本轮合成库。
- 按需分别执行 `git revert 36b9cb5d`、`git revert f1887e46`。已通过 `git apply -R --check` 反向补丁检查，未实际回滚。审计监控可关闭 mrr.audit.gap.enabled，既有告警保留。未执行全量回归、Chrome 86、Windows 或医院现场验证。

## 相邻问题（待认领）

浏览器预热期间 ExternalArchiveTicketTester 的 findExternalArchiveClient 出现读取未定义值的 find 错误，视口切换期间出现 ResizeObserver 通知警告。修复前后均有观察，另行复核，不扩展本轮修改。
