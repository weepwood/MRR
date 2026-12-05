# 管理员密码恢复

风险 P1。适用 1.2 及以后（引用 `V20261129001600__security_change_audit.sql`；1.0/1.1 没有 `mr_security_change_audit`，对应审计步骤以 `SECURITY_AUDIT` 日志为准）。事实来源：`AuthUserMapper#resetPassword`、`AuthServiceImpl#resetPassword`、`PasswordUtil`、`V20260719053000__user_credential_lifecycle.sql`、`UserController`。

## 背景

仓库不应提供可直接使用的固定管理员恢复凭据。本手册采用现场生成密码、强制改密和递增密码版本的恢复方式。历史内容的处置、现场凭据轮换及已有会话失效须另行核验，不能因删除脚本而视为完成。

既有基线迁移仍包含已公开的固定种子账号密码哈希，历史迁移不可改写。前向迁移仅识别仍使用这些已公开哈希的原始种子账号，禁用原口令并递增凭据版本；已改密账号不修改。首次 Windows 安装从受限文件读取随机口令初始化 `br_admin` 并记录系统审计，其他被禁用的种子账号由管理员按需重置。旧令牌及历史泄露仍须按现场制度核查；不因删除旧脚本推断凭据已轮换。

## 首选：系统内由另一位管理员重置

适用于还有至少一个可用 `ADMIN` 账号的情况。

1. 管理员登录 →「系统管理 → 用户管理」→ 目标账号 → 重置密码。
2. 接口 `POST /api/v1/auth/users/{id}/password/reset` 需再次验证**操作者本人**的管理员密码。
3. 系统行为（与 `AuthUserMapper#resetPassword` 一致）：写入新 bcrypt、`must_change_password = true`、`temporary_password_expires_at = 当前时间 + N 小时`、`password_reset_at`、`password_reset_by`、`password_version + 1`。
4. 审计落两处：事务内写入 `app.mr_security_change_audit`（`event_type = 'USER_PASSWORD_RESET'`，含 `actor_user_id` / `target_user_id`，见 `V20261129001600__security_change_audit.sql`），提交后再写 `SECURITY_AUDIT` 结构化日志（含 `passwordVersion` 和临时口令到期时间）。
5. 临时密码只在响应中返回一次，由操作人当面交付；账号首次登录被 `PasswordChangeRequiredInterceptor` 强制改密。

注意：接口拒绝"管理员重置自己"，且仅 `status = 'active'` 的账号可重置。因此**唯一管理员被锁定的场景，本路径不可用**，走下面的兜底。

## 兜底：已无可用管理员时的现场操作

前置条件：维护窗口；数据库已备份；已确认目标为启用的管理员账号；具备 PostgreSQL 直连权限；操作人身份与时间写入运维记录。确认客户端命令历史、数据库语句日志及审计扩展不会保存下面输入的明文口令；如果无法确保不会记录明文，停止此路径并由运维人员确定安全恢复方式。

1. 现场生成随机密码，不写入任何文件或聊天记录：

```powershell
$bytes = New-Object byte[] 24
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
([Convert]::ToBase64String($bytes)).TrimEnd('=').Replace('+', '-').Replace('/', '_')
```

2. 先由数据库管理员确认 `pgcrypto` 尚未安装或已安装在 `public` schema，且具备所需权限；若已安装在其他 schema，不要移动扩展，应停止并确定该环境的限定函数名。然后在同一数据库会话中启动事务，读取并锁定目标账号：

```sql
BEGIN;
CREATE EXTENSION IF NOT EXISTS pgcrypto WITH SCHEMA public;

SELECT id, username, role_code, status, password_version
  FROM app.mr_auth_user
 WHERE username = '<管理员账号>'
   AND status = 'active'
   AND upper(role_code) = 'ADMIN'
 FOR UPDATE;
```

3. 仅当查询恰好返回一行时，记录操作前的 `password_version`，再在同一会话和事务内执行下面的更新；否则执行 `ROLLBACK;` 并停止。生成 bcrypt 必须使用 `bf` + cost 12，与 `PasswordUtil` 的 `BCryptPasswordEncoder(12)` 一致；`$2a$12$` 前缀可直接被 `BCrypt#matches` 校验。

```sql
UPDATE app.mr_auth_user
   SET password_hash                = public.crypt('<现场输入的新密码>', public.gen_salt('bf', 12)),
       must_change_password         = true,
       temporary_password_expires_at = NOW() + INTERVAL '24 hours',
       password_reset_at            = NOW(),
       password_version             = password_version + 1,
       updated_at                   = NOW()
 WHERE username = '<管理员账号>'
   AND status = 'active'
   AND upper(role_code) = 'ADMIN'
RETURNING id, username, role_code, status, password_version;
```

4. 在同一会话和事务内确认更新恰好返回一行，再核对写入结果：`must_change_password` 必须为 `t`，`password_version` 必须比操作前大 1：

```sql
SELECT username, role_code, status, must_change_password, password_version, password_reset_at
  FROM app.mr_auth_user
 WHERE username = '<管理员账号>';
```

核对全部通过后在同一会话执行 `COMMIT;`。如果返回零行、多行或出现错误，执行 `ROLLBACK;` 并核对账号及数据库状态；不要在未决定提交或回滚时离开事务。

5. 用新密码登录 → 被强制改密 → 改密成功后 `must_change_password` 回落为 `f`、`password_changed_at` 写入、`password_version` 再 +1。

6. 收尾：若本次安装了 `pgcrypto`，不要自动删除；由数据库管理员确认依赖与恢复策略后单独处理。

**手工 SQL 不产生应用审计。** 此路径不经过 `AuthServiceImpl`，不会写入 `app.mr_security_change_audit` 或 `SECURITY_AUDIT` 日志；重置事件要求真实操作者，不得伪造应用审计。操作人、时间、原因和影响账号须按现场制度记录，记录中不得包含口令或哈希，并在事后复核 `password_version` 与登录情况。

## 禁止做法

- 把密码、哈希、临时口令提交到仓库、Issue、PR、截图或日志。
- 用 `UPDATE ... SET password_hash = '<固定哈希>'` 制作"通用管理员"。
- 只改 `password_hash` 而不置 `must_change_password` 且不自增 `password_version`：前者会留下长期有效的弱口令，后者会让已泄漏的旧令牌继续可用。
- 用 SHA-256 摘要代替 bcrypt；`PasswordUtil.sha256` 只用于旧密码迁移校验，新写入必须 bcrypt。
- 直接改 `role_code` 提权，或改动其他账号达成登录。

## 验证清单

- [ ] `git ls-files --error-unmatch backend-repo/src/main/resources/reset-br-admin-password.sql` 返回非零；历史凭据处置和现场轮换须另行核验。
- [ ] 目标账号首次登录被强制改密，未改密前访问业务接口被拦截。
- [ ] 恢复前签发的 JWT 在恢复后返回 401（`password_version` 已失效）。
- [ ] 走应用路径时：按目标用户 ID 查询 `app.mr_security_change_audit` 的 `USER_PASSWORD_RESET` 记录，并核对操作者与时间。
- [ ] 走手工 SQL 时：运维变更记录已写入操作人、时间、原因与账号，且不含口令或哈希；不要声称应用审计表有记录。
- [ ] `pgcrypto` 扩展状态与清理结论已记录。
