# 第四阶段现场验收执行包

日期为 2026-12-31。本阶段把现场验收所需的只读检查、HIS 联调探针和真实打印机取证流程整理成可核对的执行包。执行包不包含凭据、Cookie、病案数据、数据库备份或本机测试日志。

## 交付物

在仓库根目录执行：

```bash
cd "$(git rev-parse --show-toplevel)"
python3 scripts/build_field_acceptance_package.py --output "${MRR_WORK:?请设置仓库外的临时目录}/field-acceptance"
```

生成目录和压缩包：

```text
MRR-第四阶段现场验收执行包-20261231/
MRR-第四阶段现场验收执行包-20261231.zip
```

目录内的 `MANIFEST.json` 记录来源 Git SHA、文件大小和 SHA-256。复制到现场前由交接双方对压缩包和清单做一次摘要核对。现场证据写入院内受控目录，不回填仓库或普通工单。

## 执行顺序

### 1. 版本和副本登记

复制 `docs/hospital-replica-acceptance-record.md` 到院内受控目录，填写验收编号、版本、Git SHA、制品摘要、数据库迁移上限、脱敏副本范围、性能预算、负责人和证据保管位置。副本必须获得书面授权并与生产数据隔离。

### 2. Windows Server 2022 只读验收

在获准的 Windows Server 2022 主机以管理员 PowerShell 执行。脚本只读取操作系统、PowerShell、目标目录、磁盘空间、`MRR-Backend` 和 `MRR-Gateway` 服务状态。脚本不会安装、启动、停止、迁移或修改服务。

```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
.\scripts\windows-server2022-acceptance.ps1 `
  -MrrRoot 'C:\MRR' `
  -OutputDirectory 'C:\MRR-Acceptance\windows-server2022' `
  -BaseUrl 'http://127.0.0.1' -HttpProbe
```

`windows-server2022-acceptance.json` 中所有检查为 `PASS` 才能记录为脚本通过。`BLOCKED` 表示环境不符或材料缺失，`PENDING` 表示需要现场复核。Windows 脚本在本机 macOS 上不能执行，必须在目标 Windows 主机取得原始 JSON。

### 3. 真实 HIS 联调

探针从环境变量读取配置，Secret 不进入命令行。环境变量只在获准的 HIS 联调主机临时会话中设置，联调结束后清除。`MRR_HIS_EXTERNAL_USER_ID`、`MRR_HIS_BAH` 和可选的 `MRR_HIS_SJH` 必须使用已批准的合成或等量脱敏测试对象。

```powershell
$env:MRR_HIS_BASE_URL = 'https://mrr.example.internal'
$env:MRR_HIS_CLIENT_ID = 'his-system'
$env:MRR_HIS_HMAC_SECRET = '<由院内 Secret Manager 注入>'
$env:MRR_HIS_EXTERNAL_USER_ID = '<已批准测试用户>'
$env:MRR_HIS_BAH = '<已批准测试病案号>'
$env:MRR_HIS_SJH = '<已批准测试上架号>'
$env:MRR_HIS_ALLOW_DOWNLOAD = 'false'
python scripts\his_integration_probe.py --timeout 30 --evidence C:\MRR-Acceptance\his\his-probe.json
Remove-Item Env:MRR_HIS_HMAC_SECRET,Env:MRR_HIS_EXTERNAL_USER_ID,Env:MRR_HIS_BAH,Env:MRR_HIS_SJH
```

探针覆盖签票、票据单次消费、会话上下文、影像清单、单张影像、可选 ZIP、登出、登出后拒绝和错签名拒绝。报告只写入状态码、请求号、耗时、字节数和内容摘要，不写入票据、Cookie、Secret、完整 URL 或病案标识。没有可用影像时状态保持 `BLOCKED`，不能把空数据写成通过。

现场必须额外核对 HIS 侧日志、反向代理转发头、时钟偏差、退出通知和 IP 白名单。探针通过只证明应用契约在该测试对象上闭环，不能替代医院对业务身份和数据范围的签字。

### 4. 真实打印机验证

先盘点队列，再在批准的测试窗口提交纯文本合成页。执行包内的 `fixtures/mrr-printer-synthetic.txt` 不含业务数据。

```powershell
.\scripts\windows-printer-acceptance.ps1 `
  -PrinterName '院内指定打印机名称' `
  -Fixture '.\fixtures\mrr-printer-synthetic.txt' `
  -OutputDirectory 'C:\MRR-Acceptance\printer' `
  -SendTestPage
```

`printer-acceptance.json` 会保留提交前后的队列快照。队列提交只代表 Windows 接收了作业，不能代表实际出纸。现场负责人必须检查纸张、方向、页数、顺序、病案标识隔离、重复出纸和驱动版本，并填写人工证据编号与复核人后，才能在同一份脚本上再次运行：

```powershell
.\scripts\windows-printer-acceptance.ps1 `
  -PrinterName '院内指定打印机名称' `
  -OutputDirectory 'C:\MRR-Acceptance\printer' `
  -ManualEvidenceId '院内照片或签收编号' `
  -ManualVerifiedBy '复核人姓名或工号'
```

脚本不取消、清理或重排现场队列。发现跨病案出纸、重复出纸、换档后仍送印或人工证据无法回查时，立即停止放行并保留队列编号和原始日志。

## 状态和放行规则

| 状态 | 含义 | 处理 |
|---|---|---|
| `PASS` | 脚本定义的检查和现场证据均满足 | 由验收负责人签字后进入矩阵 |
| `PENDING` | 需要人工确认或补充现场材料 | 保持阻塞，不得写成通过 |
| `BLOCKED` | 环境、数据授权或前置条件不满足 | 不继续扩大测试范围 |
| `FAIL` | 已观察到不符合项 | 保留请求号和日志，走缺陷与回退流程 |

## 本机验证结果

在 macOS 隔离环境已完成：

- HIS 探针 5 项单元测试，包含 HMAC、脱敏、签票重放、登出后拒绝和缺影像阻塞；伪 HTTP 服务端到端链路通过。
- 执行包 2 项清单与 SHA-256 测试通过。
- Windows Server 2022 和真实打印机脚本的静态契约测试通过，确认只读边界、服务检查、队列快照和人工证据要求。
- 第三阶段后端全量和现场前专项验证保持既有基线。阶段三范围为 76 项通过，0 失败，0 跳过。真实 Windows、HIS 和实体打印机尚未连接。

本机没有 Windows Server 2022、真实 HIS、等量脱敏副本或实体打印机。上述现场项目保持待验，不能据此签发医院验收结论。
