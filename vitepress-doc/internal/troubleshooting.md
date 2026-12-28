# 故障排查

## 排查顺序

先判断问题属于哪一层：

1. 浏览器与前端静态资源。
2. Nginx 路由或权限子请求。
3. Spring Boot 业务进程。
4. PostgreSQL 与 Flyway。
5. 图片文件服务或 OSS。
6. Actuator、Prometheus、Grafana 等运维组件。

不要在未确认层级前同时修改多个配置。

## 后端无法启动

### 数据库连接失败

```powershell
Test-NetConnection 127.0.0.1 -Port 5432
```

核对 PostgreSQL 服务、数据库名 `imgapi`、Schema `app`、账号密码、`pg_hba.conf` 和环境变量覆盖。

### 新数据库迁移初始化失败

检查：

- `spring.flyway.locations=classpath:db/migration,classpath:db/callback`。
- `spring.flyway.baseline-on-migrate=false`。
- 迁移目录完整包含 `V20260715113552__baseline_schema.sql` 及其后的全部正式迁移。
- 应用账号能创建 `app` Schema、表、索引、函数和视图。
- `pg_stat_statements`、`pg_trgm` 等扩展已由管理员创建，或应用账号具备创建权限。
- 未把 `out-of-order` 或 `ignore-migration-patterns` 当作常规绕过手段；默认配置严格按版本顺序迁移。

不要把历史迁移目录或 `migration-legacy` 加入 Flyway locations。

### 旧数据库启动出现迁移冲突

已经运行其他迁移链或修改过迁移文件的数据库，不能直接切换迁移入口。禁止：

- 删除 `flyway_schema_history`。
- 随意执行 `flyway repair`。
- 开启 `baseline-on-migrate` 强行接管。
- 把不兼容的迁移记录插入现有迁移链。

应停止升级，恢复发布前状态，并制定结构对比、备份、数据搬迁或兼容迁移方案。

### 上传失败（413）

上传文件超过大小限制时接口返回 `413`，并提示单文件最大 `50MB`。默认限制：

```properties
spring.servlet.multipart.max-file-size=50MB
spring.servlet.multipart.max-request-size=60MB
```

先确认文件是否超过上限；确需调整时同步检查 Nginx `client_max_body_size`、磁盘空间和导入耗时，不要只改其中一层。

### 缺少密钥

```powershell
$env:JWT_SECRET_KEY
$env:AES_SECRET_KEY
```

生产密钥应由服务配置或密钥管理系统注入，不长期暴露在命令历史中。

## 前端无法启动

### 依赖冲突

```bash
pnpm install --frozen-lockfile
```

前端项目使用 pnpm，不使用 `npm install`，也不使用 `--legacy-peer-deps` 掩盖依赖问题。

### 页面空白

检查浏览器首个错误、JS/CSS 404、Nginx SPA 回退、部署 Base、API 地址和运行模式。

### 页面切换残影或 Padding 消失

检查是否重新加入离场页面叠层、档案袋是否错误进入 `KeepAlive`、离开时是否清理 `body.archive-immersive`、全局监听和定时器。

### 弹窗打开页面抖动

项目通过 `scrollbar-gutter: stable` 预留空间，并覆盖 Element Plus 临时 Body 宽度：

```css
body.el-popup-parent--hidden {
  width: auto !important;
}
```

不要逐页面关闭滚动锁定。

## VitePress 无法启动

### `listen EACCES`

Windows 常见原因是端口位于系统排除范围：

```powershell
netsh interface ipv4 show excludedportrange protocol=tcp
netsh interface ipv6 show excludedportrange protocol=tcp
```

当前 `run-docs.mjs` 会从请求端口开始探测，遇到 `EACCES` 或 `EADDRINUSE` 自动选择后续可用端口，并打印实际地址：

```bash
npm run docs:dev:internal -- --port 5310
```

普通进程占用可检查：

```powershell
Get-NetTCPConnection -LocalPort 5310 -ErrorAction SilentlyContinue
```

### Shiki 语言回退警告

`env` 或 `gitignore` 高亮回退不会导致启动失败。代码块使用 `dotenv`、`text` 或 `properties`。

### 文档资源 404

核对用户手册 Base `/docs/`、内部文档 Base `/docs/internal/`，以及 Nginx location 与部署目录是否一致。

## API 请求失败

### 401

