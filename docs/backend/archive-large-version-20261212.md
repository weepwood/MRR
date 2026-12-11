# 大文件不可变版本、签发绑定及拒绝审计隔离验收（2026-12-12）

基线d9961c4c，测试8a9e0974。P1候选，错误披露潜在P0。仅test夹具，独立PG16空库、Java21、Mac本地POSIX合成文件；未修改生产Bean、迁移、配置及接口。

## 实测

`python3 scripts/local_backend_verify.py --scope ld-external-fence` 两轮：首轮PID79712退出0，26.42秒；补验变更后新签发独立版本及旧会话不刷新，最终PID80055退出0，26.43秒，Maven24.959秒。18/18单测、62/62集成（48候选含继承+14既有外部访问，较61新增1）；失败/错误/跳过0，轮次不累计。日志 /tmp/mrr-large-version-run{1,2}.{log,exit}、/tmp/mrr-it-8recljsz/maven.log。隔离集群均已停止并清理数据；diff检查通过。

- 40MiB（41943040字节）确定性合成源，64KiB复制缓冲、64MiB单快照预算；私有临时文件关闭写句柄后打开只读描述符并解除路径链接，先完整复制及校验后才提交准入；不是全文件内存缓存。原源改写后已准入快照SHA-256及长度仍一致。新签发变更版本另行流式摘要对账，旧会话摘要保持不变；2次成功披露配对。
- 票据签发事务内保存扫描长度及摘要，兑换核验原绑定并原样继承，不能静默刷新。3条票据绑定、2条会话绑定；同长度字节变化后兑换回滚，票据未消费、会话不增长；旧兑换及打开路径绕过拒绝2次；检查后变更拒绝1次、旧会话重试拒绝2次（另外审计故障及恢复各重试一次）。64MiB+1字节超预算签发回滚，票据及绑定无新增；无OPEN租约、无命名快照残留。
- 独立拒绝账本在准入回滚后用独立事务落两阶段观察记录，7组14条，按可信测试操作ID/阶段/客户端确认，重复对账不增长1次；注入OUTCOME约束失败，两阶段均回滚、返回503、无披露，解除后同ID重试完整配对。两次成功影像共4条披露审计事件，独立拒绝账本不冒充生产账本。专项624ms包含多次复制、事务及故障测试，热本机口径，不是单次传输延迟；64KiB为显式复制缓冲，不是进程峰值内存实测。

原始标记：
```text
LD02 LARGE_SNAPSHOT bytes=41943040 digest=d378509679c7d13333a90bd3bd2574a7db9e2be2f221192dddf621a276c3aa02 buffer=65536 ticket_bindings=3 session_bindings=2 exchange_rollback=1 legacy_bypass_reject=2 check_open_reject=1 stale_retry_reject=2 immutable_stream=1 revised_stream=1 reject_pairs=7 replay_noop=1 audit_failure=1 audit_retry=1 oversize_issue_rollback=1 success_pairs=2 open=0 elapsed_ms=624
```

## 边界与剩余门禁

摘要绑定的是内容身份，不是外部对象单调世代；字节完全恢复的ABA未保证拒绝。签发/兑换只持久化摘要与长度，非跨阶段持久化原文件；源变更则拒绝。POSIX unlink后的只读描述符仅适用于本轮本机可信夹具，不代表Windows/NAS/OSS不可变对象，也不承诺防同权限进程、断电、磁盘耗尽或多实例。拒绝审计为事后独立成对观察，未证明准入前持久拒绝意图、进程崩溃后补账、任意异常统一审计；超预算IO失败仅验证回滚。五表锁及同步复制不是生产性能设计；真实HTTP、导出Range、正式对象版本、Windows存储、跨主机及正式拒绝审计接入仍待。AI自审非独立审批。正式G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO；生产写入冻结默认OFF，不发布、不部署、不合并main。
