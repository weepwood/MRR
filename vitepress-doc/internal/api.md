# API 与权限

## 事实来源

接口路径、参数和响应模型会随代码变化。静态文档只维护分组、权限和约定，完整字段查看运行中的 Springdoc：

```text
管理端同域入口：/api-docs/
OpenAPI JSON：/v3/api-docs
OpenAPI YAML：/v3/api-docs.yaml
后端 Swagger UI：/swagger-ui.html
```

生产环境通过文档访问会话保护这些路径，不能把 Swagger 当作公开接口目录。

## 接口前缀

业务接口通常使用：

```text
/api/v1/**
```

新增接口应保持资源化路径和明确 HTTP 方法，避免一个万能接口根据参数执行多个不相关操作。

## 主要接口域

| 域 | 典型职责 | 常见权限 |
|----|----------|----------|
| 认证 | 登录、当前用户、退出 | 登录公开，其余需会话 |
| 用户与角色 | 用户、状态、角色与权限 | `user:manage`、`role:read` 或管理员 |
| 扫描记录 | 列表、查询、维护、下载 | 查询 record:read；记录维护 record:edit；ZIP record:download；具体接口另有约束 |
| 患者与搜索 | 病案号、上架号、身份证查询 | `record:read` 或 `search:read` |
| 统计 | 汇总、趋势、明细 | `statistics:read` |
| 档案装箱 | 箱号、异常状态和位置维护 | 记录权限 |
| OSS 迁移 | 任务、进度、校验和日志 | 读取 record:read；创建、取消及重试 record:manage |
| 日志审计 | 访问日志、图片访问审计 | `log:read` |
| 系统监控 | 数据库、连接池、运行指标 | `system:read` |
| 数据质量 | 手动执行、批次和问题明细 | 摘要 system:read；异常样本 system:read + record:read；检查写入 system:manage；工单与人工决策 system:manage + record:manage |
| 系统设置 | 读取、保存和删除运行时设置 | 读 `system:read`，写与删 `system:manage` |
| 阅片与打印默认值 | 影像列表、预览模式、缩略图宽度、首批渲染数量、小图缩放、记住选择、工作区布局、全屏长图、工具栏自动隐藏和 A4 模板 | `record:read`（`GET /api/v1/settings/archive`） |
| 界面外观设置 | 全局外观与导航外链 | 仅需登录（`GET /api/v1/settings/ui`） |
| 文档会话 | 签发用户或内部文档 Cookie | 按目标文档校验 |
| 公开状态 | 当前状态、每日可用率、异常区间 | 公开且脱敏 |

阅片接口只返回白名单内已配置的键，未配置的项使用内置默认值。它不会返回水印、身份证策略、目录规则或运维参数。另一个独立接口 `GET /api/v1/settings/ui` 只返回已配置的 `adminAppSettings`，不要求 `system:read`。前端仅为有管理权限的账号同步全局外观与外链。

下表列出新增白名单。所有值以字符串传输。打印预览在每次跟随全院打开时读取一次，服务端校验取值，投影时过滤不合规的新字段。

| 键 | 值与内置默认 |
| --- | --- |
| `archiveLayoutMode` | `standard`（默认）或 `wall` |
| `archiveFullscreenAutoLong`、`archiveToolbarAutoHide` | `true` 或 `false`，分别默认关闭和开启 |
| `archivePrintTemplate` | `single`（默认）或 `double` |
| `archivePrintSingleOrientation`、`archivePrintDoubleOrientation` | `portrait` 或 `landscape`，分别默认纵向和横向 |
| `archivePrintSingleMargin`、`archivePrintDoubleMargin` | 0 至 50 的十进制整数，默认 2 mm |
| `archivePrintSingleAutoRotate`、`archivePrintDoubleAutoRotate` | `true`（默认）或 `false` |
| `archivePrintSinglePageNumbers`、`archivePrintDoublePageNumbers` | `true` 或 `false`（默认） |

### 系统设置的条件写入

批量保存、单项保存与清除覆盖都需要 `system:manage`。请求体中的 `_expected` 逐项提供上次读取的原始字符串。键不存在时传 JSON 的 `null`，已保存的空串传 `""`。运行参数取 `overrideValue`，不能用格式化后的值或 `effectiveValue` 代替原值。

| 操作 | 合成请求体示例 |
| --- | --- |
| `PUT /api/v1/settings` | `{"archiveThumbnailSize":"240","_expected":{"archiveThumbnailSize":"200"}}` |
| `PUT /api/v1/settings/archiveThumbnailSize` | `{"value":"240","_expected":{"archiveThumbnailSize":null}}` |
| `DELETE /api/v1/settings/archiveThumbnailSize` | `{"_expected":{"archiveThumbnailSize":"240"}}` |

