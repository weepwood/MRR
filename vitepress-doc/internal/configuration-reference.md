# 配置参考

本文以 `backend-repo/src/main/resources/application.properties` 为事实来源，整理正式部署常用配置。生产环境应通过 Windows 环境变量、服务包装器参数或外部配置文件覆盖默认值，不要修改打包后的 JAR。

## 配置优先级

Spring Boot 常见优先级从高到低为：

1. 命令行参数；
2. Java 系统属性；
3. 操作系统环境变量；
4. 外部 `application-*.properties`；
5. JAR 内置 `application.properties`。

同一参数不要同时在多个位置维护，避免排障时无法确定实际值。

### 数据库覆盖层（仅限已注册的运行参数）

系统设置表 `app.mr_system_settings` 是运行参数的**覆盖层**，优先级高于上表全部来源：

```text
数据库非空覆盖值 → 注册表默认值（部分取自部署配置）
```

规则：

- 登录、注册、限流、会话使用注册表默认值。日志清理参数默认取自部署配置。数据库未设值或留空时沿用相应默认值。
- 只有管理员在「系统设置 → 运行参数」中显式填写后，数据库值才覆盖配置；
- 覆盖层**只对注册表中声明的键生效**（见下节）。数据库凭据、密钥、CORS、可信代理和 Flyway 仍由服务器管理。开发者模式另受服务器启动开关约束。
- 写入时服务端会校验类型与安全值域，越界值直接拒绝；直接改库写入的越界值在读取时会被兜底回落到配置默认值。

## 后台可配置的运行参数

读取参数及元数据需要 `system:read`，写入和恢复需要 `system:manage`。下表列出随包默认值，保存后由后续请求或清理任务读取。目录规则 `imageDirectoryRoutingRules` 由专用表单维护，最长 32,768 字符，路由节点仍须在服务器配置。无需重启。

通用设置接口仅接受注册项和已知表单键。升级前核对外部脚本是否使用了自定义键，特别是维护状态和备份记录。这些字段不再通过通用接口读写，原有数据保留。批量提交包含不可管理键时整批拒绝。运行参数页面保存后核对覆盖值与生效值，恢复后核对覆盖已清除并回到默认值。读取失败或结果不一致时先刷新，避免重复写入。

| 设置键 | 默认值 | 安全值域 | 说明 |
| --- | --- | --- | --- |
| `loginMaxAttempts` | `5` | 3–20 次 | 登录失败上限。低于 3 次会明显削弱暴力破解防护，因此不允许配置 |
| `loginLockWindowMinutes` | `15` | 5–60 分钟 | 登录锁定窗口 |
| `registerMaxAttemptsPerIp` | `3` | 1–20 次 | 同一 IP 的注册请求上限（成功与失败均计入） |
| `registerWindowSeconds` | `60` | 10–600 秒 | 注册统计窗口 |
| `apiRateLimitMaxRequests` | `30` | 10–600 次 | 敏感接口限流上限（登录、检索、导出等） |
| `apiRateLimitWindowSeconds` | `60` | 10–600 秒 | 敏感接口限流窗口 |
| `sessionExpireMinutes` | `1440` | 60–1440 分钟 | 登录会话有效期。仅影响新签发的令牌，已签发令牌按原有效期有效 |
| `accessLogRetentionEnabled` | `true` | — | 访问日志自动清理开关 |
| `accessLogRetentionDays` | `1095` | 7–3650 天 | 访问日志保留天数 |
| `accessLogCleanupBatchSize` | `5000` | 100–50000 条 | 单批删除条数 |
| `accessLogCleanupMaxBatches` | `20` | 1–200 批 | 单次清理任务的最大批次数 |

约束：

- `app.log-retention.cron` **不支持运行时修改**（`@Scheduled` 在启动时解析），仍需通过部署配置调整；
- 修改限流、会话与留存类参数属于敏感操作，后台会要求二次确认，并写入运维审计：写操作以 `SETTING_UPDATE` / `SETTING_DELETE` 记录在 `app.access_log` 的审计字段中，`audit_target` 为本次变更的设置键名，描述中单独标注涉及的敏感参数数量。未在注册表中登记的其他设置键（例如界面外观的 `adminAppSettings`）不产生审计记录，以免外观同步写满审计表；
- 元数据可通过 `GET /api/v1/settings/schema` 获取，前端据此动态渲染，无需在页面代码中重复维护默认值。

## 全局界面外观与导航外链

