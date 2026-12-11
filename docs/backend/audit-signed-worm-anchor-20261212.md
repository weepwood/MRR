# W3/G04 签名与WORM锚点候选隔离验收（2026-12-12）

基线6516ed24，测试de94d933。P1候选；仅test夹具、w3-audit-chain scope、独立PG16空库、Java21。独立本机文件目录模拟追加式WORM，不接真实异地服务，不改生产DDL、Bean、账号、配置或迁移。

## 实测

`python3 scripts/local_backend_verify.py --scope w3-audit-chain` 两轮：PID92662退出0、21.08秒；补未知密钥、损坏签名、错误信任根和中段删除后PID93690退出0、21.49秒，Maven20.135秒。16/16单测、25/25 PG集成（继承24、新增1）、Runner8/8；失败/错误/跳过0，轮次不累计。日志 /tmp/mrr-signed-anchor-run{1,2}.{log,exit}、/tmp/mrr-it-1dw3krak/maven.log、/tmp/mrr-it-cx5k2uwb/maven.log；两集群停止清理、socket空，diff检查通过。

- Java原生Ed25519，随机生成初始签名、新签名、轮换授权及无关密钥4对，仅测试内存使用。签名覆盖协议域、账本、key ID、前一及当前序号/摘要；轮换证书由独立固定授权公钥验证，绑定账本、旧/新key ID、已提交边界及新公钥。2账本各序号2/4/6，边界2后仅新密钥可签；6检查点（旧2、新4），新实例仅凭预置信任公钥和持久轮换证书重验，6/6与PG真实账本前缀一致，12事件覆盖、未锚定0。
- 提前新密钥2、无关签名2、未知key ID2、签名字节损坏2、摘要/账本/前序/序号变更8；错误初始/授权信任根4，均拒绝。轮换未授权2、边界错误2、冲突轮换2、轮换后旧密钥签署2，均拒绝；2次正常轮换、旧签名历史保留可验。
- 文件force、进程锁、不可覆盖硬链接发布与目录force。每账本2次同名实际文件创建冲突（锚点/轮换证书），合计4；另2次合法签名但同序号冲突拒绝；6次相同锚点/轮换请求幂等无新增。协议无更新/删除入口，不声称操作系统级WORM。
- 直接特权文件修改模拟锚点内容篡改2、轮换证书篡改2、缺失轮换证书2、中段锚点删除2，均拒绝；恢复原文件后完整历史再验通过。新专项未把签名服务接入现有回环HTTP锚点；此前HTTP权限证据仍为独立继承项，不冒充签名HTTP协议端到端验收。
- 边界：单次k1→k2轮换模拟、未验证多轮/撤销/泄漏追溯、跨部署身份、硬件密钥/HSM、可信时间、真实异地WORM保留与法律保全、跨主机并发及权限隔离。签名不能单独证明末尾完整性或签名者提交事实真实性；完整尾部及轮换记录同时回滚仍须独立单调见证，私钥泄漏后需另行授权恢复。特权用户仍能改删本机文件，本轮仅证实受控入口不可覆盖与篡改检测。全量小样本验证非生产预算。AI自审非独立审批，独立revert测试和文档可回滚。

```text
W3_SIGNED_WORM ledgers=2 signed_anchors=6 historical_k1=2 active_k2=4 rotation=2 early_key_reject=2 rogue_signature_reject=2 payload_mutation_reject=8 unauthorized_rotation=2 boundary_reject=2 rotation_conflict=2 retired_key_reject=2 same_seq_reject=2 physical_create_conflict=4 replay_noop=6 file_tamper_detected=2 rotation_tamper_detected=2 missing_rotation_reject=2 unknown_key_reject=2 damaged_signature_reject=2 wrong_trust_root_reject=4 missing_middle_reject=2 verified=6 pending_events=0
```

正式G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO。生产写入冻结默认OFF，不发布、不部署、不合并main。
