# 运维与监控

## 监控组成

MRR 的原生监控体系包括：

- Spring Boot Actuator：应用、JVM、HTTP 和 HikariCP 指标。
- postgres_exporter：PostgreSQL 连接、事务、锁、死锁和容量。
- windows_exporter 或 node_exporter：主机和磁盘。
- Prometheus：指标采集和规则计算。
- Alertmanager：告警路由。
- Grafana：应用、PostgreSQL 和数据质量看板。

这些组件可作为操作系统服务运行，不要求 Docker。

## Actuator

默认地址：

```text
http://127.0.0.1:18046/actuator/health
http://127.0.0.1:18046/actuator/prometheus
```

关键配置：

```properties
management.server.port=18046
management.server.address=127.0.0.1
management.endpoints.web.exposure.include=health,info,prometheus
management.endpoint.health.show-details=never
```

使用 `prod` 配置时，启动前检查实际生效的管理端口。仅允许独立端口及回环地址 `127.0.0.1` 或 `::1`，HTTP 端点限定在上述三项内，健康详情必须关闭。端口 `-1` 可禁用管理 HTTP，但 Windows 安装和版本核对依赖本机 health、info，不宜禁用。启动被拒绝时先检查外部属性和环境变量，恢复上面的配置再启动。

## 只读与恢复核对

- 启动时维护标志缺失按未开启处理。读取失败或值非法时先只读，每 30 秒重读未确认的快照。恢复后核对维护状态和就绪检查两项，退出计划维护仍受自动降级约束。
- 备份时间缺失、解析失败、晚于当前时间或超过允许时长时显示警告。默认时限 48 小时，超过几秒也会提示。检查备份记录、系统时钟和时区，修正后刷新。告警消失不说明备份已通过还原演练。
- 临时目录不可写、空间不足或首选 OSS 不可用时，检查对应的严重故障。恢复目录权限、容量或存储连接后刷新就绪状态，确认所有严重故障解除。保留失败时间及响应中的 `X-Request-Id` 供查证。

## PostgreSQL 监控

当前迁移链声明了监控相关扩展，但生产部署仍应由 PostgreSQL 管理员确认扩展可用：

```conf
shared_preload_libraries = 'pg_stat_statements'
track_io_timing = on
compute_query_id = on
pg_stat_statements.max = 10000
pg_stat_statements.track = all
```

重启 PostgreSQL 后创建独立监控角色并执行：

```bash
psql -U postgres -d imgapi -f monitoring/postgresql/enable-monitoring.sql
```

postgres_exporter 默认监听 `127.0.0.1:9187`。

## Prometheus

配置文件：

```text
monitoring/prometheus/prometheus.yml
```

默认目标：

| 目标 | 地址 |
|------|------|
| MRR 后端 | `127.0.0.1:18046` |
| PostgreSQL exporter | `127.0.0.1:9187` |
| Windows exporter | `127.0.0.1:9182` |
| Alertmanager | `127.0.0.1:9093` |

Linux 使用 node_exporter 时，将主机目标改为 `127.0.0.1:9100`。

验证：

```bash
promtool check config monitoring/prometheus/prometheus.yml
```

## Alertmanager

配置文件：

```text
monitoring/alertmanager/alertmanager.yml
```

仓库默认配置不保存邮件、企业微信或 Webhook 凭证。通知渠道必须在部署环境单独配置。

```bash
amtool check-config monitoring/alertmanager/alertmanager.yml
```

## Grafana

仓库提供三个预置看板：

- `mrr-application-overview`
- `mrr-postgresql-overview`
- `mrr-data-quality`

前端入口可通过以下变量调整：

```dotenv
VITE_GRAFANA_URL=http://127.0.0.1:3000
VITE_GRAFANA_DASHBOARD_UID=mrr-application-overview
```

完整 provisioning 说明见 `monitoring/README.md`。

## 数据质量检查

当前默认关闭自动定时检查（`app.data-quality.enabled=false`，cron 为 `-`）。手动检查仍可使用，需对应管理权限：

```http
POST /api/v1/system/data-quality/run
```

当前检查范围包括：

- 病案号或上架号缺失、编号或关联冲突；不以固定八位长度作为有效性标准。
- 页数无效。
- 文件名或目录缺失。
- 已迁移但 OSS URL 为空。
- 迁移成功但未校验。
- 疑似重复扫描页。
- 统计记录无法关联扫描记录。
- 档案装箱状态异常。

结果保存到检查批次、检查汇总和受样本限制的异常明细。配置：

