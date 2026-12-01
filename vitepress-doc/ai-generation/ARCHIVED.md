# 本目录已归档

`vitepress-doc/ai-generation/` 是早期由 AI 批量生成的后端说明与数据库说明，**不再维护，也不作为事实来源**。

现状：

- 内容基于 2026-07 前后的代码快照，涉及的表、接口、脚本多数已经变更。
- 其中的相对链接（如 `schema-postgresql.sql`、`reset-br-admin-password.sql`）指向的文件已删除，按这些文档操作会失败。
- 内部站点继承 `config.full.mts` 中的 `ai-generation/**` 排除规则；用户站点的源目录为 `user-guide`。按当前两套配置构建时，本目录不会生成站点页面，仓库中的历史文件仍可直接查看。

事实来源优先级以根目录 `README.md` 的「文档与代码一致性」为准：`main` 代码与 Flyway 迁移 → `application.properties` / `VERSION` / `release-baseline.json` → 自动化测试与运行中的 OpenAPI → `vitepress-doc/internal` → 用户手册与历史更新日志。

需要保留的内容请迁移到 `vitepress-doc/internal/` 或 `docs/engineering/` 后删除对应页面。整体删除本目录需要先确认没有被外部文档站引用。
