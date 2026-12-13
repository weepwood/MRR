# 病案查询、数据关系与日志排障手册

适用：P1 变更提案 #349。部署边界为 Windows Server、Nginx、Java 21、PostgreSQL 16；下述操作先在合成数据及副本演练。不能以本地测试认定医院“库中有记录但查询为空”的具体原因。

现场按 [医院副本验收包](hospital-replica-acceptance.md) 组织步骤，并将 [验收记录模板](hospital-replica-acceptance-record.md) 复制到院内受控目录填写；未执行项保持待验收。

## 查询为空时的现场步骤

1. 在业务页面保留查询模式、时间和追踪编号，点击重试。区分需要上架号、匹配歧义、查询失败、没有有效影像和当前分类无影像。不要把接口错误当空数组。
2. 管理员使用“排查本次查询”，按失败请求实际使用的病案号或上架号以及原追踪编号查看报告。报告呈现当前时刻的只读探测，包括主档精确和兼容候选、扫描记录样本、关联 ID 和缓存。访问日志用于追溯原请求。探测结果区分无匹配样本、未检查、配置不符和探测失败；达到采样上限时按样本核对。
3. 没有访问日志不等于请求没到达：核对 Nginx、浏览器网络状态、本地结构化文件和采集积压。诊断访问日志阶段另需 `log:read`，无权限只显示“未检查”。
4. 主档无记录而扫描有记录：进入数据关系和异常清单；禁止补建猜测主档或选第一个候选。高位 BAH 必须使用 SJH。比较键冲突必须核实来源，不能合并病案。
5. 有有效扫描但业务为空：核对原请求时间、应用版本、schema、响应 `data/meta`、前端当前分类、缓存及较早请求覆盖。刷新影像会沿用已有缓存失效入口。源码中不再自动补零，也不重写存储路径。
6. 有记录而文件打不开：显式运行已有影像来源诊断；业务端只看安全摘要，禁止复制签名 URL、底层异常或真实路径到 Issue。

业务查询仍沿用现有 1–8 位数字输入校验；原始异常历史值可由管理员诊断定位。若医院存在超过此长度的合法业务编号，应先确认来源规则，再单独扩大校验，不通过补零、截断或强制数值转换解决。

## 关系模型与约束

```mermaid
erDiagram
  mr_archive ||--o{ mr_scan : archive_id
  mr_archive ||--o{ mr_statistics : archive_id
  mr_archive ||--o{ mr_archive_box_record : archive_id
  mr_statistics o|--o| mr_archive : source_statistics_id
  mr_patient }o..o{ mr_archive : "BAH兼容匹配，无外键"
```

| 字段/关系 | 数据库事实与使用边界 |
|---|---|
| `mr_archive.id` | 病案主档技术主键，影像查询优先使用 |
| 原始 `bah/sjh` | 清理首尾空白；保留前导零，不用于猜测患者身份 |
| `app.numeric_code_key` | 独立比较键，去数字前导零；等价值可能产生歧义，不代表唯一身份 |
| 三个从表 `archive_id` | 历史迁移添加 `ON DELETE SET NULL NOT VALID` 外键；对已有数据是否已验证，必须查实际 `convalidated` |
| `mr_archive.source_statistics_id` | 唯一、可空，引用统计源行，删除源行设 NULL；与统计表的反向主档关联构成依赖，不能据此级联删除 |
| `mr_patient` | 无病案外键；BAH 兼容结果可能多患者、多就诊，仅供有权限的人工核对 |

触发器入口包括 `trg_mr_statistics_sync_archive`、`trg_mr_scan_resolve_archive`、`trg_archive_box_resolve_archive`。新增前向迁移修正 `resolve_scan_archive_reference()`，编号变化后重新解析；歧义或 BAH/SJH 冲突会清除错误关联并保留原编号。不会批量重写历史扫描。

`collect-governance-evidence.ps1` 从系统目录输出真实约束、触发器状态、未验证约束、无效索引、Flyway 和版本摘要。文档描述不能替代现场清单。

关系页概览计数和覆盖率来自 PostgreSQL 统计快照，不在刷新时执行全表COUNT；缺少统计必须显示未知。完整性快照仅检查最近100万 ID 窗口，日常质量规则含最近50万 ID 窗口；样本0不能证明全库正常。后台超时或失败必须显示失败，不显示绿色0异常。

