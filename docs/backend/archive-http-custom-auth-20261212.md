# 公开及自定义鉴权HTTP入口专项隔离验收（2026-12-12）

基线4e2738d0，测试3458bae4；P1候选验收、越权披露潜在P0。只新增显式Experiment和原生runner scope，真实Spring Boot/Tomcat回环随机端口、Java21、独立新PG16空库，合成编号、患者、扫描、本地PNG及运行时生成的外部HMAC密钥。未接入生产版本围栏、未修改生产代码/迁移/默认开关，不访问真实医院数据。外部集成与strict-intent仅测试环境显式启用；公开端点不错误地要求登录，匿名退出仍清Cookie而不授予权限。

## 结果及对账

执行 `python3 scripts/local_backend_verify.py --scope http-custom-auth`。最终PID73368退出0，23.51秒，Maven22.115秒，单测22/22、集成1/1、Runner8/8、diff检查通过，失败/错误/跳过0。最终新集群 /tmp/mrr-it-z944he0c 停止、数据及PNG目录清理。日志 /tmp/mrr-custom-http-run7.{log,exit} 和该集群maven.log。最终90个实际HTTP请求覆盖20个路径，与运行时[入口矩阵](archive-http-entry-fence-matrix.tsv)公开/自定义鉴权集合逐项相等，保留前一轮未测历史列，新列custom_auth_evidence记录本轮证据。并非90个独立测试方法，也不与前轮1144次请求累计。

|入口/场景|实测|
|---|---|
|10个公开GET|匿名、签名被篡改的Bearer、真实短时签发后过期Bearer各10次，30/30 HTTP200；合成医疗标识/密钥/数据库连接等指定敏感内容未出现，无Set-Cookie；文档配置3字段、开发者模式及权限旁路关闭|
|文档访问校验|匿名、错误类型的正常JWT、过期文档JWT、篡改签名及其他无效凭证5/5返回401，合法合成文档token 204，护士内部文档403；无响应体|
|登录、注册|匿名/篡改/过期Bearer下错误账号凭据及非法注册各3次，共6次4xx，无token，账号数量不变；另真实只读健康状态注册503一次。匿名入口本身允许正常登录/申请注册，不能把无Bearer当作独立拒绝理由|
|HMAC票据|缺头、错误签名、过期签名401各1；重复nonce409一次，四次有效签发成功并审计|
|票据兑换|缺票据400、无效/过期/重放401各1；三次有效兑换，Cookie HttpOnly/SameSite/Path校验|
|外部上下文、列表、单图、下载|四路各匿名、无效、数据库期限过期、已退出session 401，共16次；合规上下文/列表/单图/ZIP各1成功；未授批量下载及越权病案列表各403一次；真实单图及ZIP解压字节一致、无缓存|
|退出|匿名、无效、过期session三次安全清Cookie成功；两个有效session退出各1审计；其中一份旧会话退出后四路401|
|披露审计故障|真实PG CHECK约束分别拒绝SESSION_CONTEXT、ARCHIVE_VIEW、IMAGE_VIEW、ARCHIVE_DOWNLOAD的INTENT，4/4 HTTP503，无指定敏感内容、对应账本写入0|
|外部账本|按独立HTTP request_id、action、client_id、external_user_id逐请求对账13/13，恰1 INTENT+1 SUCCESS，26条实际持久事件，总数与预期一致，缺失/多余0。4签发+3兑换+4披露+2退出，其他拒绝未产生成功披露事件|

初轮构造负TTL被真实JWT签发器拒绝；第二轮动态列表配置缺同一属性源client-id/IP，正向签发401；第三轮低位BAH/SJH不等被真实身份校验409，修正合成夹具及MyBatis映射。第四轮79请求/8配对退出0，第五轮85请求/13配对含真实文件与单图故障退出0。第六轮加强4xx断言发现注册被启动只读健康联锁503阻断，不能当作参数验证；最终轮先证实503，再用独立回环HTTP合成影像源实际HEAD健康探测并刷新真实readiness，确认非只读后运行6次原生校验，未stub或绕过生产拦截器。失败轮1/2/3/6退出1并停止各自合成库，保留日志及失败目录；日志 /tmp/mrr-custom-http-run{,2,3,4,5,6}.{log,exit}。首个较大工具写入被安全检查拦截，无仓库变化；后续使用运行时生成合成密钥的独立测试实现。历史结果不替换或加总。

## 边界与剩余正式门禁

覆盖20/20是现行HTTP鉴权负例和指定正向披露，不是所有认证语义/参数组合/完整生产LD通过。公开GET的200为正确契约，退出无效Cookie也不应返回401。登录注册正向创建/审批、账号持久撤权和文档JWT重新核权未验；文档合法token为合成签发器产生而非完整会话签发流程。HMAC仅回环允许来源，真实HIS/IP白名单/代理信任、TLS及安全Cookie、请求体篡改及并发nonce、真实网络断流/Range及跨实例未覆盖；ticket/session数据库时间直接在合成库推进过期，不是长时间等待。外部strict-intent在本轮开启（不等于生产默认开启）；账本按现有外部审计契约记录合成身份，不把它当作内部脱敏医疗账本或独立不可变锚点；OUTCOME落库故障、告警及成功事实恢复、多实例竞争、主档合并拆分后的旧票据失效与排空、309条未精确版本绑定均仍待。实际医疗事实三表行数未变，无真实数据操作。正式G0/8、W0/7、LD0/12仍NO-GO，AI自审不替代院方审批。生产写入冻结、未发布、未部署、不合并main。可独立revert测试及文档提交。

原始最终结果：
```text
CUSTOM_AUTH_HEALTH degraded_register=1 healthy_validation=6
CUSTOM_RESULT routes=20 requests=90 public=30 doc_invalid=5 external_invalid=24 scope_denied=2 logout_noop=3 auth_cases=6 fail_closed=4 audit_pairs=13 audit_events=26
```
