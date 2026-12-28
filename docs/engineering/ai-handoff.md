# AI 开发交接入口

当前状态以实际 Git SHA、工作树和 [统一任务池](../../ROADMAP.md) 为准。日常只更新任务池及关联验收证据，不在本文件累计逐轮日志。

## 接手工作

1. 按[项目规则](../../AGENTS.md)核对工作树和未提交改动。确认当前授权、风险、负责人及最近验证过的 SHA。
2. 查[任务池](../../ROADMAP.md)的下一步和停止条件，按[文档索引](../README.md)读取模块指南。涉及病案归属时先查[正式启用决策](../backend/archive-route05-decision-brief-20261211.md)。
3. 查[更新日志](../../CHANGELOG.md)区分已发布和未发布改动。交接时将实际命令、结果、未验项、回滚路径及下一步写入任务记录。接手者先核实差异再继续。

## 交接模板

将适用字段填入[任务池](../../ROADMAP.md)对应条目或其链接的专题记录。新窗口先核实工作区和目标 SHA，再按差异补验。仅在本地交接中记录个人目录，提交到仓库时用相对路径。

```text
任务与状态　目标、验收条件、非目标、风险等级、负责人、Issue/PR（如有）
当前基线　分支、HEAD、已验证的 SHA、未提交文件及归属、仍在运行的进程与端口
实际改动　关联入口、关键决定、保留的行为、已知影响
验证证据　工作目录、命令、环境与合成数据、通过/失败/跳过数量、拒绝与恢复路径
审查结论　规格、实现和测试分别检查了什么，注明自审或独立审查
待办与回退　未验项、阻塞原因、下一条可执行动作、停止条件、回退入口
授权边界　已获准的操作，分别说明本地提交、推送、合并、发布和现场启用状态
```

若任务已经跨过发版归档，按[归档流程](ai-assisted-development-governance.md#发版合并后自动归档开发历史并对齐主线)核对标签和备份。旧提交不在当前分支时，先用 `git tag --contains <旧SHA>` 查本地归档；缺少对象时在临时裸仓库验证对应 bundle，不直接覆盖开发分支。

## 历史证据

- [前端架构阶段 6](frontend-acceptance-phase6.md) · [逐页设计复核与回归](../design/page-review-20261227.md) · [窄屏、键盘与操作结果](../design/frontend-interactions-20261227.md) · [六页交互复核](../design/frontend-six-page-review-20261227.md) · [统计与状态七页复核](../design/frontend-statistics-and-status-20261227.md)

- [统一开发入口与双仓库归档](local-ui-consolidation-20261209.md)
- [1.2.4 发布前完整任务快照](roadmap-history-20261214.md) · [前后端专项回归](full-stack-review-regression-20261213.md)
- [打印工作台第三批集中UI优化](print-workspace-ui-20261129.md)
- [打印工作台阶段切换：冻结算法研发、优先UI交互](print-development-roadmap-20261129.md)
- [扫描文档增强第六批：影像效果对照](print-comparison-20261129.md)
- [扫描文档增强第五批：受限CLAHE、混合样本与单页建议](print-advice-research-20261129.md)
- [扫描文档增强第四批：背景归一化与CLAHE对照](print-background-research-20261129.md)
- [扫描文档增强第三批与合成基准](print-enhancement-algorithms-20261129.md)
- [档案袋 Mock、影像阅读及打印本地冻结验收](mock-data-governance-20261129.md)
- [截至 0c520e7d 的完整交接历史](ai-handoff-history-20261126.md)（原始内容不变）
- [V1.2 历史设计与优先级](v1.2-agents-history.md)
- [V1.2 候选验收](v1.2-candidate-closure.md) / [发布准备](v1.2-release-preparation.md)
- [后端十三批冻结边界](../backend/governance-stage-freeze-batch13.md) / [资源证据](../backend/api-resource-review-batch13.tsv)
- [前十一批累计风险审查](../backend/governance-cumulative-review-batch12.md)
- [独占维护恢复](../backend/migration-maintenance-batch13.md)
- [产品历史任务](../product/ROADMAP-history-20261126.md) / [后端历史任务](../backend/ROADMAP-history-20261126.md)

不得将历史已验 SHA 当作当前版本通过；本地、远端集成、发布和生产部署是独立状态。
