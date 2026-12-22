# 服务状态页重新设计

2026-12-22，分支 `integration/local-development`，初版 `16cf717a`，本轮以该提交为基线。仅调整公开页面 `/status` 和配套测试，保留匿名访问、自动刷新及监控页的跳转入口。不改后端或采集逻辑，未发布。

## 页面与交互

参考 [OpenAI Status](https://status.openai.com/) 和 [Notion Status](https://www.notion-status.com/) 的窄栏布局与历史色条。只展示 MRR 已有的整体可用率，不推断各组件的独立可用率。

- 顶部横幅展示当前状态、说明和最后检查时间。刷新失败时保留最近检查时间，标题提示当前状态未知，停止显示旧的持续时间。
- 90 天记录在宽屏连续排列，600 像素及以下每行 30 天。颜色区分正常、异常和未采样，焦点提示与读屏标签提供日期和采样信息。支持方向键、Home 和 End，也可通过分时明细旁的按钮逐日切换。
- 历史事件默认收起，选日、发生故障或事件读取失败时自动展开。点击异常时间段会打开列表并聚焦对应记录，也能从记录返回时间轴。

## 验证范围

本地服务无有效监控采样，复查浅色和深色各 8 档宽度（320、390、560、768、820、1024、1100、1440）。使用合成接口演示正常和异常状态，检查两种主题的 320、390 和 1440 像素布局。未触发真实服务故障。

前端单测 1,756 项通过。Playwright 22 项通过，含 1 项预热。变更文件 ESLint、Stylelint、类型检查、生产构建及 Chrome 86 静态校验通过。构建保留 7 处现代 CSS 选择器提示，未进行 Chrome 86 实机验收。

前端回归命令如下。

```sh
pnpm exec vitest run
pnpm exec playwright test e2e/{public-status-controls,public-status-monitoring-handoff,monitoring-status-summary,standalone-layout}.spec.ts --project=chromium --workers=3
pnpm run build
pnpm run test:compat:chrome86
```

## 回退

使用 `git revert` 回退本次提交并重建前端，不涉及数据迁移。
