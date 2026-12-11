# W3/G04 异步乱序与非对称分区Mock隔离验收（2026-12-12）

基线fcb492b3，测试b430c534。P1候选，仅test夹具，单JVM固定三成员、不可变消息快照、虚拟时间和独立方向链路，复用合成PG16链头摘要。无生产代码、配置、迁移或部署变动。

## 实测与复核

`python3 scripts/local_backend_verify.py --scope w3-audit-chain` 首轮退出1（延迟投票的测试预期错误：旧日志长度应被拒绝），修正断言并补同任期旧轮次确认拒绝后复验退出0，Maven25.024秒。最终16/16单测、31/31 PG集成（继承30、新增1）、Runner8/8；最终失败/错误/跳过0，轮次不累计。日志 /tmp/mrr-async-quorum-run{1,2}.{log,exit}、/tmp/mrr-async-quorum-runner.{log,exit}、/tmp/mrr-it-4iwj51mu/maven.log、/tmp/mrr-it-ndsm209n/maven.log。两隔离集群停止、data移除、socket为空（失败轮按停止状态及PG16身份核验后手动清理，保留日志），diff检查通过。

- 两账本各3逻辑副本，4次单向链路阻断，8次虚拟时间到期前拒绝交付，6次链路丢弃；12陈旧任期/轮次消息拒绝（含恢复后重投旧消息）、2延迟旧日志投票拒绝、2重复投票回复拒绝。4重复追加消息及4重复确认幂等，不重复推进应用前缀。
- 4次成功选举、4次多数派提交轮次；两次领导者可发送追加但收不到多数派确认，未推进提交。新领导者以当前任期多数派追加恢复2条先前仅复制的前缀；最终6逻辑提交、18副本记录、12合成PG事件逐条对账，6逻辑副本任期2，待处理消息0。
- AI自审非独立审批，可独立revert文档及测试提交。仅确定性手动消息调度，整段日志复制、同任期单调消息轮次和不可覆盖已提交前缀，非拜占庭假设；未测真实网络、时钟/选举计时器、跨进程持久投票/日志、任意消息交错穷举、快照与成员变更或真实共识库。PG仅用于合成事实对账。不得计入正式门禁。

```text
W3_ASYNC_QUORUM ledgers=2 replicas=6 directed_link_faults=4 delayed_checks=8 dropped_messages=6 stale_messages=12 delayed_vote_reject=2 duplicate_append=4 duplicate_ack=4 repeated_vote_reply_reject=2 elected=4 majority_commit_rounds=4 isolated_commit_reject=2 recovered_prefix=2 logical_commits=6 replica_entries=18 synthetic_events=12 pending_messages=0
```

正式G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO。生产写入冻结默认OFF，不发布、不部署、不合并main。
