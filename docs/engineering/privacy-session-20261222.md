# 身份证查询、隐私和会话回归 · 2026-12-22

基于 v1.2.7（852cf36b），分支 integration/local-development。后端及代理 dadd54f8，前端 e7d6d819。P1，AI 自审，未推送或部署。仅使用合成数据及本地临时服务，无数据库迁移和授权范围变更。

## [#715 身份证查询](https://github.com/weepwood/MRR/issues/715)

| 使用方 | 当前协议 | 结论 |
|---|---|---|
| 患者管理 | POST /api/v1/patients/idcard | record:read。保留旧路径 GET，禁止新调用传明文 URL |
| 查询页面 | POST /api/v1/search/getBAHByID | search:read。普通查询使用内存，已登录旧深链仍可访问。未登录返回 /idcard 后重新输入 |
| 档案袋 | POST /api/v1/search/archive-cases、GET 使用不透明 id | 后端权限与令牌规则保持不变。禁止将令牌当作明文编号 |
| 兼容调用方 | getBAHByID 路径 GET、getBAHByEncryptID、getBAHByEncryptIDLegacy | 前端无加密 GET 包装调用，删除包装及类型。保留模拟环境拒绝规则和后端原入口。无时间戳入口默认 410，测试确认不调用查询服务 |

旧日志会包含外部 userId 或异常正文。改为记录事件及错误类型。查询、历史和认证接口在 MVC 校验前增加隐私头。MockMvc 复核缺会话 401、权限不足 403 均不查库，允许的 POST 正常查询。旧深链本身仍可出现在浏览器历史，无法由本次修复追溯移除。调用方负责人及旧 GET 退役时间需院内确认。

## [#137 隐私](https://github.com/weepwood/MRR/issues/137) 与 [#101 会话](https://github.com/weepwood/MRR/issues/101)

- 登录、外部调阅、主访问审计和限流使用 IpUtil。回环代理才解析转发地址，开发模式告警保留直连地址。授权配置错误、开发模式和限流告警使用路由模板，缺失时为 UNKNOWN。未更改代理信任、限流阈值或票据范围。
- 本机 Nginx 用 Windows 模板中的映射和两种日志格式复现请求头原文落盘。改用占位符，保留来源地址、路由类别、状态、耗时及 JSON 请求编号。验证未知路由、编码路径及请求头。外部调阅终态审计不再保存原始浏览器标识，保留主体、事件结果和请求编号。需核对使用这些列的采集规则。
- 旧页面退出或收到失效通知时，先检查当前存储令牌，避免清除其他标签的新账号。内存登录也检查后来出现的共享令牌。删除历史旧键失败时继续检查令牌。退出返回地址移除查询、片段和身份证路径值。会话检查 503 时控制台只记录状态，保留候选会话。存储完全不可读时仅能依赖当前页内存和服务端授权，无法推断跨页状态。
- 回归包含登录失败、改密、禁用、撤权后相同令牌被拒、并发注销、同时间戳游标按用户隔离、历史 100 条和 30 天边界、迟到响应、影像读取及下载审计。完整页面和接口的逐项审计矩阵、实体共享终端及共享出口误限流恢复尚未全部验收。

## 回归与恢复

1. Java 21、PostgreSQL 16，使用 scripts/local_backend_verify.py 临时选择 Maven clean verify 专项。234 项单测、53 项集成测试通过，零跳过。集成类为 ExactPatientDisclosure、PersistentTokenRevocation、ArchiveSearchHistory、InternalDisclosureAudit、MedicalAuditAdmission、DurableAudit、MedicalWriteAuthorization（均以 PostgresqlIT 结尾）。新增 SensitiveRoutePrivacyTest 和外部审计测试在修改前复现日志或响应问题。
2. 前端 pnpm exec vitest run 共 242 个文件 1,721 项通过，类型检查及变更文件 ESLint 通过。Chromium 对 auth-storage-healing、archive-history-privacy、archive-session-privacy、login-error-privacy、scan-img-keyboard 使用模拟接口，4 个并发工作进程重复两轮共 48 次通过。旧测试等待探测请求时曾超时，改为阻塞真实登录导航后，核对权限撤销、控件移除及迟到响应未恢复本地数据。
3. 脚本回归 369 项，8 项跳过。Nginx 专项静态和实际运行均通过。内部文档测试及构建、发布基线和测试清单检查通过。未执行全量发布及真实医院环境验证。
4. [#350](https://github.com/weepwood/MRR/issues/350) 跟踪调用方、终端、代理覆盖、共享出口、日志采集和升级后的实际配置。现场不复制患者标识或凭据。未签核前保留兼容入口。历史日志按院方保全规则处置。
5. 异常时暂停相关入口，保留审计，按提交逆序在隔离环境核对撤销差异。生产采用前向修复，禁止恢复敏感日志或放宽授权。
