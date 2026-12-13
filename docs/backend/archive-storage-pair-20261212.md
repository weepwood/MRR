# 双资源并发发布及跨资源提交可见性隔离验收（2026-12-12）

基线535c2844，测试13c9a881。P1候选（错误披露潜在P0）；仅既有test夹具与显式ld-storage-version scope，独立PG16空库、Java21、合成256KiB对象、NAS本地Mock及OSS回环HTTP读取。无生产Bean、接口、配置、迁移或真实存储改动。

## 实测

`python3 scripts/local_backend_verify.py --scope ld-storage-version`，PID86101退出0，32.81秒，Maven31.315秒；22/22单测、64/64 PG集成（50候选含继承+14既有外部访问，较63新增1），失败/错误/跳过0。Runner8/8；diff检查通过。日志 /tmp/mrr-storage-pair-run1.{log,exit}、/tmp/mrr-it-yu6cz9ol/maven.log；新集群停止、数据目录清理、socket为空。

- 两来源按固定顺序持有独立指针行锁；8线程闩锁同步发起同一预期世代、不同操作UUID的发布，1提交、7过期拒绝；未产生失败竞争者对象。双指针、版本元数据、操作回执同PG事务。双方世代1→2→3，3对提交、6条版本，6对象逐条长度及SHA-256校验；两新凭据读正确。
- 第二资源真实本地CREATE_NEW碰撞1次：第一资源已写入且事务内更新，第二资源拒绝覆盖；双方指针、4版本、2回执不变，新增未引用NAS对象1。双资源均暂存后提交前异常1次：独立连接在暂停点只见旧双指针及旧回执，事务回滚后仍旧；第二代凭据分别读取正确，另有未引用NAS/OSS各1。最终9物理对象中6有引用、3未引用；不自动删除，JUnit临时目录负责测试退出清理。
- 应用层模拟提交后确认丢失1次（实际PG事务已提交；非网络COMMIT报文丢失），稳定操作UUID按预期世代与摘要对账，重放1次不再暂存、不增加行，变更负载复用UUID拒绝1次。两次切换后旧绑定拒绝4次、4组合成拒绝审计8事件、无上游打开；恢复原字节但版本键不复用。存储许可归零、执行器关闭。
- 本批只证明数据库控制面发布的逻辑原子可见性，不是物理跨资源ACID：文件不随PG回滚。OSS写入仍是本地文件替身（真实SDK仅读取），不是远端PUT；竞争同负载不同UUID，不证明跨主机或真实NAS/OSS故障。无真实存储持久化/断电证明、真实提交未知故障注入或安全孤儿回收；直接存储访问、真实HTTP/凭据统一接入、正式独立审计仍待。AI自审非独立审批。回滚可单独revert测试及文档提交；无需业务迁移或数据修复。

```text
LD02 STORAGE_PAIR writers=8 winners=1 stale=7 committed_pairs=3 second_put_rollback=1 precommit_rollback=1 invisible=1 lost_ack=1 replay=1 mismatch_reject=1 verified_versions=6 stale_credentials=4 audit_events=8 nas_objects=5 oss_objects=4 unreferenced=3 digest=20ce35f81aa8fb851e4e003a28d75825535a78bc5705b947d932a03c0615fe3b
```

正式G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO。生产写入冻结默认OFF，不发布、不部署、不合并main。
