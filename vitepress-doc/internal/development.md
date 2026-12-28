# 开发流程

## 环境要求

- JDK 21
- 仓库 Maven Wrapper
- Node.js 满足 `^24.15.0 || >=26.0.0`
- pnpm 10.33.0
- PostgreSQL 16
- Git

## 工作区与分支

维护者本机使用现有的 `integration/local-development`。按仓库根目录 `AGENTS.md` 核对工作区，保留未提交内容。外部贡献者按 `CONTRIBUTING.md` 从主题分支提交 PR。正式主分支 `main` 只作快进同步和检查。

```bash
git rev-parse --show-toplevel
git branch --show-current
git rev-parse HEAD
git worktree list --porcelain
git status --short
```

## 本地数据库与后端

```powershell
if (-not (Test-Path backend-repo/src/main/resources/application-local.properties)) {
    Copy-Item backend-repo/src/main/resources/application-local.template.properties `
      backend-repo/src/main/resources/application-local.properties
}
```

在本机开发配置中填写隔离 PostgreSQL 16 连接和合成影像路径，通过本机安全配置提供独立的 JWT、AES 密钥。不要提交密钥或使用生产连接。配置完成后从仓库根目录运行：

```powershell
Set-Location backend-repo
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"
```

新数据库由 Flyway 按 `db/migration` 的完整迁移链初始化，首个迁移为 `V20260715113552__baseline_schema.sql`。

## 前端开发

只改页面、样式或交互且不需要真实 API 时，在仓库根目录运行轻量入口：

```powershell
.\scripts\dev.ps1 frontend
```

首次使用前，在前端目录安装依赖：

```powershell
cd frontend-fantastic-admin
pnpm install --frozen-lockfile
```

轻量入口使用 Mock API，不启动后端、PostgreSQL 或 Docker。需要真实登录和接口联调时，再使用 `pnpm dev` 并启动后端。

```bash
cd frontend-fantastic-admin
pnpm install --frozen-lockfile
pnpm dev
```

仅浏览界面或执行无后端测试时：

```bash
pnpm dev:mock
```

Mock 模式不能替代认证、数据库、图片服务和 OSS 的真实联调。

## 文档开发

从仓库根目录进入 `vitepress-doc` 执行 `npm ci`，然后在该目录下用两个终端分别启动所需站点。启动开发服务和构建都会刷新 Git 更新记录，离线配置见[更新日志工作流](./changelog-workflow.md)。

```bash
# 终端一
npm run docs:dev:user -- --port 5210

# 终端二
npm run docs:dev:internal -- --port 5310
```

启动脚本默认绑定 `127.0.0.1`，遇到 Windows `EACCES` 或端口占用时自动向后查找可用端口。可检查排除范围：

```powershell
netsh interface ipv4 show excludedportrange protocol=tcp
```

## 前端检查

本地日常开发默认运行类型检查、修改文件的 lint 和必要的手工冒烟；完整单测、覆盖率、构建兼容检查及 E2E 由 PR GitHub Actions 按改动范围执行。无需每次启动或提交前跑完整套测试。调试具体问题时，可本地运行相关测试。

以下命令按需手动执行；不是本地每次改动都要全部运行：

```bash
pnpm lint:tsc
pnpm lint:eslint
pnpm lint:stylelint
pnpm test:run
pnpm build
pnpm build:mock
pnpm test:e2e
```

PR 合并前由 CI 验证：

1. TypeScript 检查通过。
2. 修改文件的 ESLint 与 Stylelint 通过。
3. 相关 Vitest 通过。
4. 正式构建通过。
5. 交互变更执行 Playwright 或人工回归。

## 后端检查

本地日常开发可先运行编译检查；单测和 PostgreSQL 集成测试由 PR GitHub Actions 执行。仅在调试或定位 CI 失败时，按需在本地运行对应测试。

以下 Maven 测试命令用于本地定位问题；普通 PR 的测试由 GitHub Actions 执行：

```bash
cd backend-repo
./mvnw -B -ntp test
./mvnw -B -ntp package -Dlocal.config.exclude=true
```

数据库和权限变更应增加：

- 空数据库完整迁移链测试。
- 新增增量迁移测试。
- 边界病案号 `9999999` 与 `10000000`。
- 仅病案号、仅上架号和成对查询。
- 权限允许与拒绝。
- 身份证令牌往返、随机 IV 和篡改失败。

## 文档检查

```bash
python3 -m scripts.check_repository
python3 scripts/check_main_branch_references.py
cd vitepress-doc
npm test
npm run docs:build
```

确认：

- 用户手册不泄露内部实现和敏感配置。
- 内部文档与当前代码、路由和迁移链一致。
- 不描述未实现功能。
- 链接有效。
- 代码块语言使用 Shiki 支持的 `text`、`properties`、`dotenv` 等。

## 提交规范

```text
feat(archive): 增加住院病案切换入口
fix(frontend): 修复弹窗布局偏移
docs(internal): 更新部署指南
```

提交说明使用中文。按仓库 PR 模板填写风险、关联事项、验证和回滚方案。合并采用 Squash and merge，保留长期开发分支。

## PR 说明

至少包含背景、根因、主要变更、影响范围、数据库或配置变化、验证结果、未执行检查和部署注意事项。不要声称未实际运行的检查已通过。

## 开发约束

- 不引入 TailwindCSS，延续 UnoCSS、CSS 和设计令牌。
- 已执行的数据库迁移不直接修改；数据库变化新增增量迁移。
- 不把密钥、医院内网地址或患者信息提交仓库。
- 新设置项必须有实际消费方。
- 新图表复用统一 ECharts 体系。
- 新弹窗验证滚动锁定、焦点和布局稳定性。
- 路由页面离开后清理全局监听、定时器和类名。

## 按风险选择验收

| 变更范围 | 验证方式 |
| --- | --- |
| 文档与静态图 | 文档测试、双站构建、死链及资源验证 |
| 普通页面交互 | 受影响单元测试、类型检查及定向浏览器 |
| 权限、存储和数据库 | 失败复现、真实 PostgreSQL、必要 HTTP 或现场验收 |
| 正式候选 | 固定 SHA 的完整门禁、制品身份及部署恢复 |

保留每项检查的实际结果，区分跳过和通过。已有证据只在依赖及行为未受影响时复用；不得为了让 CI 变绿而移除必要的安全、数据及业务断言。开发任务仅在仓库根 ROADMAP 维护，不复制新的活跃任务池。