检查 JWT 是否存在且未过期、后端 JWT 密钥是否变化、前端是否重复登出。文档 Cookie 与业务 JWT 用途不同，不能混用。

### 403

检查角色权限、路由 `meta.auth` 与后端接口权限。内部文档和 Swagger 需要 `system:read` 或管理员。

### 同一错误出现两条提示

页面已经提示业务错误时，请求层不应重复提示。检查是否绕过统一错误去重，或同时使用多个消息组件。

## 影像档案袋查询异常

### 按 Request ID 追踪一次查询

1. 在失败卡片复制追踪编号。有诊断权限时可打开「排查本次查询」，再通过「查看原请求访问日志」进入日志管理。
2. 核对访问记录的 Request ID、访问时间、接口和 HTTP 状态。打开追踪链接会用该编号重新检索，清除上一次的筛选条件。「重置」可退出这次追踪。
3. 对失败请求，有权限的账号可从访问详情打开「查看相关运行错误」。运行错误按指纹聚合，每组保存最近一次事件的 Request ID。较早的请求可能只能在访问日志或服务器的脱敏文件日志中追溯。

### 高位病案号查错患者

病案号大于或等于 `10000000` 时必须同时提供上架号，后端使用 `BAH AND SJH`，不能使用 OR。

### 前导零丢失

病案号与上架号必须使用字符串保存和传输，不能转换为数字。

### 身份证仍留在 URL

先确认链接来自表单还是旧调用方。新查询只经 POST 请求体发送号码，地址中只允许出现返回的短期令牌。旧明文链接需排查生成方，页面替换地址无法清除已有的浏览历史和代理日志。排查时只记录脱敏信息、请求号和时间。

恢复失败时检查是否已超过 10 分钟、切换账号、重新登录或更新密码。核对节点时钟后，通过表单重新查询。详见[档案袋查询协议](./api.md#身份证查询)。

### 刷新后仍显示旧图片

检查图片刷新接口是否返回并保存新的版本参数，前端图片 URL 是否携带该版本，避免浏览器复用旧缓存。

## 图片与 PDF

图片无法显示时依次检查数据库文件名与目录、后端 URL、浏览器直接访问、MIME、Nginx 映射和 OSS 状态。

PDF 出现 CORS 错误时检查图片服务：

```nginx
add_header Access-Control-Allow-Origin "http://localhost:9200" always;
add_header Access-Control-Allow-Methods "GET, HEAD, OPTIONS" always;
add_header Access-Control-Allow-Headers "Content-Type, Range" always;
```

还需检查图片状态、空文件、浏览器解码、Canvas 尺寸和选中图片是否属于同一档案袋。

## 监控没有数据

### Prometheus Target DOWN

检查 Actuator `127.0.0.1:18046`、网络边界、postgres_exporter 连接、监控角色和 PostgreSQL 扩展。

### Grafana 无看板

检查 Datasource/Dashboard provisioning、`MRR_GRAFANA_DASHBOARD_PATH`、Prometheus 地址和 Dashboard UID。

### 数据质量按钮不可用

检查 `system:read`、是否已有任务运行、数据质量表是否存在（由正式迁移创建）；后台 Cron 应保持禁用。

## 保留证据

缺陷或事故记录应包含 Commit SHA、精确时间与时区、首个错误和完整堆栈、脱敏请求信息、request ID、Flyway 版本、浏览器/Node/Java/PostgreSQL 版本和复现步骤。不要只提供最后一行错误。

## 按故障性质选择恢复路径

| 现象 | 核对证据 | 恢复原则 |
| --- | --- | --- |
| 权限拒绝 | 账号状态、操作权限、资源归属、错误编号 | 不绕过授权；重新核对合法权限 |
| 请求超时 | Request ID、调用时间、数据库与存储指标 | 区分读取失败与可能已生效的写入 |
| 导出失败 | 任务身份、内容版本、生成与下载状态 | 保留失败证据，不以旧文件替代 |
| 迁移异常 | 活动任务、来源可读性、目标对象及日志 | 安全取消不是回滚，保留源文件 |
| 监控正常但业务失败 | 实际业务请求、来源节点和审计指标 | 独立验证业务，而非仅查看 health |
| 升级失败 | 候选 SHA、包清单、Flyway 状态与备份 | 停止扩大操作范围，按发布兼容矩阵恢复 |

如无法确定某项操作是否已经生效，优先只读核对。恢复必须以实际业务验证结束，并记录未恢复的功能、数据及审计风险。