批量正文只写改动的键。以下联动组中，只要修改或删除其中任一键，就要在 `_expected` 中附上全组原值。

- `systemAdminContactEnabled`、`systemAdminPublicVisible`、`systemAdminPhone`、`systemAdminEmail`。
- `developerModeEnabled`、`developerModeAllowedSources`、`developerModeApiAccessEnabled`。
- `ocrEnabled`、`ocrProfile`。

编辑或删除某套模板的任一排版参数，需核对该套全部四项和 `archivePrintTemplate`。切换默认模板时核对选择器和目标套的四项，删除选择器时核对单图。一次涉及多套时合并应核对的键。模板之外的阅读默认值仍独立核对。

比较和写入在同一事务中完成。缺少原值或原值已变化时返回业务码 `409`，本批不落库。重新读取后核对差异，再确认保存。响应丢失时先查最新值，避免重复提交。

升级时同步更新前端、后端及其他写入方，刷新已打开的旧页面。现场确认代理保留 DELETE 的 JSON 请求体。回退前暂停编辑并核对已写入内容，前后端一起回退。

关于文档会话：`/v3/api-docs`、`/v3/api-docs.yaml`、`/swagger-ui/**` 与 `/swagger-ui.html` 由后端文档访问拦截器校验 `MRR_DOCS_ACCESS` Cookie，未携带有效会话时返回 401，权限不足时返回 403。

Windows 正式部署的新版 Nginx 模板通过 `auth_request` 调用 `/api/v1/documentation/access`，分别验证 `/docs/` 和 `/docs/internal/` 的文档会话范围。未携带有效会话时跳转到 `/help?docsAuth=required`，权限不足时返回 403。升级定制部署时先备份 `nginx.conf`，再手动合并新版文档鉴权配置。运行 `mrrctl.ps1 doctor` 检查缺失指令提示，然后分别验证两类文档的未登录跳转、权限拒绝和正常访问。

## 加密身份证查询的时间戳约束

`GET /api/v1/search/getBAHByEncryptID` 的 `timestamp` 不只是密钥派生材料，还参与**新鲜度校验**：请求时间与服务器时间的偏差超过 `aes.id-card-query.timestamp-tolerance-seconds`（默认 300 秒）时直接用 400 拒绝，以限制密文被无限期重放。该参数接受秒或毫秒时间戳。

- 关闭校验（`0` 或负数）仅用于临时兼容调用方时钟偏差，属于运维逃生阀，不应长期开启；
- 校验只读取时间戳，不改变密钥派生输入，因此对调用方的加密实现**零影响**；
- 解密或查询失败统一返回 `加密身份证查询失败`，不回显内部异常信息，避免形成区分性的错误响应；
- 访问审计使用路由模板及字段白名单脱敏，不能等同原始URL和所有历史日志已清理。旧路径、浏览器历史、Referer和定制Nginx日志仍存在隐私风险。

### 身份证查询兼容迁移

新调用使用 JSON 请求体 `{"idCard":"合成测试号码"}`，禁止在 URL、查询串、持久化浏览器状态中传递明文；使用授权会话和 HTTPS（院内受控入口），不得以 POST 替代鉴权。既有患者精确查询新增 `POST /api/v1/patients/idcard`，权限仍为 record:read，合法15/18位格式，响应 private, no-store；旧 GET /api/v1/patients/idcard/{idCard} 保留原精确查找及响应形状，同样禁止缓存。此 POST 精确路径在只读模式可读，导入仍受限制。

扫描页普通查询使用 `POST /api/v1/search/getBAHByID`（search:read），表单和结果在 /idcard 页面内存，返回/刷新/离页/账号变化不恢复普通查询。合法旧 /idcard/{idCard} 深链仍可查询，API 调用改用 POST，旧链接本身仍带明文，返回查询时替换为 /idcard；不能声称历史深链已脱敏。旧 Search GET、加密GET、现有 archive token 和外部 HMAC/Ticket 不退役、不改鉴权及默认关闭的无时间戳兼容开关。

未登录访问旧身份证深链时，登录页只保留返回入口 `/idcard`，登录后需重新输入查询条件。已授权用户仍可使用原深链。退出登录时不将查询参数、片段及身份证路径值带给下一位操作者。前端已移除未使用的加密 GET 包装，后端旧接口仍按原配置提供兼容。

查询、患者、检索历史及认证接口在 MVC 授权前设置 `private, no-store` 和 `no-referrer`。Windows 自带 Nginx 访问日志保留来源地址、路由类别和耗时，JSON 格式保留后端返回的 Request ID。原始转发头、Origin 和 User-Agent 用固定占位符代替。外部调阅审计保留操作主体及事件关联，新增记录不再存储浏览器原文。现有安装需核对实际加载的配置与日志采集规则，旧日志不会自动修改。

