# 管理员密码恢复

风险 P1。适用 1.2 及以后（引用 `V20261129001600__security_change_audit.sql`；1.0/1.1 没有 `mr_security_change_audit`，对应审计步骤以 `SECURITY_AUDIT` 日志为准）。事实来源：`AuthUserMapper#resetPassword`、`AuthServiceImpl#resetPassword`、`PasswordUtil`、`V20260719053000__user_credential_lifecycle.sql`、`UserController`。

## 背景

2026-11-30 删除 `backend-repo/src/main/resources/reset-br-admin-password.sql`。该文件把 `br_admin` 的 bcrypt 哈希与明文口令写进源码，任何拿到仓库、构建产物或历史快照的人都能直接获得 `ADMIN` 角色。它不是运维工具，是凭据泄漏。

仓库内不得再次出现固定密码、固定密码哈希、可预测的初始口令，或"执行即可登录"的脚本。恢复路径必须满足三个条件：密码现场生成、写入时强制改密、密码版本自增使旧令牌失效。

## 现状：基线迁移内置的种子账号

只删除 `reset-br-admin-password.sql` 不足以清除已知口令。`V20260715113552__baseline_schema.sql` 的 7.2 节同样写入了四个账号的固定 bcrypt 哈希（`br_admin` 与已删除文件中的哈希完全相同，其余为 `admin`、`doctor1`、`nurse1`）。已进 `main` 的迁移不可修改，因此现状是：

- `V20260719174500__force_seed_account_password_change.sql` 已对"用户名 + 种子哈希同时匹配"的账号置 `must_change_password = TRUE`。**只有从未改过密码的种子账号受影响**，正式环境里已改过密码的账号不会被触碰。
- 残余风险窗口：从安装完成到真正的管理员首次登录之间，任何能访问登录页的人都可以用公开的种子口令抢先登录并改成自己的密码，随后 `must_change_password` 被清除。医院内网环境下窗口窄但真实存在。
- `V20260715113552` 的种子语句使用 `ON CONFLICT (username) DO UPDATE SET password_hash = EXCLUDED.password_hash`。Flyway 保证一次性执行，因此当前不可利用，但它意味着未来任何形式的重放都会把密码打回已知值。后续新基线不得沿用该写法。

### 建议的前向修复（P1，需批准后实施）

方向二选一，都改变首次安装行为，不得由实施者单方面决定：

1. **迁移侧随机化**：新增前向迁移，仅当 `username` 与种子哈希同时匹配时，把密码改为不可知的随机值（`crypt(gen_random_uuid()::text, gen_salt('bf', 12))`），并保留 `must_change_password`。对已改密账号是空操作；对全新安装则彻底关闭抢先登录窗口，代价是首次启用必须走本文兜底流程。
2. **安装侧生成**：在 Windows 首次安装脚本中生成随机管理员口令（与已有的随机 JWT/AES 密钥同一处置方式），写入受限权限文件并打印一次，同时让上述迁移只对"未被安装脚本处理过"的账号生效。

推荐 2，因为不改变"装完即可用"的交付体验，且与 `#698` 的密钥处置一致；1 作为无部署链改动时的最小可行方案。

## 首选：系统内由另一位管理员重置

适用于还有至少一个可用 `ADMIN` 账号的情况。

1. 管理员登录 →「系统管理 → 用户管理」→ 目标账号 → 重置密码。
2. 接口 `POST /api/v1/users/{id}/password/reset` 需再次验证**操作者本人**的管理员密码。
3. 系统行为（与 `AuthUserMapper#resetPassword` 一致）：写入新 bcrypt、`must_change_password = true`、`temporary_password_expires_at = 当前时间 + N 小时`、`password_reset_at`、`password_reset_by`、`password_version + 1`。
4. 审计落两处：事务内写入 `app.mr_security_change_audit`（`event_type = 'USER_PASSWORD_RESET'`，含 `actor_user_id` / `target_user_id`，见 `V20261129001600__security_change_audit.sql`），提交后再写 `SECURITY_AUDIT` 结构化日志（含 `passwordVersion` 和临时口令到期时间）。
5. 临时密码只在响应中返回一次，由操作人当面交付；账号首次登录被 `PasswordChangeRequiredInterceptor` 强制改密。

