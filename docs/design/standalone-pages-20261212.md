# 独立页面与影像查询体验复核

2026-12-12，P2。基线 integration/local-development 的 d4b1c898，单工作区本地开发。依据用户前端优化任务，未建远端 Issue 或 PR。

## 发现与取舍

按 src/views/*/index.vue 检查 30 个一级入口的页头、筛选栏、表格与样式，嵌套页面不计。后台列表已经大量复用 Mrr 组件。优先处理脱离后台外壳的查询入口、影像结果、公开状态页，保留各自的全屏或匿名访问方式。

- idcard 继续使用 MrrFilterActionButton 和既有校验。持久标签与描述覆盖 15 位和 18 位，返回后清空并重新聚焦。沿用内存查询与旧深链策略。
- scan-img 的两块固定最小高度面板在 390 × 667 下把预览挤至 0px。改为窄屏上下分区，列表内部滚动，极短视口允许滚动到预览区。焦点环移入滚动区域，区分禁用、悬停和选中。
- status 与查询、结果统一使用应用背景、卡片、描边、主色和文字令牌。保留服务状态语义、日期筛选和刷新。未改动全局主题、API、授权、影像加载、数据库或部署。

## 下一步建议

1. scan-img 已有懒加载，两个视图仍按 filteredImages 逐项创建节点。用合成大病案测量 DOM 数、首张可见时间、滚动与切换峰值内存，再决定是否引入可视区渲染。需保留键盘选页和焦点定位。
2. oss-migration、operations-center、data-relations 入口分别为 1960、1710、1646 行。按业务区块拆分视图，保留请求与权限的唯一归属。先补切换筛选时旧响应迟到的用例。
3. 预热出现 Element Plus 分页 small 弃用告警。组件示例 DataExamples.vue 仍使用该写法，单独迁移到 size 并复核紧凑密度。

## 本地验证与回滚

AI 自审规格、代码及测试。新回归用例在旧代码上分别因找不到有名称的输入框、预览区高度为零失败。保留原 POST、旧深链、跨住院拒绝、迟到响应与键盘路径断言。测试使用隔离端口 9342 和合成数据。

- pnpm lint:tsc、改动文件 ESLint 和 Vue 文件 Stylelint 通过。
- pnpm exec vitest run src/views/scan-img src/views/status src/assets/styles/motion.test.ts 通过 2 个文件 17 项。
- Playwright Chromium 运行 scan-img-keyboard、archive-encounter-identity、public-status-controls、standalone-layout，22 项通过（含预热）。布局覆盖 390、760、1100、1440，390 宽另查默认与暖色的亮暗组合，系统减少动效开启。校验几何和主题色，未做像素比对。
- 未运行全量套件、Chrome 86、Windows 或真实医院环境。未宣称性能提升。回滚可在干净工作区对本次独立提交执行 git revert，无需数据恢复。
