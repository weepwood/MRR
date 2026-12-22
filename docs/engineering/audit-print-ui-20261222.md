# 病案图片访问审计与打印预览

2026-12-22 在 `integration/local-development` 分支以 `8accb14a` 为基线。仅调整前端及测试，未改动后端、权限、审计数据、打印输出算法、影像阅览器或档案袋主布局。未关联新 Issue 或 PR，未发布。

## 变更与边界

- 审计页按访问日期和访问类型分别展示统计，单日显示柱状图。统一日志管理与图片访问审计的筛选布局。
- 脱敏摘要与遮盖标记不再按冒号推断病案号和上架号。排行、明细和详情使用同一摘要简写，前八位仅供显示，可能重复，不用于身份判定。按目标导出仍传回原始审计目标。
- 已提交条件与输入草稿分开。修改未提交时提示用户，翻页和导出沿用已查询条件。统计失败时不显示误导性的零值。
- 打印弹窗保留列表、纸张、设置三栏。当前纸张显示原图页码，无页码时显示选图序号。支持撤销移除，按原始位置排序，窄屏可滚动查看设置。

## 验证

隔离合成库中 61,000 条访问记录，验证详情打开与关闭、未提交关键字不进入翻页请求、第二页首行序号 21。用 48 张影像的合成病案选第 1、3、5 张，实测双拼、翻页、移除、撤销和取消后保留原选区，检查 320、390、768、1024 和 1440 像素宽度。导出过滤参数、系统打印调用边界及 PDF 下载使用模拟业务接口回归。未发出实体打印任务。

前端目录执行以下检查，单元测试 243 个文件共 1,754 项通过，Chromium 专项 106 项通过。改动文件通过 ESLint、Stylelint。类型检查、生产构建和 Chrome 86 兼容校验通过，构建仍提示 7 处现代 CSS 选择器用法。

```sh
pnpm exec vitest run
pnpm run build
pnpm run test:compat:chrome86
MRR_E2E_PORT=19498 pnpm exec playwright test e2e/{archive-print-studio,archive-folder-density,archive-reading-settings,archive-viewer-navigation,archive-lookup-surface,archive-scan-navigation,archive-search-and-actions,archive-session-privacy,chart-card-layout,business-table-style,log-detail-stable-geometry,query-page-consistency,table-control-overflow,user-filter-labels,monitoring-refresh-status}.spec.ts --project=chromium --workers=4
```

现场需在目标浏览器和打印机上核对边距、双面、缩放及水印清晰度。可使用 `git revert` 撤回本次提交，无需数据迁移。
