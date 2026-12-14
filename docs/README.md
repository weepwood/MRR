# MRR 文档索引

从[统一任务池](../ROADMAP.md)查看待办和阻塞，从[交接索引](engineering/ai-handoff.md)查验收证据。两者冲突时，先核对任务范围、提交和实际运行结果。

## 按问题查找

| 要确认的事情 | 维护位置 |
|---|---|
| 谁能操作，数据和组件边界在哪里 | [架构](../ARCHITECTURE.md)、[架构决策](adr/)、[后端工程规范](../backend-repo/ENGINEERING_GUIDE.md) |
| 页面应如何表现，已有组件能否复用 | [设计导航](design/README.md)、[前端规范](../frontend-fantastic-admin/ENGINEERING.md)、[设计语言](../frontend-fantastic-admin/DESIGN.md) |
| Agent 如何接手、选择技能、交付 | [项目规则](../AGENTS.md)、[研发治理](engineering/ai-assisted-development-governance.md)、[技能选择](product/AI-DEVELOPMENT.md) |
| 操作步骤或部署配置变更 | [用户手册](../vitepress-doc/user-guide/index.md)、[内部手册](../vitepress-doc/internal/index.md)、[文档构建](../vitepress-doc/README.md) |
| 版本包含什么，能否升级或恢复 | [版本源](../VERSION)、[更新日志](../CHANGELOG.md)、[发布说明](../release-notes/)、[兼容及恢复边界](../release-baseline.json)、[发布流程](../vitepress-doc/internal/release.md) |

## 哪些资料只用于追溯

- [旧产品需求](../PRD.md)、[自动生成资料](../vitepress-doc/ai-generation/ARCHIVED.md)和 [Superpowers 阶段方案](superpowers/)记录当时的设想。实现状态须比对目标版本源码、迁移和测试。
- [产品旧任务池](product/ROADMAP.md)、[后端旧任务池](backend/ROADMAP.md)和 [1.2.4 发布前快照](engineering/roadmap-history-20261214.md)保留原始决策与未验项。旧分支、路径、端口、命令和临时授权不沿用。
- [旧技能锁文件](engineering/archive/skills-lock-cacfc205.json)来自 `cacfc205`，含 Vercel、React 等九项历史记录。仓库技能以 [.agents/skills](../.agents/skills/) 中的实际文件为准。
- 带日期的验收报告只证明其所列环境和提交。保留历史原文，发现影响当前工作的差异时，在对应维护位置更正并链接证据。

## 更新时检查

在根目录运行 `python3 scripts/check_engineering_docs.py` 和 `python3 scripts/check_main_branch_references.py`。前者检查入门版本、分支示例及 Agent 入口的本地文件链接，不验证外部网址和页内锚点。用户或内部手册有改动时，再构建对应文档站点。
