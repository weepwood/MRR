# 网络分区与监督者崩溃隔离验收（2026-12-12）

基线79855e94，测试abbd4d61。P1候选、错误归属披露潜在P0；仅test目录，复用LD02持久租约、两端排空、五表事务锁及主档审批候选。新建PG16空库、Java21、回环TCP代理、合成临时文件；未修改生产Bean、迁移、配置、系统网络或生产数据。

## 实测

执行 `python3 scripts/local_backend_verify.py --scope ld-external-fence` 两轮。首轮PID75276退出0；审查补强重连后拒绝的零租约断言及异常进程清理，最终PID75606退出0，25.33秒、Maven23.828秒。18/18单测、59/59集成（45候选含继承+14既有外部访问，较57新增2），失败/错误/跳过0；不累计首轮。日志 /tmp/mrr-ld-partition-run{1,2}.{log,exit}、/tmp/mrr-it-9ww31vfd/maven.log；两新集群均已停止并清理数据。

- 分区：实际回环代理中断子JVM与数据库的TCP通路，PG及控制侧保持可用。3子JVM：1原租约、1分区期间SQLState 08拒绝、1重连后排空拒绝，两拒绝均无租约。真实合成句柄关闭后终态连接失败，持久OPEN保留；恢复网络不自动清租约。分区、关闭未确认及重连三个阶段合并均IN_FLIGHT回滚，主档证据不变，3组INTENT/OUTCOME配对。显式重试确认DONE一次，重放0，合并提交及旧会话拒绝1次，OPEN 0。
- 监督者：实际启动独立监督者与子JVM，进程外合成收据保存UUID与所有者；强杀监督者1次，观察到子JVM仍存活。新监督者独立启动3次，读取OPEN拒绝恢复1次、DONE确认1次、重复确认1次。OPEN期间合并拒绝1次且证据不变；孤儿自行关闭实际文件并持久DONE，未凭PID、监督者缺席或超时取消。排空后合并提交1次、旧会话拒绝，OPEN 0。主档审计配对2组。
- 两场景合计4组回滚、2组提交，6组主档候选INTENT/OUTCOME；2次终态恢复和2次幂等对账（监督者重放为只读观察），并非6个独立测试方法。既有57项集成全部复验通过。AI自审非独立审批，git diff --check通过。

原始标记：
```text
LD02 PARTITION workers=3 partition_admission_reject=1 unconfirmed_close=1 mutation_block=3 reconnect_admission_reject=1 durable_done=1 replay_noop=1 retry_commit=1 open=0
LD02 SUPERVISOR killed=1 orphan_survived=1 fresh_supervisors=3 recovery_blocked=1 mutation_block=1 durable_done=1 replay_noop=1 retry_commit=1 open=0
```

## 剩余正式门禁

同宿主代理模拟网络连接被切断，不代表真实跨主机双向分区、长时间黑洞、网络抖动或代理缓冲。已准入原文件可完成既有输出，不能承诺召回字节。监督者恢复仅证明进程强杀后收据仍可读、孤儿自行确认DONE；收据未验证断电持久性、所有者世代或可信外部隔离证明。若孤儿也失联/崩溃且无可信终止证明，保持OPEN并升级人工处置，不自动回收；此组合未独立验收。真实HTTP/NAS/OSS、导出全域、真实PG提交应答丢失和生产披露审计仍待。正式G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO；生产单实例约束不变，生产写入冻结默认OFF，不发布、不部署、不合并main。测试及文档可分别git revert。
