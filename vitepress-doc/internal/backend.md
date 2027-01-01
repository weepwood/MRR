# 后端工程

## 技术基线

后端目录为 `backend-repo/`：

- Java 21
- Spring Boot 4.2
- Spring MVC、Validation、JDBC 与 Actuator
- MyBatis Spring Boot Starter 4.1
- PostgreSQL 与 Flyway
- Springdoc OpenAPI 3.2
- Micrometer Prometheus Registry
- Caffeine Cache
- Maven Wrapper 3.10.2（无需全局 Maven）

Maven 坐标保留历史名称 `com.weepwood:imgapi`。后端版本由 `${revision}` 注入，默认值与根目录 `VERSION` 保持一致。用 `python3 scripts/release_baseline.py validate` 检查版本和基线。

## 分层约定

```text
Controller
  ↓ HTTP 映射、参数校验、权限
Service
  ↓ 业务规则、事务、外部存储协作
Mapper
  ↓ MyBatis SQL 与数据访问
PostgreSQL
```

新增业务应延续现有分层。Controller 不直接拼接复杂 SQL，Mapper 不承担跨领域流程，图片文件访问通过存储边界统一处理。

## 配置体系

默认配置：

```text
src/main/resources/application.properties
```

本地开发：

```text
application-local.template.properties  # 可提交模板
application-local.properties           # 本地私有配置，不提交
```

启动示例（在 `backend-repo` 目录执行）：

```bash
./mvnw spring-boot:run "-Dspring-boot.run.profiles=local"
```

Windows 下使用 `.\mvnw.cmd`。生产环境通过环境变量提供数据库密码、JWT、AES、图片路径和 OSS 凭证。

上传与后台调度的默认边界：

- 单文件上传上限 `50MB`，单次请求上限 `60MB`（`spring.servlet.multipart.max-file-size` / `max-request-size`），超限返回 `413`；
- 后台定时任务线程池 `mrr.scheduler.pool-size` 默认 `8`，可通过 `MRR_SCHEDULER_POOL_SIZE` 调整；
- 静态资源缓存由 `WebConfig` 显式控制：`/assets/**` 与 `/browser_upgrade/**` 缓存 365 天并标记 immutable，其余路径不缓存，确保前端发版后及时生效。

## 服务端口

| 用途 | 默认地址 |
| --- | --- |
| 业务 API | `0.0.0.0:18045` |
| Actuator | `127.0.0.1:18046` |

Actuator 与业务接口分离，默认只暴露 `health`、`info` 和 `prometheus`。

## 认证与权限

业务接口使用 JWT 与 RBAC。常见权限：

- `record:read`
- `record:manage`
- `statistics:read`
- `log:read`
- `user:manage`
- `role:read`
- `system:read`

前端权限只控制菜单和路由，后端 Controller 或拦截器必须独立校验。公开状态接口和登录接口属于明确例外，不能通过宽泛路径匹配放开其它接口。

## 病案主档与关联

当前数据库使用 `mr_archive` 作为病案主档：

- `mr_archive.id` 是稳定的 `BIGINT IDENTITY` 主键。
- `sjh` 允许为空；非空值由部分唯一索引保证唯一。
- `bah` 保留为业务查询字段，不设置全局唯一。
- `mr_statistics`、`mr_scan`、`mr_archive_box_record` 通过 `archive_id` 关联。
- 触发器和解析函数负责兼容历史按 `bah/sjh` 写入的数据。

旧版批量回填入口已停用。先在授权的只读副本核验主档外键索引和扫描编号索引，再运行 `mrr-db/diagnostics/scan-link-census.sql` 与 `mrr-db/diagnostics/archive-link-coverage.sql`。两者分别按扫描 ID、主档 ID 固定上界并独立续跑。部分关联会阻止整档查询和导出，不能直接拼接未确认的影像。依据 `docs/backend/archive-history-reconciliation.md` 核实来源、审批工单、复验和补偿条件，禁止直接调用旧建档回填函数。

## 病案号与上架号

编号规范化只负责清理输入：

- 去除首尾空格。
- 空白字符串转换为 `NULL`。
- 不再把 1～8 位数字补齐为 8 位。
- `123` 保持为 `123`。
- `00000123` 保持为 `00000123`。

该规则用于避免数据库编号与本地图片文件夹名称不一致。已经被历史逻辑补零的数据不能自动去零，应根据原始数据源修复。

查询规则：

- 病案号小于 `10000000` 时可单独查询。
- 病案号大于或等于 `10000000` 时必须同时提供上架号。
- 非空唯一上架号可单独查询。
- 同时提供病案号和上架号时使用 `AND` 匹配。

## 图片存储边界

受控网关和 `ArchiveExportServiceImpl` 通过 `ImageStorage` 取图。默认实现 `ResolvedImageStorage` 调用 `ArchiveImageSourceResolver`，按每张影像的来源类型、对象键及节点配置筛选候选。服务端 ZIP 和服务端 PDF 均逐张打开文件。

