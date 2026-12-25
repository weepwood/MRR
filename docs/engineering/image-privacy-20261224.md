# 医疗影像访问隐私与改类审计

2026-12-24 · P1 · [#137](https://github.com/weepwood/MRR/issues/137) · integration/local-development，基于 v1.2.11（1c977752）。本地 AI 自审，使用合成数据。本文补充[原入口矩阵](archive-link-session-20261224.md)。

## 逐入口复核

| 入口 | 请求与响应 | 审计及失败处理 |
|---|---|---|
| 缩略图、原图 | 两者复用同一内容地址。SensitiveRoutePrivacyTest 在 MockMvc 中顺序验证匿名 401、授权异步流 200、撤权 403、资源缺失 404。逐次检查 no-store、no-referrer 和正文不含合成编号或路径 | 每次恰有一条 VIEW_IMAGE 提交给模拟日志服务。检查路径模板、受保护目标、响应状态和相同请求号。拒绝时不打开内容。ImageContentTomcatTest 另测断流 |
| 手动改类 | PUT 需要 record:edit。影像及分类接口在鉴权前设置隐私头。LogInterceptorTest 核验客户端伪造的请求号不生效 | TYPE_CHANGE 表示请求，包含拒绝。LogMapperIT 验证统计口径。成功以同事务 mr_image_type_audit 为准，不能按 HTTP 200 推算 |
| 正式类型写入 | ClassificationAuditPostgresqlIT 核对可信用户、原值、新值、类型版本及 MDC 请求号。事务内重新查权限 | 触发器跳过插入时旧实现仍提交，现要求实际插入一行。零行、约束错误、冲突、事务中撤权均不得提交本次改类。缓存只在提交后失效 |
| 档案袋、扫描页和审核队列 | 只读禁改，确认时校验当前图片和权限。改类等待响应，拒绝时清除当前结果。普通网络错误允许重新核对 | useArchiveImagesConcurrency、scan-img、ClassificationReview 测试覆盖迟到响应、重复提交、审核队列与预览清空。查询拒绝不追加失败历史 |
| 受限终端 | 换会话或撤销读取权时清理版本、旧历史和选页。删除被拒时尝试写入空值，枚举或覆盖失败时禁止当前页面继续恢复该存储 | useArchiveSelectionStorage 和 archive-history-privacy 覆盖重新挂载和直接换号。保留无病案内容的阅读偏好。浏览器完全拒绝操作时无法证明物理擦除，内存保护不跨整页重载 |
| 诊断和审计详情 | [运维权限矩阵](operations-access-20261224.md)及 operation-lifecycle、audit-images 测试复核低权限、撤权和迟到响应 | 清空输入、结果及详情。接口拒绝与临时错误分别处理 |
| 身份跳转、外部调阅、下载 | [链接会话](archive-link-session-20261224.md)、ExternalArchiveAccessPostgresqlIT、SensitiveDownloadCacheHttpTest | 复用会话绑定、外部票据消费与撤权、[传输中断](export-transfer-20261224.md)的独立证据 |

## 兼容与验收边界

- 新增动作随前后端一起交付，旧 LIST 不回填。无数据库迁移。现有分区影像部分索引只涵盖原四种动作，按 #167 用现场分区规模复核五动作查询计划后再决定是否扩索引。
- 缩略图和原图共享请求或由浏览器复用时，无法据日志统计各自曝光次数。旧直连地址未经过应用网关的请求不能据此对账。未修改外部票据、共享出口信任配置或阅览器布局。
- MockMvc 检查日志提交，PostgreSQL 检查写入和查询，未贯通真实代理与后台日志队列。[#350](https://github.com/weepwood/MRR/issues/350) 第 4 项仍需在院内用授权测试账号验证共享出口、浏览器缓存、撤权与跨终端请求号对账。证据只保留脱敏结果。

## 回归与回退

- 后端执行 `python3 scripts/local_backend_verify.py --scope all`，Java 21 和隔离 PostgreSQL 16 下通过 1,800 个单测和 559 个集成测试，无失败或跳过，临时数据库已停止。
- 前端执行 `pnpm exec vitest run`，244 个文件共 1,846 个用例通过。变更文件通过 ESLint。先复现只读写入、拒绝后残留、禁止枚举和整个 localStorage 暂时不可用，再回归修复。
- Playwright Chromium 使用本地模拟接口。archive-session-privacy、archive-history-privacy、archive-search-and-actions、archive-encounter-identity、archive-resource-window、mock-archive-integrity、archive-type-select-layer 和 scan-img-keyboard 共 67 项通过，含预热。首轮发现全屏切图提示丢失，保留拦截并恢复提示后复测。
- 最后补强存储对象暂不可访问的隔离后，重跑上述前两组隐私场景，7 项通过。执行 `pnpm run build` 和 `pnpm run test:compat:chrome86` 均通过，保留 7 处 CSS 提示。未在 Windows 或真实 Chrome 86 终端验收。
- 回退时成对恢复前后端代码，保留已有审计数据。用独立 Git 索引反向应用本次补丁并与基线树比较。回退后旧版筛选不会展示 TYPE_CHANGE，需保留按请求号对账能力。
