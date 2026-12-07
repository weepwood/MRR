# ImageContentTomcatTest 关闭时序回归

## 证据与边界

PR #926 run 47836847917（ebb24a90）首次使用新 Maven 缓存，依赖解析成功，1446 个后端测试中 ImageContentTomcatTest.slowClientDisconnectReleasesClaimedStreamAndNextRequestRecovers 在第 89 行失败，expected 2 but was 1。前置慢客户端断开、首流关闭与异常、后续 HTTP 200 及完整单字节正文断言均已通过。ImageContentResponse 的异步 StreamingResponseBody 使用 try(content) 在输出后关闭；客户端收完 Content-Length 与服务器关闭不是同步边界。当前证据符合测试观测时序竞争，不足以证明所有生产资源关闭路径均正确。

只修改隔离测试 Probe：第二个流 close 更新计数和 active 状态后发出 nextClosed latch；客户端确认正常响应后最多等 5 秒再断言 active=false、closeCount=2。首流原有失败/关闭/连接恢复断言不变。不引入 sleep、整套测试重跑、异常吞掉、生产逻辑或配置变更。

## 验证

实际远端旧断言红灯如上；未在本地声称复现原竞态。修复后的真实 Tomcat/loopback TCP 测试临时 RepeatedTest(12)，12/12 通过，零失败/跳过；恢复正常 @Test 后 `bash ./mvnw -o -B -ntp test '-Dtest=ImageContent*Test,PendingImageStreamTest' -Dlocal.config.exclude=true -Djacoco.skip=true` 实际执行17项均通过（控制器7、服务9、Tomcat1；未声称匹配名称的其他测试执行）。仍需远端完整候选及实际资源生命周期验收。独立 revert 即可恢复测试，无生产数据影响。
