# 大病案与工作台优化

P2，2026-12-12，integration/local-development，基线 9fd8c0d4。用户授权本地前端优化，无远端 Issue/PR。AI 自审规格、组件和回归断言。不修改数据库、接口、权限、审计或生产配置。

## 身份证查询的影像结果

- 旧版已对全部项赋值图片地址，随后又逐项监听可见性，监听回调无法缩小 DOM。参照档案袋 ThumbStrip，100 页起复用 VueUse 固定行虚拟列表，图标和列表切换按当前索引定位。较小结果保留所有键盘目标。全屏仅额外预取前后页，换页、关闭、卸载清除旧预取引用。
- 端口 9342，合成 1000 页同一 Chromium 用例先失败后通过，初始 .thumb-item 数量 1000 → 9。断言上下限、末页、列表切换、键盘焦点及切换至 6 页病案。指标随视口变化，不能外推首屏秒数、网络流量或内存。元数据和全屏地址列表仍随页数增长。
- pnpm exec playwright test e2e/scan-img-keyboard.spec.ts --project=chromium --workers=1 通过 12 项含预热，pnpm exec vitest run src/views/scan-img 通过 7 项，覆盖预加载释放、失败重试、跨记录拒绝。pnpm lint:tsc 通过。
- 回滚使用 git revert 对应独立提交。未执行 Windows、Chrome 86 实机、真实存储和全量套件。
