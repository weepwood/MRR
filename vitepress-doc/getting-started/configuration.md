# 配置说明

本文说明本地与生产环境的最小配置项。完整参数表、默认值和安全值域见[配置参考](../internal/configuration-reference.md)。本文以 `application.properties`、本地模板和前端环境文件为准，历史文档中的 JPA、Redis、SMTP 或未接入的设置项不属于当前运行配置。

## 配置来源

### 后端

| 来源 | 用途 |
|------|------|
| `backend-repo/src/main/resources/application.properties` | 默认配置和环境变量映射 |
| `application-local.template.properties` | 本地开发模板 |
| `application-local.properties` | 本地私有配置，不提交 Git |
| 操作系统环境变量 | 生产密码、密钥、地址和开关 |

本地启动（在 `backend-repo` 目录执行，Windows 使用 `.\mvnw.cmd`）：

```bash
./mvnw spring-boot:run "-Dspring-boot.run.profiles=local"
```

### 前端

| 文件 | 用途 |
|------|------|
| `.env.development` | 开发服务器 |
| `.env.production` | 生产构建 |
| `.env.local` | 当前机器覆盖值 |

### 文档站点

`MRR_DOCS_MODE=user` 构建用户手册，`MRR_DOCS_MODE=internal` 构建内部文档。通常由 `scripts/run-docs.mjs` 设置，无需手工配置。

## 服务端口

```properties
server.port=${SERVER_PORT:18045}
management.server.port=${MANAGEMENT_SERVER_PORT:18046}
management.server.address=${MANAGEMENT_SERVER_ADDRESS:127.0.0.1}
```

- `18045`：业务 API 和 Springdoc 资源。
- `18046`：Actuator、Health 和 Prometheus，默认只监听本机。

## 数据库与连接池

```properties
spring.datasource.url=${SPRING_DATASOURCE_URL:jdbc:postgresql://localhost:5432/imgapi?currentSchema=app}
spring.datasource.username=${SPRING_DATASOURCE_USERNAME:postgres}
spring.datasource.password=${SPRING_DATASOURCE_PASSWORD}
spring.datasource.hikari.maximum-pool-size=${SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE:20}
spring.datasource.hikari.minimum-idle=${SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE:5}
spring.datasource.hikari.connection-timeout=${SPRING_DATASOURCE_HIKARI_CONNECTION_TIMEOUT:30000}
spring.datasource.hikari.idle-timeout=${SPRING_DATASOURCE_HIKARI_IDLE_TIMEOUT:300000}
spring.datasource.hikari.max-lifetime=${SPRING_DATASOURCE_HIKARI_MAX_LIFETIME:1800000}
```

生产环境必须设置数据库密码。连接池大小需要结合 PostgreSQL `max_connections`、实例数量和并发量调整。

## Flyway

```properties
spring.flyway.enabled=true
spring.flyway.locations=classpath:db/migration,classpath:db/callback
spring.flyway.schemas=app
spring.flyway.default-schema=app
spring.flyway.out-of-order=${SPRING_FLYWAY_OUT_OF_ORDER:false}
spring.flyway.ignore-migration-patterns=${SPRING_FLYWAY_IGNORE_MIGRATION_PATTERNS:}
spring.flyway.baseline-on-migrate=false
spring.flyway.validate-on-migrate=true
spring.flyway.validate-migration-naming=true
spring.flyway.postgresql.transactional-lock=${SPRING_FLYWAY_POSTGRESQL_TRANSACTIONAL_LOCK:false}
```

规则：

- 新数据库执行 `db/migration` 下的完整迁移链（首个迁移为 `V20260715113552__baseline_schema.sql`），不存在单独的 `V0` 初始化入口。
- 生产默认严格按版本顺序迁移：`out-of-order` 为 `false`，且不忽略缺失或未来版本迁移；兼容开关只能在已评估的本地或测试 Profile 中显式开启。
- 已执行的迁移不可修改、重命名或删除；结构变化新增 `VyyyyMMddHHmmss__description.sql` 迁移。
- 不删除旧数据库的 Flyway 历史，也不通过 `repair` 掩盖迁移链差异。
- `transactional-lock=false` 用于支持 `CREATE INDEX CONCURRENTLY` 等非事务迁移，会话级锁仍保证迁移串行执行。

## 安全密钥

```properties
aes.secret.key=${AES_SECRET_KEY:}
```

JWT 通过 `JWT_SECRET_KEY` 提供。真实环境必须使用强随机且互不相同的密钥；AES 密钥为空时后端拒绝解密（fail-closed）。密钥变化会使现有登录 Token 或身份证查询令牌失效。

