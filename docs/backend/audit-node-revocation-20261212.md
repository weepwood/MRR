# W3/G04 跨节点吊销传播与失联隔离模拟验收（2026-12-12）

基线 d06ba4e8，测试 12419284。P1候选，仅test夹具，复用签名锚点及密钥恢复Mock；独立PG16合成空库、Java21、随机内存Ed25519密钥。无生产Bean、DDL、接口、配置、部署变动。采用逐次在线授权，不签发离线租约，不允许节点脱离中心独立发布；该可用性取舍仅用于候选模拟。

## 实测与复核

`python3 scripts/local_backend_verify.py --scope w3-audit-chain` 两轮退出0，第一轮Maven20.968秒，补伪造状态转换及权威重启拒绝后第二轮Maven20.913秒、Runner进程22.39秒。最终16/16单测、27/27 PG集成（继承26、新增1），Runner8/8（`python3 -m unittest discover -s scripts/tests -p test_local_backend_verify.py -v`）；失败/错误/跳过0。轮次不累计。日志 /tmp/mrr-node-revocation-run{1,2}.{log,exit}、/tmp/mrr-it-msxc2xit/maven.log、/tmp/mrr-it-m_z58mss/maven.log；两集群停止、data移除、socket为空、diff检查通过。

- 两账本各3逻辑节点，签名状态绑定账本、世代及旧公钥指纹/吊销证书摘要/恢复证书摘要。每次追加在同一权威monitor内确认当前状态并落锚。世代1正常、2吊销冻结、3新根恢复；2次吊销、2次恢复，4伪造状态转换拒绝且权威状态保持。
- 吊销后连接正常但尚未同步的节点并发旧请求拒绝4次；加上旧状态重放与恢复后未同步请求，陈旧世代拒绝共12次。冻结世代4次写入拒绝。1次其他账本签名状态拒绝、6次伪造状态/旧密钥冒充拒绝。
- 失联节点仍持有缓存，但8次离线写入/接收旧状态均拒绝；重连清除缓存、节点重建默认未同步，合计6次未同步拒绝（包含首次启动）。2次节点重建重新同步通过；权威进程已有吊销/恢复标记时4次模拟重建拒绝，不回退为旧根。
- 2旧锚点及2新锚点，8次幂等重放无新增，12合成事件PG链对账，4不确定间隔事件保留（恢复证书UNCERTAIN_GAP），不因新根签署自动认证。所有拒绝路径后精确对账文件历史。
- AI自审非独立审批：读取完整测试差异，复核断言及两轮实际日志，未引入业务代码或迁移。可独立revert文档及测试提交。隔离模拟仅单JVM对象、共享权威monitor、文件Mock，未测真实跨主机网络、TLS/节点身份与恶意节点绕过、权威高可用/恢复、在途网络响应、时延与吞吐、可信时间或离线租约；本地标记同时删除或权威根泄漏不在保证范围。不把逻辑节点计为真实部署节点，不把模拟通过计为正式门禁通过。

```text
W3_NODE_REVOCATION ledgers=2 nodes=6 restarts=2 revocations=2 recoveries=2 stale_epoch_reject=12 partition_reject=8 sync_required_reject=6 frozen_reject=4 signature_reject=6 invalid_transition_reject=4 authority_restart_reject=4 foreign_ledger_reject=1 old_anchors=2 new_anchors=2 replay_noop=8 committed_events=12 uncertain_gap_events=4
```

正式G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO。生产写入冻结默认OFF，不发布、不部署、不合并main。
