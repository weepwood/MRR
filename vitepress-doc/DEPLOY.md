# 文档站点部署指南

本文说明 MRR 用户手册与内部文档两套 VitePress 站点的本地运行、构建和正式部署方式。文档内容维护规范见[文档维护规范](./internal/documentation.md)。

## 站点划分

| 站点 | 源目录 | 基础路径 | 构建产物 | 发布包位置 |
| --- | --- | --- | --- | --- |
| 用户手册 | `user-guide/` | `/docs/` | `.vitepress/dist-user/` | `docs/user/` |
| 内部文档 | `vitepress-doc/`（含 `internal/`、`user-guide/`、`getting-started/`） | `/docs/internal/` | `.vitepress/dist-internal/` | `docs/internal/` |

两个站点独立构建和搜索，避免内部资料进入用户搜索索引。站点标题与页脚中的产品版本在构建时读取仓库根目录 `VERSION`，不在文档中单独维护。`architecture/`、`api/`、`development/`、`maintenance/`、`ai-generation/` 等历史目录已从内部站点构建中排除。

## 环境要求

- Node.js `^20.19.0` 或 `>=22.12.0`（VitePress 要求；仓库 `.node-version` 为 `24.15.0`）；
- npm，使用 `package-lock.json`；
- 仓库根目录必须存在 `VERSION`；
- 刷新 Git 更新记录时需要可用的 Git 历史。

## 本地开发

在 `vitepress-doc` 目录执行：

```bash
npm ci
npm run docs:dev:user
npm run docs:dev:internal
```

- 启动脚本默认绑定 `127.0.0.1`，默认端口 `5173`；
- 端口被占用或被 Windows 系统保留（`EACCES`）时自动向后查找可用端口并打印实际地址；
- 需要同时运行两个站点时显式指定端口：

```bash
npm run docs:dev:user -- --port 5210
npm run docs:dev:internal -- --port 5310
```

## 构建与预览

构建两套站点：

```bash
npm run docs:build
```

单独构建或预览：

```bash
npm run docs:build:user
npm run docs:build:internal
npm run docs:preview:user
npm run docs:preview:internal
```

- 开发与构建命令会先运行 `scripts/generate-git-changelog.mjs` 刷新 `user-guide/changelog.md`；
- 两套站点均启用 `ignoreDeadLinks: false`，发现死链时构建失败；
- 构建产物位于 `.vitepress/dist-user/` 和 `.vitepress/dist-internal/`；
- 预览默认端口 `4173`，预览的是静态产物，不包含正式部署中的登录和文档 Cookie 保护。

## 正式部署

文档随 Windows 离线包发布，由 Nginx 作为外置静态目录托管：

- `/docs/` 对应用户手册目录，要求已登录用户；
- `/docs/internal/` 对应内部文档目录，要求管理员或 `system:read`；
- `/api-docs/` 由 Nginx 代理到后端 Springdoc，权限规则与内部文档一致；
- 访问控制使用后端签发的短期 HttpOnly Cookie 与 Nginx `auth_request`，不要将内部站点部署到无认证的公开静态托管平台。

部署、鉴权与升级步骤见 [Windows Server 部署](./internal/windows-deployment.md)、[部署总览](./internal/deployment.md) 和 [发布流程](./internal/release.md)。

## 常见问题

### 构建失败

1. 检查 Node.js 版本是否满足要求；
2. 确认仓库根目录存在 `VERSION`；
3. 按构建输出的死链路径修正链接或补充页面，不要通过关闭 `ignoreDeadLinks` 规避。

### 启动时报 `listen EACCES`

端口被占用或被 Windows 排除范围保留。使用 `--port` 指定其他端口，或让启动脚本自动顺延；不要关闭系统安全策略。

### 文档资源 404

核对 `base`（用户站点 `/docs/`、内部站点 `/docs/internal/`）与 Nginx 目录映射是否一致。

### 页面未更新

重新执行 `npm run docs:build`，确认发布包中的 `docs/user/` 与 `docs/internal/` 已替换，并检查 Nginx 与浏览器缓存。

## 相关链接

- [文档系统说明](./README.md)
- [文档维护规范](./internal/documentation.md)
- [VitePress 官方文档](https://vitepress.dev/)