```powershell
$env:SPRING_DATASOURCE_PASSWORD = 'replace-me'
$env:AES_SECRET_KEY = 'replace-with-a-strong-aes-secret'
$env:JWT_SECRET_KEY = 'replace-with-a-strong-jwt-secret'
```

## 图片与 OSS

```properties
image.url=${IMAGE_URL:}
image.username=${IMAGE_USERNAME:}
image.password=${IMAGE_PASSWORD:}
image.basePath=${IMAGE_BASE_PATH:}
image.server-url-default=${IMAGE_SERVER_URL_DEFAULT:}
image.server-url-ba01=${IMAGE_SERVER_URL_BA01:}
image.server-url-ba02=${IMAGE_SERVER_URL_BA02:}
image.server-url-ba03=${IMAGE_SERVER_URL_BA03:}

oss.endpoint=${OSS_ENDPOINT:}
oss.bucket=${OSS_BUCKET:}
oss.access-key-id=${OSS_ACCESS_KEY_ID:}
oss.access-key-secret=${OSS_ACCESS_KEY_SECRET:}
oss.region=${OSS_REGION:}
oss.base-url=${OSS_BASE_URL:}
oss.url-expire-seconds=${OSS_URL_EXPIRE_SECONDS:3600}
oss.path-style-access=${OSS_PATH_STYLE_ACCESS:false}
```

图片路径、节点地址和 OSS 凭据均无内置默认值，生产环境必须按实际环境显式配置。本地开发可使用 `application-local.template.properties` 中的示例值。`oss.path-style-access=true` 用于以 `http(s)://endpoint/bucket/object` 访问的 S3 兼容存储。

### 浏览器 PDF 的 CORS

```nginx
add_header Access-Control-Allow-Origin "https://mrr.example.com" always;
add_header Access-Control-Allow-Methods "GET, HEAD, OPTIONS" always;
add_header Access-Control-Allow-Headers "Content-Type, Range" always;
```

前端图片请求使用 `credentials: omit`。

## 上传与后台调度

```properties
spring.servlet.multipart.max-file-size=50MB
spring.servlet.multipart.max-request-size=60MB
mrr.scheduler.pool-size=${MRR_SCHEDULER_POOL_SIZE:8}
```

- 单文件上限 `50MB`，单次请求上限 `60MB`；超过限制时接口返回 `413`。
- 后台定时任务线程池默认 `8` 个线程，数据质量、分区维护等任务共用；调整前评估数据库连接池与磁盘压力。

## Springdoc 与文档访问

```properties
springdoc.api-docs.enabled=${SPRINGDOC_API_DOCS_ENABLED:true}
springdoc.api-docs.path=/v3/api-docs
springdoc.swagger-ui.enabled=${SPRINGDOC_SWAGGER_UI_ENABLED:true}
springdoc.swagger-ui.path=/swagger-ui.html
```

- 后端直连：`/swagger-ui.html`、`/v3/api-docs`。
- 正式入口：`/api-docs/`。
- 内部文档和 API 文档需要管理员或 `system:read`。
- 文档访问使用短期 HttpOnly Cookie 与 Nginx `auth_request`。

## Actuator 与 Prometheus

```properties
management.endpoints.web.exposure.include=${MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE:health,info,prometheus}
management.endpoint.health.show-details=${MANAGEMENT_ENDPOINT_HEALTH_SHOW_DETAILS:never}
management.prometheus.metrics.export.enabled=${MANAGEMENT_PROMETHEUS_METRICS_EXPORT_ENABLED:true}
management.metrics.tags.application=mrr
spring.datasource.hikari.metrics.enabled=true
```

不要把管理端口直接暴露公网。

## 服务状态与数据质量

```properties
app.status.enabled=${APP_STATUS_ENABLED:true}
app.status.check-interval-ms=${APP_STATUS_CHECK_INTERVAL_MS:60000}
app.status.initial-delay-ms=${APP_STATUS_INITIAL_DELAY_MS:60000}
app.status.heartbeat-timeout-ms=${APP_STATUS_HEARTBEAT_TIMEOUT_MS:120000}
app.status.request-timeout-ms=${APP_STATUS_REQUEST_TIMEOUT_MS:3000}
app.status.frontend-health-url=${APP_STATUS_FRONTEND_HEALTH_URL:}
app.status.retention-days=${APP_STATUS_RETENTION_DAYS:365}
app.status.zone-id=${APP_STATUS_ZONE_ID:Asia/Shanghai}

app.data-quality.enabled=false
app.data-quality.cron=-
app.data-quality.async-enabled=${APP_DATA_QUALITY_ASYNC_ENABLED:true}
app.data-quality.run-budget-seconds=${APP_DATA_QUALITY_RUN_BUDGET_SECONDS:180}
app.data-quality.sample-limit=${APP_DATA_QUALITY_SAMPLE_LIMIT:200}
app.data-quality.retention-days=${APP_DATA_QUALITY_RETENTION_DAYS:90}
```

