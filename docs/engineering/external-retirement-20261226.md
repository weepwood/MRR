# 外部调用入口、注销重试与旧接口退役

2026-12-26 · P1 · [#715](https://github.com/weepwood/MRR/issues/715) · [#350](https://github.com/weepwood/MRR/issues/350) · integration/local-development · 基线 67133546 · 本地修复完成，院内切换待确认

## 入口与去向

API 省略 `/api/v1`。依据[权限矩阵](../backend/api-access-matrix.tsv)、ExternalArchiveController、SearchController、PatientController、路由守卫和[上轮审查](external-access-review-20261226.md)。以下是代码可达入口，院内实际调用量未知。

| 调用方和入口 | 权限与去向 |
|---|---|
| HIS、EMR 后端 POST `integration/archive/tickets` | 保留。校验客户端、签名、时间戳、nonce 和来源 IP。限定病案范围，优先提供明确病案号与上架号组合。身份证选择器停用。GET `integration/archive/status` 仅供具备 `user:manage` 的管理人员核对状态。 |
| 浏览器打开 `/archive/external?ticket=…` | 保留。POST `external/archive/session` 一次兑换，使用 HttpOnly Cookie。进入 `/archive?external=ticket` 时 GET `external/archive/context` 重验。GET 同前缀的 `images`、`image/{id}`、`download` 由服务端限定范围，下载另验授权。免内部 JWT 的路由仍有独立校验。 |
| 浏览器 POST `external/archive/logout` | 保留。正式票据阅读页按 Alt + Shift + X 主动结束调阅，失败后可重试，不注销内部账号。HIS 后端不代管浏览器 Cookie。 |
| 旧系统直开 `/archive` 并传病案参数 | 迁移至票据。开发者兼容模式默认关闭，另受运行开关、真实 IP/CIDR、只读 GET 白名单和审计约束。禁用前核实哪些无令牌请求仍靠兼容放行，不能按全部档案页访问量判断。 |
| GET `search/getBAHByEncryptIDLegacy` 和 `search/getBAHByEncryptID` | 均需 `search:read`。前者无时间戳，默认业务码 410，先清点例外。后者有时间戳，保留到调用方完成迁移。未接入备份旧 V2。 |
| GET `search/getBAHByID/{idCard}`、`patients/idcard/{idCard}`、页面 `/idcard/:idCard` | 分别迁移至同名无路径参数 POST（搜索需 `search:read`，患者需 `record:read`）和 `/idcard` 表单。患者列表与 Excel 查询改用 POST `patients/query`、`patients/export/excel`。详见[身份查询清单](identity-migration-20261225.md)。 |

内部已登录查询继续走权限控制。仅调阅指定影像的外部系统改用票据。仍需返回患者列表的系统要独立确认合法授权及返回字段，不能用影像票据替换查询权限。内部会话绑定的档案链接按[原会话矩阵](archive-link-session-20261224.md)处理。

## 退役顺序与停止条件

1. 先部署日志保护并验证。按系统代号、责任人、版本、入口类别、方法、调用周期、最近成功与拒绝时间、替代入口、验收人、回退负责人建账。仅汇总脱敏计数，覆盖全部入口节点、直连和低频批任务。来源 IP 不能唯一识别调用方，HTTP 200 也可能携带失败业务码。
2. 优先清理无时间戳例外及明文深链。核对 `aes.id-card-query.legacy-encrypt-id-enabled`，已关闭的保持关闭。逐系统切换 POST，核对权限拒绝、结果范围、顺序、分页与导出。发现漏记录或权限变化即停止该批。
3. 分批迁移无令牌档案袋，每批验证票据一次性、跨病案拒绝、下载限制、注销后拒绝，再收窄对应来源。最后关闭运行开关及 `mrr.developer-mode.allowed`。单独评估带时间戳查询的剩余调用，不随档案袋一起切断。
4. 每个入口至少覆盖院方确认的完整业务周期及低频任务。所有调用方签认、旧入口无未解释业务调用、拒绝均可归因、替代路径与回退演练通过后，再单独提案停用并观察。仍有未知来源、遗漏节点或异常拒绝则暂停删除。没有现成开关的接口需单独开发下线响应，不能直接移除控制器。保留审计和历史记录。

## 本地修复和证据

- a4e6e3a0 修复 Windows 模板及开发容器日志。真实本机 Nginx 在模拟上游断开时复现 502，旧错误日志和容器默认访问日志含合成路径、票据或来源页。HTTP 层改为 emerg，Windows 保留进程 warn、固定路由访问日志和结构化审计。代价是常规 HTTP 错误详情减少。按方法、类别、耗时、上游状态和可用请求 ID 定位，不能据此保证所有紧急日志无敏感内容。
- eef365fe 补全显式退出。离开病案页面并替换地址，不等待网络成功。超时或失败只允许主动重试，不重新兑换。前端拦截迟到注销结果，刷新不触发请求也不宣称成功。独立联调脚本在异常后仍尝试退出，同一 Cookie 容器最多再试一次，拒绝跳转、不打印业务响应或查询参数。没有变更数据库、后端协议或现场开关。
- 先复现后修复，AI 自审调用边界、迟到 401、重复提交、日志继承及断言。运行 `python3 -m unittest scripts.tests.test_external_archive_simulator scripts.tests.test_nginx_log_privacy scripts.tests.test_windows_bundled_nginx scripts.tests.test_windows_nginx_log_rotation`，25 项通过。使用回环 HTTP、合成 Cookie、临时目录和本机 Nginx，分别验证上下文失败清理、HTTP 与业务码 503、非 JSON 502、403 不重试、缺少业务码、重试上限及代理故障日志。模板替换端口和运行路径，未运行 Windows 服务或 Docker 镜像。
- 后端 `./mvnw -o -B -ntp -Dtest='ExternalArchive*Test' test` 28 项通过。前端 `pnpm exec vitest run external-archive archive-header session.test.ts` 45 项通过，改动文件 ESLint 和 `pnpm lint:tsc` 通过。`MRR_E2E_PORT=19483 pnpm exec playwright test e2e/external-logout.spec.ts e2e/archive-session-privacy.spec.ts --workers=1` 通过 Chromium Mock 5 项及预热 1 项。未重跑 PostgreSQL、全量 E2E 或发布验收。
- 本地独立回退可在干净开发分支按需执行 `git revert eef365fe` 或 `git revert a4e6e3a0`。前者会失去显式退出，后者会恢复日志泄露风险。现场若异常先暂停相应入口，保留脱敏策略，使用已验证的受限配置恢复，禁止扩大白名单、重启旧授权格式或绕过审计。

## 医院现场单独确认

- **信息科与各厂商** 核实 HIS、EMR、门户、旧客户端、定时任务、直连地址、版本、负责人、停用窗口及回退演练。核对例外开关、来源名单、真实代理跳数及各节点一致性。
- **联调人员** 在隔离验收环境用合成记录验证真实浏览器和嵌入窗口的 Cookie 路径、HTTPS、SameSite、多标签与换人。503 后检查仍可重试，成功后检查清 Cookie、旧会话访问被拒及 SESSION_LOGOUT 审计。共享 Cookie 的其他窗口可能换会话，旧窗口不要继续重试。超时后先确认状态，未能确认时按仍可能有效处理。
- **运维与审计** 按[部署说明](../../vitepress-doc/internal/windows-deployment.md)逐台比对生效配置。安装只补缺失文件。核查上级代理、采集器、错误日志、历史压缩档、访问权限和留存政策。合成验证正常、拒绝、维护、上游中断及超时，检查轮转后仍脱敏且可定位故障。不得直接清除历史审计。

## 现场只读检查工具验收

2026-12-27 · P1 · #715、#350 · 基线 7780fdb3 · [操作说明与字段口径](../../deploy/windows/external-access-check.md)

- 独立 JDK 21 源文件随现有发布目录分发。默认读取标准路径及 PID 进程证据，显式选择 psql 后才查询本机开关。输出仅含固定分类、日期、状态及计数。未调整现有安装和轮转流程。未执行现场命令。
- AI 自审了 Nginx 模板、WinSW 参数、DeveloperModeService、DeveloperApiAccessService、SearchController、SystemSettingMapper 和调用统计。修复了 Cookie 转发误报、HTTP 层重复 warn 漏报、非标准路径漏报和配置漂移时统计缺口未标记的问题。检查前后逐文件比较合成目录文件大小、修改时间和文件集合。
- JDK 21 下设置 MRR_CHECK_PG16_BIN 为本机 PostgreSQL 16 bin 目录，运行 `python3 -m unittest scripts.tests.test_external_access_check scripts.tests.test_nginx_log_privacy scripts.tests.test_windows_bundled_nginx scripts.tests.test_windows_nginx_log_rotation`，33 项通过。包含独立临时 PostgreSQL 角色只读查询、本机 Nginx 故障测试、损坏归档、字段缺失、错误 PID、路径隔离和脱敏断言。便携包解压后在独立目录用合成安装目录生成 JSON，核对模板一致、旧入口 4xx 为 1、隐私命中为 0 及 SHA-256。
- Windows 服务、PowerShell 5.1、进程参数可见性、现场环境覆盖、真实上级代理和重载状态待院内确认。缺失证据不能作为退役批准。停止使用时撤下独立工具，按院方制度保留报告。代码回滚可在干净开发分支 revert 本次独立提交。

## 一键检查与离线分析

2026-12-27 · P1 · #715、#350 · 基线 d0f6182a · [运行与分级说明](../../deploy/windows/external-access-check.md)

- 现有 JDK 21 入口增加 --run 和 --analyze。双击只采集本机文件和进程摘要，拖入既有脱敏报告仅离线读取。每次使用新目录。保留原命令和可选数据库查询，未修改服务、数据库、Nginx 配置或开关。退出成功仅表示生成报告。
- AI 自审覆盖输入字段和计数一致性、分类优先级、兼容开关与退役顺序、输出目录和敏感字段。先验证旧入口不支持报告，再验证高、中、低、仅 4xx、全零、未知证据、超限、重复键、版本不符、只见注销以及重跑不覆盖。规则不能验证证据真实性或院内调用周期。
- 本机 JDK 21、独立 PostgreSQL 16 和合成目录，设置 MRR_CHECK_PG16_BIN 后执行 `python3 -m unittest scripts.tests.test_external_access_check scripts.tests.test_nginx_log_privacy scripts.tests.test_windows_bundled_nginx scripts.tests.test_windows_nginx_log_rotation scripts.tests.test_windows_one_click_manager`。53 项中 51 项通过，既有 Windows ACL 和 CMD 集成 2 项跳过。新增 CMD 入口在 macOS 只检查脚本契约，实际双击和拖放仍待 Windows 验证。解压便携包后已复核旧版合成 JSON，当前合成高风险样本的两种模式报告逐字节一致，SHA-256 校验通过。
- 现场继续核对可信 JDK、目录权限、实际重载、来源范围、全部调用方和回退窗口。停用新入口可继续使用原 JSON 命令，代码可在干净开发分支 revert 本次独立提交。未部署或发布。
