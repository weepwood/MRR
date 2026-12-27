# MRR 外部调阅现场只读检查

供院内运维、安全审计和接口负责人逐台核对。工具只读取指定安装目录、网关进程元数据，以及主动选择的本机数据库开关。不会加载应用、发起业务请求、执行 Nginx、重载服务、改写日志或上传报告。不需要执行安装脚本。

## 双击检查或拖放分析

将工具解压到安装目录以外的受限可写目录。保留同级的 `templates` 文件夹、Java 源文件及 CMD 启动器。确认 `JAVA_HOME` 指向可信 JDK 21。无需管理员权限启动，读取不到的项目需由有权限的人员复核。

- **双击 `MRR-External-Check.cmd`** 检查默认安装目录 `C:\MRR`。工具不会主动连接数据库。非标准目录可提前设置环境变量 `MRR_CHECK_ROOT`，使用绝对路径且末尾不加反斜杠。
- **将一个脱敏 JSON 文件拖到同一 CMD 上**，只分析已有报告。离线分析不读取目标安装目录，也不连接数据库。请核实采集时间、节点和来源，旧报告只反映当时的证据。
- 每次成功均在工具旁新建 `MRR-check-*` 目录，终端显示目录名。用中文文本编辑器或 Markdown 阅读器打开 `review.md`。双击采集还生成 `check.json`。离线分析不会复制或改写原始 JSON。失败时不得使用残留的不完整文件。

### 分级与处置

以下为本地复核优先级，取命中项中的最高等级。证据缺口单独列出。未经现场确认，命中规则不能直接认定为泄露或授权已生效。

| 等级 | 主要条件 | 操作 |
|---|---|---|
| 高 | 日志风险规则命中、注销 5xx、无时间戳许可开启，或启动许可、档案袋与开发者 API 开关同时开启 | 暂停退役，优先核查并保全审计，复测后再切换 |
| 中 | 有旧入口或候选流量、注销跳转或拒绝、兼容例外、网关偏差或证据不足 | 确认来源、补齐证据并安排迁移。默认跳过数据库会提示证据不足 |
| 低 | 标准证据齐备且未命中上述条件 | 继续覆盖完整业务周期，仍需人工核准 |

报告按入口列出 HTTP 各状态段、建议替代方式及验收清单。开发者 API、无时间戳查询和旧档案袋分别核实依赖。保留正式 Ticket 与注销接口。工具不会自动关闭任何功能。

### 命令行等价操作

在工具目录打开 PowerShell 后任选一条。输出父目录必须已经存在。仅在已授权并按下文准备数据库连接后，才可在第一条命令末尾追加 `--psql` 和客户端绝对路径。

```powershell
& "$env:JAVA_HOME\bin\java.exe" --source 21 .\ExternalAccessCheck.java --run 'C:\MRR' .
& "$env:JAVA_HOME\bin\java.exe" --source 21 .\ExternalAccessCheck.java --analyze '.\check.json' .
```

支持原版工具的 schemaVersion 1 平面 JSON，UTF-8 可带 BOM，最大 64 KiB。拒绝未知版本、重复或缺失字段、额外字段、不支持的转义及不一致的关键计数。不会复述输入内容。请勿拖入日志、配置或人工拼接的数据。格式校验无法证明报告真实性。

## 仅采集 JSON 的原有命令（Windows PowerShell 5.1）

1. 使用可信离线包中的 `deploy\windows` 或解压后的便携目录。保留 `ExternalAccessCheck.java` 和同级 `templates`，放在安装目录之外。不要用待查服务器上的模板替换基准。使用有相应读取权限的账号和已安装的 JDK 21。
2. 切换到工具目录，下面以标准安装目录为例。报告保存在当前工具目录，使用新文件名防止覆盖。请事先限制该目录的访问权限。

