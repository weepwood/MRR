# 真实HTTP断流与重试审计隔离验收（2026-12-12）

基线084f6e4d，测试fd5cedf9。P1候选、错误披露潜在P0。仅test及本地runner显式scope；复用实际Spring Boot/Tomcat随机回环端口、真实外部HMAC签发/兑换/鉴权、PG16独立空库、真实本地影像及ZIP输出。严格INTENT仅在合成隔离启用。无生产Bean、迁移、配置变更。

## 实测

执行 `python3 scripts/local_backend_verify.py --scope http-disconnect`，PID76418退出0，26.80秒，Maven25.423秒。32/32定向单测、1/1 PG集成（沿用原真实HTTP集成方法，增加6次HTTP，不虚增测试方法）、Runner8/8（`python3 -m unittest discover -s scripts/tests -p test_local_backend_verify.py -v`），失败/错误/跳过0。包含既有真实Tomcat慢客户端断流后句柄关闭恰1次与下一请求恢复的单测。日志 /tmp/mrr-http-disconnect-run1.{log,exit}、/tmp/mrr-it-bpdq4wf1/maven.log；新集群已停止、数据清理。

- 32MiB确定性不可压缩合成字节，保留PNG前缀，非真实医疗影像或有效大PNG解码验证。单图、整案ZIP各以真实TCP客户端接收HTTP200、no-store及1024字节响应体前缀后SO_LINGER=0关闭（ZIP前缀含HTTP传输分块帧）；不是输出流Mock。服务端按请求ID各持久INTENT+FAILED，2/2，无虚假SUCCESS。
- 单图及ZIP各完整重试两次，4/4 HTTP200；单图逐字节相等、ZIP解压单条目逐字节相等，4/4独立INTENT+SUCCESS。每次读取有独立审计事实，幂等指业务数据不改变，不是跨请求审计去重或写命令幂等。主档/扫描/患者/票据/会话行数不变，扫描整行及源文件逐字节一致；正常会话访问时间更新不声称全库零写入。
- 继承原90次HTTP，加6次断流/重试，20路96请求、19组38事件（原13组26事件+新增6组12事件），逐请求action/client/user/result及全账本总数对账，重复/多余/缺失0；4项既有INTENT故障阻断复验通过。AI自审，diff检查通过。

原始标记：
```text
HTTP_DISCONNECT routes=2 bytes_per_source=33554432 resets=2 prefix_bytes=1024 failed_pairs=2 successful_retries=4 retry_pairs=4 duplicate_events=0
CUSTOM_RESULT routes=20 requests=96 public=30 doc_invalid=5 external_invalid=24 scope_denied=2 logout_noop=3 auth_cases=6 fail_closed=4 audit_pairs=19 audit_events=38
```

## 剩余门禁

真实外部HTTP断流子证据，不代表候选版本绑定/跨实例排空已经接入实际HTTP；未测生产导出任务下载、Range续传、Nginx缓冲、NAS/OSS、TLS/HIS、真实PG提交应答丢失、终态审计落库失败恢复、双重崩溃。当前SUCCESS仅表明服务器输出完成，不证明客户端持久保存；无法召回已发送字节。生产单实例约束不变，G0/8、W0/7、LD0/12、D0/8、S0/8，NO-GO；生产写入冻结默认OFF，不发布、不部署、不合并main。测试及文档分别可git revert。