界面外观与「其他」菜单的外部链接保存在系统设置键 `adminAppSettings`（JSON）中，使同一科室各终端保持一致。

- `PUT /api/v1/settings` 需要 `system:manage`。外观与链接共用一个 JSON 字符串，保存时按[条件写入约定](./api.md#系统设置的条件写入)提交原始字符串。不同管理员对该键的改动需要重新核对。
- `GET /api/v1/settings/ui` 仅需登录会话。前端仅为具备管理权限的用户拉取该值。
- 数据仅包含外观与导航白名单字段，**不包含** `menu.subMenuCollapse` 等本机状态，也不包含任何安全参数；
- 前端仍在本机 localStorage 保留副本：服务端不可用时界面配置不回退为默认值；
- 缺少 `system:manage` 权限的账号不参与全站同步（既不推送也不拉取），配置仅在本机生效，界面会明确标注生效范围，其本机调整也不会在下次登录时被服务端值静默覆盖。

## 必须设置的敏感配置

| 环境变量 | 用途 | 建议 |
| --- | --- | --- |
| `SPRING_DATASOURCE_PASSWORD` | PostgreSQL 密码 | 使用专用数据库账号，禁止默认空密码 |
| `JWT_SECRET_KEY` | JWT 签名 | 使用高强度随机值，轮换会使旧 Token 失效 |
| `AES_SECRET_KEY` | 身份证解密与加密查询令牌 | 使用满足实现要求的随机密钥；**留空时后端 fail-closed 拒绝解密**，不会退化为可预测密钥 |
| 外部调阅 HMAC 密钥 | HIS/EMR Ticket 签名 | 每个接入方独立管理，禁止写入前端 |
| `OSS_ACCESS_KEY_ID` | OSS AccessKey ID | 使用最小权限账号 |
| `OSS_ACCESS_KEY_SECRET` | OSS AccessKey Secret | 不写入仓库、日志或页面设置 |

实际 HMAC 配置名称以外部调阅模块和当前配置类为准；升级前应核对运行环境已有配置。

应用启动时校验 JWT 密钥和已配置的 AES 密钥。模板占位值或明显弱值会阻止启动。外部调阅 HMAC 密钥为空或仍为模板占位值时，该客户端按密钥未配置处理。Windows 首次安装会为 JWT、AES 和模板中的外部调阅客户端生成随机密钥，并将本机密钥文件的访问权限限制为 Administrators 和 SYSTEM。

## 档案袋影像下发（ADR-0009）

| 配置 | 默认值 | 说明 |
| --- | --- | --- |
| `archive.image-delivery.mode`（环境变量 `ARCHIVE_IMAGE_DELIVERY_MODE`） | `direct` | `direct`：列表返回影像源 Nginx / OSS 预签名地址，浏览器直接取图。`gateway`：列表只返回 `/api/v1/img/content/{id}`，浏览器凭 HttpOnly `MRR_IMAGE_ACCESS` Cookie 经内容网关取图，逐张校验权限并写入 `VIEW_IMAGE` 审计 |

`gateway` 要求前端与 API 同源。Windows 正式部署可在 `mrr-backend.xml` 中增加 `<env name="ARCHIVE_IMAGE_DELIVERY_MODE" value="gateway" />` 后重跑安装脚本；改回 `direct` 并重启即回退。稳定运行后应让影像源 Nginx 节点只对 MRR 服务器开放。

## 加密身份证查询

| 配置 | 默认值 | 说明 |
| --- | --- | --- |
| `aes.id-card-query.timestamp-tolerance-seconds` | `300` | `GET /api/v1/search/getBAHByEncryptID` 允许的时间戳偏差（秒）。超窗直接拒绝，用于限制密文重放 |

设 `0` 或负数会关闭该校验，仅作为临时兼容调用方时钟偏差的逃生阀；长期关闭等同于放弃重放防护。

> 后端不再内置任何默认 AES 密钥。历史实现中存在一个 32 字符的硬编码兜底密钥，密钥漏配时会静默生效；现在密钥为空即拒绝解密（fail-closed）。

## 服务端口

| 配置 | 默认值 | 说明 |
| --- | --- | --- |
| `SERVER_PORT` | `18045` | 业务 API |
| `MANAGEMENT_SERVER_PORT` | `18046` | Actuator 管理端口 |
| `MANAGEMENT_SERVER_ADDRESS` | `127.0.0.1` | 默认仅本机监听 |

不要把 `18046` 直接暴露给普通内网用户或外网。Nginx 只代理业务所需的受保护入口。

## 上传与后台调度

| 配置 | 默认值 | 说明 |
| --- | --- | --- |
| `spring.servlet.multipart.max-file-size` | `50MB` | 单文件上传上限 |
| `spring.servlet.multipart.max-request-size` | `60MB` | 单次 multipart 请求上限，预留边界余量 |
| `MRR_SCHEDULER_POOL_SIZE` | `8` | 后台定时任务线程池大小；数据质量、分区维护等任务共用 |

超过上传上限时接口返回 `413`，提示压缩或拆分后重试。调整上传上限需同时评估 Nginx `client_max_body_size`、磁盘空间和导入耗时。

## PostgreSQL

| 配置 | 默认/示例 | 说明 |
| --- | --- | --- |
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://localhost:5432/imgapi?currentSchema=app` | 数据库地址和业务 Schema |
| `SPRING_DATASOURCE_USERNAME` | `postgres` | 建议改为专用账号 |
| `SPRING_DATASOURCE_PASSWORD` | 无默认值 | 必填 |
| `SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE` | `20` | 最大连接数 |
| `SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE` | `5` | 最小空闲连接 |
| `SPRING_DATASOURCE_HIKARI_CONNECTION_TIMEOUT` | `30000` | 获取连接超时，毫秒 |
| `SPRING_DATASOURCE_HIKARI_IDLE_TIMEOUT` | `300000` | 空闲回收，毫秒 |
| `SPRING_DATASOURCE_HIKARI_MAX_LIFETIME` | `1800000` | 连接最长生命周期，毫秒 |

连接池大小应结合 PostgreSQL `max_connections`、应用实例数和慢查询情况配置。不要仅为解决超时无限增大连接池。

## Flyway

当前迁移目录：

```text
backend-repo/src/main/resources/db/migration
backend-repo/src/main/resources/db/callback
```

关键配置：

| 配置 | 当前值 | 说明 |
| --- | --- | --- |
| `spring.flyway.enabled` | `true` | 启动时执行迁移 |
| `spring.flyway.schemas` | `app` | 业务 Schema |
| `spring.flyway.out-of-order` | `${SPRING_FLYWAY_OUT_OF_ORDER:false}` | 默认严格按版本顺序；仅已评估的本地/测试 Profile 显式开启 |
| `spring.flyway.ignore-migration-patterns` | 空 | 默认不忽略缺失或未来版本迁移 |
| `spring.flyway.validate-on-migrate` | `true` | 启动前校验 |
| `spring.flyway.validate-migration-naming` | `true` | 校验文件命名 |
| `spring.flyway.postgresql.transactional-lock` | `false` | 允许 `CREATE INDEX CONCURRENTLY` 等非事务迁移，会话级锁仍保证串行执行 |

迁移统一采用：

```text
VyyyyMMddHHmmss__description.sql
```

已执行迁移禁止修改内容或重命名。数千万行更新不应放入普通 Flyway 启动事务，应使用可恢复批处理脚本。

## 图片基础配置

| 环境变量 | 说明 |
| --- | --- |
| `IMAGE_URL` | 兼容图片基础地址 |
| `IMAGE_USERNAME` / `IMAGE_PASSWORD` | 受保护图片服务凭据 |
| `IMAGE_BASE_PATH` | 后端可直接读取的本地/NAS 根目录 |
| `IMAGE_SERVER_URL_DEFAULT` | 默认 Nginx 图片节点 |
| `IMAGE_SERVER_URL_BA01` | BA01 节点 |
| `IMAGE_SERVER_URL_BA02` | BA02 节点 |
| `IMAGE_SERVER_URL_BA03` | BA03 节点 |

Nginx URL 应指向受控只读图片根路径，建议以 `/` 结尾。不要配置可访问系统任意目录的 autoindex。

## 多来源图片解析

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `ARCHIVE_IMAGE_SOURCE_PREFER_OSS` | `true` | 是否优先 OSS |
| `ARCHIVE_IMAGE_SOURCE_ACQUIRE_TIMEOUT` | `PT30S` | 单张图片获取总超时 |
| `ARCHIVE_IMAGE_SOURCE_LOCAL_MAX_CONCURRENCY` | `16` | 本地读取并发 |
| `ARCHIVE_IMAGE_SOURCE_NGINX_MAX_CONCURRENCY` | `8` | Nginx 读取并发 |
| `ARCHIVE_IMAGE_SOURCE_NGINX_CONNECT_TIMEOUT` | `PT5S` | Nginx 连接超时 |
| `ARCHIVE_IMAGE_SOURCE_NGINX_READ_TIMEOUT` | `PT60S` | Nginx 读取超时 |
| `ARCHIVE_IMAGE_SOURCE_NAS_MAX_CONCURRENCY` | `8` | NAS 读取并发 |
| `ARCHIVE_IMAGE_SOURCE_HTTP_MAX_CONCURRENCY` | `8` | HTTP 读取并发 |
| `ARCHIVE_IMAGE_SOURCE_OSS_MAX_CONCURRENCY` | `8` | OSS 读取并发 |

NAS/HTTP 节点使用 Map 风格环境变量，例如：

```text
ARCHIVE_IMAGE_SOURCE_NAS_NODES_ARCHIVE01_ROOT=\\archive01\medical-images
ARCHIVE_IMAGE_SOURCE_HTTP_NODES_BA01_BASE_URL=http://192.0.2.11/images/
```

节点名称应稳定，不要在不同环境中用同一名称指向不同业务目录。

## ZIP/PDF 导出

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `ARCHIVE_EXPORT_TEMP_DIRECTORY` | 系统临时目录下 `mrr-archive-exports` | 导出临时文件目录 |
| `ARCHIVE_EXPORT_MAX_TOTAL_BYTES` | `21474836480` | 临时文件总配额，20 GiB |
| `ARCHIVE_EXPORT_MAX_FILE_BYTES` | `134217728` | 单文件上限，128 MiB |
| `ARCHIVE_EXPORT_RETENTION` | `PT24H` | 成功文件保留时间 |
| `ARCHIVE_EXPORT_CLEANUP_INTERVAL` | `PT15M` | 清理间隔 |
| `ARCHIVE_EXPORT_MAX_CONCURRENT_DOWNLOADS` | `8` | 全局并发下载上限 |
| `ARCHIVE_EXPORT_MAX_CONCURRENT_DOWNLOADS_PER_USER` | `2` | 单用户并发下载上限 |
| `ARCHIVE_EXPORT_WORKER_CORE_SIZE` | `1` | 核心线程数 |
| `ARCHIVE_EXPORT_WORKER_MAX_SIZE` | `2` | 最大线程数 |
| `ARCHIVE_EXPORT_WORKER_QUEUE_CAPACITY` | `20` | 排队容量 |
| `ARCHIVE_EXPORT_ASYNC_ITEM_THRESHOLD` | `500` | 图片数异步阈值 |
| `ARCHIVE_EXPORT_ASYNC_ESTIMATED_BYTES_THRESHOLD` | `1073741824` | 预估 1 GiB 异步阈值 |
| `ARCHIVE_EXPORT_ASYNC_SOURCE_COUNT_THRESHOLD` | `2` | 多来源异步阈值 |
| `ARCHIVE_EXPORT_FALLBACK_BYTES_PER_IMAGE` | `5242880` | 无大小信息时每图估算 5 MiB |

Windows 新安装会将默认导出临时目录设为安装根目录下的 `data\exports`，并限制为 Administrators 和 SYSTEM 访问。已有应用配置保留原导出路径。修改已有路径前需确认旧目录内的导出任务和文件已处理完毕。

生产建议：

- 将临时目录放在独立磁盘；
- 监控剩余空间、任务队列和清理失败；
- 不要把临时目录放在 Nginx 可直接目录浏览的位置；
- 杀毒软件实时扫描可能显著拖慢大 ZIP/PDF；
- 配额应小于磁盘可用空间，并预留日志、数据库和发布空间。

## OSS

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `OSS_ENDPOINT` | 无默认值 | S3 兼容 endpoint，使用 OSS 时必填 |
| `OSS_BUCKET` | 无默认值 | Bucket，使用 OSS 时必填 |
| `OSS_ACCESS_KEY_ID` | 无默认值 | 使用 OSS 时必填 |
| `OSS_ACCESS_KEY_SECRET` | 无默认值 | 使用 OSS 时必填 |
| `OSS_REGION` | 无默认值 | Region，使用 OSS 时必填 |
| `OSS_BASE_URL` | 无默认值 | 对象公开/签名基础地址 |
| `OSS_URL_EXPIRE_SECONDS` | `3600` | 签名 URL 有效期 |
| `OSS_PATH_STYLE_ACCESS` | `false` | 启用后按 `http(s)://endpoint/bucket/object` 访问 S3 兼容存储 |

AccessKey 只授予目标 Bucket 和必要操作。文件浏览、迁移和业务读取可能需要不同权限，应优先拆分账号。

## 状态与监控

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `APP_STATUS_ENABLED` | `true` | 内置状态历史 |
| `APP_STATUS_CHECK_INTERVAL_MS` | `60000` | 检查间隔 |
| `APP_STATUS_INITIAL_DELAY_MS` | `60000` | 首次检查延迟 |
| `APP_STATUS_HEARTBEAT_TIMEOUT_MS` | `120000` | 心跳超时 |
| `APP_STATUS_REQUEST_TIMEOUT_MS` | `3000` | 请求超时 |
| `APP_STATUS_FRONTEND_HEALTH_URL` | 空 | 可选前端检查地址 |
| `APP_STATUS_RETENTION_DAYS` | `365` | 历史保留 |
| `APP_STATUS_ZONE_ID` | `Asia/Shanghai` | 状态统计时区 |

Actuator 默认暴露：

```text
health,info,prometheus
```

`/status` 与主后端同进程，不能替代独立的外部监控。

## 日志

| 环境变量 / 配置 | 默认值 | 说明 |
| --- | --- | --- |
| `LOG_FILE_NAME` | `img-api.log` | 主日志文件 |
| `MAPPER_LOG_LEVEL` | `WARN` | MyBatis Mapper 日志 |
| `app.file-log.buffer-days` | `30` | 应用文件日志保留天数（`logback-spring.xml`） |
| `app.file-log.buffer-cap` | `3GB` | 应用文件日志归档总量上限（`logback-spring.xml`） |
| `APP_LOG_RETENTION_ENABLED` | `true` | 数据库访问日志清理 |
| `APP_LOG_RETENTION_RETENTION_DAYS` | `1095` | 保留 3 年 |
| `APP_LOG_RETENTION_BATCH_SIZE` | `5000` | 单批删除数量 |
| `APP_LOG_RETENTION_MAX_BATCHES_PER_RUN` | `20` | 每次最大批数 |

应用文件日志由 `logback-spring.xml` 控制：单文件 10MB、按天归档为 `.gz`，保留天数与总量由 `app.file-log.buffer-days` / `app.file-log.buffer-cap` 决定；`app.log-retention.*` 只清理数据库 `app.access_log`。Windows 部署的 Nginx 入口日志位于 `C:\MRR\logs\nginx\`，由计划任务 `MRR-Nginx-Log-Rotation` 每日轮转（默认保留 30 天、归档总量上限 2 GB），详见 [Windows Server 部署](./windows-deployment.md)。

生产环境不要长期启用 SQL DEBUG。日志不得记录完整身份证、密码、Token、AccessKey、HMAC 密钥和未脱敏患者信息。

## 数据质量

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `APP_DATA_QUALITY_ASYNC_ENABLED` | `true` | 允许管理员手动触发的检查以异步任务运行 |
| `APP_DATA_QUALITY_RUN_BUDGET_SECONDS` | `180` | 单次检查时间预算 |
| `APP_DATA_QUALITY_SAMPLE_LIMIT` | `200` | 异常明细样本上限 |
| `APP_DATA_QUALITY_RETENTION_DAYS` | `90` | 检查结果保留天数 |

后台 Cron 保持禁用（`app.data-quality.enabled=false`、`cron=-`），由管理员在页面手动触发。

## 缓存与通用异步线程池

当前 Caffeine 默认：

```text
initialCapacity=100,maximumSize=1000,expireAfterWrite=10m
```

通用异步线程池默认：

```text
core-size=5
max-size=10
queue-capacity=100
```

影像导出使用独立线程池，不应只调整通用线程池来解决导出排队。

## 配置变更流程

1. 记录当前版本和配置快照；
2. 在测试环境修改；
3. 校验路径、端口、网络和权限；
4. 重启后检查 `/actuator/health` 和 `/actuator/info`；
5. 抽样测试登录、查询、图片、ZIP、PDF、OSS/Nginx 浏览；
6. 观察日志和磁盘；
7. 更新内部文档和部署记录。

## 禁止事项

- 不要把密钥提交到 Git；
- 不要把生产密码写入用户可见的系统设置；
- 不要让 Actuator 监听所有网卡；
- 不要用 `IMAGE_BASE_PATH` 指向系统盘根目录；
- 不要开放任意 Nginx URL 或服务器文件路径；
- 不要为解决性能问题无上限增加线程和连接池；
- 不要修改已经执行的 Flyway 文件。
