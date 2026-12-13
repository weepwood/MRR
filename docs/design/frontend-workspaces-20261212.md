# 大病案与工作台优化

P2，2026-12-12，integration/local-development，基线 9fd8c0d4。用户授权本地前端优化，无远端 Issue/PR。AI 自审规格、组件和回归断言。不修改数据库、接口、权限、审计或生产配置。

## 身份证查询的影像结果

- 旧版已对全部项赋值图片地址，随后又逐项监听可见性，监听回调无法缩小 DOM。参照档案袋 ThumbStrip，100 页起复用 VueUse 固定行虚拟列表，图标和列表切换按当前索引定位。较小结果保留所有键盘目标。全屏仅额外预取前后页，换页、关闭、卸载清除旧预取引用。
- 端口 9342，合成 1000 页同一 Chromium 用例先失败后通过，初始 .thumb-item 数量 1000 → 9。断言上下限、末页、列表切换、键盘焦点及切换至 6 页病案。指标随视口变化，不能外推首屏秒数、网络流量或内存。元数据和全屏地址列表仍随页数增长。
- pnpm exec playwright test e2e/scan-img-keyboard.spec.ts --project=chromium --workers=1 通过 12 项含预热，pnpm exec vitest run src/views/scan-img 通过 7 项，覆盖预加载释放、失败重试、跨记录拒绝。pnpm lint:tsc 通过。
- 回滚使用 git revert 对应独立提交。未执行 Windows、Chrome 86 实机、真实存储和全量套件。

## 三个业务工作台

基线 d707a2de。页面继续持有请求、筛选和权限，子组件接收类型化数据，只上报刷新或关闭。保留 MrrSectionCard、MrrMetricCard、MrrDialog、MrrStatusTag 和现有表格序号。未统一两个接口的数字单位。

| 页面 | 局部组件与边界 | 失败路径 |
|---|---|---|
| 数据关系 | RelationCoverageCard 接收 0 到 100 的百分数，页码复核改用状态标签 | 未统计、待核实、缺值不再显示为零进度，实际 0% 仍有进度条 |
| 运维中心 | IntegrityPanel 展示快照时间与样本。IntegrityDiagnosticsService.ratio 返回 0 到 1 的比例，演示数据按后端四位小数规则修正 | 防止刷新重入，失败清除旧结果并支持再试。未就绪与异常不展示正常指标 |
| OSS 迁移 | UploadResultDialog 只展示结果与状态，复用父页文件大小格式 | 关闭不会重复发起上传，保留部分失败详情及窄屏表格 |

### 验收

- 旧代码下演示比例、汇总状态、未知覆盖率进度和页码告警用例失败。组件归属清单精确保留 OSS 的两处普通计数标签，数据关系仍为三处。AI 自审核对事件、原有重试与权限用例、数据单位、响应空值、滚动区域和测试选择器。
- pnpm exec vitest run src/assets/styles src/views/{data-relations,operations-center,oss-migration,scan-img} 通过 33 文件 308 项。pnpm lint:tsc、变更范围 ESLint、Stylelint 和 git diff --check 通过。
- Chromium 隔离 Mock 端口 9342，第一轮 scan-img-keyboard、standalone-layout、archive-encounter-identity、operations-dashboard、ui-page-composition、oss-dialog-normalization、oss-summary-layout 共 48 项通过。后续页码和进度调整复验 workspace-themes、archive-scan-navigation、ui-page-composition、archive-reconciliation 共 13 项通过。两轮含预热和重复用例，不累计为唯一用例数。
- 组件仍按业务归属拆分，三个入口仍有 1500 行以上。预热及相邻流程可见分页 small 弃用、页面缺少缓存名称和用户名空值校验日志，本批未改全局组件、页面缓存策略或账号表单。未运行全量发布验证。
- 可用 git revert 单独回滚本批。两批都回滚时先撤工作台，再撤 d707a2de。
