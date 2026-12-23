# 运维诊断、运行错误与系统监控

2026-12-22 在 `integration/local-development` 分支以 `143c0ef1` 为基线。范围为前端、回归用例和说明文档。未调整服务端授权、数据库、定时任务或影像阅览器和档案袋的布局。未发布。

## 行为变化

- 运维总览收紧正常读写提示。保留降级与主动维护告警，快照失效时不再用成功色强调旧模式。堆内存用量缺失时隐藏百分比，分区状态按可用宽度分列。
- 运行错误页优先展示发生次数。高级筛选折叠后显示列表已使用的模块和级别，草稿尚未生效时单独提示。点击级别或模块按已应用值切换。自动刷新失败保留原列表并提示，成功后清除提示。
- 监控页区分从未检查、未取得摘要和已成功检查但无样本。定时开关仅表示调度状态。手动执行需要系统管理权限，样本仍需系统读取和病案读取权限。取得摘要后按有效批次读取样本，摘要失败或缺少批次时不再请求无范围明细。会话切换清除旧数据，未成功的批次不可作为严重异常定位目标。
- 只读核对后端 DataQualityController 和 DataQualityServiceImpl。未在本地合成库执行质量检查、维护切换、分区迁移或备份操作。故障、权限和手动检查响应通过模拟接口覆盖。

## 验证

本地 241,182 条关联测试数据环境中，打开三个页面并操作 WARN 筛选。浅色与深色下分别检查 320、390、768、1024、1440 像素宽度，30 组页面均未出现整页横向溢出。表格可在容器内横向滚动。此项不覆盖医院现场环境。

单元测试 243 个文件共 1,754 项通过。Chromium 扩展回归 94 项中 93 项一次通过，运行期间修改了监控组件，轮询用例在恢复刷新处超时。在独立启动的测试服务上保留原超时和断言，连续复测两次通过。最终代码另复测 9 项监控刷新和 15 项相关页面用例，均通过。

变更文件的 ESLint 和 Stylelint、类型检查、生产构建、Chrome 86 静态校验通过。构建仍提示 7 处现代 CSS 选择器用法，未使用 Chrome 86 实机验收。

在前端目录执行以下命令。

```sh
pnpm exec vitest run
pnpm run build
pnpm run test:compat:chrome86
pnpm exec playwright test e2e/{operations-dashboard,query-page-consistency,monitoring-*,runtime-error-detail,metric-info,log-detail-stable-geometry,public-status-monitoring-handoff,ui-quality-settings-monitor,table-control-overflow,table-column-widths}.spec.ts --project=chromium --workers=4
```

## 回退

使用 `git revert` 回退本次提交，重新构建前端。无需迁移或回滚业务数据。现场仍需在实际浏览器和账号下核对权限、调度状态及分区配置。
