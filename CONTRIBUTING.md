# 贡献指南

感谢您对 MRR 项目的关注！本文档描述了参与贡献的流程和规范。

## 📋 目录

1. [行为准则](#行为准则)
2. [开发流程](#开发流程)
3. [分支规范](#分支规范)
4. [提交规范](#提交规范)
5. [代码风格](#代码风格)
6. [Pull Request 流程](#pull-request-流程)
7. [报告问题](#报告问题)

## 行为准则

- 尊重所有参与者，保持友善和专业
- 欢迎建设性的批评和反馈
- 关注问题本身，而非人身

## 开发流程

1. 先阅读 [AGENTS.md](AGENTS.md)，核对[任务池](ROADMAP.md)、验收标准、分支和工作树。P0/P1 必须关联 Issue 或提案。
2. 按[文档索引](docs/README.md)查找模块规范。声明风险、最小范围和回退路径，优先复现缺陷。
3. 按风险验证，审查实现、测试与文档。按任务独立提交，提交说明使用中文。
4. 本机 Agent 获得对应授权后再推送、创建 PR、合并或发布。

## 分支规范

- `main` 是唯一正式主分支。通过 PR 集成，本地只作快进同步和核对。
- 维护者本机沿用 `integration/local-development` 和现有工作区。只有明确授权的独立实验或并行任务才创建临时分支或工作树，保留其他人的未提交改动。
- 外部贡献者使用自己的主题分支向 `main` 提交 PR。分支名示例为 `fix/login-redirect`、`feat/archive-search`、`docs/release-guide`。

## 提交规范

使用 [Conventional Commits](https://www.conventionalcommits.org/) 规范：

```
<type>(<scope>): <description>

[optional body]
```

### 类型说明

| 类型 | 说明 |
|------|------|
| `feat` | 新功能 |
| `fix` | Bug 修复 |
| `docs` | 文档变更 |
| `style` | 代码格式（不影响功能） |
| `refactor` | 代码重构 |
| `perf` | 性能优化 |
| `test` | 测试相关 |
| `chore` | 构建/工具变更 |
| `ci` | CI 配置变更 |

### 示例

```
feat(scan): 增加扫描记录分页筛选
fix(auth): 修复 Token 刷新时 NPE 异常
docs(api): 更新统计分析接口文档
refactor(mapper): 抽取公共查询方法
```

## 代码风格

### 后端 (Java)

- 遵循阿里巴巴 Java 开发手册
- 使用 Lombok 减少样板代码
- Controller 层只做参数校验和路由
- Service 层处理业务逻辑
- Mapper 层只做数据访问

### 前端 (Vue 3 + TypeScript)

- 使用 Composition API + `<script setup>`
- 组件名使用 PascalCase
- 文件夹名使用 kebab-case
- 类型定义放在 `types/` 目录
- API 调用封装在 `api/` 目录

### 检查命令

从仓库根目录按改动范围选用。下面的子目录命令各自独立。

```bash
python3 scripts/check_engineering_docs.py
python3 scripts/check_main_branch_references.py
(cd backend-repo && ./mvnw -B -ntp test)
(cd frontend-fantastic-admin && pnpm lint:tsc)
(cd frontend-fantastic-admin && pnpm test:run)
```

## Pull Request 流程

使用仓库[唯一 PR 模板](.github/pull_request_template.md)，填入关联事项、风险、实际验证、未验范围和回滚方案。P2/P3 无 Issue 时说明理由。

审查最新差异和受影响的测试。按[治理规范](docs/engineering/ai-assisted-development-governance.md)执行独立审查或获授权的 AI 自审，明确记录审查方式。合并前核对 `governance` 和 `pr-gate` 及适用专项检查。发布另按[发布流程](vitepress-doc/internal/release.md)验收。

## 报告问题

提交 Issue 时请包含：

- 问题描述（清晰简洁）
- 复现步骤
- 预期行为和实际行为
- 环境信息（OS、JDK 版本、浏览器等）
- 仅使用合成数据或脱敏日志与截图，不附真实患者信息、密钥、令牌或生产配置

### Issue 标签

| 标签 | 说明 |
|------|------|
| `bug` | 缺陷报告 |
| `enhancement` | 功能建议 |
| `documentation` | 文档相关 |
| `good first issue` | 适合新手 |
| `help wanted` | 需要协助 |
| `question` | 疑问咨询 |

---

再次感谢您的贡献！
