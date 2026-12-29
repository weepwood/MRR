# MRR 医疗病案文件管理系统

[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2.0-brightgreen)](https://spring.io/projects/spring-boot)
[![Vue](https://img.shields.io/badge/Vue-3.5-4FC08D)](https://vuejs.org/)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-336791)](https://www.postgresql.org/)
[![VitePress](https://img.shields.io/badge/VitePress-1.6-646CFF)](https://vitepress.dev/)

MRR 面向医疗机构的病案扫描、归档、检索、调阅、导出、统计、数据治理和运维场景。系统以患者、病案主档、扫描图片、实体档案位置和多来源文件为核心，提供管理端、影像档案袋、外部系统调阅、权限审计、OSS 迁移、运行诊断与 Windows 原生部署能力。

> 根目录 [`VERSION`](VERSION) 是唯一产品版本源，当前值为 **1.2.19**。升级与恢复见 [1.2.19 说明](release-notes/1.2.19.md)，实际发布状态以 GitHub Release 及对应制品身份为准。数据库兼容范围和回滚条件以 [`release-baseline.json`](release-baseline.json) 为准。

AI 接手请先读 [AGENTS.md](AGENTS.md)，再从[业务与代码索引](docs/README.md#按业务追踪代码)查找前后端实现和测试，从[交接入口](docs/engineering/ai-handoff.md)核对当前任务与历史证据。

## 项目定位

MRR 主要解决：

- 将患者、病案、扫描记录、图片和实体档案位置建立稳定关联；
- 在数千万级扫描图片元数据规模下完成检索、调阅和导出；
- 同时兼容本地/NAS、Nginx 静态资源、HTTP 节点和 OSS；
- 对病案查看、修改、下载、PDF 导出和系统管理执行权限控制与审计；
- 通过 HMAC 一次性 Ticket 向 HIS、EMR 等外部系统提供受控调阅入口；
- 在 Windows Server 内网环境中完成部署、升级、回滚、维护和排障。

MRR 不是 DICOM 诊断工作站，不提供窗宽窗位、医学测量、多帧诊断播放或自动医学结论。

## 文档导航与阅读路径

![病案业务操作路径](vitepress-doc/user-guide/assets/business-workflow.svg)

- **病案人员**：[用户手册](vitepress-doc/user-guide/index.md)、[影像查询与导出](vitepress-doc/user-guide/images.md)、[数据交换](vitepress-doc/user-guide/data-exchange.md)。
- **管理员**：[账号](vitepress-doc/user-guide/accounts.md)、[系统设置](vitepress-doc/user-guide/admin.md)、[数据治理](vitepress-doc/user-guide/data-relation-workbench.md)。
- **开发与运维**：[内部文档](vitepress-doc/internal/index.md)、[架构边界](ARCHITECTURE.md)、[生产运行手册](vitepress-doc/internal/runbook.md)、[发布门禁](vitepress-doc/internal/release.md)。

当前开发分支中的候选改进与已发布版本不是同一个概念。以运行实例、正式 Release 与包内清单判定部署版本；研发剩余任务及风险证据仅在 [ROADMAP.md](ROADMAP.md) 维护。以下图解使用虚构编号与逻辑流程，不包含患者资料。

## 当前能力

| 领域 | `main` 当前能力 |
| --- | --- |
| 患者与病案 | 查询、编辑、导入导出、年度/科室统计、身份证缺失与疑似同人分析 |
| 扫描记录 | 大表分页、记录查询、病案类型、扫描统计与明细 |
| 影像档案袋 | 按病案号、上架号或身份证查询，分类浏览、全屏预览、选择、打印、ZIP/PDF 导出 |
| 异步导出 | 后台生成 ZIP/PDF、进度、取消、重新下载、临时文件过期和 Range 续传 |
| 多来源图片 | 逐张解析 OSS、Nginx、本地目录或指定的 NAS、HTTP 节点 |
| OSS 迁移 | Nginx 原图迁移、等待补齐、失败重置确认、任务分页监控与恢复 |
| 文件浏览 | 只读 OSS/Nginx 浏览；OSS 支持失败导航重试与过期预览隔离 |
| 目录路由与设置 | 精确目录/年月节点规则、命中预览、恢复内置规则；敏感运行参数确认与核对 |
| 界面验收 | 登录后组件展示、主题/状态示例及 OSS 只读测试摘要 |
| 外部调阅 | HMAC-SHA256 Ticket、有效期、nonce、来源 IP 校验和外部访问审计 |
| 账号与权限 | JWT、RBAC、管理员建号、自助注册审核、首次改密、重置密码和账号状态 |
| 审计与监控 | 操作日志、图片访问审计、接口响应分析、Actuator、服务状态和数据库诊断 |
| 运行错误中心 | 聚合后端 WARN/ERROR、错误编号、Request ID、基础脱敏堆栈和处理状态 |
| 部署运维 | 内嵌前端 JAR、Nginx 统一入口、外置前端回退、Windows 离线包、一键管理和单体 JAR |
| 文档 | 帮助中心文档链接可配置；Windows 包可提供外置 VitePress；Springdoc 提供实时 API 文档 |

## 技术基线

| 层次 | 技术 |
| --- | --- |
| 后端 | Java 21、Spring Boot 4.2.0、MyBatis 4、Flyway、Springdoc、Micrometer |
| 前端 | Vue 3.5、TypeScript 6、Vite 8、Element Plus 2.14、Pinia 3、ECharts 6 |
| 数据库 | PostgreSQL 16，业务 Schema 为 `app` |
| 认证安全 | JWT、bcrypt、AES-GCM、RBAC、HMAC 外部调阅票据 |
| 对象存储 | S3 兼容 OSS，后端 SDK 读取和签名 |
| 文档 | VitePress 1.6、Mermaid |
| 正式部署 | Windows Server、Spring Boot JAR、Nginx、WinSW、PostgreSQL |

## 业务规则摘要

### 病案号与上架号

- `bah`、`sjh` 保留数据库原始格式，不自动补零；
- 病案号小于 `10000000` 时可以单独查询；
- 病案号大于或等于 `10000000` 时必须同时提供上架号；
- 非空且唯一的上架号可以单独查询；
- 身份证号只在档案袋查询表单中输入。新调用通过 POST 请求体提交，禁止拼入链接。查询成功后用绑定当前登录会话的短期令牌恢复关联住院，详见[查询接口](vitepress-doc/internal/api.md#身份证查询)。

### 图片降级顺序

同一病案可混合多种来源。影像网关、服务端 ZIP 和服务端 PDF 逐张选择可用来源。允许自动选择的记录可依次尝试符合条件的 OSS、Nginx 和本地文件。显式绑定 NAS 或 HTTP 时只使用指定节点。详见[来源选择与导出](vitepress-doc/internal/backend.md#图片存储边界)。

### 记录类权限

| 权限 | 能力 |
| --- | --- |
| `record:read` | 查看病案和图片 |
| `record:edit` | 编辑记录，并继承读取 |
| `record:download` | 生成和下载 ZIP，并继承读取 |
| `record:pdf:export` | 生成和下载 PDF，并继承读取 |
| `record:manage` | 包含读取、编辑、下载和 PDF 导出 |

具体接口权限以当前 Controller、授权拦截器、自动化测试和运行中的 OpenAPI 为准。

## 访问入口

| 入口 | 路由或设置 | 访问要求 |
| --- | --- | --- |
| 管理端 | `/` | 登录及相应业务权限 |
| 影像档案袋 | `/archive` 或 `/archive/embed` | `record:read`。按身份证查关联住院还需 `search:read` 和有效登录会话 |
| 外部影像调阅 | `/archive/external?ticket=...` | 有效的一次性 Ticket |
| Nginx 文件浏览 | `/nginx-browser` | `record:read` |
| OSS 文件浏览 | `/oss-browser` | `record:manage` |
| 运维诊断中心 | `/operations-center` | `system:read` |
| 运行错误中心 | `/runtime-errors` | `system:error:read` |
| 服务状态 | `/status` | 公开脱敏信息 |
| 系统监控 | `/monitoring` | `system:read` |
| 用户使用手册 | 系统设置 `documentationUserGuideUrl` | 已登录账号 |
| 开发文档 | 系统设置 `documentationDeveloperUrl` | 由文档服务决定 |
| 运维指南 | 系统设置 `documentationOperationsUrl` | 由文档服务决定 |
| 实时 API | `/swagger-ui/index.html#/` | 管理员或 `system:read` |

## 发布制品与端口

| 制品 | 默认业务端口 | 内容 | 适用场景 |
| --- | ---: | --- | --- |
| `MRR-vX.Y.Z.zip` | `18045` | JAR、Nginx、WinSW、外置文档、运维脚本和外置前端回退 | Windows Server 正式受管理部署 |
| `MRR-vX.Y.Z-standalone.jar` | `8002` | 后端 + 内嵌 Vue 前端 | 直接运行、已有反向代理或轻量部署 |
| 源码直接运行 | `18045` | Spring Boot 开发实例 | 本地开发 |

Actuator 默认监听 `127.0.0.1:18046`。所有业务端口都可以通过 `SERVER_PORT` 覆盖。

## 本地开发

### 环境要求

根目录运行 `python scripts/engineering_preflight.py --scope all --integration` 只读检查。Maven OCR 测试需将 `MRR_TEST_PYTHON` 指向实际 Python；Linux 使用 `./mvnw`。

- JDK 21+
- 仓库自带 Maven Wrapper 3.10.2（以 Wrapper 配置为准），无需全局 Maven
- PostgreSQL 16+
- Node.js `^24.15.0 || >=26.0.0`
- pnpm 10.33.0
- Python 3.10+

### 首次获取代码

已有本机统一工作区时，直接按 [AGENTS.md](AGENTS.md) 核对分支和工作树，跳过以下步骤。

```bash
git clone https://github.com/weepwood/MRR.git
cd MRR
git switch main
```

### 本机前端 + 后端 Docker 联调

如果只修改前端，可在 Docker 中运行后端与 PostgreSQL，在本机运行 Vite：

```powershell
.\scripts\backend-docker.ps1 setup
.\scripts\backend-docker.ps1 up
.\scripts\backend-docker.ps1 status
.\scripts\backend-docker.ps1 logs
.\scripts\backend-docker.ps1 down
```

`setup` 在忽略且限制当前用户访问的 `.mrr-dev` 目录生成随机本地密钥；`up` 只构建后端镜像，并自动启动独立 PostgreSQL。后端默认绑定 `127.0.0.1:18045`，PostgreSQL 绑定 `127.0.0.1:15432`，不会构建或启动前端容器。本机前端使用 `pnpm dev`，Vite 默认在 `http://localhost:9200` 并将 `/proxy/` 请求转发给后端。`down` 保留数据库卷和本地密钥。详细说明见[本地开发文档](docs/engineering/local-development.md)。

数据库只执行应用迁移，不会创建开发免登录账号或填充演示病案；账号仍需走现有注册审批或系统建号流程。

### 仅前端开发

只改页面、样式或交互时，在仓库根目录运行：

```powershell
.\scripts\dev.ps1 frontend
```

该入口直接启动 Vite Mock 模式，不需要 Python、Java、Docker 或 PostgreSQL。首次使用前，在 `frontend-fantastic-admin` 目录执行一次 `pnpm install --frozen-lockfile`。 本地可直接安装 pnpm；进入项目后以 `packageManager` 声明的版本为准，Corepack 可选。需要真实后端接口时，再使用下面的 Docker 联调或完整本地开发入口。

### 数据库

Windows 本地开发可以使用统一入口，自动创建独立 PostgreSQL16、随机本地密钥并启动原生 Java/Vite：

```powershell
.\scripts\dev.ps1 doctor
.\scripts\dev.ps1 up
.\scripts\dev.ps1 status
.\scripts\dev.ps1 down
```

如 `python` 不可执行，添加 `-PythonExe 'C:\Python312\python.exe'` 指定实际路径。Web 端口被占用时使用 `-WebPort 0`。资源归属、日志隐私、数据卷保留和容器验证见[可重复的本地开发与启动](docs/engineering/local-development.md)。

正式迁移位于：

```text
backend-repo/src/main/resources/db/migration
```

迁移命名：

```text
VyyyyMMddHHmmss__description.sql
```

本地可以只启动仓库提供的 PostgreSQL 容器；正式部署不依赖 Docker：

```bash
docker compose up -d postgres
```

### 后端

```powershell
if (-not (Test-Path backend-repo/src/main/resources/application-local.properties)) {
    Copy-Item backend-repo/src/main/resources/application-local.template.properties `
      backend-repo/src/main/resources/application-local.properties
}
```

在本机配置隔离开发库、合成影像来源及独立的 `SPRING_DATASOURCE_PASSWORD`、`JWT_SECRET_KEY` 和 `AES_SECRET_KEY`，不要将真实凭据写入仓库。配置完成后启动：

```powershell
Set-Location backend-repo
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"
```

默认业务端口 `18045`，管理端口 `18046`：

```text
http://127.0.0.1:18046/actuator/health
```

### 前端

```bash
cd frontend-fantastic-admin
pnpm install --frozen-lockfile
pnpm dev
```

开发入口默认是 `http://localhost:9200`，Vite 通过 `/proxy/api/**` 转发到后端。正式构建不使用 `/proxy`。

### 文档

从仓库根目录安装文档依赖。需要同时预览两个站点时，在两个终端分别进入 `vitepress-doc`，一个执行 `npm run docs:dev:user`，另一个执行 `npm run docs:dev:internal`。启动和构建都会刷新已跟踪的 Git 更新记录，详见[生成规则](vitepress-doc/README.md#更新日志)。

```bash
cd vitepress-doc
npm ci
npm test
npm run docs:build
```

用户手册和内部文档分别构建，避免内部工程资料进入普通用户搜索索引。构建产物不写入单体 JAR，可以由 Windows 离线包中的 Nginx、独立 Nginx 或其他文档平台托管。

## 生产部署

### Windows 离线包

推荐拓扑：

```text
浏览器
  → Nginx :80
      ├── /、/assets/** → Spring Boot 内嵌前端 :18045
      ├── /api/**       → Spring Boot API :18045
      ├── /docs/**      → 外置用户手册
      ├── /docs/internal/** → 外置内部文档
      └── /api-docs/**  → Springdoc

Spring Boot → PostgreSQL / 图片源 / OSS
Actuator    → 127.0.0.1:18046
```

发布包保留外置前端目录，但默认由 Nginx 代理到 JAR 内嵌前端。用户手册与内部文档作为外置静态目录提供，不写入后端 JAR。

### 单体 JAR

```powershell
$env:SPRING_DATASOURCE_URL='jdbc:postgresql://127.0.0.1:5432/imgapi?currentSchema=app'
$env:SPRING_DATASOURCE_USERNAME='mrr_app'
$env:SPRING_DATASOURCE_PASSWORD='数据库密码'
$env:JWT_SECRET_KEY='JWT随机密钥'
$env:AES_SECRET_KEY='AES随机密钥'

java -jar .\MRR-vX.Y.Z-standalone.jar
```

默认访问：

```text
http://localhost:8002
```

单体 JAR 包含后端、Vue 管理端和 Springdoc 实时 API，不包含 VitePress 用户手册、开发文档、运维指南、数据库、Nginx、WinSW 或医院环境配置。三项文档入口可以在“系统设置 → 帮助与文档”中改为独立文档服务器地址，也可以清空停用。

## 项目结构

```text
MRR/
├── VERSION                       # 唯一产品版本
├── release-baseline.json         # 数据库、配置与回滚兼容基线
├── backend-repo/                 # Spring Boot 后端与 Flyway 迁移
├── frontend-fantastic-admin/     # Vue 管理端与影像调阅端
├── vitepress-doc/                # 用户手册与内部文档
├── deploy/windows/               # Windows 部署和服务管理脚本
├── deploy/standalone/            # 单体 JAR 说明
├── scripts/                      # 发布、校验、迁移和文档辅助脚本
├── mrr-db/                       # 数据库辅助脚本与参考资料
├── monitoring/                   # 可选扩展监控配置
├── CHANGELOG.md
└── README.md
```

## 本地快速检查与 CI 验证

日常检查按改动范围执行。PR 按累计变更选择测试，完整发布候选另有覆盖率、制品和恢复检查。先在仓库根目录核对代码边界、文档与版本。

```bash
python3 -m scripts.check_repository
python3 scripts/check_main_branch_references.py
python3 scripts/release_baseline.py validate
python3 -m unittest discover -s scripts/tests -p 'test_*.py'
```

**后端集成测试会清表。** macOS 和 Linux 可使用[原生 PostgreSQL 16 隔离验证](docs/engineering/local-postgresql-verification.md)。第一条只检查工具，第二条创建独立的临时实例并执行后端验证。其他环境见[后端工程指南](backend-repo/ENGINEERING_GUIDE.md)，不得指向业务库或共享开发库。

```bash
python3 scripts/local_backend_verify.py --check --scope all
python3 scripts/local_backend_verify.py --scope all
```

前端与文档依赖安装后，可从仓库根目录依次运行以下检查。浏览器示例仅使用 Chromium，双站构建会刷新 Git 更新记录，离线选项见[文档构建说明](vitepress-doc/README.md#更新日志)。

```bash
cd frontend-fantastic-admin
pnpm lint:tsc
pnpm test:run
pnpm build
pnpm exec playwright test --project=chromium

cd ../vitepress-doc
npm test
npm run docs:build
```

涉及 PostgreSQL、Nginx、OSS、文件系统、大数据导入或 Windows 服务管理的修改，还应在隔离环境完成真实集成验证。单元测试通过不能替代部署验证。

## 文档入口

- [文档索引与历史资料边界](docs/README.md) · [贡献流程](CONTRIBUTING.md) · [Agent 入口](AGENTS.md) · [更新日志](CHANGELOG.md)

- [项目设计导航：产品、架构、界面与验收](docs/design/README.md)
- [用户手册](vitepress-doc/user-guide/index.md)
- [日志、审计与运行错误](vitepress-doc/user-guide/logs.md)
- [系统架构](vitepress-doc/internal/architecture.md)
- [配置参考](vitepress-doc/internal/configuration-reference.md)
- [部署总览](vitepress-doc/internal/deployment.md)
- [Windows Server 部署](vitepress-doc/internal/windows-deployment.md)
- [单体 JAR 部署](vitepress-doc/internal/standalone-jar.md)
- [运行错误中心](vitepress-doc/internal/runtime-errors.md)
- [外部系统影像接入](vitepress-doc/internal/external-archive-integration.md)
- [发布流程与版本基线](vitepress-doc/internal/release.md)
- [主分支审查历史快照（2026-07-23）](vitepress-doc/internal/code-review.md)
- [更新日志](CHANGELOG.md)

## 文档与代码一致性

文档只描述已进入 `main` 的能力。尚未合并的 Issue、PR 或实验分支不视为当前功能。发生冲突时，事实来源优先级为：

1. 当前 `main` 代码与 Flyway 迁移；
2. `application.properties`、`VERSION`、`release-baseline.json`；
3. 自动化测试和运行中的 OpenAPI；
4. 内部文档；
5. 用户手册和历史更新日志。

## 贡献与许可

提交变更前请阅读 [CONTRIBUTING.md](CONTRIBUTING.md)。根目录缺少项目级 `LICENSE` 文件，许可入口待[维护者核对 #555](https://github.com/weepwood/MRR/issues/555)。子目录的许可文件随对应组件保留。
