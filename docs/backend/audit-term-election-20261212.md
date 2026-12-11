# W3/G04 多进程选主与持久任期崩溃恢复隔离验收（2026-12-12）

基线9cf44739，测试c6cb2d67。P1候选，仅test夹具及临时合成表；Java21、多独立JVM、隔离PG16。采用单一PostgreSQL权威、会话级advisory lock选主、事务递增任期与同事务合成效果落账；下游同一行锁校验持久任期及节点标识，不采用缓存授权。无生产代码、迁移、配置或部署变动。

## 实测与复核

`python3 scripts/local_backend_verify.py --scope w3-audit-chain` 两轮退出0，Maven24.588/24.468秒。最终16/16单测、29/29 PG集成（继承28、新增1）、Runner8/8（`python3 -m unittest discover -s scripts/tests -p test_local_backend_verify.py -v`）；失败/错误/跳过0，轮次不累计。日志 /tmp/mrr-term-election-run{1,2}.{log,exit}、/tmp/mrr-term-election-runner.{log,exit}、/tmp/mrr-it-r5mskxxb/maven.log、/tmp/mrr-it-yep_8zq9/maven.log。两隔离集群停止、data移除、socket为空、diff检查通过。

- 2账本各8独立子JVM，16不同PID且全部退出；2轮三候选竞争各仅1胜者，4败者拒绝。强杀2名存活领导者，观察PG会话锁释放后接续选主。
- 每账本在任期2及合成效果写入事务内提交前halt(41)，2次未提交任期/效果完整回滚，仍为任期1；再次选主提交任期2后、返回确认前halt(42)，2次通过持久任期及操作记录确认已提交。未提交任期不对外发布，允许该未提交编号重用。
- 后续新领导者取得任期3，两账本持久效果任期序列均严格为1→2→3，共6已提交任期/效果；4次恢复选主成功（含提交后确认丢失者），4次旧任期合成下游写入拒绝。每账本3个真实合成PG链头摘要与持久效果精确对账，合计12事件。无存活子JVM，临时表清理。
- AI自审非独立审批，可独立revert文档及测试提交。本批是真实多进程竞争与崩溃、单PG线性化选主及持久围栏实验，不是Raft/Paxos或多副本多数派共识。新候选由测试驱动，未实现自动故障检测、网络分区、数据库自身HA及持久任期跨副本回滚保护、节点认证与选主联合接入、外部WORM写入围栏；下游校验作用域仅本PG合成事务。提交确认丢失通过持久查询对账，未模拟完整客户端自动重试协议。不得计入正式门禁。

```text
W3_TERM_ELECTION ledgers=2 child_jvm=16 election_races=2 contenders=6 winners=2 loser_reject=4 leader_kill=2 before_commit_crash=2 after_commit_crash=2 rollback_term=2 ack_loss_reconciled=2 committed_terms=6 recovered_leaders=4 stale_term_reject=4 committed_effects=6 synthetic_events=12 alive_children=0
```

正式G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO。生产写入冻结默认OFF，不发布、不部署、不合并main。
