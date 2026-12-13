# 本地 MRR 双仓库整合（2026-12-09）

## 事实与唯一开发入口

两套独立 Git 仓库并行开发导致页签实现缺失。整合提交 f6c3b56f 完成后，唯一活跃仓库已迁回 `~/Documents/MRR`，分支重命名为 `integration/local-development`。Mock 使用 9138；另一套仓库及全部附属 worktree 已退出活跃目录。新任务先核对实际根目录、分支、HEAD、worktree 与未提交内容，不重新建立已退役入口。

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

上表记录代码整合阶段的处置；随后完成物理收口。另有历史发行、查询历史测试和隐私草稿需要独立核验，不把本记录当作所有旧提交内容完全等价的证明。

## 物理收口与恢复

- 活跃 MRR 仓库 2 → 1，注册工作区 10 → 1；当前仓库保留 main（本地已知 origin/main 7eae10d6）及 integration/local-development。18 个原 Documents 本地分支退出 refs/heads；另一套仓库的 7 个分支整体归档。远程分支、标签及发布均未修改。
- 两套全引用 Git bundle（各约 85 MiB）通过 SHA-256 及引用集合核验。8 个附属 worktree 完整迁出，Git 链接改名为 git-worktree-link.archive 后只 prune 路径已不存在的登记；旧 Volumes 主仓库整体迁出，.git 改名为 git-metadata.archive。未清空文件、未丢弃未提交测试。旧开发依赖、构建、截图与日志仍在私有归档，未回收磁盘容量。MRR-preview 独立项目、历史实验数据与证据目录不动。
- 原演示 9000、9002、9003、19426 与 Pages 预览 4178 已退出，9138 从主目录重新启动。测试用隔离端口，不使用医院数据。
- 私有归档根：Documents/MRR-local-artifacts/workspace-consolidation-20261209；外置卷 Project/MRR-worktree-archive/workspace-consolidation-20261209。两者均有 all-refs.bundle、SHA-256、refs-before.txt、worktrees-before.txt、状态与补丁。当前仓库另有 refs/mrr-cleanup-archive/workspace-consolidation-20261209/{documents,volume,local-volume}/... 恢复引用。
- 查询历史工作区原始修改完整保留在 retired-worktrees/history-response-minimization，同时保留 history-response-minimization.dirty.patch；未跟踪设计计划单独保存于 Documents 归档。恢复需先检查归档引用与补丁，按任务在当前基线上审查，不直接回退当前开发树。若需恢复旧分支，可使用 git branch <恢复分支> <对应归档引用>；也可从 bundle fetch 至隔离恢复引用。未经授权不重新启用旧仓库。
- 风险 P3（仅本地开发治理和可恢复归档）；不改业务代码、权限、数据库或 CI。旧分支 PR 状态未重新联网审查，故只归档、不宣称均已合并，不删除远端。

- 收口复验：原两套仓库 27 个本地分支头逐一核对归档引用与原 SHA；8 个工作区完整目录及旧仓库元数据存在，9138 Chromium 实际进入组件库、检索页签与提示、确认滑动指示器就绪及切换交互说明成功。此次仅治理文档改动，未重复运行完整产品测试或生产构建。