全历史只读扫描使用 `backend-repo/scripts/check-scan-quality.ps1`：检查点绑定 PostgreSQL 系统标识、数据库 OID、service 及规则版本的摘要（取实例标识需要 `pg_monitor` 或相应授权，权限不足直接失败）；固定高水位、ID 有界批次、成功后原子推进检查点，失败重跑不推进。输出只有分类计数，不能替代逐行复核；并发修改需要复查。不得把这个统计脚本作为数据修复脚本。

如需按主档候选细分全历史批次，使用 [#142 关联普查](../backend/archive-history-reconciliation.md#固定高水位普查) 的 `scan-link-census.sql` 汇总模式，保持同一高水位并按返回游标接续。

已有修复预览继续保持只读。历史修复尚未启用：现场确认唯一且可证明的目标后，另建批次修复项，保存记录 ID、旧值、新值、操作者和恢复清单，并以旧值比较防止覆盖并发修改。旧 `backfill-archive-links.ps1` 不提供完整恢复清单，不能直接拿来批量修复现场历史数据。

## 运行日志与隐私

日志各链路的现状、运行日志工作台失败恢复与后续可靠性工作见 [日志功能分析与完善记录](runtime-log-function-review.md)。页面中“登记补录成功”仅表示服务端接受登记，后台入库进度仍需核对来源状态与积压；部分失败时仅重试保留的未确认文件。

日志源为统一脱敏 JSON 文件，明细按月分区长期入库，错误中心从同一事务的明细投影更新。文件、事件 UUID、字节断点与投影共同保证重读幂等；数据库失败不确认断点。兼容错误采集与文件编码共享事件UUID和错误编号，持久化收据与聚合在同一SQL提交；反复开关采集不会重复计数。收据长期保留并计入数据库容量，不能随错误组清理。日志级别仍由现有 logger 配置控制，不开启全局 DEBUG。

未审核正文、参数及异常消息默认隐藏；保留 logger、级别、时间、追踪编号、错误编号和技术堆栈。旧日志补录也先过滤正文和堆栈。旧格式没有可与旧错误聚合关联的可靠身份，因此只建立历史明细，不重新累计错误中心；新私有格式按共享UUID投影。历史审计读取时脱敏，避免旧数据库内容重新暴露；原历史数据未批量删除。

密钥可由进程环境 `MRR_AUDIT_HMAC_KEY` 或受保护配置 `mrr.audit.hmac-key` 提供，至少32字符，必须与 JWT、外部票据密钥分开。安装目录内运行：

```powershell
powershell.exe -NoProfile -File deploy/windows/initialize-audit-key.ps1 -SecretsFile <受保护的application-secrets.properties>
```

脚本核对实际 DACL，只允许当前操作者、SYSTEM、Administrators 和显式服务 SID，拒绝广泛主体；不打印密钥；备份该受保护配置后重启后端，确认页面 `auditHmacConfigured=true`。没有密钥时编号一律隐藏，摘要检索不可用；不得使用固定默认密钥。历史摘要采用数值比较键；未经计划更换密钥会失去旧摘要检索能力。

参数示例见 `deploy/windows/templates/data-governance.properties.example`，仅将所需条目合并到服务器受保护配置，不能用示例替换整份配置；默认值已由应用提供。原部署模板不改动，密钥由初始化脚本单独写入受保护的secrets文件。

| 开关/限额 | 行为 |
|---|---|
| `app.runtime-logs.enabled=true` | 默认关闭新采集与运行日志接口；副本验收后逐批开启，关闭时仍产生日志文件，现有错误中心保留 |
| `app.operations.query-diagnostics-enabled=false` | 关闭深入查询诊断。授权用户收到 HTTP 404，普通查询继续可用。 |
| `app.runtime-logs.poll-ms` | 默认2000ms，每轮最多250行；需根据实测积压调整，不以扩大线程数掩盖数据库压力 |
| `app.runtime-logs.buffer-cap` / `buffer-days` | 默认3GB/30天的轮转缓冲边界；达到边界可能淘汰尚未入库文件 |
| 补录 | 固定目录、固定文件名清单，最多128MB解压字节/文件；日期按轮转文件名选择，每批最多20个文件 |

运行日志页面需要 `system:manage` 与 `log:read`；历史补录另需 `system:log:import`。诊断需要 `system:manage` 与 `record:read`。日志读取、诊断和补录都沿用现有访问审计，不记录原始患者输入。

`pollAgeSeconds` 只反映最近成功轮询；积压看待处理文件、原始字节与最早观察时间。压缩文件偏移是解压字节，不能直接减压缩文件大小。页面容量预测只对应缓冲卷；数据库容量增长与数据库卷剩余空间分别核实。

业务优先：异步队列满时不阻塞业务，饱和次数是观察下界。无效行、已登记未确认文件消失会持久化缺口；轮转重读可能产生保守的“可能缺口”，需人工核对后处理。进程崩溃、磁盘满或源文件在登记前就被删除时，精确丢失数量无法保证；“未发现缺口”不是完整性证明。不能以3GB磁盘承诺无限保留。

恢复演练：中断数据库→产生脱敏日志→轮转→重启后端→恢复数据库，确认事件只入库一次、错误聚合不重复、断点推进。再删除合成环境未确认来源，确认缺口持久化。旧格式文件必须显式登记，新的私有格式轮转文件可自动恢复。

### 默认访问审计积压与故障处置（2026-11-27）

普通 HTTP 访问审计与上述运行日志文件补录是不同链路。默认 `LogInterceptor.afterCompletion` 调用 `AsyncLogServiceImpl`，不保证医疗字节返回前持久化；不能以运行日志补录恢复普通访问审计。实验性 spool、medical admission 和外部 strict intent 继续冻结，不能在现场自行启用。

| 环节 | 当前源码边界 |
|---|---|
| 异步执行器 | 核心2、最大5线程、500个队列位置；运行期间饱和仍由调用线程执行；关闭后拒绝提交不再静默丢弃，HTTP 完成回调计数并记录不含审计正文的错误日志。停机超时需单独验证。|
| 内存写库缓冲 | 含在途最多1000条，50条一批；容量超限计数并告警，进程崩溃可丢失未落库记录。|
| 数据库恢复 | 失败批次保留，先核对不确定提交；恢复阶段每次定时回调最多50条，固定延迟5秒（不含处理耗时），并非持续满速排空保证。|
| 关闭 | 执行器等待预算15秒；WinSW stoptimeout 80秒不证明全部事件均落库，实际服务停止顺序、断流与超时需副本验证。|

现场仅从服务主机本地读取既有 `/actuator/prometheus`（默认127.0.0.1:18046），核实是否实际出现 `mrr.audit.pending`、`mrr.audit.dropped`、`mrr.audit.requeued` 对应的 Prometheus 样本；点分隔为 Micrometer 名称，具体导出名称以实际响应为准。pending 只包含服务内部等待及在途条目，不包含执行器排队；dropped 仅统计已到达服务后因缓冲容量被拒绝的条目；requeued 是累计重排次数，同一事件可多次累计。三个值均不能作为跨重启完整性凭证。当前仓库通过实际 Micrometer 注册器确认三项 gauge 导出名为 mrr_audit_pending、mrr_audit_dropped、mrr_audit_requeued，application=mrr。HTTP 完成回调另登记 counter mrr.audit.submission.rejected，实际导出为 mrr_audit_submission_rejected_total，用于计数异步服务尚未接收的提交拒绝，不能解释为缓冲区容量丢弃或全部审计缺口。两类丢弃/拒绝值任一大于零即触发既有 MrrAuditDropped（同实例同时出现不重复告警）、MrrAuditBufferFull（等待及在途达到1000条告警）、MrrAuditMetricsMissing（后端可抓取但任一积压/丢弃指标连续1分钟缺失告警）；按目标实例识别盲区，不把累计 gauge 当作 counter，不将进程重启归零当作恢复。1000为当前默认实现物理容量边界，非院方可接受积压SLA，不适用于冻结的持久化实验；1分钟仅为采集缺失确认窗口。重排指标保留观察，不设未确认的重排告警阈值。指标缺失告警仍检查原有 pending/dropped 两项，以兼容旧部署；现场升级后须另核对新 counter 是否存在。健康 UP、缺失样本或两类丢弃/拒绝均为零都不证明审计无损；关闭时可能来不及抓取最后一次样本，因此还须检查停机错误日志。现场未配置采集时由已有监控平台或人工取证，禁止新增公开管理端口。当前仓库 Alertmanager 的 local-dashboard 接收器仅用于本地观察，未配置邮件、Webhook 或其他外发集成；现场须由获准人员设置实际通知渠道、使用非生产测试通知确认送达及接收责任人，不以告警规则测试通过代替通知链路验收。

处置：发现丢弃、持续积压、采集缺失或异常停止时记录候选身份、时间、聚合指标和数据库可用性，交院方确认是否暂停相关调阅及写入；先恢复数据库可用性，观察积压排空并核对合成/受控事件，不盲目重启、不直接扩大线程或缓冲、不补造缺失审计。保留私有日志与已确认数据库记录，禁止把医疗正文复制到外部。院方需明确允许的审计缺口、恢复时限、峰值流量、留存及故障时业务拒绝策略，再确定具体告警阈值和可靠性改动。

复用 a7ded32d 已有验收：LogInterceptorTest 22项、AsyncLogServiceImplTest 14项、AuditRecoveryPostgresqlIT 2项，全部通过且零跳过；至 fa5a09ef 的已提交后端生产、资源及测试源码无差异。随后在 bf580b33 实际 Spring 异步代理中，合成队列停机两种注册顺序均排空；关闭后提交曾正常返回但未写入且 dropped=0，数据库故障停机仍遗留一条内存记录。新增拒绝显式报告后，Java 定向41项通过（含真实异步代理、运行时满载调用线程执行、实际 Prometheus 导出及 HTTP 指标/MDC 清理）；新增告警时序验证通过。Alertmanager 0.28.1 官方校验工具确认原配置有效；仅在临时回环 Webhook 配置中缩短分组时间，合成三种告警触发/恢复共6项送达，未验证真实采集或医院接收端。仍不宣称 Windows 生产停止、崩溃或断连零丢失。

## 性能、备份与回滚

记录管理页使用完整比较键与稳定 ID 游标，不同步 COUNT；旧 OFFSET/模糊接口为旧客户端保留。新接口超时3秒；无合适索引时可能超时，必须先在副本构建并验证表达式索引。

`build-code-key-indexes.sql` 在事务外逐条 `CREATE INDEX CONCURRENTLY`。失败先检查同名无效索引，再单独 `DROP INDEX CONCURRENTLY` 后重试；不要修改已发布 Flyway。回滚仅删除这两个新增索引，不改病案数据或编号语义。

`inspect-query-plans.sql` 只执行选定只读 SELECT，5秒超时；计划可能含筛选值，仅在院内留存。记录扫描行数、缓存命中、连接池与锁等待。在相同等量副本和负载下分别关闭/开启采集，使用 `scripts/measure_query_latency.py` 输出 P50/P95/P99，记录实际磁盘增长。失败响应不得参与“达标”结论；P95额外开销≤10%尚需现场实测。

PowerShell 脚本使用 PostgreSQL service/pgpass，不通过参数传密码：

```powershell
powershell.exe -NoProfile -File deploy/windows/collect-governance-evidence.ps1 -Service replica -OutputDirectory <院内证据目录> -ApplicationVersion <版本>
powershell.exe -NoProfile -File backend-repo/scripts/check-scan-quality.ps1 -Service replica -Checkpoint <院内检查点.json> -MaxBatches 10
powershell.exe -NoProfile -File deploy/windows/database-recovery.ps1 -Action Backup -Service replica -Archive <受保护备份目录/backup.dump>
powershell.exe -NoProfile -File deploy/windows/database-recovery.ps1 -Action Verify -Service replica -Archive <备份文件>
powershell.exe -NoProfile -File deploy/windows/database-recovery.ps1 -Action RestoreToEmptyReplica -IsolatedReplica -Service empty-replica -Archive <备份文件>
```

备份须保留在医院受控存储；Verify 只确认归档目录可读，真正恢复必须在隔离空库执行并核对应用查询、Flyway、数据数量与影像来源。脚本拒绝覆盖既有备份及 `.partial`，写入前创建并校验临时文件 ACL；不使用 `--clean`，也不会恢复到非空库。

代码按独立 PR 回退；数据库只做前向修复，新增日志及撤销表保留。不得回滚到 Token 重启重新生效、日志泄露或错误合并病案的行为。医院环境先只读取证，再逐批启用；本次没有在医院执行任何修改。

### 编号游标索引就绪检查（03.3）

仅认可预期的 `app.mr_scan` B-tree 索引：有效、就绪、存活、非部分索引，两个键按 `app.numeric_code_key(bah/sjh), id` 顺序及默认排序定义，并核对函数依赖。同名但定义不同归入现有 `invalid` 列表，不输出实际索引表达式或病案值。小表阈值和 WARNING 级别不变。此检查读取系统目录，不执行全表 COUNT，也不能证明实际优化器选择或性能达标。构建脚本仍可能因同名有效错误索引而跳过创建；发现此类异常先由 DBA 核对定义、依赖和批准的副本维护窗口，不自动删除或重建。实际 archive_id 路径、EXPLAIN 与等量性能仍由 #350 验收。

#758 已合并 3b0a05b，governance 45409847390、quality 45409847512 成功；实际后端1118单测、PG16集成140项，索引就绪6项，均零失败、错误及跳过。

### 编号索引构建前置检查（03.3.3）

关联 #99、#350。现有两个并发 CREATE 保持不变；构建前检查同名关系的目录定义，与 #758 预期编号游标结构一致。缺失可创建、正确已有可重跑、无效或错误定义及同名非索引关系立即停止；脚本自身设置 ON_ERROR_STOP。不得依据名字盲目删除对象，异常交由 DBA 核对依赖与维护窗口。预检不消除其他会话并发 DDL 竞态，要求独占维护窗口并核对最终目录和应用就绪状态。代码不自动执行脚本，不改变 Flyway 或现场索引。测试先提交 73778d8（RED 未实际执行），真实 PG16 验证错误键、部分索引、同名表、正确重跑、原无效索引与可独立移除测试；最新 CI 待核验。独立 revert，无本地 worktree。

#759 已合并 676b6dd，governance 45410672727、quality 45410673024；1118 单测、143 PG16集成（构建专项6项）均零失败、错误与跳过。

### 三千万级编号索引部署与容量预检（03.3.4）

依据独立PG16.16实测：3000万行、两个索引各902MB，扫描表及索引总量18122883072→20015456256字节，净增1892573184字节，构建144.977秒；这不是现场峰值磁盘/WAL或耗时上界。先在批准的等量副本执行只读预检：

```powershell
psql -X --dbname 'service=replica' --file backend-repo/scripts/inspect-code-key-index-capacity.sql
```

预检使用系统目录估算行数、不执行全表COUNT，列出实际表/索引容量、表空间、配置的默认/临时表空间、维护内存和现有同名关系状态。two_index_reference_bytes 是按合成实测净增线性换算的两索引参考量（估算行数过期、编号长度/分布不同会偏差），不是余量或上限。仅在院内记录。先核对 PG16、统计新鲜度、实际表空间/默认索引表空间/临时目录/pg_wal及归档所在卷；在 Windows 主机对对应卷用 Get-Volume 或 Get-PSDrive 确认实际可用空间。远程客户端磁盘、pg_database_size 或 pg_tablespace_size 不能证明服务器卷余量。

维护计划要求分卷预留：副本测得的新增索引最终容量 + 并发构建期间临时排序峰值 + WAL/归档峰值 + 正常业务增长与应急余量；相同卷上的需求合计。没有现场峰值实测时先按保守预算审批，不把902MB直接当作可用空间门禁。检查长事务/复制积压/备份、确认无其他索引构建。保留构建前目录快照和已有索引身份；只在批准的维护窗口执行原 build-code-key-indexes.sql（禁止事务封装、禁止自动执行）。原脚本5秒锁等待、2小时语句预算及同名错误定义拒绝保持不变；实时检查 pg_stat_progress_create_index、卷余量、WAL/归档、复制延迟与业务P95，达到现场批准的停止阈值立即停止后续构建，人工评估当前DDL。

构建后核对两个索引 valid/ready/live 与定义（原脚本和应用就绪检查）、同页计划及端到端分位数。若只完成第一个，保留已成功索引，检查另一个状态后重跑；失败留下无效索引不能视为就绪。回滚前对比构建前快照、确认该对象确为本次创建且无额外依赖；已有索引不得删除。仅对已确认对象单独执行 `DROP INDEX CONCURRENTLY app.idx_mr_scan_bah_numeric_cursor;` 或 SJH 对应命令，禁止 CASCADE、禁止盲目按名称删除同名冲突，批准窗口内执行。回滚后复查目录、查询兼容及应用就绪；无索引可能性能退化但不改变数据。正式生产操作另行批准，不自动执行此处命令。

### 同页查询计划证据（03.4）

inspect-query-plans.sql 新增显式 compare_exact=1；compare_sjh=1 使用 SJH，默认 BAH。独立游标探测的 after_id 不参与该比较。只读 REPEATABLE READ 同一快照，从精确条件的上一条 ID 自动求边界，并比较非空有序 ID 序列；只有 SAME_PAGE_VERIFIED 才执行两份 SELECT * LIMIT 51 的实际计划。NOT_COMPARABLE 或超时不得视为性能通过。编号精确比较不同于旧 LIKE，不得混算。验证先读取数据，两份计划受缓存与顺序影响，仅是热快照证据；不同轮次需控制缓存、顺序、负载并记录边界定位成本另计，不以一次计划宣称端到端加速。档案袋 bounded probe 使用实际投影 SELECT *，完整无 LIMIT Mapper 仅 EXPLAIN，不自动执行无界读取。原3s/5s、1s锁预算保留，计划留院内。

测试先提交 966bc9a（RED 未执行），直接抽取脚本标记 SQL 在真实 PG16 验证 BAH/SJH、首页、后续页、空页与缺失边界；尚未执行 psql 全流程或等量副本。关联 #99/#350，P1，独立 revert，无本地 worktree，不变更业务 SQL、DDL 或生产配置。

#760 已合并 114b448，governance 45411756024、quality 45411756050；1118单测、144 PG16集成（ScanMapper 14项）均零失败、错误及跳过。仅验证脚本核心SQL，未运行完整psql或等量副本。

### HTTP 延迟基线证据质量（03.5）

复用 scripts/measure_query_latency.py，不扩大样本/并发上限；版本2要求随机UUIDv4案例与已知合成夹具正数返回条数。空结果、条数错误、无效JSON、预热失败不能通过；报告聚合状态、失败率、成功吞吐量、P50/P95/P99和耗时，不保存响应内容、请求值、URL或Token。两次同案例、条数、样本、并发、成功预热及有效P95才可比较；旧报告不兼容，按 [副本验收](hospital-replica-acceptance.md) 重测。带baseline时不可比或超目标返回非零。案例UUID为操作者关联标签，不证明数据/配置相同；现场仍须核对。测试先提交 27d7698（RED 未实际执行），最新CI待核验。现有 seed_dev_data.py 是小规模演示造数器，不提升其安全上限；千万级副本造数/实际压测仍待专项审批。P2，独立revert，无本地worktree。

#761 已合并 4ffab09，governance 45414401426、quality 45414401584；实际 Python 256项通过，新增延迟报告3项通过。无医院负载实测。

### 迁移汇总缓存代际一致性（03.6 / 04）

关联 #99、#350，P2。MigrationServiceImpl 两个汇总缓存采用共享递增 generation；加载开始时记录代际，读取快照同时核验 TTL 和代际。已有在途查询可返回自己读取的旧快照，但失效后的后续调用不能复用其回填；每种汇总仍由原锁合并同代加载，迁移线程不等待统计读锁。保留15秒统计、60秒目录预算、原 SQL/状态机及统计口径；失败重置在事务提交后失效，回滚不触发提交回调。非事务调用立即失效。不是病案缓存一致性或多节点一致性方案，不新增缓存组件、不改数据表或部署。测试先提交 264d402（RED 未实际执行），latch 确定性复现两种加载竞态并核对事务同步回调，最新 CI 待验收。无本地 worktree，独立 revert。千万级基准及真实负载仍由后续任务与 #350 验收。

#762 已合并 71d36fd，governance 45415453201、quality 45415453095；1121单测、144 PG16集成、迁移专项19项均通过，无失败、错误或跳过。#763 尚未合并，quality 45416755045 失败，详细接续见 [2026-11-24 交接](ai-handoff-2026-11-24.md)。
### OSS 迁移后扫描来源缓存失效（04首批）

关联 #230、#99、#350，P1。实际 updateOssInfo 影响行数大于0后清理现有五类扫描缓存：单ID直接evict，Caffeine 档案/列表按结果中的记录ID或非空archiveId选择性删除，覆盖同一病案不同编号表示，不清空无关缓存、不修改签名缓存。使用并发映射条件删除；非Caffeine提供者无法枚举时整缓存清理。存在事务同步时 afterCommit，无事务时立即执行。未改变更新行数为0的既有任务结果、迁移状态机、来源优先级、权限、SQL、TTL或DDL。此措施针对已缓存结果，不能阻止在途旧查询在失效后重新填入；后续需审查统一扫描缓存失效机制。每次更新最多遍历现有四个有界缓存（每个最多1000项，列表长度不设新限制），实际批量CPU开销与命中率须在副本评估，不宣称性能提升。测试先提交 321c47d（RED 未实际执行）；Caffeine 五类缓存、别名、无关记录、提交回调和直接路径、领取失败，初始 quality 45416755045 失败，未执行 PG16。后续本地修复与验证见下。独立 revert，不执行生产迁移。

本地接续：a7990828 实际 RED 25 项（1 失败、1 错误、0 跳过），9ffe44a1 修复后实际 GREEN 25 项全通过。每个缓存单独捕获 RuntimeException，继续后续失效，日志仅记录缓存名和异常类型；已成功的迁移不会因此进入 retry_wait，afterCommit 不再传播缓存运行时异常。零行更新不失效、回滚不触发提交失效。失败缓存仍可能保留旧数据，在途旧回填与批量遍历成本未解决；最新专项 CI、PG16 和现场证据待核验。详见 [交接索引](ai-handoff.md)。

旧回填专项（82e03280 RED 6项/2失败，0c8beb34 GREEN 31项，扩展63项全通过）：五类原 Caffeine 缓存增加代际与每次查询视图，选择性失效和 evict/clear 与 put 原子排序，数据库查询不持锁。已在途调用可返回旧快照，但不能再写入缓存；无关已缓存值保持。并发旧填充、覆盖新值、别名及无关项已用真实缓存/确定性 latch 验证。未验证真实批量迁移吞吐、普通事务切面顺序与其他进程写路径；最新 P1 CI/PG16 待核验。


## 外部专用账本最小准入契约（本地候选，2026-11-29）

- 外部凭据成功事实与凭据原子提交；上下文/清单/影像/ZIP每次授权访问先写INTENT，失败503；Mapper语句超时3秒（不是整个请求或连接等待的硬时限）。流终态独立best-effort写入，失败记录类型化ERROR，不能让已发送数据回滚。安全注销继续执行，不强制追加成功事件才能撤销。
- 常规访问最多一条准入及一条结果，额外凭据INTENT实验仍关闭；失败、终止与未配对并非成功。无新缓存/队列，无自动删除。现有内部访问日志丢失、缓冲及拒绝告警继续有效；不得以普通内部best-effort满足院方强制持久审计要求。内部特定披露另见下节直接准入账本。
- 在授权维护窗口用只读聚合核对过去24小时计数、表及索引容量，以及超过1小时的近24小时未配对INTENT；下列仅为排查窗口，不是SLA/告警阈值，不导出用户、病案、路径或正文。真实外部负载、容量增长、备份、ACL、通知和保留期限需现场确认。未知事件不删除、不自动补造结果。

```sql
SELECT pg_total_relation_size('app.mr_external_archive_access_log') AS ledger_bytes;
SELECT action,result,count(*)
FROM app.mr_external_archive_access_log
WHERE created_at >= now() - interval '24 hours'
GROUP BY action,result ORDER BY action,result;
SELECT i.action,count(*) AS unresolved
FROM app.mr_external_archive_access_log i
WHERE i.result='INTENT'
  AND i.created_at >= now() - interval '24 hours'
  AND i.created_at < now() - interval '1 hour'
  AND NOT EXISTS (
    SELECT 1 FROM app.mr_external_archive_access_log o
    WHERE o.client_id=i.client_id AND o.request_id=i.request_id
      AND o.action=i.action AND o.result IN ('SUCCESS','FAILED','DENIED')
      AND o.created_at >= i.created_at
  )
GROUP BY i.action ORDER BY i.action;
```

大表扫描可能影响业务；使用只读会话、短statement_timeout和维护窗口，必要时先EXPLAIN，不在生产擅自运行。当前无请求ID索引及现场容量证据，不添加未经验证索引或自动轮询任务。


## 内部敏感披露直接准入账本（本地候选，2026-11-29）
原图、旧代理、签名地址、文件浏览器内容、ZIP/PDF/异步下载、医疗CSV/Excel、直接身份查询及审计导出，按MedicalAuditAdmissionInterceptor固定handler清单，在既有权限之后、来源打开或数据输出前，向app.medical_audit_event独立提交INTENT。失败503，保持no-store。直接路径不启动实验引擎/加密spool，原冻结开关保持关闭。完成观测独立写OUTCOME，HTTP_COMPLETED仅Servlet观测，不是业务成功、全量传输或客户端保存证明。未配对记录不补造、不重放，终态异常类型告警。原图每个请求及Range均独立计数，每次准入最多两行；普通列表及模板仍沿用既有尽力日志，注销/取消不增加强制准入。无请求正文、凭据、明文URI/query或患者数据；没有有效HMAC时目标REDACTED，POST正文不重建。3秒事务超时不是连接等待或整请求SLA。
以下只读聚合用于授权维护窗口的容量检查；窗口仅排查建议，不是自动告警或保留期限。不输出身份和目标，不运行在未经授权的生产环境。

```sql
SELECT pg_total_relation_size('app.medical_audit_event') AS ledger_bytes;
SELECT phase, observation, count(*) FROM app.medical_audit_event
WHERE observed_at >= now() - interval '24 hours'
GROUP BY phase, observation ORDER BY phase, observation;
SELECT count(*) AS unresolved FROM app.medical_audit_event i
WHERE i.phase='INTENT' AND i.observed_at >= now() - interval '24 hours'
  AND i.observed_at < now() - interval '1 hour'
  AND NOT EXISTS (SELECT 1 FROM app.medical_audit_event o
                  WHERE o.correlation_id=i.correlation_id AND o.phase='OUTCOME');
```
发布前必须现场核对图像并发峰值、数据库提交和连接等待、每日增长、表/索引/WAL/备份容量、审计读取权限、保留期限、故障告警及拒绝医疗访问的可用性影响；不可因性能不达标擅自降级、删除或开启实验引擎。旧OSS删除无产品前端调用，受管Key范围校验并不代表可安全删除任何受管对象；对象引用、备份、授权维护与实际ACL仍需批准核验。


### 扫描查询缓存的本地可观测性与外部维护边界（R2.4-C3）

本节适用于 R2.4 候选验收后部署的单实例后端。现有五类扫描查询缓存使用进程内 Caffeine；数据库事务提交后清理和代际围栏不覆盖独立 SQL 会话、HIS/ETL 外部写入、旧版本进程或多实例。不得将缓存命中或健康指标解释为主档身份已经权威确认。

沿用现有受限 Actuator/Prometheus 采集配置，不开放新端口、不暴露缓存键、患者标识或医疗内容。每个固定 cache 标签（scanByBah、scanByCode、scanLookupByBah、scanLookupByCode、scanById）有以下五个进程内指标，使用实际 Prometheus 注册器验证导出名称：

| 指标 | 含义 |
| --- | --- |
| mrr_scan_cache_bypassed | 0/1，当前实例因失效异常绕过缓存 |
| mrr_scan_cache_invalidation_failures_total | 当前实例累计失效异常次数，完整清理恢复不归零 |
| mrr_scan_cache_native_hits_total | 原生缓存命中次数，不是 HTTP 请求次数 |
| mrr_scan_cache_native_misses_total | 原生缓存未命中次数，不含绕过查询 |
| mrr_scan_cache_entries | 原生缓存估计条目数，含降级后尚未移除的旧值，不是内存字节 |

排查建议：在已有授权监控中检查 mrr_scan_cache_bypassed > 0、increase(mrr_scan_cache_invalidation_failures_total[5m]) > 0，并按实例核对五个 cache 标签是否完整。窗口仅为排查建议，不是正式告警SLA；本轮未安装告警规则、未验证现场抓取或通知送达。进程重启后累计值重置，采集缺失不代表正常。命中率仅可按原生 hit/(hit+miss) 有请求样本的窗口估算，包含诊断读取，不能直接推导数据库调用次数或业务成功率。查日志仅保留固定缓存名、异常类型及恢复事实；如出现降级，确认后端查询负载及数据库连接等待。实例内部完整清理成功可恢复，局部清理不能解除；若持续失败、缓存管理器访问异常或运行状态无法确认，保持受影响业务的安全边界，按已批准维护流程停止入口、排空在途请求并重启单实例，再核对指标及受控合成查询。不能为恢复缓存而重复执行医疗数据写入。

**外部写入与部署门禁**：任何可能改变 mr_archive 身份、mr_scan 内容/关联或由统计、装箱触发器间接影响主档的外部批处理，必须先获得维护批准；禁止与普通在线读取无协调并行。确认所有旧后端实例、内部后台任务、外部会话/导出等相关在途活动已排空并停止旧进程，再由获准维护者在明确事务边界内执行已验证变更。备份、核对影响范围、提交及回滚证据均按现有数据库运维规范。完成后启动唯一新后端进程（空缓存），先核对就绪状态、五类指标、受控正确性及必要的授权检查，再恢复入口；失败则保持入口关闭并按批准的恢复方案处理。不得只等待TTL、只清理部分缓存或仅切流而保留旧读实例。现场是否存在外部写入者与多实例部署尚未核实；若确有持续外部写入或水平扩容需求，须另行建立经过验证的失效协议或不共享缓存的读取策略，不能直接沿用当前单进程保证。不新建CDC、Redis、定时重试或公开清理端点。