注意：接口拒绝"管理员重置自己"，且仅 `status = 'active'` 的账号可重置。因此**唯一管理员被锁定的场景，本路径不可用**，走下面的兜底。

## 兜底：已无可用管理员时的现场操作

前置条件：维护窗口；数据库已备份；已确认目标账号名；具备 PostgreSQL 直连权限；操作人身份与时间写入运维记录。

1. 现场生成随机密码，不写入任何文件或聊天记录：

```powershell
-join ((48..57) + (65..90) + (97..122) | Get-Random -Count 24 | ForEach-Object { [char]$_ })
```

2. 生成 bcrypt 并更新账号。必须使用 `bf` + cost 12，与 `PasswordUtil` 的 `BCryptPasswordEncoder(12)` 一致；`$2a$12$` 前缀可直接被 `BCrypt#matches` 校验。

```sql
CREATE EXTENSION IF NOT EXISTS pgcrypto;

UPDATE app.mr_auth_user
   SET password_hash                = crypt('<现场输入的新密码>', gen_salt('bf', 12)),
       must_change_password         = true,
       temporary_password_expires_at = NOW() + INTERVAL '24 hours',
       password_reset_at            = NOW(),
       password_version             = password_version + 1,
       updated_at                   = NOW()
 WHERE username = '<管理员账号>'
   AND status = 'active';
```

3. 校验写入结果，`must_change_password` 必须为 `t`，`password_version` 必须比操作前大 1：

```sql
SELECT username, role_code, status, must_change_password, password_version, password_reset_at
  FROM app.mr_auth_user
 WHERE username = '<管理员账号>';
```

4. 用新密码登录 → 被强制改密 → 改密成功后 `must_change_password` 回落为 `f`、`password_changed_at` 写入、`password_version` 再 +1。

5. 收尾：若 `pgcrypto` 不是既有依赖，确认无其他对象使用后 `DROP EXTENSION pgcrypto;`。

**这条路径不产生应用审计。** 手工 SQL 不经过 `AuthServiceImpl`，因此 `app.mr_security_change_audit` 与 `SECURITY_AUDIT` 日志都不会有记录，且该表的 `actor_user_id` 有非空约束，无法补写"由谁执行"。执行人、时间、原因、影响账号必须写入运维变更记录，并在事后复核 `password_version` 与登录情况。

## 禁止做法

- 把密码、哈希、临时口令提交到仓库、Issue、PR、截图或日志。
- 用 `UPDATE ... SET password_hash = '<固定哈希>'` 制作"通用管理员"。
- 只改 `password_hash` 而不置 `must_change_password` 且不自增 `password_version`：前者会留下长期有效的弱口令，后者会让已泄漏的旧令牌继续可用。
- 用 SHA-256 摘要代替 bcrypt；`PasswordUtil.sha256` 只用于旧密码迁移校验，新写入必须 bcrypt。
- 直接改 `role_code` 提权，或改动其他账号达成登录。

## 验证清单

- [ ] `git grep -n "2a\$12\$" -- backend-repo/src/main/resources` 无结果（基线迁移的种子哈希除外，见上文残余风险）。
- [ ] 目标账号首次登录被强制改密，未改密前访问业务接口被拦截。
- [ ] 恢复前签发的 JWT 在恢复后返回 401（`password_version` 已失效）。
- [ ] 走应用路径时：`SELECT event_type, actor_user_id, target_user_id, observed_at FROM app.mr_security_change_audit WHERE event_type = 'USER_PASSWORD_RESET' ORDER BY observed_at DESC LIMIT 5;` 能看到本次记录。
- [ ] 走手工 SQL 时：运维变更记录已写入操作人、时间、原因与账号；不要声称审计表有记录。
- [ ] `pgcrypto` 扩展状态与清理结论已记录。
