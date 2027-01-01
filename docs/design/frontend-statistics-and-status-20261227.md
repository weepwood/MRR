# 统计、患者与运行状态的七页交互复核

2026-12-27 · P2 · `integration/local-development` · 本地交付 · AI 自审

接续[六个页面的设计与交互复核](frontend-six-page-review-20261227.md)，起点为 `19cae62d`，五个前端提交基于后端会话完成记录后的 `0c82a8c6`，两点之间前端目录一致。这轮按维护者要求优先选择此前主要做过首屏、通用布局或局部流程检查的页面。用本机 Google Chrome for Testing 和合成接口，从输入条件一直检查到翻页、错误恢复和键盘继续操作。

## 七个页面

| 入口与本地提交 | 可以复现的问题 | 修复与验收 |
| --- | --- | --- |
| [统计明细](../../frontend-fantastic-admin/src/views/statistics-detail/ArchiveDetailContent.vue) · `9ce53875` | 输入草稿后拉宽窗口，档案袋从每页 18 条变为 20 条，同时发出带草稿的请求。350 像素窗口中八位编号被截断。概况失败缺少单独重试入口。 | 换列、切换列表、排序和重试沿用已提交的条件。草稿留在输入框，查询或重置后才改变结果。概况重试不刷新明细。编号与卡片底部操作在窄屏单独排布。翻页失败收起无效分页，重试保留原页。 |
| [病案数据](../../frontend-fantastic-admin/src/views/statistics/ArchiveData.vue) · `d4dbf2c4` | 排序、翻页和失败重试会悄悄提交新关键词，重新进入时还会把草稿当成已提交条件。 | 复用内存筛选快照，分别保存草稿与提交条件。排序箭头与实际请求保持一致。保留每页 20、50、100、200 条。类型与列表独立恢复。 |
| [统计概览](../../frontend-fantastic-admin/src/views/statistics/index.vue) · `d4dbf2c4` | 没有有效日期仍显示绿色统计日标签和两个零均值。缺测页数可被当作零参与趋势。 | 保留已有总数，空趋势隐藏日均与峰值，缺测序列留空。真实零值正常显示。处理历史斜杠日期，排除不存在的日期。 |
| [患者管理](../../frontend-fantastic-admin/src/views/patients/index.vue)及[分组分析](../../frontend-fantastic-admin/src/views/patients/components/PatientAnalyticsPanel.vue) · `a70ded6a` | 失败后重试带上新词。缺证和多病案号空表难以区分。切换是否包含同名疑似分组时，短暂显示原口径的结果。 | 重试沿用已提交的 POST 请求条件。按当前分组展示缺证或同证件多病案号说明，保留同名需人工核对的提示。新口径的结果写入前收起旧表及页码。 |
| [公开服务状态](../../frontend-fantastic-admin/src/views/status/index.vue) · `cc71009c` | 方向键预览后按 Tab 又回到今天。逐日到达边界、刷新或重试后失焦。从历史事件定位到某天时又回到历史入口。 | 90 天色条只保留一个 Tab 入口。预览不查询。明确跳转后焦点落到分时明细，普通关闭回到原按钮。切日失败不借用前一天的数据，同日刷新失败标明上次结果。 |
| [系统与数据库监控](../../frontend-fantastic-admin/src/views/monitoring-dashboard/ServiceAvailability.vue) · `cc71009c` | 未做前端健康检查时笼统显示服务正常。停用与无采样混同，异常摘要甚至显示 190% 的可用率。 | 显示实际监测范围，区分停用、心跳超时和暂无状态，解释下一次检查前状态未知的原因。摘要与事件分别保留有效结果。后续摘要失败时只标记刷新失败，避免沿用旧的心跳提示。 |
| [运维诊断中心](../../frontend-fantastic-admin/src/views/operations-center/components/OperationsHistoryCard.vue) · `5554c60b` | 只返回一条记录时图表仍是空白，容量缺测只剩坐标轴。同一时间桶的两条样本在图上被折叠，数量却计入两次。 | 仅为孤立值绘点，保留连续折线和缺口。容量缺测说明原因。校验 24 小时或 7 天的范围，含两端的 5 分钟采样时段必须严格递增。无效范围和重复记录进入可重试的失败态。 |

## 规格、实现和测试自审

