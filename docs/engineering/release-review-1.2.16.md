# MRR 1.2.16 累计审查

2026-12-27 · P1 · [PR #955](https://github.com/weepwood/MRR/pull/955) · [发布说明](../../release-notes/1.2.16.md)

## 范围

主线 `112438ad` 至统一开发分支 `2a9f39fd` 共 152 个提交，涉及 509 个文件。原 PR 的 `e9a36d8c` 是本次提交的祖先，保留原有 19 个提交并快进追加。前端以 `5554c60b` 完成最后一轮代码交接。后端以 `ff8c01b3` 完成业务和测试复核。版本资料另计。

前后端共享查询条件、版本冲突处理、退出结果和调阅界面，按同一发行版本配套验证。变更超过常规单项规模，保留分模块的验收及回退记录。AI 按需求、实现和测试分别自审，未取得独立人工审批。

## 核查记录

- [导航与工作区](frontend-acceptance-phase6.md)完成页面依赖边界调整。[逐页复核](../design/page-review-20261227.md)、[窄屏交互](../design/frontend-interactions-20261227.md)、[六页复核](../design/frontend-six-page-review-20261227.md)及[统计、患者和运行状态](../design/frontend-statistics-and-status-20261227.md)记录操作路径与失败恢复。最后七页定向单测 129 项，分批去重的 Chromium 用例 43 项，包含主机繁忙后按原断言复测的结果。
- [档案历史](archive-history-review-20261226.md)、[外部调阅](external-access-review-20261226.md)及[现场检查工具](external-retirement-20261226.md)涵盖查询历史、退出确认、代理日志和离线报告。旧版 PR 的报告上传触发制品额度限制，演示站静态检查另报退出路由缺口。统一分支重新执行 Mock 检查，工具测试 5 项通过，开发与演示各匹配 265 / 265 条静态路由，无重复。
- 后端[第一轮](backend-reliability-20261227.md)、[第二轮](backend-second-review-20261227.md)和[第三轮](backend-third-review-20261227.md)覆盖导入、迁移、清单、分类、质控、日志、运维和导出。第三轮独立临时库执行 Java 21、PostgreSQL 16 完整回归，2,038 项单测和 852 项集成通过，未跳过。合并行覆盖率 87.56%，分支覆盖率 69.88%。脚本测试 395 项通过，8 项因 Windows 或 PowerShell 环境跳过。四组专项和早期回归均与默认全量分开计数。

## 发布和恢复

无 Flyway、回滚基线或工作流变更。版本与 Maven 默认版本同步。合并前检查最新提交对应的 PR 门禁，合并后以实际主线提交的推送检查、完整候选、Windows 恢复、正式产物和演示站记录为准。失败时保留证据并停止推进，不移动正式标签或覆盖已公布资产。

尚未合并可撤回版本资料。合并后出现异常应按影响暂停相关操作，保留文件和任务、配置、检查点及审计证据，通过新 PR 前向修复。应用直接降级仍受禁止。现场验收归 [#350](https://github.com/weepwood/MRR/issues/350)，正式身份切换与 OCR 试点分别保留 [#142](https://github.com/weepwood/MRR/issues/142) 和 [#342](https://github.com/weepwood/MRR/issues/342) 的决策边界。
