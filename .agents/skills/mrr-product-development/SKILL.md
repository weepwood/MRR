---
name: mrr-product-development
description: 实现或改进 MRR 医疗业务流程、工作台与界面交互时使用。单纯的文档整理、分支管理和发版按项目治理规范执行。
---
# MRR 产品研发

1. 遵守[项目规则](../../../AGENTS.md)的读取顺序，核对[统一任务池](../../../ROADMAP.md)、[交接索引](../../../docs/engineering/ai-handoff.md)和实际工作树。说明使用角色、操作目标、权限边界和可验证结果。
2. 沿页面、组件、接口、服务和数据访问追踪已有行为。涉及页面时查[设计规范](../../../frontend-fantastic-admin/DESIGN.md)和[复用索引](../../../docs/references/opensource-reuse.md)，按需使用[专项技能](../../../docs/product/AI-DEVELOPMENT.md)。
3. 按风险先复现问题，再做最小改动。覆盖正常操作、拒绝、失败恢复和相关边界。浏览器验证使用独立端口及合成数据，数据库专有行为使用 PostgreSQL 16。
4. 将实测结果、未验范围、回退方法和后续任务写入统一任务池或关联证据。区分 Mock、本地集成、正式发布与医院启用。不要外传患者信息、凭据或生产配置。
