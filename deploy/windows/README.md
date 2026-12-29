# MRR Windows 原生部署运维

本目录提供面向单台 Windows Server 的 MRR 部署方案。生产服务器只需要预装 PostgreSQL 和 JDK；Nginx 与 WinSW 已固定版本并包含在 MRR Windows 离线包中，不需要安装 Node.js、pnpm、Maven，也不执行 `git pull`。

可选 OCR 使用单独的不可变离线运行时包；部署、校验与关闭步骤见 [OCR Windows 交付说明](../../backend-repo/docs/ocr-windows-release.md)。未安装或未启用 OCR 不影响影像调阅。

现场核查请使用[外部调阅只读检查工具](external-access-check.md)，解压后双击 `MRR-External-Check.cmd` 生成 JSON 和中文复核清单，或拖入已有脱敏 JSON 离线分析。

## 组成

- **MRR-Backend**：Spring Boot JAR，由 WinSW 注册为 Windows 服务；
- **MRR-Gateway**：Nginx，由 WinSW 注册为 Windows 服务；
- **mrrctl.ps1**：状态、启停、维护、部署、版本和回滚入口；
- **MRR 一键管理中心**：双击运行的 Windows 图形化管理入口，复用受控脚本执行操作；
- **不可变发布目录**：`releases/current/previous`；
- **外置配置**：普通配置和敏感配置与发布包分离；
- **运行识别**：发布 manifest 与 `/actuator/info` 双重核对产品版本和 Git Commit。

## 服务器准备

建议使用：

- Windows Server 2019 或更高版本；
- PowerShell 5.1 或 PowerShell 7；
- JDK 21；
- PostgreSQL 16；
Nginx for Windows 与 WinSW 由发布工作流下载、记录版本和 SHA256，并随离线 ZIP 交付，无需在服务器上单独准备。

## 单实例及独占恢复契约

- 同一生产数据库、任务队列与导出临时目录只允许一套 MRR 后端实例。禁止在旧 WinSW 服务运行时手工启动另一个 JAR，也不支持多个主机共享这些资源执行任务。
- 重启、更新和恢复前先开启维护模式并停止入口新请求；等待正在执行的操作结束，确认旧后端进程及工作者实际退出，再启动唯一的新实例。服务状态、进程及任务状态任一未知，保持维护，不自动接管。
- 导出启动恢复可能将处理中任务重新置为待领取；必须先确认旧工作者已停止并保持临时目录独占。恢复后复核所有者授权、任务终态、文件摘要及下载访问；不手工改写成功状态。
- OSS 迁移恢复默认关闭（`app.migration.recover-on-startup=false`）。仅在已批准的独占维护窗口、全部迁移工作者及外部存储写入停止并核验备份后，按[独占维护恢复流程](../../docs/backend/migration-maintenance-batch13.md)临时启用；完成后关闭。数据库锁不能证明外部写入已结束。
- 不支持自动跨实例接管，不使用数据库锁冒充对象存储租约。无法证明独占或提交结果未知时停止恢复并保留记录、文件与对象，交由授权运维复核。
- 发布验收需记录服务/进程退出证据、独占性、恢复前后任务摘要、未知写入处理和操作者确认；本地测试不能代替医院现场签字。

## 首次安装

### 单文件图形化入口

