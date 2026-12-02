# 跨标签页会话资料竞态

风险 P1；关联 #480。负责人 Codex，分支 `codex/session-privacy-review`，工作区 `D:/Project/CodexWorkTress/session-privacy-review/MRR`，基线 `9e12efad5edf50b666e36ce1d0f1631779be72c9`。仅本地工作，不连接真实患者数据。

## 范围与事实

用户资料刷新复用 `user` store 的会话与请求代次，跨标签令牌变化由 `App.vue` 的 storage 事件触发清理。另一标签已退出或切换账号、但当前页尚未处理该事件时，旧资料响应此前仍通过本页代次检查，重新写入共享存储或覆盖新账号资料。使用合成数据的两项测试在原实现均失败；不声称绕过后端授权。

在已跟踪共享令牌的会话中，资料刷新落地和强制改密标记前核对当前共享令牌，拒绝过期会话写入；存储不可用时保留原有内存会话语义。无 API、数据库、部署或权限模型变更；不处理既有种子口令、所有跨标签交错及现场浏览器安全策略。

## 验证与审查

- `pnpm exec vitest run src/store/modules/__tests__/user-cross-tab-profile.test.ts src/store/modules/__tests__/user-session.test.ts src/utils/auth-storage.test.ts`：24 项通过，覆盖退出、替换、正常刷新、存储写入受限及既有会话行为。
- 合成 Mock、隔离 `127.0.0.1:19093` 和本机 Chrome：两个真实标签页在延迟旧页 storage 事件下重现令牌切换；临时关闭核对后测试失败（旧用户覆盖新用户），恢复后通过。只验证该时序，不代表穷尽所有交错。
- `pnpm lint:tsc`、相关文件 ESLint、工程文档与发布基线检查通过。未运行完整测试套件或远端 CI。
- 规格、调用链、原代次与对应测试由 AI 自审，非独立人工审批。真实 Chrome 86、医院终端和生产数据未验证；浏览器存储既不可写又不可读时沿用内存会话，不提供跨标签协调保证。

## 回滚

独立 revert 本次提交即可恢复旧逻辑，但会重新引入旧资料覆盖和退出后资料残留风险；不涉及数据库。当前仅本地提交，尚未推送或合并。