- 前端健康地址为空时，只判断后端和数据库；配置时应指向实际 `/healthz.txt`。
- 数据质量检查保持管理员手动触发，不通过 Cron 自动运行。

## 日志

```properties
logging.level.com.weepwood.imgapi.mapper=${MAPPER_LOG_LEVEL:WARN}
logging.file.name=${LOG_FILE_NAME:img-api.log}

app.file-log.buffer-days=30
app.file-log.buffer-cap=3GB

app.log-retention.enabled=${APP_LOG_RETENTION_ENABLED:true}
app.log-retention.cron=${APP_LOG_RETENTION_CRON:0 30 2 * * ?}
app.log-retention.retention-days=${APP_LOG_RETENTION_RETENTION_DAYS:1095}
app.log-retention.batch-size=${APP_LOG_RETENTION_BATCH_SIZE:5000}
app.log-retention.max-batches-per-run=${APP_LOG_RETENTION_MAX_BATCHES_PER_RUN:20}
```

- 应用文件日志由 `logback-spring.xml` 控制：单文件 10MB、按天归档，保留天数与归档总量由 `app.file-log.buffer-days` 和 `app.file-log.buffer-cap` 决定。
- `app.log-retention.*` 控制数据库 `app.access_log` 的自动清理，不处理日志文件。
- Windows 部署的 Nginx 入口日志位于 `C:\MRR\logs\nginx\`，由计划任务 `MRR-Nginx-Log-Rotation` 每日轮转，见 [Windows Server 部署](../internal/windows-deployment.md)。
- 生产环境不建议开启 Mapper DEBUG。

## 前端环境变量

开发环境（`.env.development`）：

```dotenv
VITE_APP_SETTING = true
VITE_APP_TITLE = MRR 管理系统
VITE_APP_API_BASEURL = http://localhost:18045
VITE_APP_DEMO_MODE = false
VITE_OPEN_PROXY = true
VITE_OPEN_DEVTOOLS = false
VITE_APP_DISABLE_DEVTOOL = false
```

生产环境（`.env.production`）关键差异：

```dotenv
VITE_APP_SETTING = false
VITE_APP_API_BASEURL = /
VITE_APP_DEMO_MODE = false
VITE_BUILD_MOCK = false
VITE_BUILD_COMPRESS = gzip,brotli
```

生产构建必须关闭展示模式和 Mock，并使用同源 `/` 或实际 API 地址。开发服务器默认访问 `http://localhost:9200`，`/proxy/api/**` 由 Vite 转发到后端；生产构建不包含 `/proxy`。

## 运行时系统设置

全院设置保存在 `mr_system_settings`。服务器不可用时，部分只读页面可暂用浏览器缓存。管理端需先读取服务器原值才能保存。当前已接入的选项包括以下内容。

- 系统名称。
- 档案袋影像栏和预览模式。
- 缩略图宽度、首批渲染数量和普通单页小图缩放。
- 记住选中图片。
- 水印开关和透明度。
- 页面标题风格和全局圆角。
- 科室配色。
- 档案袋局部显示项和本地浏览偏好。

数据库、密钥、OSS 凭据、备份和 SMTP 不属于运行时设置页面。

## 生产检查

- [ ] 新数据库由完整迁移链初始化；现有数据库已核对 Flyway 历史
- [ ] 所有默认账号密码已替换
- [ ] 数据库、AES 和 JWT 密钥已设置
- [ ] Actuator 只允许本机或监控网络访问
- [ ] Springdoc 只通过受保护入口访问
- [ ] 图片路径、服务地址和 CORS 正确
- [ ] OSS 凭据未提交仓库
- [ ] 上传上限、导出目录和日志磁盘容量匹配
- [ ] 数据质量保持手动触发
- [ ] 日志保留期与 Nginx 日志轮转符合审计要求
- [ ] `/status` 时区和前端健康地址符合环境
- [ ] 前端生产构建关闭展示模式
