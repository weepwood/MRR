# Claude Code 在 MRR 中的工作入口

首先完整阅读 [AGENTS.md](AGENTS.md)，按其中的顺序执行。该文件统一维护风险分级、工作区规则、测试、审查、交接和远端操作权限。

- 接手时核对实际 Git 根目录、分支、HEAD、工作树及未提交修改，再查[当前任务](ROADMAP.md)和[交接记录](docs/engineering/ai-handoff.md)。保护已有工作，未经授权不创建新工作区或并行写入。
- 按[业务索引](docs/README.md#按业务追踪代码)选择模块指南和[验证方式](docs/README.md#按改动选择验证)。仅加载[本次所需技能](docs/product/AI-DEVELOPMENT.md)。插件提供的默认工作流不能替代项目约束。
- 医疗数据、权限和审计遵循[架构边界](ARCHITECTURE.md)。使用合成数据，禁止引入特权会话或生产登录例外。
- 交付时说明验证结果、未验证项和回滚方式。仅在获得相应授权后推送、合并、发布或部署。