现场先盘点调用方/版本/协议/负责人，使用合成号码验证权限、等价结果、15/18位兼容、错误与回退，检查Nginx/应用访问日志是否只含模板和脱敏字段。真实路径、标识、凭据与原始日志仅留院内。旧接口退役需单独明确批准，不能以未检出仓库调用方推断院内零调用。回滚采用安全前向修复，不重新生成普通查询明文URL。

## 患者列表与 Excel 请求体查询

内部患者列表使用 `POST /api/v1/patients/query`（`page`、`size`、`keyword`），Excel 使用 `POST /api/v1/patients/export/excel`（`keyword`）。权限仍为 `record:read`，分页、导出上限、数量一致性和既有审计准入不变；响应禁止缓存。只读模式允许这两个原有只读操作，不开放导入或写入。旧 GET 保留兼容，禁止新调用在 URL 中传输患者关键词；旧调用方退役另见 #715。

## 角色编辑的并发前置条件（#903）

角色列表 `GET /api/v1/auth/roles` 返回每个角色的 `editVersion`（服务端对当前角色字段生成的状态指纹，非密钥）。打开编辑时保存该指纹；`PUT /api/v1/auth/roles/{code}` 必须包含 `expectedVersion`。服务端在原有角色锁和事务授权检查内比较指纹，不一致返回 409 且不修改角色、不写成功审计；缺失或格式错误返回 400。旧客户端必须刷新升级后提交，不能自动以新版本重试旧修改。空权限字符串表示撤销全部角色配置权限，省略字段则表示不改。该机制是当前状态比较，不是单调历史版本，不引入数据库迁移。

## 认证与权限

前端登录成功后在业务请求中携带 JWT。后端解析用户 ID、用户名、角色和权限集合。令牌签名密钥通过 `JWT_SECRET_KEY` 注入。

权限原则：

1. 管理员可以具有全局能力。
2. 普通用户必须具备接口声明的具体权限。
3. 前端路由与按钮权限只是交互提示。
4. 后端权限校验是最终安全边界。
5. 新权限需要同步更新角色种子、权限页面和文档。

常用权限：

```text
record:read
record:edit
record:manage
statistics:read
log:read
system:read
user:manage
role:manage
role:read
search:read
```

## 响应与错误

接口应使用统一响应和异常处理，调用方至少区分：

- 参数错误。
- 未认证。
- 无权限。
- 资源不存在。
- 业务规则冲突。
- 数据库或外部文件服务异常。
- 服务端未知错误。

错误信息不能泄露 SQL、服务器绝对路径、密钥或完整个人信息。

## 分页与筛选

列表接口应明确页码起始、每页上限、总记录数、排序字段白名单和日期范围语义。不要把前端排序字段直接拼接 SQL。

## 病案查询规则

病案号与上架号是业务文本标识，只去除首尾空格，不自动补零。例如 `1234` 保持 `1234`，`00001234` 保持 `00001234`。比较键仅用于判断格式差异，不替代原值查询。

- `bah < 10000000`：允许只提供病案号。
- `bah >= 10000000`：必须同时提供上架号。
- 只提供上架号：允许。
- 同时提供：使用 `bah AND sjh` 精确匹配。

### 身份证查询

档案袋的关联住院查询使用 `/api/v1/search/archive-cases`，需要 `search:read` 和有效登录会话。患者精确查询、扫描页搜索和外部 Ticket 各自使用独立接口。

| 操作 | 请求与结果 |
| --- | --- |
| 首次查询 | 通过 HTTPS 发出 POST，请求体字段为 `idCard`。返回脱敏号码、关联住院和不透明令牌 |
| 页面恢复 | 以 GET 参数 `id` 传递原令牌。返回相同令牌，刷新不续期 |
| 令牌过期、版本不符或会话改变 | 请用户重新登录或重新填写表单。不得改用明文 URL 重试 |

