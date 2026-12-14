# 架构、复用与交互审查 · 2026-12-14

本地分支 `integration/local-development`，基线 `9bea49a3`，代码及测试截至 `e4a9c590`。AI 自审。最高风险 P1，关联 [#171](https://github.com/weepwood/MRR/issues/171)。未修改授权、医疗数据、数据库、后端实现或发布配置。

## 扫描范围与取舍

基线跟踪 471 个后端主源码 Java 文件和 503 个前端 TS、TSX、Vue 文件（排除声明、测试目录和测试后缀）。以直接依赖扫描及重复片段筛查定位候选，再沿调用方、组件、测试核对。重复筛查比较去掉空行、导入和整行注释后的连续 12 行，长度超过 280 字符才检查。不能覆盖所有语义重复、运行时引用或页面组合。

62 个 Controller 源文件未触发直连 Mapper、Repository、JDBC 的既有规则。扫描和装箱导入的错误回执相似，但各自处理唯一性、暂存与事务后缓存失效。未合并写入流程。保留按二进制单位显示的迁移阶段指标、不同时间精度的专用页面，以及依赖游标的分页。

## 已修复

| 范围 | 旧行为与复现 | 修复和复验 |
|---|---|---|
| P1 客户端 PDF | 演示导出 API 动态导入阅片页面，原检查未发现 | `10b1fd33` 将取图和 PDF 工具及测试原样迁到 src/utils。保留延迟加载、资源预算和取消行为。扩展[直接依赖检查](../../scripts/check_architecture_boundaries.py)，拒绝生产 API、组件、Store 和工具直接依赖页面。新规则在迁移前检出该路径，迁移后通过。 |
| P2 日志、影像审计、运行错误 | 暂缓第 2 页响应时，下一页仍可点击 | `29dc5bfd` 复用[分页组件](../../frontend-fantastic-admin/src/components/MrrDataTablePanel/TablePagination.vue)和现有 useCrudList，加载时禁用页码与跳页，响应后恢复。检查了每页条数切换、跳页、窄屏和失败重试。 |
| P2 监控、运维与存储 | 数据库容量为 0 显示缺失，42 秒显示为零小时零分钟，多个页面回显非法日期 | `54f0eb74` 统一[容量、时长和日期](../../frontend-fantastic-admin/src/utils/display-format.ts)。数值零与未知分开，运行时长以秒为输入，JVM 毫秒先换算。容量沿用 1024 进位及项目既有单位标签。 |
| P2 登录展示 | 公开页面和内部设置各自维护同样的 16 项品牌字段及默认值 | `cb4d9643` 共享[品牌文案](../../frontend-fantastic-admin/src/utils/login-branding.ts)。公开字段筛选、联系人可见性、内部设置和解析逻辑仍分开，验证本地修改不会改变公开默认值。 |
| P3 冷启动测试 | 关闭预热后有一次仍停留在启动界面就开始检查数据库值 | `e4a9c590` 等待概览响应成功后再断言原有 0 B 与 42 秒，保留四秒内容断言。 |

## 验证与回退

- 前端 `pnpm exec vitest run --no-cache --maxWorkers=4` 全部 233 文件、1653 项通过。类型检查 `pnpm lint:tsc`、变更文件 ESLint、提交钩子与差异空白检查通过。
- Chromium Mock 端口 61484 执行 monitoring-current-panel、monitoring-status-summary、monitoring-layout、operations-dashboard、public-status-controls、storage-browser-explorer、pagination-spacing、query-page-consistency、oss-automatic-migration、users-query-feedback、log-detail-stable-geometry，共 82 项含预热通过。另在 61486 关闭预热重跑含登录、PDF、运维、分页及监控的 9 项，均通过。两组存在重叠。
- `python3 -B -m unittest discover -s scripts/tests -p 'test_*.py'` 运行 342 项，334 项通过、8 项跳过。`python3 -B scripts/check_architecture_boundaries.py` 和 `python3 -B scripts/test_inventory.py --fail-on-focused` 通过。
- 浏览器批次出现 5 条 ResizeObserver 通知未及时交付的错误。宽度和控件定位断言通过，尚未定位触发源。需要单独记录连续缩放时的回调与布局变化。不屏蔽日志。未跑全量后端、完整 E2E、真实医院环境及 Chrome 86。
- 可在开发分支按提交逆序使用 git revert，监控测试与显示修改配套撤销。PDF 工具迁移与依赖检查同一提交回退。无需迁移数据。
