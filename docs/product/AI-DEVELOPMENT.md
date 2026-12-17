# MRR 技能选择与维护

先按 [AGENTS.md](../../AGENTS.md) 核对工作区、风险、[当前任务](../../ROADMAP.md)和[交接](../engineering/ai-handoff.md)。按实际交付物选择技能，普通文档、后端或 Git 任务直接使用对应工程规范。

| 用户目标 | 仓库技能 | 期望产出 |
|---|---|---|
| 实现或迭代医疗工作流 | [mrr-product-development](../../.agents/skills/mrr-product-development/SKILL.md) | 可操作的业务链和分级验证 |
| 从授权素材归纳设计规则 | [ui-vault-design-extract](../../.agents/skills/ui-vault-design-extract/SKILL.md) | 有来源的设计约束 |
| 查找现有页面问题 | [ui-vault-design-review](../../.agents/skills/ui-vault-design-review/SKILL.md) | 可复现的问题及优先级 |
| 改善排版、层次或密度 | [ui-vault-visual-refine](../../.agents/skills/ui-vault-visual-refine/SKILL.md) | 有对照的视觉改动 |
| 移植或交付组件 | [ui-vault-component-handoff](../../.agents/skills/ui-vault-component-handoff/SKILL.md) | 依赖、接口与移植验收 |

同一任务只加载相关技能。先查[复用索引](../references/opensource-reuse.md)及现有实现。全局技能按当前环境实际可用性选用，缺少可选技能时继续按项目规范执行。技能不授予安装、外传、并行写入、推送或发布权限。

项目路由由本仓库维护。四个 UI-Vault 技能来自 `a0def2b`，保留各目录的 `SOURCE.md` 和 MIT `LICENSE`。升级时核对上游差异、许可和适用范围，再用真实任务检查触发条件、相对路径与交付结果。不要将个人插件版本或安装命令写成团队前提。
