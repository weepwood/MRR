# 服务状态页重新设计

2026-12-22，分支 `integration/local-development`，基线 `93a25a7e`。仅调整公开页面 `/status` 和配套测试，保留匿名访问、自动刷新及监控页的跳转入口。不改后端或采集逻辑，未发布。

## 页面与交互

- 首屏用状态标题、图标和医院建筑线稿区分正常、异常、尚无数据与摘要过期。刷新失败时保留最近检查时间，标题明确提示当前状态未知，停止显示旧的持续时间。
- 宽屏将服务可用率、监控时长、累计异常时长与 90 天运行日历并排展示。月份分行，同一日号上下对齐。窄屏采用连续日期，月初用月份标记，读屏标签提供完整日期。
- 支持方向键、Home 和 End。宽屏上下键寻找相邻月最接近的可用日号。选日后保留分钟时间轴、当天事件及双向定位。

## 验证范围

本地服务无有效监控采样，复查浅色和深色各 8 档宽度（320、390、560、768、820、1024、1100、1440）。使用合成接口演示正常和异常状态，检查两种主题的 320、390 和 1440 像素布局。未触发真实服务故障。

前端单测 1,756 项通过。Playwright 21 项通过，含 1 项预热。变更文件 ESLint、Stylelint、类型检查、生产构建及 Chrome 86 静态校验通过。构建保留 7 处现代 CSS 选择器提示，未进行 Chrome 86 实机验收。

前端回归命令如下。

```sh
pnpm exec vitest run
pnpm exec playwright test e2e/{public-status-controls,public-status-monitoring-handoff,monitoring-status-summary,standalone-layout}.spec.ts --project=chromium --workers=3
pnpm run build
pnpm run test:compat:chrome86
```

## 回退

使用 `git revert` 回退本次提交并重建前端，不涉及数据迁移。
