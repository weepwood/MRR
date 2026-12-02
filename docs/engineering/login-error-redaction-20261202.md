# 登录错误日志脱敏

P1；关联 #883。负责人 Codex；分支 `codex/login-error-redaction`；独立工作区 `D:/Project/MRR/.claude/worktrees/codex-login-redaction`。

登录失败的错误对象可能携带请求内容。现仅记录有效 HTTP 状态码或固定网络失败标记；用户提示和认证流程保持不变。

独立 Mock 使用合成输入，在拒绝登录和网络失败两条路径上先复现控制台泄露，修复后两条 Playwright 测试通过；ESLint 通过。测试不连接真实账号或现场系统。AI 对代码和测试自审，非独立人工审批；远端以最新 PR 门禁为准。

回滚可独立 revert，但会重新暴露日志风险；不涉及数据库或存储。
