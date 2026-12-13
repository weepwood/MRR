# HTTP Range续传与版本绑定隔离验收（2026-12-12）

基线fe884233，测试47a37db6。P1候选、错误披露潜在P0；仅test及本地runner，真实Spring Boot/Tomcat随机回环端口、外部HMAC签发/兑换/鉴权、独立PG16空库及32MiB合成文件。测试围栏默认关闭，经显式scope及临时库/文件路径校验才打开。无生产Bean、迁移、配置变化。

## 实测

执行 `python3 scripts/local_backend_verify.py --scope http-range-fence` 两轮，首轮PID77250退出0，25.66秒；审查补强未绑定会话、旧If-Range回退及主档行版本变化，最终PID77551退出0，26.11秒，Maven24.710秒。28/28单测、1/1 PG集成（沿用既有集成方法）、Runner8/8（`python3 -m unittest discover -s scripts/tests -p test_local_backend_verify.py -q`，首轮通过，后续未修改runner），失败/错误/跳过0。日志 /tmp/mrr-http-range-run{1,2}.{log,exit}、/tmp/mrr-it-s1udwqhe/maven.log；两新集群均已停止并清理数据。两轮不累计。

- 真实206响应读取1024字节后TCP reset；同会话从1024续传，逐字节及全文件SHA-256一致。断流INTENT+FAILED，续传INTENT+SUCCESS。
- 5次206成功（续传、首段、后缀段、新绑定2段），Content-Range、Content-Length、no-store及字节对账；越界416空响应1次并记FAILED；未验证If-Range按现行契约回退200完整文件1次并记SUCCESS，不能将完整响应拼接至旧片段。
- 合成绑定记录会话哈希、扫描ID、主档ID、主档及扫描行xmin/快照、文件SHA-256；扫描行ABA、主档行版本变化、同长度字节变化、未绑定会话触发拒绝；旧Range、无Range及旧If-Range回退均不得绕过。7/7返回409、空体、无Content-Range，真实专用账本INTENT+DENIED。新签发并显式绑定后仅验证新版本字节，不与旧版本拼接。
- 专项15组30事件，另2次真实票据签发与2次兑换共4组8事件；原90次HTTP+本轮19次=109次，20路32组64事件，逐请求action/client/user/result对账且全账本无多余或缺失。主档/扫描行数不变，合成版本及字节变化为刻意故障注入。AI自审、diff检查通过。

原始标记：
```text
HTTP_RANGE source_bytes=33554432 reset=1 resumed_sha256=1 partial_success=5 invalid_range=1 if_range_full=1 stale_or_unbound=7 fresh_bindings=2 range_pairs=15
CUSTOM_RESULT routes=20 requests=109 public=30 doc_invalid=5 external_invalid=24 scope_denied=2 logout_noop=3 auth_cases=6 fail_closed=4 audit_pairs=32 audit_events=64
```

## 剩余门禁

仅真实外部单图HTTP接入测试专用前置围栏，顺序故障注入，不是生产事务内版本校验及排空协议。会话绑定由可信测试夹具写入，不是实际票据签发原子绑定；xmin及全文件读取哈希不可直接作为生产版本/吞吐设计，校验与打开之间TOCTOU、跨实例、持久世代及真实合并拆分仍待。未验证异步导出任务Range版本绑定、NAS/OSS、Nginx、审计终态故障恢复；导出Range仅既有单测回归。正式G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO；生产写入冻结默认OFF，不发布、不部署、不合并main。可分别git revert测试与文档。