```properties
app.data-quality.sample-limit=200
app.data-quality.retention-days=90
```

发现异常后应建立修复记录，不能只删除检查结果。

## 服务状态页

公开页面：

```text
/status
```

展示当前状态、持续时间、最近 90 天可用率、每日状态和异常区间。

```properties
app.status.enabled=true
app.status.check-interval-ms=60000
app.status.heartbeat-timeout-ms=120000
app.status.request-timeout-ms=3000
app.status.frontend-health-url=
app.status.retention-days=365
app.status.zone-id=Asia/Shanghai
```

状态页与业务应用同部署，服务完全停止时页面也不可访问。需要外部即时告警时必须增加独立探针。

## 日志运维

默认日志文件：`img-api.log`。应用文件日志由 `backend-repo/src/main/resources/logback-spring.xml` 控制：

```properties
# 单文件 10MB、按天归档（logback-spring.xml 固定值）
app.file-log.buffer-days=30
app.file-log.buffer-cap=3GB
```

访问日志数据库保留策略：

```properties
app.log-retention.enabled=true
app.log-retention.cron=0 30 2 * * ?
app.log-retention.retention-days=1095
app.log-retention.batch-size=5000
app.log-retention.max-batches-per-run=20
```

后台对上述参数设置的非空覆盖值优先。过期导出、按批清理和按月淘汰会核对各自用到的参数。读取失败或参数超出允许范围时，先恢复数据库连接或核对原策略，再确认本轮进度。禁止为了消除告警直接清空覆盖值。定时清理的开关只控制自动任务，手工清理仍需单独授权。

分区卡片的剩余 ID 跨度仅适用于复制中与等待切换阶段。跨度包含 ID 空洞，不能据此推算行数、耗时或磁盘容量。普通刷新失败会标记旧快照，权限失效时清空。ID 跨度为零仍应核对双写一致性、长事务、WAL、回退空间及维护窗口。未确认保全范围和责任人前不要切换、退役旧表或缩短留存期。

Windows 部署的 Nginx 入口日志位于 `C:\MRR\logs\nginx\`（`access.log`、`access-audit.jsonl`、`error.log`）。安装脚本注册计划任务 `MRR-Nginx-Log-Rotation`，每日 03:20 执行 `ops\rotate-nginx-logs.ps1`，将日志移入 `logs\nginx\archive` 并压缩为 `.gz`，默认保留 30 天、归档总量上限 2 GB；轮转时会短暂停止 `MRR-Gateway`（通常 1-3 秒）。详见 [Windows Server 部署](./windows-deployment.md)。

定期检查日志目录空间、访问日志增长、清理任务和敏感信息泄露。

## 预置告警

- 后端或 PostgreSQL 不可用。
- 数据库连接使用率超过 80% 或 90%。
- PostgreSQL 死锁。
- HikariCP 等待、接近耗尽或获取超时。
- 主机磁盘空间不足。
- 最近一次手动数据质量检查出现严重异常。
- 数据质量检查运行超过 30 分钟。

## 巡检周期

### 每日

- 查看应用和数据库可用状态。
- 检查新增错误日志和高耗时请求。
- 检查磁盘空间和连接池。

### 每周

- 检查慢查询、锁等待和 Prometheus Target。
- 检查 Grafana 数据连续性。
- 抽查图片访问与数据库记录是否一致。

### 每月

- 执行一次手动数据质量检查。
- 验证数据库备份可读取。
- 检查日志保留和清理效果。
- 复核监控账号与服务账号权限。

## 事件记录

故障处理至少记录开始和恢复时间、影响范围、版本、日志与指标证据、临时措施、根因、永久修复及验证。禁止在未确认根因时删除审计数据或随意修改 Flyway 历史。

## 审计告警和现场送达验证

默认访问审计已包含丢弃、缓冲满与关键指标缺失规则，规则和合成时序测试位于仓库 `monitoring/prometheus/`。使用与 CI 一致的 Prometheus 工具检查配置和规则；合成数据能证明规则计算，不能证明现场采集或通知链路可用。

现场验收分为四步：确认后端实际暴露指标；确认 Prometheus 目标与实例标签；检查 Alertmanager 路由是否匹配；通过获准的非生产测试通知确认责任人收到并记录时间。不要为触发告警而在生产环境主动耗尽审计缓冲。真实数据库故障或停机演练必须先授权，并在隔离数据与可恢复环境实施。

告警含义及故障处置见[生产运行手册](./runbook.md#默认访问审计故障处置)。
