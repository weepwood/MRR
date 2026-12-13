# W3/G04 节点双向认证与权威故障转移Mock隔离验收（2026-12-12）

基线931410df，测试d44a27a3。P1候选，仅test夹具，复用签名锚点、见证和密钥恢复存储。独立PG16合成空库、Java21、随机内存Ed25519密钥。无生产Bean、DDL、接口、配置和部署变动。

## 实测与复核

`python3 scripts/local_backend_verify.py --scope w3-audit-chain` 两轮退出0，Maven21.019/21.166秒，第二轮增加双候选并发争抢及客户端提交前独立过期围栏。最终16/16单测、28/28 PG集成（继承27、新增1），Runner8/8（`python3 -m unittest discover -s scripts/tests -p test_local_backend_verify.py -v`），失败/错误/跳过0，轮次不累计。日志 /tmp/mrr-node-identity-run{1,2}.{log,exit}、/tmp/mrr-node-identity-runner.{log,exit}、/tmp/mrr-it-2h_qrwpt/maven.log、/tmp/mrr-it-xdzd16jh/maven.log；两个隔离集群停止，data移除、socket为空，diff检查通过。

- 2账本，各2客户端及2权威服务身份；模拟CA签名、固定身份/公钥白名单、用途/账本/有效期、双方持钥证明。随机nonce及请求摘要绑定权威身份、任期、签名世代和双方身份；单次会话消费后不可重放。缺证2、伪CA2、未登记/替换公钥4、身份/用途/账本越界6、时间无效6（含握手后提交前客户端独立过期）、服务端证明/目标错误4、客户端持钥证明2、载荷替换2、会话重放2拒绝。
- 节点撤销2次，撤销前已建立会话提交、重新认证及故障转移后旧身份共6拒绝。每账本经历签名根吊销冻结和新根恢复，逻辑权威故障转移共4次；双候选竞争2轮，各仅1胜者，连同已有活动权威时竞争共4拒绝。旧权威/在途旧会话8拒绝，吊销标记缺失导致的状态回退2拒绝，冻结写入2拒绝，泄漏旧签名根冒充新根2拒绝。各类拒绝共54次（不同断言，不含正常幂等）。
- 2旧锚点、2新锚点，4次合法幂等无新增；12合成事件PG链对账，4不确定历史事件不因恢复自动采信。文件历史精确断言。
- AI自审非独立审批；回滚可独立revert文档和测试提交。该mTLS语义模拟并非真实TLS/X.509握手；无真实网络、PKI/证书链、私钥托管、证书轮换和可信时钟、独立节点进程、网络分区共识、持久任期/撤销表或多协调者竞争。故障转移假定单一线性化协调者仍存活、故障已确认、文件证据共享且完整；任期和事故世代下界在协调者内存中。单槽会话仅候选，不代表生产并发容量；协调者自身崩溃恢复、双活和确认丢失待验。不能将此模拟计为正式门禁。

```text
W3_NODE_IDENTITY ledgers=2 client_nodes=4 authority_nodes=4 failovers=4 missing_cert_reject=2 rogue_ca_reject=2 unlisted_or_substituted_reject=4 scope_reject=6 cert_time_reject=6 server_proof_reject=4 client_proof_reject=2 payload_reject=2 session_replay_reject=2 node_revocation_reject=6 split_leader_reject=4 old_leader_reject=8 incident_rollback_reject=2 frozen_reject=2 old_signer_reject=2 old_anchors=2 new_anchors=2 replay_noop=4 committed_events=12 uncertain_gap_events=4
```

正式G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO。生产写入冻结默认OFF，不发布、不部署、不合并main。
