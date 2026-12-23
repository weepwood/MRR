# 病案工作台与关系总览样式统一

2026-12-22 在 `integration/local-development` 以 `53ce4a4e` 为基线。本轮为本地前端调整，未关联新 Issue 或 PR，未发布。

## 交互与边界

- 对照患者管理、统计页的页头、筛选区和列表间距，复用项目组件与主题变量。检索与候选共用面板，桌面按列对照多次住院，窄屏分行保留上架号、主档 ID 和匹配方式。键盘可选择并返回原候选。
- 关系总览统一卡片布局，技术字段和统计来源移入信息提示。保留非空率估算、未统计、未核实及未关联影像提醒。调整工单区间距。
- 未修改后端、权限、身份判定或数据。病案号相同仍需逐次核对。

## 本地回归

- 在 241,182 条合成病案的隔离副本上通过 Chromium 实测单条查询、15 条候选和同一病案号两次住院的切换，核对上架号及扫描目录请求。检查关系总览、指标提示和修复工单页面。
- 前端目录运行 `pnpm exec vitest run`（1,752 项）、`pnpm run build`、`pnpm run test:compat:chrome86`。兼容检查提示 7 处现代 CSS 选择器，未在院内 Chrome 86 实机验收。
- 浏览器回归使用模拟接口，覆盖两套配色、明暗主题、列表滚动、键盘、影像调阅与换案。切换视口后先等待插图完全进入视口，再校验尺寸和边界。

```sh
cd frontend-fantastic-admin
MRR_E2E_PORT=19498 pnpm exec playwright test e2e/{archive-workbench-*,v11-entry-quality,v11-repair-workbench,svg-workbench,ui-page-composition,metric-info,ui-final-surface}.spec.ts --project=chromium --workers=3
```

上线前需在目标终端确认字号和屏幕缩放效果。回滚可对本次前端提交执行 `git revert`，无需数据库操作。
