# 前端架构阶段 3 普通分页与复合查询

2026-12-27，P2，统一开发分支 `integration/local-development`，基线 `b13eec99`。按维护者的阶段方案在本地实施，无单独 Issue 或远端 PR。沿用 [ADR-0012](../adr/0012-frontend-feature-boundaries.md) 的依赖方向和统一 Axios 实例。

## 实现与审查

- `aaf1e3cb` 保留六处使用分页组合函数的页面及组件。患者列表、缺失证号、多病案号分组、装箱记录和箱号分组将取消信号传入请求配置。日志、运行错误和影像审计原有传递方式保持不变。请求体、查询参数与后端接口不变。
- `81520ec6` 将每次读取的取消、加载态、结果归属集中到 [useLatestQuery](../../frontend-fantastic-admin/src/composables/useLatestQuery.ts)。普通分页仍由 [useCrudList](../../frontend-fantastic-admin/src/composables/useCrudList.ts) 保存提交快照。统计概览的两项数据整体更新，任一失败就取消同组余下请求。类型分组和明细分别加载，各自重试。
- `af99e692` 将患者和装箱摘要接入独立查询实例。患者概况失败时可单独重试，保留列表与可见明细。装箱写操作和统计导出继续使用各自的身份及权限检查。

本轮为 AI 自审。逐批复核规格、代码差异、测试断言和 Mock。特意让模拟请求在取消后仍然返回，检查旧成功、失败和 finally 都不能覆盖新结果或提前结束加载。检查会话变更同步清空、撤权阻止写回、卸载后排队重试失效、缓存页面停用时静默刷新停止。普通分页保留用户草稿与已提交条件的隔离。未改鉴权、缓存策略、后端、数据库或部署配置。

## 验证

三批新增断言在改动前分别出现 6、3、4 项失败，覆盖传输层缺少信号、完成后上下文仍有效、停用后轮询、概览失败未取消同组请求及摘要重试。修复后对应测试组分别通过 50、33、28 项，组间有重叠。

- 前端目录执行 `pnpm lint:tsc`、改动文件 ESLint 和 `pnpm exec vitest run --maxWorkers=4`，249 个测试文件共 2081 项通过。
- `pnpm mock:check:strict` 的 dev、pages 各匹配 265/265，覆盖静态 API 调用点。浏览器使用独立端口 19531、合成数据和仓库 Mock 配置，禁用复用预览服务。
- `pnpm exec vite build --outDir "$D/prod"` 输出到临时目录。Chrome 86 校验脚本的 11 项单测以及 `node scripts/verify-chrome86-build.mjs "$D/prod"` 通过。生产 CSS 仍有 7 处 Selectors Level 4 提示。
- 首轮 Playwright 56 项通过，1 项仍定位旧组件的 CSS 类。改为验证错误提示的 alert 角色，保留列表可见和无假零断言，并补充点击重试后指标恢复、列表请求次数保持一次。最终完整重跑 57 项通过，含 1 项预热。复跑命令见下方，`D` 为独立临时目录。
- 架构边界、工程文档、主分支引用、测试清单与差异空白检查通过。架构边界和前端测试范围工具单测 19 项通过。
- 未执行全量 E2E、真实 Chrome 86、Windows、医院环境或后端集成。前端取消请求不保证服务端已经停止查询。

```sh
MRR_E2E_PORT=19531 MRR_E2E_REUSE_SERVER=false pnpm exec playwright test --workers=3 --output="$D/browser" e2e/{query-page-consistency,log-detail-stable-geometry,runtime-error-detail,patient-id-card,list-workspace-ui,statistics-query-results,statistics-year-shortcut,statistics-mock-data,scan-workspace}.spec.ts
```

## 回退

已从 `af99e692` 使用临时 Git 索引逆向应用三批代码差异，每步树对象均与父提交一致，最终回到 `b13eec99`。仅摘要需回退时可单独撤销第三批。整体回退先判断后续依赖，再执行 `git revert af99e692 81520ec6 aaf1e3cb` 并复跑上述回归。回退会恢复旧的取消缺口，无数据迁移。阶段 4 留待后续任务。
