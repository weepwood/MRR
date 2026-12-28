<script setup>
import figure1 from './assets/runtime-boundary.svg?url'
</script>

# 系统架构

## 设计目标

MRR 采用单前端、单 Spring Boot 后端、单 PostgreSQL 数据库的部署模型，图片存储支持本地/NAS 和 OSS。当前架构优先考虑医院内网环境下的部署简单、数据可追溯、大表可维护和权限边界清晰，不以微服务或分布式部署为前提。

<p class="doc-figure"><a :href="figure1" target="_blank" rel="noopener noreferrer" aria-label="Windows 单机运行边界（在新标签页查看原图）"><img :src="figure1" alt="Windows 单机运行边界" loading="lazy"></a></p>

*图 1：单机运行拓扑与独立依赖 · 流程示意，点击查看原图。*

## 运行结构

```mermaid
flowchart TB
  Browser[浏览器]
  Nginx[Nginx / 静态服务]
  Vue[Vue 3 管理端]
  Docs[VitePress 用户与内部文档]
  Swagger[Springdoc]
  API[Spring Boot API]
  Security[JWT / RBAC / 文档会话]
  Service[业务服务]
  Storage[ImageStorage]
  PG[(PostgreSQL 16 / app)]
  Local[本地或 NAS 图片]
  OSS[OSS / S3 兼容存储]
  Actuator[Actuator 127.0.0.1:18046]
  Prometheus[Prometheus]
  Grafana[Grafana / Alertmanager]

  Browser --> Nginx
  Nginx --> Vue
  Nginx --> Docs
  Nginx --> Swagger
  Vue --> API
  API --> Security
  API --> Service
  Service --> PG
  Service --> Storage
  Storage --> Local
  Storage --> OSS
  API --> Actuator
  Actuator --> Prometheus
  PG --> Prometheus
  Prometheus --> Grafana
```

## 前端职责

前端位于 `frontend-fantastic-admin/`，负责：

- 登录状态、权限导航和页面路由。
- 患者、记录、统计、装箱、OSS 迁移和运维页面。
- 病案号、上架号和身份证查询交互。
- 图片选择、全屏预览、打印及按服务端导出计划执行 ZIP/PDF。
- 当前登录用户的服务端查询历史与会话内缓存；旧共享本地存储不再使用。
- 系统设置加载、服务端优先与本地回退。
- ECharts 图表和明暗主题。
- 系统监控、数据质量结果和公开状态页展示。

前端不直接连接 PostgreSQL，不读取本地文件系统，不直接访问 Actuator，也不承担服务端身份证令牌加密。

## 后端职责

后端位于 `backend-repo/`，负责：

- REST API、参数校验、统一响应和异常处理。
- JWT、RBAC 和文档访问会话。
- 患者、病案主档、统计、扫描、日志、装箱和迁移数据访问。
- `mr_archive` 主档解析和业务表 `archive_id` 关联。
- 编号原始格式保护和高位病案号约束。
- 图片存储边界、本地路径安全和 OSS 签名回退。
- Flyway 迁移、访问日志、图片审计和保留策略。
- 手动数据质量检查。
- 可用性区间与公开状态接口。
- Actuator 与 Prometheus 指标。

## 数据模型边界

```mermaid
flowchart LR
  Archive[mr_archive] --> Statistics[mr_statistics]
  Archive --> Scan[mr_scan]
  Archive --> Box[mr_archive_box_record]
  Patient[mr_patient] -. 病案号与患者关系 .-> Archive
```

`mr_archive.id` 是稳定技术主键。病案号 `bah` 不保证全局唯一，上架号 `sjh` 允许为空但非空时唯一。业务编号用于查询和外部数据交换，`archive_id` 用于系统内部可靠关联。

## 编号与路径边界

`bah/sjh` 会参与本地图片路径定位。规范化只去除首尾空格和空白值，不自动补零：

```text
123       -> 123
00000123  -> 00000123
```

图片目录、数据库和导入文件必须使用同一原始编号。高位病案号 `>= 10000000` 必须结合上架号查询。

## 图片存储边界

图片访问统一通过 `ImageStorage`：

- Controller 不直接拼接磁盘路径。
- 本地实现校验根目录、非法字符、路径穿越、存在性和可读性。
- 默认的 `ResolvedImageStorage` 为影像网关和服务端导出逐张选择来源。显式 NAS 和 HTTP 记录仅使用指定节点，详见[图片存储边界](./backend.md#图片存储边界)。
- 内部档案袋的整份 ZIP 和选页 ZIP 由后台任务生成。选页 PDF 依服务端计划在浏览器、后端文件流或后台任务中生成，详见[前端导出流程](./frontend.md)。浏览器跨域取图需要图片服务允许对应来源。

## 大表边界

`mr_scan` 计划达到数千万行：

- 兼容列表接口在 SQL 层限制最多 1000 条。
- 顺序遍历使用 `id > last_id` 的主键游标。
- 不使用不断增长的深度 `OFFSET` 做全表迁移。
- 旧版批量回填入口已停用；`archive_id` 关联核对使用只读诊断脚本并保留证据，见[数据库](./database.md)。
- 大索引、批量导入和回填必须观察 WAL、磁盘、锁和正常查询延迟。

## 路由与权限

| 路径 | 服务 | 权限 |
| --- | --- | --- |
| `/` | Vue 管理端 | 登录和业务权限 |
| `/archive` | 影像档案袋 | `record:read` |
| `/status` | 公开状态页 | 无需登录，返回脱敏状态 |
| `/help` | 帮助中心 | 登录用户 |
| `/docs/` | 用户手册 | 已登录账号 |
| `/docs/internal/` | 内部文档 | `system:read` 或管理员 |
| `/api-docs/` | Swagger UI | `system:read` 或管理员 |
| `/api/v1/**` | 后端接口 | JWT，公开接口例外 |
| `127.0.0.1:18046/actuator/**` | 管理端点 | 本机或受控监控网络 |

## 可用性状态

状态页与主后端同部署。服务完全停止时状态页也无法访问；服务恢复后根据最后心跳和超时阈值补录停机区间。它适合展示历史可用率，但不能替代独立外部探针。

## 运行边界图解

本图按职责分组，而非表示多个独立服务。Windows 部署可由 Nginx 提供统一入口与外置文档，Spring Boot JAR 可以内嵌前端。Actuator 和可选监控组件属于运维观察面，不是业务授权入口。源文件访问、权限校验、元数据读取及任务执行依赖真实运行配置；不新增 Redis、消息队列或跨主机协调服务作为默认依赖。

构建产物、文档版本、运行版本及数据库迁移版本必须分别核对；详情见[发布流程](./release.md)和[部署总览](./deployment.md)。
