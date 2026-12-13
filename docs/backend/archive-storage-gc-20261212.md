# NAS/OSS Mock孤儿对象安全回收隔离验收（2026-12-12）

基线b1e6a559，测试80b76e87。P1候选（误删潜在P0）；仅既有test夹具和显式ld-storage-version scope，独立PG16空库、Java21、合成64KiB文件，NAS本地与OSS本地写删/真实SDK回环HTTP读。无生产Bean、接口、配置、迁移或真实存储改动。

## 实测

`python3 scripts/local_backend_verify.py --scope ld-storage-version` 两轮：首轮PID86908退出0，32.90秒；补验引用关系不可用和持久审计缺口发现后，最终PID87252退出0，33.26秒，Maven31.704秒。22/22单测、65/65 PG集成（51候选含继承+14既有，较64新增1）；Runner8/8，失败/错误/跳过0，轮次不累计。日志 /tmp/mrr-storage-gc-run{1,2}.{log,exit}、/tmp/mrr-it-fdj36_7m/maven.log；两独立集群停止、数据目录清理、socket为空。diff检查通过。

- 实际第二资源写失败、双资源提交前失败各1次生成NAS2/OSS1共3个孤儿。扫描按来源及精确对象键匹配全部版本（包括历史及绑定版本）与候选pin引用；12个不同物理对象最终仅删3、保留9：4已提交版本、2 pin（含1扫描后新增引用）、1未知所有权、1同长度内容变更、1未满宽限期对象。已提交4版本SHA-256对账、2当前凭据完整读、2旧凭据拒绝。误删0。
- 首次未引用观察写入PG，逻辑时钟24小时宽限：差1秒拒绝3、时钟倒退拒绝1、新出现对象拒绝1；pin新增清除旧观察；正式阈值未决。回收前在与发布/绑定共享的来源指针行锁下重新查询引用、观察和身份；实际临时重命名合成pin表使引用查询失败，扫描/回收均拒绝（2），未生成删除意图、对象仍存在。未知所有权和身份变更拒绝，删除后3次同键复用拒绝。
- 2回收线程竞争同一对象，1删除/1幂等无操作；独立PG事务提交INTENT后才允许删。意图写入后回滚1次，对象保留；删除后终态回滚1次，持久INTENT未丢失，新增pin拒绝；从PG查询未配对意图发现1次，重查缺失并记录ABSENT_AFTER_INTENT（不伪称删除者身份），再次重放无操作。3组回收审计6事件（2 DELETED、1 ABSENT_AFTER_INTENT），未完成意图0；另有2组旧凭据拒绝审计，不混算。存储许可归零、执行器关闭。
- 仅隔离控制入口的测试候选：内存所有权台账/文件身份与摘要不是跨进程持久凭证；扫描为小规模全量，宽限是逻辑时钟且依赖完整引用与共享锁；不证明真实NAS/OSS条件删除、版本ID、物理断电、外部并发改写、跨主机、持久所有权、备份/法定保留全引用、生产级批量和审计防篡改。跳过决定有断言但未建正式持久审计，未执行真实存储删除。剩余9对象由测试临时目录清理，不等同于业务回收。AI自审非独立审批。独立revert测试及文档即可回滚，无生产数据迁移。

```text
LD02 STORAGE_GC scanned=12 rollback_orphans=3 deleted=3 retained=9 version_refs=4 pin_refs=2 late_ref=1 unknown=1 changed=1 grace_reject=5 concurrent_collectors=2 duplicate_noop=1 intent_rollback=1 outcome_rollback=1 reconciled=1 reference_unavailable_reject=2 pending_audit=0 key_reuse_reject=3 gc_audit_events=6 versions_verified=4 current_reads=2
```

正式G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO。生产写入冻结默认OFF，不发布、不部署、不合并main，不自动删除生产孤儿。
