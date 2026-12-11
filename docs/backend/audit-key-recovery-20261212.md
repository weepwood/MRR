# W3/G04 签名密钥泄漏吊销与新信任根恢复隔离验收（2026-12-12）

基线9c2ff024，测试49683d6d。P1候选，仅test夹具、w3-audit-chain scope、独立PG16空库、Java21。本机追加式文件Mock，独立历史见证目录及恢复授权公钥；所有Ed25519私钥为随机合成内存密钥，无生产DDL、Bean、账号、配置或迁移改动。

## 实测

`python3 scripts/local_backend_verify.py --scope w3-audit-chain` 两轮：PID95128退出0、21.87秒；补错误边界、吊销缺失旧入口冻结及恢复证书篡改后PID96227退出0、21.88秒，Maven20.498秒。16/16单测、26/26 PG集成（继承25、新增1）、Runner8/8；失败/错误/跳过0，轮次不累计。日志 /tmp/mrr-key-recovery-run{1,2}.{log,exit}、/tmp/mrr-it-zsjgw5li/maven.log、/tmp/mrr-it-i498npap/maven.log；两集群停止并清理数据、socket空，diff检查通过。

- 2账本模拟同一未轮换签名根泄漏；每账本序号2的原签名记录独立见证确认，序号4的真实摘要签名和序号6的伪造摘要签名均数学有效、均被旧入口接纳，但无可信见证。旧记录6条完整保留，其中2条可信、4条隔离（2条与DB一致、2条伪造与DB不一致）。历史判断依据独立见证精确前缀而非签名者自报时间；不删除、不重签、不自动采信泄漏窗口。
- 独立授权签署吊销证书，绑定账本、旧公钥指纹、可信边界、见证与全部旧记录摘要；共享文件锁内检查证据快照，2陈旧证据、2泄漏私钥伪造吊销拒绝。2次吊销持久化、2次重放无新增；每账本旧锚点重放、新签名、普通轮换3入口拒绝，共6。已吊销未获恢复授权时2次恢复读取拒绝。
- 通过只读PG一致快照验证可信序号2及现有链头6后，独立授权签署恢复证书，绑定吊销证书摘要、审查基线及每账本不同的新公钥，明确UNCERTAIN_GAP。2账本共8条历史事件处于不确定区间，不因重新签名或DB自洽而被证明真实。2非法授权、2泄漏密钥复用、2倒退基线、2同序号错误摘要、2冲突恢复均拒绝。2新根建立、2恢复证书重放无新增。
- 新根签署序号8各1个；4旧密钥冒充/旧key ID拒绝，2新签名重放无新增；重开持久记录验证2/2，并与PG链对账。合计16已提交事件，4条新根后新增事件；8条历史不确定事件保留隔离状态。证据文件删除2、吊销记录缺失2、恢复证书伪造2均阻断恢复校验；恢复标记仍在时旧入口回退2/2拒绝。旧6记录、可信/隔离分类在恢复后保持原样。
- 边界：本批仅单次未轮换根泄漏、预先可信见证及独立未泄漏恢复授权者假设。仅本地标记冻结，若特权方同时移除吊销和恢复标记、回滚见证或控制授权根，无法保证拒绝；未接HTTP/真实异地WORM、HSM、密钥泄漏识别、可信时间/法定保留、多轮撤销、授权根自身灾难恢复、跨主机吊销传播及失联节点隔离。恢复授权前DB审查仅为测试调用流程，并非外部人工审批或业务真实性证明；不能以恢复链头覆盖不确定事件。AI自审非独立审批，独立revert测试及文档，无业务迁移。

```text
W3_KEY_RECOVERY ledgers=2 revocations=2 historical_trusted=2 quarantine=4 plausible_quarantine=2 forged_quarantine=2 stale_revocation_reject=2 unauthorized_revocation=2 old_epoch_reject=6 frozen_recovery_reject=2 unauthorized_recovery=2 old_key_reuse_reject=2 backward_base_reject=2 new_roots=2 conflict_recovery_reject=2 impersonation_reject=4 uncertain_gap_events=8 new_anchors=2 replay_noop=6 evidence_loss_reject=2 missing_revocation_reject=2 legacy_fallback_reject=2 bad_base_digest_reject=2 recovery_certificate_tamper_reject=2 preserved_old_anchors=6 committed_events=16
```

正式G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO。生产写入冻结默认OFF，不发布、不部署、不合并main。
