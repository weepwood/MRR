# 管理员恢复手册：审查与验证

状态：本地修订和验证已完成，远端审查与合并状态以 PR 为准；P1，关联 #870、PR #871。负责人 Codex；分支 `fix/v1.2-admin-credentials`；工作区 `D:/Project/MRR/.claude/worktrees/codex-870-recovery`；审查基线 `a1d75e727ba91c9eff3a3cebc49758279b21a467`。

## 问题与范围

PR #871 的恢复手册所写重置接口路径与 `UserController` 不一致；现场随机口令示例使用 `Get-Random`，不能保证密码学安全；手工 SQL 未限制管理员角色、未明确提交或回滚边界，且原检查清单可能误称手工 SQL 产生应用审计。本次仅修正手册与其回归测试，不修改业务接口、数据库迁移或现场数据。

使用安装器已有的 `RandomNumberGenerator` 生成 Base64URL 值；修正实际路由；手工 SQL 在显式事务中限制启用的管理员并递增凭据版本，要求核对后提交或回滚。明确先核对 `pgcrypto` 安装位置、权限及客户端和服务端日志；无法保证明文不被记录时停止该路径。手工 SQL 使用现场运维记录，不伪造应用审计。

## 实际验证与审查

- 新增恢复手册回归先在原文上 4 项失败；补充事务约束的测试在未增加 `BEGIN` 时失败。修正后 `python -m unittest scripts.tests.test_admin_password_recovery_doc scripts.tests.test_windows_secret_bootstrap -v`：8 项通过，包含 Windows PowerShell 5.1 实际执行三次生成器；测试不输出生成值。
- 使用校验过的临时 PostgreSQL 16.16 和合成账号执行手册 SQL：启用管理员更新及回滚通过，更新提交与 bcrypt 校验通过；普通账号及停用管理员均未被修改。临时实例已停止；未访问现场数据库。
- 工程文档、main 引用、发布基线及 `git diff --check` 通过。AI 对需求、完整 diff 和测试进行了自审；这不是独立人工审批。
- 未验证医院现场日志与审计扩展配置、真实账号、实际操作人员或真实 HTTP 登录；不能用合成数据库结果代替现场恢复验收。

## 回滚

手册与测试可通过独立 revert 恢复；回滚会重新引入已识别的错误说明。现场数据库恢复须按实际维护窗口、备份与前向修复方案处理，不通过恢复旧公开口令解决问题。
