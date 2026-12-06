# 依赖安全治理与发布边界

2026-12-06。本记录针对依赖与构建供应链，不替代应用安全、真实医院环境或 Windows 运行时验收。

## 自动化门禁

- `.github/workflows/dependency-security.yml`：依赖相关变更及发布基线变更纳入原有 `pr-gate`，每周一 02:17 UTC 重新扫描，可手动触发。
- npm/pnpm 使用官方 registry 审计锁文件，阻断 high/critical；Maven Wrapper 解析完整依赖树，生成 CycloneDX 清单，固定版本及 SHA-256 的 OSV-Scanner 扫描后校验覆盖完整性，当前对任何已报告的 Maven 漏洞均阻断。失败、空结果、遗漏依赖均不得视为通过。
- 继续保留 Dependabot 安全告警与安全更新。普通升级只跟踪重大版本，不因日常补丁版本发布而主动升级。

## 安装与更新

- pnpm 10.33.0：新解析依赖设置 7 天发布冷却期及 `trustPolicy: no-downgrade`。紧急安全补丁若受冷却期影响，应以最小范围、有期限的显式例外处理；不可全局关闭保护。
- `strictDepBuilds` 开启；已验证不需要执行的四类依赖安装脚本明确忽略。新增安装脚本先审查用途、来源、最小权限和跨平台需求，再决定是否授权。
- 旧 node_modules 的历史构建审批记录可能不兼容新规则。只清理生成的 node_modules 后冻结锁文件重装，不修改源文件或锁文件来绕过安全检查。
- 安全 overrides 按受影响父依赖和版本范围最小化维护。上游更新后通过依赖树、官方审计与测试确认，再删除不必要的 override；不要为减少告警隐藏漏洞。
- 固定运行时镜像摘要和下载物校验值需要随着上游安全更新主动轮换。不得以固定摘要代替定期漏洞核查。

## 本地证据

- 前端 pnpm audit、文档 npm audit：均无已知告警。
- Maven Wrapper + JDK 21：219 个已解析组件（154 compile、21 runtime、44 test），OSV 2.7.1 无已报告漏洞，扫描覆盖检查通过。
- 前端冻结安装、重复冻结安装、生产构建、199 个测试文件 / 1322 项测试通过。此前独立工作区的 Chrome 86、Pages、Mock 和覆盖率迁移验证亦保留。
- Windows Nginx 更新至 1.31.10：官方 ZIP SHA-256 固定，ZIP CRC 及官方发布者 PGP 签名验证成功（指纹 D6786CE303D9A9022998DC6CC8464D549AF75C0A）。
- 文档容器更新至 Nginx 1.30.8-alpine 并固定多架构镜像摘要。官方 PostgreSQL 16-alpine 在检查时对应 16.16-alpine，Temurin 21 JDK/JRE 标签已更新；保持既有 Java 21/PostgreSQL 16 主版本不变。
- 本地无 Docker 运行时，未执行容器镜像 OS 层扫描、Windows 安装包真实运行、医院生产环境验证或 GitHub Actions 远程执行。以上事项仍须发布前核实；不得宣称整个系统零漏洞。

参考：https://nginx.org/en/security_advisories.html；https://nginx.org/en/pgp_keys.html；https://google.github.io/osv-scanner/supported-languages-and-lockfiles/；https://www.postgresql.org/support/versioning/；https://adoptium.net/support/。
