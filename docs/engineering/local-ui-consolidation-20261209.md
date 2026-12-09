# 本地 MRR 双仓库整合（2026-12-09）

## 事实与唯一开发入口

两套独立 Git 仓库并行开发导致页签实现缺失。统一入口为当前 fix/demo-scenario-control-layout 工作区（Documents 下 demo-scenario-control-layout），另一套仓库的 integration/local-ui-consolidation-20261209 为同步副本，不再并行开发。Mock 演示使用当前工作区端口 9138。避免仅凭仓库名判断工作区；新任务先核对 git rev-parse --show-toplevel、git worktree list、当前分支与 HEAD，检查另一个本地仓库是否产生新提交。

整合基线：Documents 2b39921f，另一本地仓库 3a5acbac。后者包含 a4a39833 页签专项的移植 101f9cb1、后续紧凑分段控件、字段、选择器、抽屉、焦点修复和辅助功能。真实合并两条历史，18 处冲突逐项解决；保留 Documents 中档案袋、阅读器、菜单、骨架、导航和登录改造。分段紧凑尺寸 32/36/40px，原生控件语义及独立滑动底板保留；普通选择器行高 32px、行间距 3px，保留 4px 外围内缩；设置抽屉显式等宽布局。

## 分支审查与处置

| 来源 | 结论 |
| --- | --- |
| fix/demo-scenario-control-layout + integration/local-ui-consolidation-20261209 | 真正合并，统一继续开发 |
| feat/tab-tooltip-design-20261208 | 专项已由另一整合分支移植；恢复滑动指示器、Tooltip、键盘和 Esc |
| docs/radius-geometry-standard / integration/radius-geometry-standard-20261209 | 规范和指标卡内容已在整合历史中 |
| chore/ci-observability | 三个文件补丁反向检查通过，已包含 |
| fix/v124-long-image-regression | 与 origin/main 文件树完全一致，保留主线 |
| fix/archive-search-surface-20261208 | 比主线少最后的长图修复，不退回 |
| fix/archive-card-visual-hierarchy-20261208 | 较新实现已用共享 Mock 统计投影、独立复制操作、档案袋层级覆盖其目标；旧选中行为不恢复 |
| fix/diagnostic-http-lifecycle、fix/export-reservation-ownership、fix/http-image-client-lifecycle、fix/log-retention-result-contract、fix/ocr-process-lifecycle、fix/response-metric-queue-lifecycle、fix/runtime-error-queue-lifecycle | 七个提交的反向补丁检查全部通过；不重复 cherry-pick |
| fix/image-content-tomcat-close-test、fix/pages-release-only | 126e176f 反向检查通过，前两项 CI 修改已在主线相同文件中，保留当前版本 |
| fix/v123-dashboard-viewport-test | 98877ec5 反向检查通过 |
| frontend/filters-and-type-refine | 多数文件与主线一致，筛选/编号逻辑已有后续变化；不回滚，原工作区未跟踪计划保留 |
| integration/v1.2.2-local、integration/v1.2.3-local | 已有正式发行，多个实际修复反向检查通过；旧发行文档及有差异的提交未盲目合并 |
| fix/480-history-response-minimization | 主线含游标、隐私、前后端测试多数完全相同；源工作区另有未提交记录查询历史测试（现目标无该功能），完整保留，待独立开发验证 |
| fix/715-idcard-privacy-consolidated | 有 c037595a 旧协议退役草稿；涉及 API、兼容和安全边界，未在 UI 合并中覆盖现有协议 |

原分支、worktree、未提交文件均不删除，不改远程，不触发发布。另有历史发行和隐私草稿需要独立核验，不把本记录当作所有旧提交内容完全等价的证明。
