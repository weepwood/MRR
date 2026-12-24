# 档案袋链接、身份查询与隐私核验 · 2026-12-24

P1 · [#101](https://github.com/weepwood/MRR/issues/101) / [#715](https://github.com/weepwood/MRR/issues/715) / [#137](https://github.com/weepwood/MRR/issues/137)。基于 104b2156 本地自审，仅用合成数据。未修改数据库、病案归属、外部 Ticket、代理信任范围及阅览布局。

## 链接有效范围与上线影响

- POST /api/v1/search/archive-cases 在 search:read 校验后签发 V2。GET 同路径用 id 恢复，仍须当前授权。沿用 AES-GCM 和现有密钥，认证数据绑定档案袋用途、账号、口令版本及登录会话摘要。令牌内含服务端签发秒数。摘要不返回前端。
- 本地选择与 Mock 相同的 600 秒窗口。签发时间最多领先验证节点 30 秒，满 600 秒拒绝，刷新不续期。过期、其他会话、错误版本和无效令牌均在查库前拒绝。已打开页面无定时清屏，期限约束服务端恢复请求，后续读图仍独立鉴权。
- 同一登录会话可在有效期内重开。重新登录、换账号、改密或撤权后不能用旧链接恢复。缺少登录会话摘要时不签发、不恢复，包括仅依靠开发模式放行的调用。开发模式下按编号读图和外部 Ticket 路径没有改动。
- V1 无可信签发时间，未设置兼容宽限。部署前应确认期限、时钟同步及开发模式调用方，统一切换节点并通知重新查询。未退役患者 GET、搜索 GET、两种加密查询或已授权旧深链。登录跳转丢弃档案袋查询参数及片段。旧明文深链仍可能出现在原请求、历史及代理记录。
- #715 现场清单沿用 [查询协议表](privacy-session-20261222.md)。院内负责人须逐入口补最后使用时间、替代协议、批准窗口与回退责任人。禁止从本地调用数推断院内无人使用。

## 失败路径及修复复核

| 原实现复现 | 修复后验证 |
|---|---|
| 同账号换会话仍返回旧档案 | SensitiveRoutePrivacyTest 用 MockMvc 签发和恢复，再切换用户、口令版本、会话及权限，拒绝时业务服务无调用 |
| 切换链接时上一份列表仍可见 | useArchiveImagesConcurrency 断言等待中立即清空，错配响应不能填回。失效刷新提示重新查询，不使用 URL 中的病案号兜底 |
| 仅撤销搜索权限后首页请求未取消 | HomeArchiveLookup 断言取消、迟到响应不跳转、普通病案号仍可查。档案袋会话或权限失效同步清空 |
| 登录 redirect 含旧链接和病案号 | login-layout 覆盖独立档案袋、嵌入页和旧身份证深链 |

## #137 证据范围

| 入口 | 本机复核 | 尚缺现场或独立证据 |
|---|---|---|
| 身份查询和跳转 | MockMvc 成功、拒绝、no-store 与 no-referrer。LogInterceptorTest 断言 id 和 idCard 查询值不落访问日志 | 代理与浏览器历史保全、真实跨标签切换 |
| 原图 | LogInterceptorTest 验证访问目标、请求号和匿名归属。ImageContentTomcatTest 验证断开后释放与恢复 | 真实终端缓存及逐请求代理对账 |
| 缩略图 | 浏览器合成影像入口回归 | 未单独核对缩略图拒绝、撤权和审计行 |
| 外部调阅 | ExternalArchiveAccessPostgresqlIT 验证重复消费、会话撤销、审计不可用时拒绝披露 | 院内外部调用方与共享出口 |
| 诊断 | DiagnosticEndpointPermissionsTest 覆盖权限组合与禁止缓存 | 现场低权限终端的错误正文及请求号 |
| 下载 | SensitiveDownloadCacheHttpTest 与 [断流核验](export-transfer-20261224.md) | 实网断流、续传及网关字节 |
| 类型变更 | ImageControllerMedicalRecordTypeTest 校验范围，Mock 浏览器验证更新和恢复 | 逐次复核操作者、前后值、请求号及拒绝不写入 |

## 验证与回退

- Java 21、隔离 PostgreSQL 16，执行 `python3 scripts/local_backend_verify.py --scope all`，1788 个单测、556 个集成测试通过。补强 MockMvc 断言后定向复跑 49 个单测、12 个集成测试通过。绑定使用合成登录上下文，未模拟院内认证服务器。
- 前端在 frontend-fantastic-admin 执行 `pnpm exec vitest run`，244 个文件、1827 项通过。变更文件 ESLint、生产构建和 Chrome 86 静态兼容校验通过，仍有 7 项 CSS 选择器提示。Chromium 分组运行，按文件和用例去重后 63 项通过，不计预热。首次按路由名过滤遗漏尚未注册的嵌入页，改为路径识别后登录、首页和档案袋会话组复验通过。浏览器使用隔离端口与合成接口。
- 上线前确认 #101 期限和旧版处置，代理、共享终端及旧调用方验收归 #350。禁止据此关闭全部隐私验收项。
- 回退前暂停链接签发与恢复，核对 `git log -1 --format=%H -- docs/engineering/archive-link-session-20261224.md`，在干净工作树对该提交执行 `git revert <提交号>`，一并重建前后端。回退会恢复 V1 无期限风险且不能解析 V2，应保持入口受限并复查访问记录。无数据迁移或日志删除。
