# TOCTOU竞争与原子绑定候选隔离验收（2026-12-12）

基线31e53248，测试0a889330。P1候选、错误披露潜在P0。仅test与显式本地runner；两类独立PG16空库、Java21、真实回环HTTP和本地合成文件，不修改生产Bean、迁移或配置。

## 实测

- `python3 scripts/local_backend_verify.py --scope ld-external-fence`：首轮PID78334退出0，25.61秒；审查收紧合并入口排空检查与源句柄所有权，最终PID78909退出0，25.68秒，Maven24.178秒。18/18单测、61/61集成（47候选含继承+14既有外部访问，较59新增2）。日志 /tmp/mrr-toctou-atomic-run{1,2}.{log,exit}、/tmp/mrr-it-h9rlbqsj/maven.log。
- `python3 scripts/local_backend_verify.py --scope http-toctou`：PID78634退出0，25.56秒，Maven24.172秒；28/28单测、1/1 PG集成（沿用既有方法）；继承109请求，新增2请求，20路111请求、34组68事件。最终候选修改仅数据库夹具，HTTP专项证据可复用。日志 /tmp/mrr-toctou-http-run1.{log,exit}、/tmp/mrr-it-xayo5gck/maven.log。
- Runner8/8（`python3 -m unittest discover -s scripts/tests -p test_local_backend_verify.py -q`）。各专项失败/错误/跳过0；单测范围有重叠，不累计重复轮次或宣称唯一总数。临时集群均停止并清理数据。diff检查通过，AI自审非独立审批。

## 竞争矩阵

1. 旧HTTP测试前置围栏：真实请求通过版本检查后由闩锁暂停；另一线程同长度改写合成文件；实际控制器仍返回206及新字节，INTENT+SUCCESS，复现1次；后续旧绑定409拒绝、INTENT+DENIED 1次。这是旧测试围栏的已知缺陷证据，不是实际医院披露。
2. 原子候选：兑换事务内持久会话绑定及扫描摘要（仅64KiB以内非空快照），准入在五表锁下验证会话/主档/扫描归属、打开真实文件、读取并校验摘要、登记OPEN及INTENT，提交后才能输出同一份内存快照。检查后替换拒绝1次，租约及披露INTENT均回滚；准入后改写源文件仍仅返回已验证原字节1次；旧摘要重试拒绝1次；超预算绑定失败，票据仍未消费、会话及摘要行不增长1次。成功影像审计配对1次。
3. 并发合并：读取先持锁、排空竞争NOWAIT返回55P03；读取提交后排空，持久OPEN阻断合并并记录回滚1次。释放读取后新审批计划合并；合并先持锁、旧会话读取竞争55P03，提交后旧会话拒绝；重开目标、新绑定读取正确。影像审计2组、合并审计2组，OPEN 0。
4. 两候选测试合计3组影像成功配对、2组合并配对。拒绝发生于准入事务提交前时无已提交披露INTENT，不等于已建立独立拒绝审计。HTTP缺口复现2组在34组HTTP账本内，不混算候选审计。

原始标记：
```text
HTTP_TOCTOU legacy_stale_disclosure=1 post_change_reject=1 audit_pairs=2
CUSTOM_RESULT routes=20 requests=111 public=30 doc_invalid=5 external_invalid=24 scope_denied=2 logout_noop=3 auth_cases=6 fail_closed=4 audit_pairs=34 audit_events=68
LD02 ATOMIC_RACE lock_reject=2 in_flight_rollback=1 merge_commit=1 old_session_reject=1 fresh_read=1 image_pairs=2 master_pairs=2 open=0
LD02 ATOMIC_SNAPSHOT checked_replacement_reject=1 post_admission_immutable=1 stale_retry_reject=1 binding_rollback=1 success_pairs=1 open=0
```

## 剩余正式门禁

候选只接入数据库测试夹具，未替换真实HTTP旧前置围栏；该旧围栏不得启用。摘要在兑换时绑定，不证明票据签发时文件版本固定。64KiB内存快照及五表锁只用于有界合成证明，非生产大文件方案；尚需不可变对象版本/流式校验、正式HTTP与排空联锁、独立拒绝审计、提交未知、跨主机、真实NAS/OSS及导出Range。正式G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO；生产写入冻结默认OFF，不发布、不部署、不合并main。
