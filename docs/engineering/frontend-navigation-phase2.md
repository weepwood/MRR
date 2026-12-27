# 前端阶段 2 导航、权限与外调入口验收

2026-12-27，integration/local-development，从 ccd6dfc2 到 91c35f3b。维护者授权本地实施和回归。Mock 修复 P2，入口、会话和菜单按 P1 自审。关联 [#350 现场验收](https://github.com/weepwood/MRR/issues/350)，复核历史提案 #933 与侧栏记录 #893，两者已关闭。本文记录本地变更范围，不代表现场验收、远端审批或上线。

## 目标和约束

- 沿用 [ADR-0003](../adr/0003-external-archive-secure-access.md) 的服务端票据授权和 [ADR-0012](../adr/0012-frontend-feature-boundaries.md) 的依赖方向。外调用户仅能查看已核验范围。内部账号的导航、旧链接与实际操作各自校验，最终授权仍由后端执行。
- 不改权限码、路由 URL、票据签发或撤销协议、服务端审计、Flyway、数据库、存储和部署。不放宽兼容模式。非目标包括第三阶段普通查询改造和真实 HIS 调用。

## 变更、失败路径与自审

1. **d78a4e1f**　原严格扫描对 dev 和 pages 都缺外调注销及 OSS 上传 v2，Mock 请求注销得到 404。后端 ExternalArchiveController.logout 不能确认撤销时拒绝，受限演示没有真实撤销能力，因此显式返回 503，不签发 Cookie。OSS 旧路径和 v2 从动态 map 改为显式注册，仍复用原处理逻辑。将 oss 和 oss-capabilities 加入严格扫描。旧版 OSS 拒绝路径运行时本就可用，修复的是静态识别。
2. **dcd11ad6**　App、守卫、阅读器、导出和水印共用 utils/archive-access-mode.ts，移除页面转出及两条例外，存量引用由 13 条降到 11 条。只有独立 archive 路由接受票据模式标识，原有 legacy 服务端开关和内嵌页鉴权不变。外调上下文和换票请求使用 AbortSignal，导航切换、重复选择当前页、页面卸载后忽略旧结果。已取消请求的 401 仍拒绝调用方，不能清除新会话。当前有效请求的 401 继续清理。
3. **91c35f3b**　沿用路由和 workspaces，先过滤菜单，再按可见成员生成入口、可切换路径和搜索别名。四个工作区九个路径各有唯一同组路由。旧工作台链接保留 system:read，导航和单案操作还需要 record:read。只有系统读取权时可见关系总览，旧核对页不发起单案读取。只有病案读取权或两者都没有时旧入口拒绝。双权限用户优先核对且能搜索到关系总览。

AI 自审覆盖实际 diff、原有断言及新增测试，无独立人工审批。先用延迟 Promise 和真实内存路由复现 5 个失败子项，分别涉及旧授权写回、拒绝覆盖新导航、过期 401、卸载后的换票成功及失败。随后追加重复导航，旧结果仍能写回，补充重复导航取消后通过。复核时发现按钮桩缺少 emits 导致点击重复触发，修正桩并要求继续等待只发送一次上下文请求。菜单测试先有 3 项缺少授权别名的失败，补齐后通过。另验空授权、非授权路由、过期后退和注销失败手动重试。

## 本地证据

代码提交树 bca06187dd4ea222b32b157aae93abdbf9020088 与测试后暂存树一致。以下前端命令在 frontend-fantastic-admin 执行。构建和测试输出使用仓库外临时目录，浏览器仅使用合成会话。

- pnpm mock:check:test 通过 5 项，pnpm mock:check:strict 在 dev、pages 各 265/265，均无缺失或重复。Pages 静态产物经本地 Chromium 加载，限制请求仅到本地站点，实测注销 HTTP 和业务码均 503，新旧上传缺上架号时 HTTP 200、业务码 400。
- pnpm exec vitest run --maxWorkers=4 全量 248 文件、2071 项通过。相关文件 ESLint、Stylelint 和 pnpm lint:tsc 通过。生产与 Pages 分别用 pnpm exec vite build 和附加 --mode pages 构建。Chrome 86 校验器 11 项及产物检查通过，仍提示 7 处 Selectors Level 4 用法。
- 下列 Mock Chromium 组合通过 75 项（含预热 1 项）。端口 19434 独立，未使用 9138。前置分批回归不重复累计。

```bash
MRR_E2E_PORT=19434 MRR_E2E_REUSE_SERVER=false pnpm exec playwright test --workers=3 --output="$(mktemp -d)" e2e/{external-logout,workspace-consolidation-routing,nav-search,scan-workspace,archive-workbench-search,storage-browser-navigation,archive-session-privacy,legacy-route-settings,archive-viewer-navigation,sidebar-login-menu,auth-storage-healing,login-error-privacy,oss-capability-probe,oss-dialog-normalization}.spec.ts
```

- 架构与测试选取 19 项、依赖检查、main 引用、测试清单、工程文档和 git diff --check 通过。未执行全库浏览器、真实 Chrome 86、Windows、医院存储、现场票据与后端集成。取消前端等待无法证明服务端已停止换票或完成撤销，现场仍按 #350 核验。

## 回滚

在隔离 Git 索引从 91c35f3b 依次逆向应用 91c35f3b、dcd11ad6、d78a4e1f 的差异，每步树对象与各自父提交完全一致。实际回退先确认没有后续依赖，再按上述顺序 git revert，复跑对应回归。回退会恢复旧导航竞争和 Mock 缺口。无数据回滚。后续第三阶段另行安排。