- 本轮只改读取、展示和交互。复用原 API、Store、请求取消机制、Element Plus、Mrr 组件和设计令牌。没有变更接口、数据表、权限判定、审计、医院数据或部署，也没有增加依赖。后端专项由另一会话独立提交，沿用同一仓库短时写入锁。
- [筛选栏](../../frontend-fantastic-admin/src/components/MrrFilterBar/index.vue)的草稿提示和[分页](../../frontend-fantastic-admin/src/components/MrrDataTablePanel/TablePagination.vue)的自选条数按页启用。患者页沿用已有 [useCrudList](../../frontend-fantastic-admin/src/composables/useCrudList.ts) 的提交快照。预览未提交值不改变导出条件。既有授权与会话失效清空逻辑继续生效。
- [计数格式](../../frontend-fantastic-admin/src/utils/display-format.ts)只在需要区分未知和零的字段使用。[可用性展示](../../frontend-fantastic-admin/src/features/monitoring/availability.ts)按实际覆盖时长显示结果，校验状态、时区和日期。运维样本按现有 [服务](../../backend-repo/src/main/java/com/weepwood/imgapi/service/OperationsHistoryService.java)与[查询](../../backend-repo/src/main/java/com/weepwood/imgapi/repository/OperationsHistoryRepository.java)的区间及顺序读取。采样时间和依赖检查时间分开显示。考虑到总改动规模，统计明细、统计概览与病案数据、患者、可用性和运维历史拆为五个提交，逐个验证回退。
- [焦点恢复](../../frontend-fantastic-admin/src/components/AppError/focus.ts)只在重试按钮卸载、没有其他活动控件时生效。复核连续失败、用户转移焦点、切换条件、卸载、迟到响应和权限失效。检查新增及受影响的测试输入、断言和等待条件，保留原断言强度，使用合成数据和本地隔离端口。
- 在默认动效下由 1440 像素切到 350 像素，运维区标题一度滚到视口上方 613 像素。展开并聚焦后等两次动画帧再定位，复测标题距顶部 71 像素。期间若用户移走焦点、自行滚动或切换页签，取消定位。按实际 DOM 位置和固定栏下缘断言，另查只读路径没有运维写入。以上规格、代码和测试均由 AI 自审，未取得独立审批。

## 实测范围

- `node node_modules/vitest/vitest.mjs run --maxWorkers=1 --no-file-parallelism <所选文件>`，共 129 项通过。首批 9 个文件 95 项，覆盖统计概览、明细、图表、数值展示、患者列表与分组、可用性、时间线和运维历史。运维生命周期和历史卡片复核 40 项通过，扣除与首批重复的 6 项历史卡片用例。
- `MRR_E2E_PORT=19673 MRR_E2E_REUSE_SERVER=true node node_modules/@playwright/test/cli.js test --config=<本地定向配置> --workers=1 --retries=0 --max-failures=1 --reporter=list,json <所选用例>`。沿用仓库 Mock 配置、隔离环境和用例超时，限定 Chromium 项目，使用 Google Chrome for Testing 159.0.8154.6，关闭视频。按测试文件和标题去重后 43 项通过。分批执行，保留每项最后一次实际结果。统计、患者及共用布局 22 项，公开状态 10 项，监控与跳转 5 项，运维历史及入口 6 项。
- 先复现翻页失败后出现零条分页、草稿进入请求、分组口径短暂错位和默认动效下定位偏移，再按原操作复测。明细第二页失败后重试的请求页码为 1、2、2。患者分析用例改为通过可见的键盘入口选择分组，统计样本补正页面字段。
- 主机繁忙期间，病案数据首行未在预期时间出现，保持原超时单独复跑通过。另一次追测中，扫描批次首次渲染、统计明细重置后恢复 20 张档案袋、窄屏明细初次导航分别超时。保留原断言与超时，仅重跑这三项，分别用时 14.0、5.8、4.6 秒。补测刷新时，旧界面缺少心跳超时原因。增加提示后，先后在读取心跳、读取后续摘要时达到 30 秒上限。未改动用例或超时，主机恢复余量后复测 8.2 秒通过。测试用时无法用于判断医院终端的加载时间。
- `tsc --noEmit --strict` 核对本轮改动的浏览器用例，`vue-tsc --noEmit -p <临时增量配置>` 覆盖本轮源码、单测和关联依赖。修复可选响应字段和测试样本的类型问题后通过。追加心跳状态说明后再跑两项检查通过。执行各次提交的仓库钩子和 `git diff --check`，在仓库根目录逐项运行 `python3 scripts/check_engineering_docs.py`、`python3 scripts/check_main_branch_references.py`、`python3 scripts/check_architecture_boundaries.py`。
- 将测试时的 34 个文件逐一与五个实际提交比对，20 个文件内容一致，14 个文件由提交钩子调整了空白、导入顺序或独立 CSS 属性顺序。复核这些差异后确认没有改变请求、状态、业务逻辑或测试断言。在 `5554c60b` 上再次运行统计明细、病案数据和患者列表三个受导入排序影响的单测文件，53 项通过，不另计。
- 验收任务按主机 CPU 余量依次启动，单 worker、低优先级。仅关闭本轮 19673 临时服务，保留 9138。离线对照页收录 11 组前后对照和补充状态，共 35 幅截图，仅含本地合成画面。验证 1440、768、390、320 像素下的布局、键盘操作、查看原图和关闭后焦点返回。

## 回滚与现场验收

- 回退按 `5554c60b → cc71009c → a70ded6a → d4dbf2c4 → 9ce53875` 依次撤销。统计明细提交提供共享格式、分页响应校验和焦点工具，最后撤销。实际回退前先检查工作区及后续依赖，确认后逐个执行 `git revert <提交>`。用独立临时索引反向应用每个补丁，逐一核对父提交文件树。从 `5554c60b` 连续撤销五个前端补丁后，前端目录树与 `19cae62d` 相同，其他路径保持原样。
- 本轮仅在统一分支本地提交，未推送、创建 PR、合并或发布。未跑全量构建、全量浏览器或真实后端联调。未连接医院数据、未触发运维诊断和维护写入。医院 Windows、实际 Chrome 86、真实终端缩放和现场存储仍按 [#350](https://github.com/weepwood/MRR/issues/350) 单独验收，Firefox 与 WebKit 本轮未执行。
