# W3/G04 三副本多数派分区与恢复对账Mock隔离验收（2026-12-12）

基线92f1ebf2，测试adb2938c。P1候选，仅test夹具；固定三成员、单JVM内独立逻辑副本、对称链路分区、确定性Raft-like模型，复用合成PG16链头摘要。无生产代码、配置、迁移或部署变动。

## 实测与复核

`python3 scripts/local_backend_verify.py --scope w3-audit-chain` 两轮退出0，Maven24.093/24.348秒，第二轮增加同任期重复选主及重复投票拒绝。最终16/16单测、30/30 PG集成（继承29、新增1），Runner8/8；失败/错误/跳过0，轮次不累计。日志 /tmp/mrr-quorum-run{1,2}.{log,exit}、/tmp/mrr-quorum-runner.{log,exit}、/tmp/mrr-it-ptkb6h35/maven.log、/tmp/mrr-it-yvglhh4h/maven.log。两隔离集群停止，data移除、socket为空，diff检查通过。

- 2账本各3逻辑副本，4次2:1分区、2次1:1:1全隔离。任期内每成员仅一票，候选日志新鲜度比较，当前任期记录经至少2副本复制才能推进提交。8成功选举、6失败选举、2额外重复投票拒绝；8次无多数派请求拒绝（含已提交记录离线重放），4旧任期领导者请求拒绝。
- 2次多数派提交后确认丢失，原领导者隔离，携带已复制但未获提交通知的副本获选，新任期提交恢复前缀；2次已提交恢复对账、4未提交分叉后缀清除、2冲突操作拒绝、4幂等无新增。最终每账本4逻辑提交，三副本日志与应用前缀逐条一致；共8逻辑提交、24副本记录、16合成PG事件，6副本最终任期6。没有将失败选举任期计为成功提交。
- AI自审非独立审批；可独立revert文档及测试提交。本批仅确定性内存模型，整段日志替换且禁止破坏本地已提交前缀，固定成员、同步消息、非拜占庭假设；未验证真正Raft/Paxos实现、跨进程持久化投票/日志、异步消息乱序/重复/延迟、非对称网络分区、磁盘及断电、成员变更、快照或真实跨主机共识。PG链用于合成事实对账，不是三副本持久存储。不得计入正式门禁。

```text
W3_QUORUM ledgers=2 replicas=6 partition_2_1=4 partition_1_1_1=2 election_success=8 election_reject=6 double_vote_reject=2 no_quorum_reject=8 stale_leader_reject=4 conflicting_operation_reject=2 lost_ack=2 recovered_commits=2 divergent_suffix_removed=4 replay_noop=4 logical_commits=8 replica_entries=24 synthetic_events=16
```

正式G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO。生产写入冻结默认OFF，不发布、不部署、不合并main。