令牌有效期及会话绑定见[身份证令牌](./security.md#aes-与身份证令牌)。禁止记录完整号码、令牌或完整查询地址。

## 统计明细批量查询

`POST /api/v1/statistics/batch-query` 返回与普通统计明细相同的分页结构。请求体中的 `batch` 接受 1 至 200 项。每项含 `sjh`、`bah` 或同时含两者，整批列结构须一致。单个编号为 1 至 64 个字符的字符串，保留前导零。两列按同一行匹配。病案号只用于筛选登记，可能命中多条记录。

可同时提供 `keyword`、`bah`、`sjh`、`type`、`startDate`、`endDate`、`page`、`size`、`sortBy` 和 `sortOrder`。批量编号精确匹配，顶层筛选沿用原有语义。页码从 1 开始，默认每页 100 条，最多 1,000 条。

`POST /api/v1/statistics/batch-query/export/csv` 使用相同筛选，忽略分页与排序参数，按原统计 CSV 规则导出，最多 100,000 条。两条接口均要求 `statistics:read` 并执行医疗披露审计。批量编号只放在 JSON 请求体。原有单项查询和导出接口不变。

## 统计导入回执

`POST /api/v1/data-exchange/statistics/import` 需要 `record:edit`。在成功回执中，`insertedRows` 为新增数，`matchedRows` 为匹配已有行数，兼容字段 `updatedRows` 也表示匹配数。`changedRows` 在预检时代表预计变化，正式提交后代表实际变化。原样重放一条已有上架号的记录会匹配 1 行、变化 0 行。旧回执缺少变化数时，客户端应显示「匹配已有（含未变化）」，不能据此推断写入量。

## 公开状态接口

```text
GET /api/v1/public/status/summary
GET /api/v1/public/status/daily
GET /api/v1/public/status/incidents
GET /api/v1/public/status/ping
```

只返回当前状态、持续时间、可用率、每日状态和脱敏异常区间，不能返回数据库地址、堆栈、路径、用户名或监控凭证。

## 公开登录页接口

登录页在未认证状态下需要展示系统标识和当前接入环境，这两个接口都不需要令牌：

```text
GET /api/v1/public/config/login-page
GET /api/v1/public/config/client-environment
```

- `login-page`：只返回白名单筛选后的系统标识、登录展示文案和管理员支持信息，单字段截断到 240 字符。管理员联系方式仅在 `systemAdminContactEnabled` 与 `systemAdminPublicVisible` 同时为真时返回。
- `client-environment`：回显服务端在本次请求中观察到的客户端地址、地址类型（`IPV4` / `IPV6` / `UNKNOWN`）、有效地址是否来自转发头（`behindProxy`），以及服务器时间与时区。

`client-environment` 用于让用户把地址报给管理员做接入排查，因此必须严格限于本次请求的观察结果：不得返回内网拓扑、代理地址列表、账号信息或其他系统配置。客户端地址一律通过 `IpUtil` 解析，仍遵循「仅当远端地址是回环地址时才采信 `X-Forwarded-For` / `X-Real-IP`」的既有规则。

## 数据质量接口

手动触发：

```http
POST /api/v1/system/data-quality/run
```

接口必须受保护并防止重复并发执行。读取批次、结果和问题样本也需要 `system:read`。

## 文档访问接口

管理端打开文档时先请求后端创建访问会话。Cookie 应：

- HttpOnly。
- 使用适当 SameSite。
- HTTPS 环境启用 Secure。
- 有明确过期时间。
- 登出时清除。

Nginx `auth_request` 与后端直连校验应保持相同权限判断。

## API 变更规则

- 向后兼容字段优先新增，不随意改名或改变类型。
- 删除接口前先标记废弃并迁移前端调用。
- 修改权限时同步检查路由、按钮、测试和文档。
- 修改数据库结构时新增 Flyway 增量迁移，不修改已执行的迁移。
- OpenAPI 说明以 Controller 与 DTO 注解为主。
- PR 写明影响范围和兼容性。

### 批量查档与清单输出

- `POST /api/v1/archive-box-records/batch-lookup` 读取清单，操作审计为 `BOX_QUERY`。
- `POST /api/v1/archive-box-records/batch-lookup/export` 在打印或 CSV 输出前重新读取同一组原始编号，操作审计为 `BOX_EXPORT`。返回 JSON，客户端逐项比对，通过后才输出。请求成功不代表实际出纸或文件交付。

两个入口均需 `record:read` 和医疗审计准入。请求体示例为 `{"items":[{"sjh":"00000001"},{"bah":"00000002","sjh":"00000003"}]}`。每次 1–200 行，每个编号最多 64 个字符。只精确匹配装箱记录原值，不套用明细筛选的包含匹配和统计提示。

结果按请求顺序返回 `bah`、`sjh`、`boxNo`、`status`。除装箱状态外，`NOT_FOUND` 表示没有该上架号，`MISMATCH` 表示病案号不符，`AMBIGUOUS` 表示多条匹配。这三种情况不返回其他候选的病案号和箱号。

### 装箱记录删除版本

从装箱列表或详情获取 `editVersion`。打开删除确认时保存该值，调用 `DELETE /api/v1/archive-box-records/{id}` 时通过 `X-Record-Version` 请求头原样提交。仍需 `record:edit`。缺失版本或记录变动返回 409，记录已不存在返回 404。冲突后刷新列表并由操作人重新核对，不自动重试删除。旧客户端需要升级，部署时同步更新前后端并确认代理转发该请求头。