```powershell
$root = 'C:\MRR'
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
$options = @()
$report = 'external-check-' + (Get-Date -Format 'yyyyMMdd-HHmmss') + '.json'
$result = & $java --source 21 .\ExternalAccessCheck.java $root @options
if ($LASTEXITCODE -ne 0) { throw '检查未完成，请核对 JDK、工具目录和安装路径' }
$data = ($result -join "`n") | ConvertFrom-Json -ErrorAction Stop
$result | Out-File -FilePath $report -NoClobber -Encoding utf8
$data | Select-Object partial,privacyReview,compatibilityReview,legacyReview,countsIncomplete,liveProcess
```

直接运行 Java 命令只向标准输出发送 JSON。退出码 0 表示已生成报告。工具参数或根目录无效返回 2，JDK 启动失败也可能返回其他非零值。不要将标准错误、命令行、现场配置或日志附到报告。报告含调用量、时间范围和安全状态，按院方规定保管。

### 可选的本机 PostgreSQL 开关核查

默认不连接数据库。如已获院内授权，在新的 PowerShell 会话中将上例的 `$options = @()` 替换为下方设置。只使用已核实的本机 app 模式、院方配置的专用只读角色和可信 PostgreSQL 16 客户端。示例库名和角色须按现场替换。凭据使用受限的 pgpass 文件，禁止在命令行写密码。

```powershell
$env:PGDATABASE = 'imgapi'
$env:PGUSER = 'mrr_settings_reader'
$env:PGPORT = '5432'
$options = @('--psql', 'C:\Program Files\PostgreSQL\16\bin\psql.exe')
```

工具固定连接 127.0.0.1，禁用启动文件及交互密码，使用 READ ONLY 事务并回滚。仅需连接库、使用 app 模式和读取 `app.mr_system_settings` 的 `setting_key`、`setting_value` 权限。仅返回三个开关或名单摘要，不读取患者表。连接和语句各限 3 秒，锁等待 1 秒。跨主机、身份不明或权限不足时保留 UNKNOWN，不能为检查扩大业务权限。

## 先看哪些字段

| 字段 | 含义与处理 |
|---|---|
| checkedUtc、partial | UTC 检查时间。partial 为 true 时证据不全。默认未查数据库也会出现。即使为 false 也需现场确认。 |
| privacyReview、unsafeLogging | 命中风险指令或日志样本时优先核对。检查原始请求、参数、Cookie、来源头、身份字段、详细错误日志及访问日志关闭等。只记录命中行数。 |
| nginxTemplate、configMissing、configDrift | MATCH 表示标准配置及受管片段比对符合预期。检查 nginx.conf、proxy、security-headers、两种 frontend-mode、维护模式及 mime.types 外形。注释或格式差异也可能产生 DRIFT。UNKNOWN 表示读取或基准不完整。额外 include 不会被执行或跟随。 |
| gatewayArguments、liveProcess | 对照 WinSW 网关参数、PID、程序路径、启动时间和可读参数。ARGS_MATCH 表示进程参数匹配。EXE_ONLY 表示仅确认程序。FILES_NEWER 可能是重载或尚未加载，MISMATCH、ARGS_DIFFER、DRIFT、UNKNOWN 均需复核服务和最近重载证据。 |
| compatibilityReview、startupAllowed、legacyEncryption | 核对 application-prod.properties 中的 mrr.developer-mode.allowed 和 aes.id-card-query.legacy-encrypt-id-enabled。DEFAULT_OFF 表示文件未声明且代码默认关闭。wrapperOverrides 为 REVIEW 时检查后端 WinSW 覆盖。工具不读取 secrets，不推断环境、额外导入、缓存或 JVM 最终取值。 |
| databaseRequested、databaseMode、databaseApi、allowedSources | 依次表示是否请求查询、developerModeEnabled、developerModeApiAccessEnabled、developerModeAllowedSources。名单仅区分空、已配置、缺失时默认回环。已配置不保证规则有效。兼容访问还依赖启动许可、真实来源和接口范围，开发者 API 开关单独复核。 |
| legacyReview、countsIncomplete | 前者标记旧入口或候选入口有调用。后者表示统计存在缺口。均不得用于自动批准退役。 |

**生效范围** 只读检查无法直接读取 Nginx 内存中的完整配置。现场仍须核对服务实际入口、最近成功重载、非标准 include、上级代理及采集器。发现隐私风险时限制日志访问，按院内流程核对并保全历史证据，勿直接删除。

## 调用统计与隐私检查

仅用 `logs/nginx/access-audit.jsonl` 及其归档计数，按 HTTP 方法、固定路由和 1xx 至 5xx 分组。例如 `legacyEncrypted_4xx` 是无时间戳 GET 的 HTTP 拒绝数，不能推断具体业务码。普通 access.log 和 error.log 只检查隐私，不参与调用计数。

| 前缀 | 统计口径 |
|---|---|
| legacyEncrypted、timestampEncrypted | GET getBAHByEncryptIDLegacy、getBAHByEncryptID |
| searchPath、patientPath | GET getBAHByID 路径参数、patients/idcard 路径参数 |
| patientList、patientExport | GET 患者列表和 Excel 导出，无法判断是否使用身份证筛选 |
| idCardPageCandidate | GET 身份证页面候选。脱敏分类可能同时包括表单首页和旧深链 |
| logout | 外部调阅 POST 注销。关注 5xx，结合应用审计核对重试结果 |

检查当前文件及各自最新 31 个标准时间戳 gzip 归档，每类按解压后 32 MiB 封顶，从当前文件开头依次读取。单行超过 32 KiB 跳过。超大当前文件可能没有覆盖最新请求。若同类目录项超过 4096，只对枚举到的前 4097 项排序。文件名异常、损坏、权限不足、轮转期间读取及中断都可能影响计数。建议避开轮转窗口。

- firstUtcDay、lastUtcDay 和 auditRows 给出可解析记录的日期边界和数量，不保证时段连续。以标准扁平 JSON 为准，含转义、重复键或不支持格式的行可能跳过。
- filesRead、fileErrors、invalidRows、truncated 分别反映读取文件、文件异常、无效或超长行及截断情况。ambiguousRoutes 表示通配或省略路由，包含日常流量，无法归属到具体旧接口。
- auditPrivacyLines、accessPrivacyLines、errorPrivacyLines 按文件类型汇总，每行至多计一次。未识别路径会保守提示。privacyLines 为零只表示已扫描内容没有命中规则。来源 IP 仍需保护。
- 旧版配置、直连后端、多节点和重复归档都可能影响结果。HTTP 成功不等于业务成功。退役前还须结合应用审计、厂商清单及覆盖低频任务的完整业务周期复核。

停止使用时移除独立工具目录前先按制度归档报告。无需变更服务、数据库、兼容开关或现场配置。