| 影像来源类型 | 可尝试的来源，按打开顺序排列 |
| --- | --- |
| 空或 `AUTO` | 启用了 `archive.image-source.prefer-oss` 且有可用对象键时先试 OSS。再尝试可解析的 Nginx 节点、本地目录 |
| `OSS` | 有对象键时先试 OSS。再尝试可解析的 Nginx 节点、本地目录 |
| `LOCAL` | 可解析的 Nginx 节点、本地目录 |
| `NAS` 或 `HTTP` | 仅匹配相应类型的指定节点。节点未配置或不可用时，不跨节点查找同名文件 |

只有打开失败、仍有预算且未取消时，才可能尝试下一来源。流打开后若中途出错或与已知长度不符，导出应报告失败。不能把探测成功或浏览器预览成功当作完整读取证明。迁移任务的来源规则另行核对。

本地实现检查根目录、文件名、路径边界、存在性和可读性。Controller 和导出服务不直接拼接磁盘路径。排查步骤见[运行手册](./runbook.md#图片无法访问)。

## 大表查询

兼容接口 `GET /api/v1/scan` 和条件查询在数据库层限制最多返回 1000 条，避免先全表读取再由 Java 截断。

面向 `mr_scan` 大表的顺序遍历使用主键游标：

```http
GET /api/v1/scan/cursor?afterId=0&size=100
```

核心查询：

```sql
SELECT *
FROM mr_scan
WHERE id > :afterId
ORDER BY id
LIMIT :sizePlusOne;
```

新功能不要使用不断增大的 `OFFSET` 扫描数千万行数据。

## 身份证查询与 URL 令牌

档案袋通过 `SearchController` 的 `archive-cases` 接口查询关联住院。表单提交使用 POST，成功后只将令牌交给路由。页面恢复使用 GET。两者都要求有效登录会话。协议及失效处理见[身份证查询](./api.md#身份证查询)。响应和日志中不得返回完整身份证号。

## 文档访问会话

后台帮助中心打开文档前，后端签发短期 HttpOnly Cookie：

- 用户手册要求已登录。
- 内部文档和 Swagger 要求 `system:read` 或管理员。
- Nginx 使用 `auth_request` 校验页面和静态资源。
- 后端直连 Springdoc 路径也执行权限检查。

## 日志、数据质量与状态

- 日志不得记录 JWT、密码、OSS 密钥或完整身份证号。
- 数据质量后台调度默认关闭，只允许管理员手动触发。
- Prometheus 标签必须保持低基数，禁止使用病案号、上架号或患者字段。
- 状态服务周期写入 `UP/DOWN` 区间，恢复后根据最后心跳补录停机时间。

## Flyway 规则

当前配置以 `application.properties` 为准：

```properties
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

1. 不删除或手工修改 `app.flyway_schema_history`。
2. 不修改已经在任何环境执行过的迁移文件。
3. 新迁移统一使用 `VyyyyMMddHHmmss__description.sql`。
4. `out-of-order` 默认关闭，按版本顺序严格迁移；仅在已评估的本地或测试 Profile 中通过环境变量显式开启，用于补执行尚未应用的低版本迁移，不代表可以重写历史。
5. `ignore-migration-patterns` 默认为空，不忽略缺失或未来版本迁移；部署前仍需核对目标数据库历史。
6. `transactional-lock=false` 用于支持 `CREATE INDEX CONCURRENTLY` 等非事务迁移，会话级锁仍保证迁移串行执行。
7. 大表回填与并发索引应使用独立脚本和维护窗口，不放入普通启动事务。

## 验证

```bash
./mvnw test
./mvnw package
```

数据库和权限变更还应验证：

- 空数据库可完整执行当前 `db/migration`。
- 现有数据库的 Flyway 历史与待发布迁移一致。
- `archive_id` 关联覆盖率。
- Mapper SQL 在 PostgreSQL 上执行正确。
- 权限允许和拒绝路径。
- 身份证令牌往返、随机 IV 和篡改失败。
- 本地与 OSS 图片来源及回退路径。

## 事务、资源与故障边界

后端请求的协议校验、操作授权、资源归属及事务一致性必须分别验证。请求入口的身份判断不能自动证明事务提交时仍有资格执行操作；对账号状态、注册审核、敏感字段以及外部调阅等高风险路径使用真实 PostgreSQL 和实际 HTTP 证据。

异步工作不得让任务创建成功被解释为内容已生成。明确记录任务终态、取消语义、失败恢复、文件过期及内容校验边界；对外部存储失败避免无界重试，对未知写入结果先查询实际状态。默认审计异步缓冲的可靠性见[生产运行手册](./runbook.md)，未通过现场或崩溃验收的能力不能写成无损保证。

研发验证遵循[开发流程](./development.md)与[安全](./security.md)，数据库变更遵循[数据库](./database.md)中的前向迁移规则。