已有业务时先打开「运行概览」。数据库异常走「故障排查」，误删数据走「备份与恢复 → 按时间恢复」。[按时间恢复操作与限制](../windows-manager/README.md#0150-诊断与按时间恢复)只适用于受管本机物理全量和配套日志。核实临时副本后停止，不覆盖业务库。配置恢复在「设置与升级 → 配置历史」。

0.15.0 的 Wails 管理器支持全新安装自定义端口和[已安装实例更换端口](../windows-manager/README.md#已安装实例更换端口)。通过「设置与升级 → 更换端口」联动修改，恢复访问前可还原。下文示例为默认值。使用自定义端口时请核实实际网址、健康地址和外部监控。随包原始脚本仍按默认值设计，使用安装目录 ops 下与本实例匹配的工具。详见[首装端口怎么选](../windows-manager/README.md#首装端口怎么选)。

0.15.0 已有 MRR 请先载入原目录，进入「设置与升级 → 数据库管理」检查主库，单独授权后在「备份与恢复 → 本机备份计划」设置。**有业务数据不要重装。** 仅全新服务器可选离线新建 PostgreSQL 16，JDK 21 和可信业务包仍需准备。详见[接入已有数据库](../windows-manager/README.md#0140-接入已有数据库)。

0.15.0 可在独立 Windows 备份机打开「备份与恢复 → 其他备份方式 → 异机备份」。首次立即全量，随后按周压缩备份并持续接收日志。使用前须由 DBA 核实专用集群、证书、复制权限和隔离恢复。默认关闭，滚动清理需单独选择。详见[物理备份与 WAL](../windows-manager/README.md#0140-异机物理备份与持续-wal)。

0.15.0 服务器在「备份与恢复 → 其他备份方式 → 定时导出单库」选择每天或每周。可选滚动保留最近 1 至 52 份，只在新归档成功并核验后清理原先已加入轮换的旧副本。另一台常开 Windows 电脑使用同一个 EXE，经「故障排查 → 网页打不开」确认院内网址后可启用异机故障提醒。两项默认关闭，请在隔离环境先试一次备份和恢复、提醒与业务验收。详见[定时备份和异机提醒](../windows-manager/README.md#0140-定时备份和异机提醒)。

0.15.0 可在「设置与升级 → 巡检与提醒」手动启用本机双计划任务。默认只检查本机，须另行授权影像、只读数据库及院方阈值。核对采集与提醒心跳后，完成关窗、锁屏、无人登录和重连演练。停用或更新固定副本前安排人工巡查。详见[关窗值守与值班交接](../windows-manager/README.md#关窗值守与值班交接)。

使用 0.15.0 管理器时，故障可先在「故障恢复」核实单项服务。在线停机前通过专用只读账号检查任务。数据库备份、校验及隔离演练可使用管理器核实后释放的 PostgreSQL 16 本机工具。详见[数据库运维准备](../windows-manager/README.md#业务任务和数据库备份的准备)。配置保存和恢复后需先由管理员单独重启核实，再升级。升级完成后入口保持维护，验收后请手动恢复访问。升级核对和恢复范围见[操作说明](../windows-manager/README.md)。下文脚本各自遵循原有流程。

Windows Server 2022 x64 桌面版可直接断网首启。WebView2 x64 完整安装程序已内嵌在管理器中，缺失或版本不兼容时经管理员授权后自动离线安装。已兼容则跳过。核对完整发布包的外部 SHA-256 后解压，保留原 ZIP。双击包根目录的 `MRR-Manager.exe`，以管理员身份打开。载入尚不存在的本机 NTFS 目录，在「检查与诊断」执行首装预检，可预览后另存脱敏 TXT。在「安装与部署」中选择原 ZIP，通过预检后点击「填写首装配置」。填写 JDK 21 和影像信息，选择离线新建或使用专用 PostgreSQL 16 空库，可先点「验证数据库」并确认只读检查，核对摘要和备份后点击「一键安装」。程序执行首次部署、数据库迁移和服务启动。已有数据、旧服务或遗留密钥需按原有升级或迁移规程处理。

已有受管实例可在「配置管理」里按用途搜索，直接点值或「编辑」暂存修改，核对后自动备份并保存。安排维护窗口重启，逐项验收前无法升级。管理员可在「操作记录」筛选本机历史，预览并另存脱敏 TXT。详见包根目录 `MRR-Manager-README.md` 或[管理器说明](../windows-manager/README.md)。在完成 Windows 隔离验收和院方批准前仅用于测试。

### 原脚本入口

以管理员身份运行 PowerShell：

```powershell
Set-ExecutionPolicy -Scope Process Bypass

.\deploy\windows\install.ps1 `
  -Root C:\MRR `
  -JavaHome 'C:\Program Files\Java\jdk-21'
```

安装脚本会创建目录、复制配置模板、保护敏感配置目录、安装后端和网关服务并校验 Nginx。首次安装不会自动启动业务服务。

首次安装会在受限的 `secrets/initial-admin-password.txt` 生成随机临时口令，并在受限配置中记录文件位置。首次启动完成数据库迁移后，仅当 `br_admin` 仍是被禁用的公开种子凭据时，系统才使用该口令初始化账号并记录系统审计；已有改密账号不会覆盖。由授权管理员在受控本机查看文件，以 `br_admin` 登录并立即按提示修改密码，确认新密码可用后安全删除该文件。不要把文件、口令或截图放入工单、聊天、日志或备份之外的共享目录。

其它仍使用公开种子凭据的账号会被禁用原口令并使旧令牌失效，需由管理员按需重置；已改密的账号不受影响。升级前核对备份与可用管理员：若原环境仍依赖公开种子口令，先安排维护窗口和[管理员恢复流程](../../docs/engineering/admin-password-recovery.md)，不要假定升级后旧口令仍可使用。重复安装不会重新生成或覆盖已有口令；首次安装若中断后文件不完整，须安全检查后重新处理，不启动业务服务。

## 一键管理中心

安装完成后，直接双击：

```text
C:\MRR\ops\MRR-管理中心.cmd
```

若解压或文件系统不支持中文文件名，也可以运行 `C:\MRR\ops\MRR-Manager.cmd`。两个入口指向同一个管理程序。

程序会自动请求管理员权限，并集中展示产品版本、后端服务、Nginx 网关、健康状态、维护模式和磁盘空间。可执行：

- 一键启动、停止和重启全部服务；
- 开启维护模式与恢复正常访问；
- 选择受管理 ZIP 执行部署；
- 查看版本列表和执行系统诊断；
- 检查或平滑重载 Nginx；
- 打开系统首页、日志、配置和发布包目录。

所有服务、维护和部署操作仍由 `mrrctl.ps1` 或 `nginxctl.ps1` 执行，管理中心不绕过发布基线、健康检查、构建身份或 SHA-256 校验。

## Windows 脚本编码约定

为兼容 Windows Server 2019 自带的 Windows PowerShell 5.1：

- `deploy/windows/**/*.ps1` 必须使用 **UTF-8 with BOM**，否则 PowerShell 5.1 会按系统 ANSI 代码页解释中文字符串和文件名；
- `deploy/windows/*.cmd` 必须使用 **UTF-8 without BOM**，避免 BOM 被 `cmd.exe` 当作首条命令的一部分；
- CMD 入口必须先执行 `chcp 65001`，再输出或解析中文内容；
- `mrr-manager.ps1 -SelfTest` 用于在 Windows PowerShell 5.1 下无界面验证程序集、中文文本和控制脚本路径。

该约定由 Python 防回归测试和 `windows-latest` 门禁共同检查。

## 配置

普通配置：

```text
C:\MRR\config\application-prod.properties
```

敏感配置：

```text
C:\MRR\secrets\application-secrets.properties
```

至少配置：

- PostgreSQL 地址、账号和密码；
- JWT 与 AES 密钥；
- 外部系统 HMAC Client 和 Secret；
- 图片目录、图片服务地址和凭据；
- OSS 凭据（使用 OSS 时）。

不要把服务器上的敏感配置复制回 Git 仓库。

发布包中的 `manifest.json` 会声明 `configuration.schemaVersion`。升级时若该值变化，必须先比较新版配置模板并补充配置。

## 开发代理与生产请求

开发环境由 Vite 提供 `/proxy`：

```text
浏览器 http://localhost:9200/proxy/api/...
    → Vite
    → http://localhost:18045/api/...
```

生产环境不运行 Vite，也不提供 `/proxy`。Nginx 同源转发：

```text
浏览器 http://服务器地址/api/...
    → Nginx :80
    → Spring Boot 127.0.0.1:18045
```

生产前端必须使用 `.env.production` 构建：

```properties
VITE_APP_API_BASEURL=/
VITE_APP_DEMO_MODE=false
VITE_BUILD_MOCK=false
```

如果生产环境请求仍包含 `/proxy/api/...`，说明发布包使用了错误的前端构建产物。

## 唯一产品版本

MRR 产品版本只由仓库根目录 `VERSION` 决定，内容是不带 `v` 前缀的 SemVer：

```text
0.4.0
```

对应关系：

```text
VERSION            0.4.0
Git Tag            v0.4.0
GitHub Release     MRR v0.4.0
Windows ZIP        MRR-v0.4.0.zip
发布目录           v0.4.0-<short-commit>
```

PR 验证包会追加短 Commit，例如：

```text
MRR-v0.4.0-abcdef12.zip
```

## 受管理发布包

从本基线开始，`mrrctl.ps1` 只把包含以下文件的 ZIP 视为受管理发布包：

```text
backend/mrr-backend.jar
frontend/index.html
docs/user/
docs/internal/
deploy/windows/
runtime/nginx/
runtime/winsw/
runtime/versions.json
runtime/SHA256SUMS
VERSION
release-baseline.json
manifest.json
SHA256SUMS
release-notes.md
```

基线建立前生成的旧格式 ZIP 缺少版本清单和兼容性声明，**不能直接作为 `mrrctl rollback` 的目标**。需要回到旧版本时，应先按数据库备份恢复和人工部署流程处理，不能绕过发布基线冒险切换旧 JAR。

`manifest.json` 示例：

```json
{
  "manifestSchemaVersion": 1,
  "productVersion": "0.4.0",
  "gitCommit": "abcdef1234567890abcdef1234567890abcdef12",
  "buildTime": "2026-07-19T12:30:00Z",
  "database": {
    "minimumCompatibleMigration": "20260715113552",
    "maximumCompatibleMigration": "20260719174500",
    "backwardCompatibleWithPreviousApplication": false
  },
  "applicationRollback": {
    "allowed": false,
    "reason": "当前版本不允许仅切回旧应用的原因"
  },
  "configuration": {
    "schemaVersion": 1
  }
}
```

## 发布前校验

在构建机仓库根目录执行：

```bash
python scripts/release_baseline.py validate
```

该命令检查：

- `VERSION` 是否为 SemVer；
- Maven `revision` 是否与 `VERSION` 一致；
- Flyway 正式迁移命名和版本是否有效；
- manifest 数据库最低、最高迁移是否存在；
- 最高兼容迁移是否为当前最新正式迁移；
- 回滚和配置结构声明是否完整。

GitHub Actions 还会检查：

- Tag 是否严格等于 `v<VERSION>`；
- 后端 JAR 中 `build.version` 和 Git SHA；
- 前端产物中的产品版本和 Git SHA；
- 两个文档站点的产品版本；
- ZIP 内 manifest 和 SHA256 清单。

## 运维命令

```powershell
$ctl = 'C:\MRR\ops\mrrctl.ps1'

# 状态与诊断
& $ctl status
& $ctl doctor

# 服务控制
& $ctl start all
& $ctl stop backend
& $ctl restart all

# 维护模式
& $ctl maintenance on -Message '系统升级中，请稍后再试。'
& $ctl maintenance off

# 独立 Nginx 控制器
$nginx = 'C:\MRR\ops\nginxctl.ps1'
& $nginx status
& $nginx start
& $nginx test
& $nginx reload
& $nginx pause -Message '系统升级中，请稍后再试。'
& $nginx resume
& $nginx restart
& $nginx stop

# 也可使用 CMD 入口
C:\MRR\ops\nginx-control.cmd status

# 版本信息
& $ctl version
& $ctl versions

# 部署当前受管理发布包
& $ctl deploy C:\MRR\packages\MRR-v0.4.0.zip

# 只回滚到 previous 指向的另一份受管理发布包
& $ctl rollback previous

# 仅在数据库已经人工恢复或确认兼容时强制执行受管理包回滚
& $ctl rollback previous -Force

# 日志
& $ctl logs backend -Tail 300
& $ctl logs backend-service -Tail 300
& $ctl logs gateway -Tail 300
```

`-Force` 只跳过当前 manifest 的回滚许可判断，不会让旧格式 ZIP 变成受管理发布包。

## 入口日志轮转

`install.ps1` 会复制 `ops\rotate-nginx-logs.ps1` 并注册计划任务 `MRR-Nginx-Log-Rotation`（每日 03:20，以 SYSTEM 运行）：

- 轮转 `logs\nginx\access.log`、`logs\nginx\access-audit.jsonl`、`logs\nginx\error.log`；
- Windows 上的 Nginx 持有日志句柄，脚本会短暂停止 `MRR-Gateway`（通常 1-3 秒），把日志移入 `logs\nginx\archive` 后立即重新启动，再压缩为 `.gz`；
- 默认保留 30 天、归档总量不超过 2 GB，可用 `-RetentionDays` 与 `-MaxArchiveBytes` 调整；
- 运行记录写入 `logs\service\nginx-log-rotate.log`。

手动执行：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File C:\MRR\ops\rotate-nginx-logs.ps1 -Root C:\MRR
```

已部署但未重新运行 `install.ps1` 的服务器，可从发布包复制 `deploy\windows\rotate-nginx-logs.ps1` 到 `C:\MRR\ops\` 后，按 `install.ps1` 中相同的固定动作注册同名计划任务。任务动作只能是安装目录内的固定脚本与 `-Root` 参数，且脚本与 `ops` 目录不得允许不受信任账号写入。

## 部署过程

`mrrctl deploy` 执行：

1. 解压发布包；
2. 校验必需文件、manifest 结构、`VERSION` 一致性和 SHA256；
3. 创建不可变发布目录；
4. 开启维护模式；
5. 停止后端；
6. 切换 `current`，保留 `previous`；
7. 启动后端并等待 `/actuator/health`；
8. 读取 `/actuator/info`，核对运行版本和 Git Commit；
9. 重新加载 Nginx 并关闭维护模式；
10. 清理超出保留数量且未被 `current/previous` 引用的旧目录。

默认保留最近 5 个版本，可用 `-KeepReleases` 调整。

## 回滚规则

`applicationRollback.allowed` 是是否可以只切换应用文件的最终判断：

- `true`：仍需确认目标受管理旧版本在数据库兼容范围内；
- `false`：普通回滚被拒绝，必须先恢复数据库或完成专项兼容处理；
- `-Force`：仅用于已经人工完成数据库恢复或明确确认兼容的受管理发布包。

`database.backwardCompatibleWithPreviousApplication=false` 表示升级后的数据库尚未通过上一应用版本兼容演练，不应直接切回旧 JAR。

如果新版本部署后健康检查失败：

- manifest 允许应用回滚时，脚本可恢复原受管理应用版本；
- manifest 禁止应用回滚时，脚本保持维护模式，不会冒险启动可能不兼容的旧应用。

Flyway 不自动降级。应用回滚从来不等于数据库回滚。

## 运行身份核对

后端管理端口仅监听本机：

```text
http://127.0.0.1:18046/actuator/health
http://127.0.0.1:18046/actuator/info
```

`/actuator/info` 至少应包含：

```json
{
  "build": {
    "version": "0.4.0"
  },
  "git": {
    "commit": {
      "id": "abcdef1234567890abcdef1234567890abcdef12"
    }
  }
}
```

该版本和 Commit 必须与当前发布目录中的 `manifest.json` 完全一致。`mrrctl deploy` 和 `rollback` 会自动执行此检查。

## 维护模式

MRR 不使用系统工具挂起 Java 或 Nginx 进程。`nginxctl.ps1 pause` 表示开启维护模式：Nginx 保持运行并返回 503 维护页，后端可完成已经进入的请求，本机 Actuator 仍保持可访问；`resume` 恢复正常流量。

## 目录结构

```text
C:\MRR
├─ config
├─ secrets
├─ releases
├─ current       -> releases\vX.Y.Z-commit
├─ previous      -> releases\vX.Y.Z-commit
├─ packages
├─ staging
├─ logs
├─ runtime\nginx
├─ backups
├─ shared
├─ state
└─ ops
```

## 常见故障

### 开发登录返回 403 Invalid CORS request

完全停止并重新启动 Vite，确认请求地址是：

```text
http://localhost:9200/proxy/api/v1/auth/login
```

该问题发生在开发代理层，不等于账号无权限。

### 生产环境仍请求 `/proxy`

使用 `.env.production` 删除旧 `dist` 后重新构建，并清理浏览器缓存。

### API 返回 502

检查后端是否监听：

```text
127.0.0.1:18045
```

### 后端服务存在但健康检查失败

```powershell
Get-Service MRR-Backend
Get-Content C:\MRR\logs\backend\img-api.log -Tail 300
C:\MRR\ops\mrrctl.ps1 doctor
```

重点检查数据库连接、Flyway、密钥、图片目录和端口占用。

### 发布失败且 manifest 禁止自动恢复旧应用

保持维护模式，不要反复切换版本。先判断数据库迁移是否已经执行，按发布前备份或专项兼容方案处理后，再决定是否对受管理包使用 `-Force`。

更多版本治理规则见 `vitepress-doc/internal/release.md`。


### 可选：从网页申请重启后端

默认关闭。不改变现有 `mrrctl.ps1 restart backend` 运维方式。只有确认单实例部署、运维脚本和配置目录仅受信任管理员可写、服务账户能查询和运行固定任务后，才在维护窗口执行：

```powershell
.\install-web-restart-task.ps1 -Root C:\MRR
```

脚本仅注册按需任务，不运行任务，不修改服务账户或 ACL。运维确认任务动作是固定的 `mrrctl.ps1 restart backend` 后，在服务器配置设置 `mrr.backend.restart.enabled=true` 并手工重启一次后端。不要给予 Java 服务账号任意任务创建、修改或管理员权限；按需任务的 ACL 应仅授权固定服务身份查询/运行，不能修改动作。若任务以 SYSTEM 运行，必须确保 ops/mrrctl.ps1、其依赖以及配置/发布目录均不允许不受信任账号写入。非 Windows 环境不可用。

网页申请需管理员再次输入密码；新写请求被拒绝，已有写请求或关键持久任务存在时拒绝重启。审计记录只表示已授权申请，不表示重启成功。前端通过新进程 bootId 与 OSS 配置状态确认恢复。若触发结果未知，禁止自动重复发送，运维检查任务计划程序历史及服务状态；若维护模式仍开启，按既有 mrrctl 恢复流程处理。若需撤回功能，关闭配置、检查任务不在运行并手工重启；可由管理员删除固定任务。真实 Windows 权限、停止/启动与健康检查必须在隔离环境验收后才允许生产启用。

OSS 隔离能力检测的测试桶应由运维在私有存储中单独创建。正式配置默认不设置 `mrr.oss.probe.test-bucket`，即禁用写入检测；需要时在服务器本地配置设置，不能与正式 Bucket 相同。重启模块继续保持默认关闭，不纳入本次生产启用。具体安全边界见 OSS 生产就绪专项记录。
