# 跨JVM在途排空隔离验收（2026-12-12）

基线7bd437f0；测试5f40b1aa。P1候选、错误归属披露潜在P0。仅test目录，复用LD02主档候选、两端排空表、持久OPEN/DONE/CANCELLED租约与五表事务锁。无生产Bean、迁移、配置或入口变化。新建PG16空库、回环DSN及实际data_directory双重校验，独立临时合成文件；Java21。子JVM直接JDBC及真实文件句柄，仅可信夹具，不冒充真实HTTP/外部鉴权或生产存储。

## 实测与审查

执行 `python3 scripts/local_backend_verify.py --scope ld-external-fence` 两轮。首轮PID74200退出0，22.53秒、Maven21.059秒；审查发现文件句柄在准入前打开，虽未读但收紧为事务内准入成功后打开、提交后才读取；最终PID74505退出0，22.57秒、Maven21.198秒。最终18/18单测、57/57集成（43候选含继承测试+14既有外部访问，较上一基线56新增1），失败/错误/跳过0；两轮不累计。日志 /tmp/mrr-ld-multi-jvm-run{1,2}.{log,exit}、/tmp/mrr-it-d07mw8p5/maven.log；新集群均已停止，runner清理数据并保留日志。

- 三个并存独立子JVM、两个主档，3个持久OPEN；子JVM提交后关闭数据库连接但保留真实文件句柄。关闭准入后，第4个JVM拒绝且租约0，原会话新流拒绝；活跃进程回收拒绝1。
- 正常关闭1个（先关句柄后CAS DONE）；另1个提交DONE后halt(42)模拟应用确认未送达，独立读取DONE，恢复CAS 0，不重复终态。剩余子JVM实际强杀，退出已确认但持久OPEN仍在。
- 主档合并在三个阶段均IN_FLIGHT阻断并回滚，3组INTENT/OUTCOME配对；已退出但未对账也不能合并。持有原始Process对象的监督者确认退出后按UUID及所有者CAS CANCELLED一次，重试0；无凭PID/数据库断连/超时推定死亡。
- 全部排空后新审批计划合并提交1、INTENT/OUTCOME配对1；活动目标重开，旧会话拒绝；持久终态恰DONE 2、CANCELLED 1、OPEN 0。子进程有界等待及finally清理；diff检查通过。AI自审，非独立审批。

最终原始标记：
```text
LD02 MULTI_JVM workers=4 admitted=3 denied=1 live_recovery_reject=1 mutation_block=3 normal_close=1 ack_loss=1 forced_exit=1 recovered=1 idempotent=2 retry_commit=1 open=0
```

## 尚未通过的正式门禁

仅同宿主、同监督者持有真实Process对象的进程死亡证明；监督者崩溃、跨主机网络分区、PID复用、真实PG提交应答丢失、OPEN准入提交未知、真实HTTP断流/代理缓冲/Range、实际NAS/OSS及导出Worker/下载全域协议未验。子JVM终态是候选租约账本状态，不等同于正式医疗披露审计；恢复取消不伪造成功，不承诺召回已披露字节。父JVM生成可信scope夹具，子JVM非正式版本/授权校验适配器；表级锁不可作为生产吞吐方案。需另行验证持久所有者世代、可证明停止/隔离、恢复授权和原子OUTCOME，无法证明即保持关闭并人工升级。正式G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO；生产单实例约束不变，生产写入冻结默认OFF；不发布、不部署、不合并main。测试及文档可分别git revert，无生产数据操作。
