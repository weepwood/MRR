# W3/G04 独立审计锚点持久化及崩溃补账隔离验收（2026-12-12）

基线d84d9c86，测试9fcdd493。P1候选，仅test夹具及显式w3-audit-chain scope，独立PG16空库、Java21、两账本W2/medical。锚点位于独立JUnit临时文件目录（非PG数据目录），不改生产服务、账号、DDL、配置或迁移。

## 实测

`python3 scripts/local_backend_verify.py --scope w3-audit-chain` 两轮：PID88058退出0、19.45秒；补同序号冲突/缺失创世/重初始化拒绝后，PID88973退出0、18.99秒，Maven17.589秒。单测16/16、PG集成22/22（继承20、新增2）、Runner8/8（首轮后复验，runner无变更）；失败/错误/跳过0，轮次不累计。日志 /tmp/mrr-audit-anchor-run{1,2}.{log,exit}、/tmp/mrr-it-tor_1p83/maven.log、/tmp/mrr-it-6ji5r9vk/maven.log。两隔离集群停止并清理数据目录，最终socket空，diff检查通过。

- 锚点文件包含账本、前一检查点、当前序号/摘要、记录校验和；验证全部检查点连续性。专用只读DB连接在同一REPEATABLE READ事务读取并校验已锚定前缀及候选head；文件发布使用进程锁、预期锚点CAS、临时文件force、不可覆盖硬链接、目录force，重启显式打开而非自动初始化。两个新专项共10非创世检查点+4创世（分别4+2与6+2）。
- 已锚定的W2尾部正文/摘要/head协同重写1次，medical尾部事件/链/head协调截断1次，独立PG读取确认仅数据库内部校验2次误接受；重新打开持久锚点2/2拒绝，重新锚定2/2拒绝。另过期CAS2、同序号冲突2、存储文件损坏1、缺失创世1、既有目录重新初始化1，均拒绝。
- 两账本各启动2个真实子JVM，用Runtime.halt在文件同步后发布前（退出71）及链接和目录同步后确认前（退出72）异常退出。前者两次实际持久提交后有2+2事件尚未锚定，重新校验并补2检查点；后者两次新锚点已存在且重放无副作用。共12已提交事件、2回滚事件排除、6幂等无操作、未锚定已提交事件0；4暂存文件不计入锚点，由测试临时目录清理。
- 该补账仅为已提交事件的检查点覆盖补齐，不伪造缺失的业务审计事件。信任边界为受控本机文件目录及写入者，不是独立主机、独立OS权限、WORM或外部签名服务。若特权主体同时改写/截断锚点目录及数据库，或在首次锚定前协同篡改未覆盖尾部，不能保证检出；完整锚点尾部回滚也需外部可信单调基准。未验硬件断电、真实外部服务不可用、跨主机权限、生产级有界扫描、异地保留、告警与审计全域接入。AI自审非独立审批；可独立revert测试及文档，无业务迁移。

```text
W3_ANCHOR_TAMPER ledgers=2 checkpoints=4 genesis=2 coherent_rewrite=1 coherent_truncate=1 db_only_false_accept=2 external_reject=2 refused_reanchor=2 stale_cas=2 same_seq_conflict=2 corrupt_store_reject=1 missing_genesis_reject=1 reinitialize_reject=1
W3_ANCHOR_CRASH ledgers=2 child_jvm=4 before_publish_crash=2 after_publish_crash=2 committed_events=12 rollback_events=2 missing_events_reconciled=4 checkpoint_backfill=2 persisted_ack_loss=2 replay_noop=6 pending_events=0 checkpoints=6 genesis=2 staging_left=4
```

正式G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO。生产写入冻结默认OFF，不发布、不部署、不合并main。
