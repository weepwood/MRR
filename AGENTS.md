# MRR 协作边界

Mac 日常只在 `~/Documents/MRR` 的 `integration/local-development` 串行修改。先核对根目录、分支、HEAD、工作树列表和未提交内容。发现并发写入先协调，独立工作区须明确授权。保留 9138 预览，测试另选空闲端口。保留他人工作，不直接修改 main。推送、开 PR、合并、发布、部署和生产写入分别按授权处理。只使用合成样本与可销毁的隔离测试库（集成测试会清表），不把病案、凭据和生产配置带入交付物。

需要医疗归属、保留策略或真实设备才能判断时，记录未决问题，保持原边界。遇到权限、审计、正式分类、数据恢复与现有约定冲突，先停止相关写入。关键缺陷用修改前后行为证明，说明实测范围和回退办法。浏览器模拟不能证明实机效果。

按任务查[业务与验证索引](docs/README.md)、[工作项](ROADMAP.md)或[技能](docs/product/AI-DEVELOPMENT.md)，只读相关章节。按最高影响说明风险。数据、权限、导出、部署和依赖方向变更先查[架构边界](ARCHITECTURE.md)及[高风险提案要求](docs/engineering/ai-assisted-development-governance.md)。P0/P1 保留失败复现、审查及回退证据。按任务中文提交。

[分支回收与发版后归档](docs/engineering/ai-assisted-development-governance.md#发版合并后自动归档开发历史并对齐主线)按原授权和核验条件执行。阶段结束按[交接约定](docs/engineering/ai-handoff.md)更新证据。
