# OSS 凭据只写管理

P1，关联 #894 与 #120；分支 `codex/oss-credentials`，独立工作区 `D:/Project/CodexWorkTress/oss-credentials/MRR`，基线 `f50b6811cde8478eadf6214a32ffa0fdb6431616`。当前为调查和开发，不代表已安全交付或允许生产部署。

## 目标与现状

维护者要求前端录入 OSS AccessKey ID 和 Secret，保存后不回显。普通运行时设置接口会读取配置值，不能承载密钥。当前 `OssServiceImpl` 和 `OssObjectReader` 各自构造并缓存 S3 客户端；热切换可能中断进行中的流和迁移，因此本次采用重启后统一生效，不修改存储网关、迁移及业务 API。

## 范围和不变量

- 新增单独的受控凭据接口，不复用普通键值设置；只读状态不返回 ID、Secret 或密文。
- 写入要求管理员权限与当前密码二次验证，重用现有账号会话/事务授权和失败限制；审计不得包含任何凭据。
- 凭据使用独立外置主密钥和认证加密保存；无主密钥或密文损坏时关闭写入/停止使用，不能悄悄覆盖或泄露。服务器原有配置保持可用，明确优先级、轮换、备份与回滚。
- 强制经 HTTPS 或仅限本机的安全连接录入；不信任未经验证的转发头。用户界面只保留短时输入，不写浏览器本地存储或日志。
- 使用前向数据库迁移、合成测试凭据和独立数据库，先写失败测试，再验证拒绝、审计、并发、重启与无明文泄漏；不接触真实 OSS、医院数据或正在运行的预览。

## 启用与使用

新安装由安装脚本在受限的 `application-secrets.properties` 中生成独立的 32 字节随机保护密钥并启用入口。升级安装保留原有密钥文件，因此默认仍为关闭；管理员需要在该受限文件中设置 `mrr.oss.vault.enabled=true` 和 `mrr.oss.vault.key=<随机密钥>`，然后重启。可在服务器本机以 Windows PowerShell 5.1 生成 Base64URL 密钥（不要将生成的值发送到聊天、工单或日志）：

```powershell
$ossKeyBytes = New-Object byte[] 32
$ossRng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
try { $ossRng.GetBytes($ossKeyBytes) } finally { $ossRng.Dispose() }
$ossVaultKey = [Convert]::ToBase64String($ossKeyBytes).TrimEnd('=').Replace('+','-').Replace('/','_')
# 将 $ossVaultKey 写入受限的 application-secrets.properties 后清除变量
```

使用管理员账号在 OSS 浏览页面打开“配置 OSS 凭据”，填写新的 AccessKey ID、Secret 与当前管理员密码。提交成功后清空输入，服务重启后生效；页面仅显示是否已保存及是否需要重启。连接地址、区域和 Bucket 仍由服务器配置。必须使用 HTTPS，或在服务器本机直接通过回环地址访问；正式 Nginx 应位于同机并覆盖转发协议头，后端应仅监听回环地址。不要将生产密钥放入源码或普通配置 API。

系统处于只读降级或计划维护时，现有写入保护会拒绝保存凭据。如果 OSS 故障导致只读降级，先按现有运维流程通过服务器配置恢复必要的存储连接，待系统恢复可写后再使用前端入口；不要绕过只读保护。

## 优先级、备份与回滚

启用凭据库且已保存时，启动统一加载数据库凭据；没有保存时继续使用现有服务器配置。主密钥错误或密文损坏时启动失败，不静默回退。数据库密文与密钥应分别备份并限制访问，恢复时需要匹配的密钥；不要把两者放入同一公开备份或日志。

轮换保护密钥时，先备份旧密钥，在服务器设置新的 `mrr.oss.vault.key` 和旧值 `mrr.oss.vault.previous-key` 并重启；使用页面重新提交 OSS 凭据，使其用新密钥重新加密，再重启验证。只有确认新密钥可独立解密并恢复后才能移除旧密钥配置。丢失密钥时不能恢复数据库密文；如需应急回滚，设 `mrr.oss.vault.enabled=false` 并重启，服务恢复使用原服务器配置的 OSS 凭据。保留数据库和审计以便调查，切勿删除生产数据来回滚。

## 验证记录与剩余事项

- 后端定向单元测试覆盖加密、防篡改、权限、错误口令、失败限流、旧密钥解密及新密钥写入。独立 PostgreSQL 16 验证了真实加密写入、审计、审计失败事务回滚以及新旧数据库迁移。
- 独立 PostgreSQL 16 中启动完整 Spring Boot 应用，通过真实 HTTP 验证匿名请求返回 401、只读模式拒绝写入；在测试中模拟恢复可写后验证管理员错误口令拒绝、正确口令保存、状态不返回凭据及审计。前端类型检查、构建、弹窗单测及 Chrome 浏览器交互测试通过。浏览器测试使用模拟接口和合成数据，不证明端到端的真实 OSS 连接。
- Windows 安装密钥模板测试及发布基线校验通过；未执行真实 Windows 安装或恢复演练、医院验收、真实 OSS 服务及 Chrome 86 验收。未做部署或正式发布，现有 1.2 本地预览不包含本次修改。

## PR #895 本地接续复核

- Mac 独立工作区 `/Volumes/data/Project/MRR-worktrees/pr-895-oss-credentials`，主线快进至 `f50b6811`，原 PR `cf4b90fc` 的 CI 单元测试 1372 项中 1 项失败：写接口未显式声明方法级权限。保留原权限，补充 `@RequirePermissions("system:manage")`，不修改测试门禁。
- Java 21 下 `mvn -o -B -ntp -Dtest=ControllerAccessPolicyTest,OssCredentialControllerTest,OssCredentialCipherTest,OssCredentialVaultTest,OssCredentialsProviderTest,LogInterceptorTest test`：44 项通过，278 条 API 路由、1108 次授权探测；`python3 -m unittest scripts.tests.test_windows_secret_bootstrap -q`：5 项通过；`python3 scripts/release_baseline.py validate` 通过；`git diff --check` 通过。
- 本轮为 AI 自审，未获得独立审批；原提交的 PostgreSQL、浏览器证据尚未在修复后的 SHA 上重新确认。必须等待新 SHA 的必需 CI 和高风险专项验收通过才允许合并；不进行生产部署。
