---
title: 更新日志工作流
description: 在本地和 GitHub Actions 中生成包含 Git 提交、Pull Request 与 Issue 的更新日志
outline: [2, 3]
---

# 更新日志工作流

MRR 的更新日志由 `vitepress-doc/scripts/generate-git-changelog.mjs` 自动生成，输出到：

```text
vitepress-doc/user-guide/changelog.md
```

目标分支依次取 `MRR_CHANGELOG_BASE_BRANCH`、`GITHUB_BASE_REF`、`origin/HEAD`，最后使用 `main`。生成器默认刷新 `origin/<目标分支>` 并读取其全部可达提交。刷新失败时优先使用已有远程跟踪引用，引用也不存在时再读本地历史。浅克隆无法补全时会标明范围。启用 GitHub 数据后，还可读取以下内容。

- 已合并 Pull Request 的标题、作者和链接；
- PR 正文中 `Closes`、`Fixes`、`Resolves`、`Related to` 等关联的 Issue；
- 记录范围内独立关闭且不是 `not planned` 的 Issue；
- Squash Merge 提交末尾的 `(#PR编号)`；
- GitHub API 数据的本地缓存。

用户手册保留更新主题、日期及 PR 和 Issue 编号。生成器会移除仓库链接、合并来源用户名及提交哈希。发布前仍需人工检查标题中的敏感信息。

无法识别项目仓库或 GitHub API 不可用时，生成器会自动降级为纯 Git 日志，不会阻止 VitePress 启动或构建。

## Windows 推荐流程

### 1. 准备环境

需要安装：

- Git；
- 建议使用 `frontend-fantastic-admin/.node-version` 指定的 Node.js，保证前端与文档构建使用同一基准。
- npm；
- GitHub CLI，建议安装但不是强制要求。

首次使用 GitHub CLI 时执行：

```powershell
gh auth login
```

登录时选择能够访问项目私有仓库的 GitHub 账号。

### 2. 一键更新

在仓库的 `vitepress-doc` 目录执行：

```powershell
.\update-changelog.ps1
```

脚本会依次：

1. 检查当前分支是否配置上游分支；
2. 有上游分支时执行 `git pull --ff-only`；
3. 优先读取现有 `GITHUB_TOKEN` 或 `GH_TOKEN`；
4. 未设置环境变量时，尝试通过 `gh auth token` 获取临时令牌；
5. 生成 Git + PR + Issue 更新日志；
6. 显示 `user-guide/changelog.md` 的 Git 差异；
7. 清除脚本临时设置的 Token。

### 3. 常用参数

- `-SkipPull` 只跳过 PowerShell 脚本里的 `git pull --ff-only`，生成器仍可能执行 `git fetch`。
- `-GitOnly` 只关闭 GitHub API 补充，不能单独保证离线。
- 要保留现有工作分支并且只读本机已有历史，安装好依赖后，在 `vitepress-doc` 用下方命令直接运行生成器。它会更新工作区中的 `user-guide/changelog.md`，不会切换分支。

### 只用本机已有历史

```powershell
$oldFetch = $env:MRR_CHANGELOG_FETCH_REMOTE
$oldGitHub = $env:MRR_CHANGELOG_GITHUB
try {
    $env:MRR_CHANGELOG_FETCH_REMOTE = 'false'
    $env:MRR_CHANGELOG_GITHUB = 'false'
    npm run docs:changelog
} finally {
    $env:MRR_CHANGELOG_FETCH_REMOTE = $oldFetch
    $env:MRR_CHANGELOG_GITHUB = $oldGitHub
}
```

同样的变量适用于 `npm run docs:build`。可在上面的 `try` 中替换命令。需要补充 GitHub 数据时使用已授权的本机凭据，不要在脚本、文档或命令历史中写入明文令牌。

## 验证与预览

运行更新日志单元测试：

```powershell
npm run docs:changelog:test
```

启动用户文档：

```powershell
npm run docs:dev:user
```

启动内部文档：

```powershell
npm run docs:dev:internal
```

构建两套文档：

```powershell
npm run docs:build
```

开发和构建命令会在执行 VitePress 前自动刷新更新日志。

## 核对生成结果

在 `vitepress-doc` 执行 `git diff --stat -- user-guide/changelog.md`，核对生成范围、目标分支和历史完整性。普通正文修改无需捎带提交整份生成记录。发布摘要与实际制品另按[发布流程](./release.md)核对。

## 环境变量

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `GITHUB_TOKEN` / `GH_TOKEN` | 无 | GitHub API 访问令牌 |
| `MRR_CHANGELOG_GITHUB` | 自动 | `true` 强制启用，`false` 强制禁用 |
| `MRR_CHANGELOG_BASE_BRANCH` | 远程默认分支 | 获取已合并 PR 的目标分支 |
| `MRR_CHANGELOG_FETCH_REMOTE` | `true` | `false` 禁止刷新远程分支；浅克隆未补全时会明确标记为浅层历史 |
| `MRR_CHANGELOG_CACHE_TTL` | `1800` | GitHub 缓存有效期，单位为秒 |
| `MRR_CHANGELOG_GITHUB_PAGES` | `10` | GitHub API 最大分页数，最大 20 |
| `MRR_GITHUB_REPOSITORY` | 从 `origin` 推导 | 仓库名称，例如 `owner/repository` |

缓存文件位于：

```text
vitepress-doc/.cache/github-changelog.json
```

该目录已加入 `.gitignore`，不会提交到仓库。

## 降级规则

生成器按以下顺序处理 GitHub 数据：

1. 有效期内的本地缓存；
2. GitHub API 最新数据；
3. API 失败时使用过期缓存；
4. API 和缓存都不可用时，仅生成本地 Git 日志。

无论 GitHub API 是否可用，只要本地 Git 历史可以读取，更新日志生成过程都应成功结束。
