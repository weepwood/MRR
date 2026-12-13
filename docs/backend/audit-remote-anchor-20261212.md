# W3/G04 异地锚点Mock回滚、权限及断网补锚隔离验收（2026-12-12）

基线73acdff6，测试fc1109c4。P1候选，仅test夹具、w3-audit-chain scope、独立PG16空库及Java21。远端为127.0.0.1临时HTTP服务，独立文件目录和本地可信见证目录，不接真实异地服务，不改生产DDL、Bean、账号或配置。

## 实测

`python3 scripts/local_backend_verify.py --scope w3-audit-chain` 两轮：PID90296退出0、20.60秒；补错误远端扩展与DB/远端协同回滚后PID91269退出0、21.09秒，Maven19.717秒。单测16/16、PG集成24/24（继承22、新增2）、Runner8/8；失败/错误/跳过0，轮次不累计。日志 /tmp/mrr-remote-anchor-run{1,2}.{log,exit}、/tmp/mrr-it-ern_db4n/maven.log、/tmp/mrr-it-ay4u2911/maven.log；两隔离集群停止清理，socket空，diff检查通过。

- 远端持久追加沿用本机检查点文件force、目录force、CAS和不可覆盖发布；读令牌仅GET、写令牌仅POST，随机无关令牌/匿名拒绝，删除与覆盖方法均拒绝。每账本6项403，共12；过期CAS及同序号冲突每账本2项409，共4。令牌是测试随机能力，不是实际IAM/OS权限；服务与见证在同一进程、同宿主。
- 见证历史必须是远端历史的精确前缀，且通过PG只读一致快照独立验证。真实文件尾部移除2次、同序号校验和自洽分叉2次，均拒绝；远端恢复2次后幂等无操作2次。另每账本授权写入者提交错误摘要（服务接收201），见证验证2/2拒绝；数据库事件/链/head与远端共同回滚到序号2，每账本4事件删除，远端和DB自洽校验通过但独立见证2/2检出。各故障均未改变可信见证。
- 实际停止回环HTTP监听器，2账本各提交4事件，2次网络失败见证仍在序号2；同端口恢复后补2检查点覆盖8事件，2次正常重放无新增。远端持久提交后主动关闭HTTP exchange不回响应2次，见证保持序号6；重新读取并验证远端序号8后补齐见证4事件覆盖，不重复发布。恢复专项合计16已提交事件、2回滚事件排除、未锚定事件0，双方历史逐条相等。没有补造业务审计事件。Mock及执行器关闭，临时目录由JUnit清理。
- 本批不证明实际异地主机、TLS/mTLS、独立系统权限、真实网络分区/长时积压、远端持久签名/WORM、跨主机并发及密钥轮换；若数据库、远端和可信见证同时被控制或回滚，或尾部尚未被见证，不能保证检出。授权远端写者仍可能造成拒绝服务，需独立签名/授权及恢复流程。服务当前仅测试顺序调用，不宣称多写者并发容量；完整历史扫描仅有界合成样本。AI自审非独立审批，独立revert测试和文档可回滚。

```text
W3_REMOTE_ANCHOR ledgers=2 permission_denied=12 cas_conflict=4 remote_rollback=2 remote_fork=2 witness_unchanged=4 restored=2 replay_noop=2 false_extension_reject=2 coordinated_rollback_reject=2
W3_REMOTE_RECOVERY ledgers=2 offline_reject=2 unanchored_catchup=8 checkpoint_backfill=2 ack_disconnect=2 ack_reconciled_events=4 replay_noop=2 committed_events=16 rollback_events=2 pending_events=0
```

正式G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO。生产写入冻结默认OFF，不发布、不部署、不合并main。
