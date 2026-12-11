# NAS/OSS不可变存储Mock世代及断流恢复隔离验收（2026-12-12）

基线8f3ec577，测试b8a53a05。P1候选，错误披露潜在P0。仅test夹具及显式runner scope；独立PG16空库、Java21、合成文件、回环OSS HTTP，不连接真实NAS/OSS或生产，不改生产Bean、配置、迁移。

## 实测

`python3 scripts/local_backend_verify.py --scope ld-storage-version` 两轮：首轮PID84917退出0，32.51秒；补验已准入句柄跨版本固定性及对象数量，最终PID85255退出0，32.84秒，Maven31.363秒。22/22存储单测、63/63 PG集成（49候选含继承+14既有外部访问，较62新增1），Runner8/8（`python3 -m unittest discover -s scripts/tests -p test_local_backend_verify.py -q`），失败/错误/跳过0，轮次不累计。日志 /tmp/mrr-storage-version-run{1,2}.{log,exit}、/tmp/mrr-it-_uwprmmo/maven.log。两新集群停止，数据/临时密码清理、socket为空，diff检查通过。

- NAS使用真实NasArchiveImageSource及受控本地目录，原生流替身在128KiB后抛IO异常；OSS使用真实OssArchiveImageSource/OssObjectReader及AWS SDK访问回环HTTP服务器，固定Content-Length响应在128KiB后实际截断。每类2MiB合成对象，旧/新同长度内容仅末字节差异，恢复原字节作为第三世代。
- PostgreSQL独立指针行锁+CAS串行发布，不可变键CREATE_NEW，世代1→2→3各一组；两类共6版本、6合成绑定、6对象。每类过期CAS拒绝1及覆盖拒绝1，文件数量3，无过期写入暂存。旧凭据拒绝各3（第一代对第二代，第一/第二代对第三代），其中ABA拒绝各1，拒绝均发生在上游打开前；独立拒绝账本6组12事件。
- 每类断流2次，同世代重新打开固定对象键、重读校验128KiB前缀、拼接剩余内容，完整长度与SHA-256一致各1。第二次断流后切换世代，旧续传拒绝各1（含于旧凭据拒绝）；已准入的第二代句柄跨第三代发布后仍只读第二代摘要各1，第三代新凭据读取各1。共10次上游打开、4断流、2续传恢复、2固定句柄验证、2新版本完整读取；NAS/OSS并发许可归零，Mock服务及执行器关闭。无声称旧已发送字节可撤回。
- 绑定为测试专用UUID，不冒充真实外部票据/会话；拒绝审计复用独立合成账本，不是生产审计。数据在测试临时目录内，由JUnit清理；本轮不执行真实HTTP入口接入，不增加生产API。

原始标记（两来源各一）：
```text
LD02 STORAGE_MOCK kind=NAS bytes=2097152 generations=3 aba_reject=1 stale_reject=3 stale_cas=1 overwrite_reject=1 cuts=2 same_version_resume=1 changed_version_resume_reject=1 pinned_read=1 fresh_read=1 objects=3 upstream_opens=5 digest=564b655137163a40c17ce34283dcb032270e59958a4b552269d87b3c46876506
LD02 STORAGE_MOCK kind=OSS bytes=2097152 generations=3 aba_reject=1 stale_reject=3 stale_cas=1 overwrite_reject=1 cuts=2 same_version_resume=1 changed_version_resume_reject=1 pinned_read=1 fresh_read=1 objects=3 upstream_opens=5 digest=564b655137163a40c17ce34283dcb032270e59958a4b552269d87b3c46876506
```

## 剩余门禁

世代按每类模拟逻辑对象独立递增；仅受控写入口CREATE_NEW及顺序CAS负例，不证明实际存储WORM、OSS VersionId/If-Match/原生Range、NAS SMB权限/原生断线、并发发布或断电后的持久性。断流恢复为同版本完整重开、校验前缀并拼接，不是原生Range；2MiB测试在内存暂存，不代表生产大文件资源预算。对象写入与DB发布跨资源原子性、未知提交及孤儿回收未验，拒绝独立审计未证明崩溃补账；正式票据/会话、真实HTTP、主档排空与存储世代统一接入仍待。AI自审非独立审批。正式G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO；生产写入冻结默认OFF，不发布、不部署、不合并main。
