# MRR 唯一活跃任务池

维护当前任务、阻塞和下一步。长篇实施记录放在专题文档，由[交接索引](docs/engineering/ai-handoff.md)导航。旧任务归档不代表通过验收或关闭 Issue。

## 待处理与验收边界

| 风险 | 工作项 | 下一步与停止条件 |
|---|---|---|
| P1 | 分发隐私自审（基线 `58d21e42`） | 本地清理配置、接口样例和文档中的身份信息，常规及隔离构建 JAR 均复核。后端 3232 项、前端设置及运行错误 113 项、文档 21 项、管理器 Go 及 Chromium/WebKit 模拟通过。参见[本地开发](backend-repo/ENGINEERING_GUIDE.md)和[监控设置](monitoring/README.md)。历史图未改，发布前另核图片来源、旧凭据轮换及 Windows 实机。异常时回退程序并保留外部配置，不恢复固定口令。 |
| P2 | MRR Web 界面改版与逐页对比 | 依照[设计规范](frontend-fantastic-admin/DESIGN.md)将四个列表页与三个运维场景的辅助统计改为页头按钮和按需弹窗。核心看板、筛选、故障和维护提示保持可见。工作区 Resources/本地产物/MRR-数据概览弹窗对比.html 收录三种状态的 42 张截图。[弹窗回归](frontend-fantastic-admin/e2e/summary-dialog.spec.ts)覆盖七个入口、四个宽度、焦点恢复及缺失总数。前端单测 2550 项和生产构建通过。登录与注册品牌区从页面底色取色，功能卡与版本卡共用磨砂和边缘高光，按设备能力降级。[动效测试](frontend-fantastic-admin/e2e/login-brand-motion.spec.ts)与登录回归共 42 项通过，另验 3 种主题 × 6 档宽度。Chromium 模拟 240 次鼠标移动，复用高光元素后布局次数由 16 降为 0，仍记录 32 次绘制，功耗待实机验证。工作区 Resources/本地产物/MRR-主题柔光磨砂对比.html 提供三版对照。右侧表单采用静态半透明渐变和内高光，减少透明度模式回退实色。三种主题下抽样的说明、标签和进度文字最低对比度为 5.20∶1。工作区 Resources/本地产物/MRR-登录注册表单轻磨砂对比.html 收录 48 张前后截图。仅用合成数据，待目标终端复核。回退时仅撤销本轮界面差异，保留已暂存的包名及隐私修订。 |
| P2 | Java 包名迁移至 `com.weepwood.imgapi`（基线 `58d21e42`） | 本地自审通过，未发布。根目录运行 `python3 scripts/local_backend_verify.py --parallel --forks 3`，隔离 PG16 合成数据验证 2233 项单元与切片、999 项集成全部通过。脚本测试 462 通过、10 跳过，管理器 Go 测试、前端运行错误页 26 项和生产构建通过。升级前按[运行手册](vitepress-doc/internal/runbook.md)核对外部日志配置，待 Windows 实机复核。异常时回退至基线程序并恢复配套配置。 |
| P0 | [病案主档与数据治理](docs/engineering/archive-governance-20261230.md) · [写入方与反例](docs/engineering/statistics-replay-and-legacy-dates-20261230.md) · [A01/A02 写入保护](docs/engineering/archive-write-conflicts-20261231.md) | 已在隔离库复现旧冲突并验证增量保护。先清点现场旧实例、写角色和停用责任人，冻结正式归属切换。信息科在院内恢复副本核实约束、错挂与同架证件冲突。遇版本不符、漏行或争议住院停止相关处理。未连接院内库，待 #142、#350 复核。 |
| P0 | [精确患者与影像访问](docs/backend/archive-route05-decision-brief-20261211.md) · [第四周验收](docs/engineering/history-export-session-20261230.md) · [A11–A14 交付复核](docs/engineering/archive-delivery-recheck-20261231.md) · [第三阶段现场验收前验证](docs/engineering/archive-stage3-preacceptance-20261231.md) · [第四阶段现场验收执行包](docs/engineering/archive-stage4-field-acceptance-20261231.md) | 明确范围 v2 须重签。已在本机隔离环境补齐流式性能、在途撤权、打印队列模拟和 HIS 签票链路证据，并生成 Windows、HIS 和打印机现场执行包。现场继续核对身份、HIS 退出联动、D4/D5 撤权时点、等量负载与实机出纸。混跑旧节点、跨档、撤权后仍输出或重复出纸时暂停交付，不扩大外调。 |
| P1 | [工作台一键检查与脱敏导出](docs/engineering/workbench-database-check.md) · [第三周验收](docs/engineering/governance-integrity-and-priority-20261230.md) · [第五周验证](docs/engineering/maintenance-recovery-load-20261230.md) | T10 本地完成（3d694dd6、ded4c642），A17 通过。维护拒绝新检查，取消等事务退出后再核实。未知不报空闲。T06、T07 本地完成（b32c83c4、c8c25d5c），A07–A10 通过，未发布。已核对来源分项、异常批次拒绝、院内风险定位与小样本联动。在院内恢复副本验证运行时限、权限、审计、脱敏阈值和 Windows 停机。出现权限变化、异常负载或计数不符时停止，保留原质量检查。 |
| P1 | [后端查询与批处理](docs/engineering/query-throughput-20261230.md) · [应用、测试与发布性能复核](docs/engineering/performance-cycle-20261230.md) · [全量测试与覆盖率复测](docs/engineering/performance-coverage-20261230.md) · [第三轮性能复测](docs/engineering/verification-round-three-20261230.md) · [第四轮调度与缓存验证](docs/engineering/verification-round-four-20261231.md) · [第五周验证](docs/engineering/maintenance-recovery-load-20261230.md) | T12（2e3714e9）已在临时 PG16 进行 12 万扫描行的合成对照。A21 缺获准等量副本、复制链和 D8，暂不判定达标、不新增索引。院方在脱敏副本复测查询、写入及索引迁移。遇同名异构、空间不足、锁等待或审计差异时停止。新增检索索引按需审批。 |
| P1 | [跨模块一致性与依赖修复](docs/engineering/mrr-local-consistency-20261230.md) | 院方确认跨日口径、长上架号与历史授权，复核实物取档和离线恢复。出现跨患者或错次住院时停用对应调阅。合并后复查依赖告警。 |
| P1 | [上架号定位与同身份证历史调阅](docs/backend/archive-history-by-shelf.md) | 本地验证。现场核查住院关联覆盖率、占位证件、完整历史授权、只读工具栏和 HIS 容器退出联动。HIS 客户端历史权限默认关闭，未核实前不得放行。 |
| P1 | [统计明细批量查询](docs/engineering/statistics-detail-batch.md) | 验收 Excel 原值和两列配对、同一病案号多条登记与筛选导出。错配、越权或导出范围不符时停用。 |
| P1 | [批量查档与取档清单](docs/engineering/archive-box-batch-lookup.md) | 本地核对编号、待核对项及输出前复查。现场验收 Excel 粘贴、实物取档及打印机出纸，编号或位置不符时停止使用。 |
| P1 | [影像操作权限提示与装箱明细返回](docs/engineering/archive-action-access-and-box-return.md) | 核对院内常用角色下的按钮位置、打印可用性及查箱后返回。权限状态不符或换账号残留筛选时停止交付。 |
| P1 | [Windows 单文件管理器](deploy/windows-manager/README.md) · [决策草案](docs/adr/0013-windows-manager.md) · [第五周验证](docs/engineering/maintenance-recovery-load-20261230.md) | T11（b61fa8b5）包摘要、PG16 迁移中断与联合恢复在本机复测。A18–A20 缺院方准入、隔离 Windows 断电及独立介质演练，保持阻塞。0.15.0 已在本地整合四栏导航、数据库健康、恢复候选时间和隔离回放。[恢复验证及回退](deploy/windows-manager/DESIGN.md)待独立复核与隔离 Windows Server 2022 实测，不允许写回正式库。0.14.0 支持本机现有数据库检查与专用权限授权、PG16 离线新建、本机物理备份和 WAL 接收。保留异机压缩物理全量、持续 WAL、按恢复链轮换及统一侧栏。支持本机每日或按周备份、按份数滚动保留、独立时效规则、异机提醒与客户端访问检查。整合运行、配置、备份和安装与升级，支持全新安装与已安装实例端口变更、受限备份及恢复访问前还原。统一 Wails + Vue 3 界面，移除独立 Win32 窗口。Windows 本机管理支持空库首装、配置编辑、服务控制及升级，内置 WebView2 x64 安装程序，启动前检测，缺失或不兼容时离线补装。支持首装预检、运行巡检、数据库只读验证、脱敏报告、配置差异和受限备份恢复。增加单项恢复、首装中断定位、任务核对与人工排空例外、本机备份、外部归档登记及临时独立实例恢复演练。配置表逐项说明、跨组草稿、已保存目标只读复核、人工验收和管理员本机持久记录已接入。待重启、未验收或验收文件异常时阻止升级。升级核对摘要、迁移范围，保存阶段记录，验收后手动开放入口。新增管理员手动启用的双任务关窗值守、已解锁管理员提醒、认领与换班复查、按目标授权的依赖巡检、容量和备份时效。Mac 演练支持真实 ZIP 校验和手动保存演练报告。完整发布流程构建 EXE，回读 ZIP 并在 Windows 上自检。待实际 CI、隔离 Windows 服务与恢复验证，院内验收归 #350。 |
| P1 | [登记一致性与大档案阅片](docs/engineering/consistency-viewer-followup.md) | 已用隔离库、Chromium 和嵌入式应用核对登记、2,000 张阅片、打印与设置。千张全景已验证卡片虚拟化、逐屏、快速往返和连续换档，另抽查一万张。逐屏模拟 P95 下降，键盘和滚轮慢页、返回首页重取及内存仍需在低配实机复核。现场另查并发锁等待、无 Web Locks 的终端及实际出纸。出现错档、重复送印或旧设置覆盖时暂停相关操作。 |
| P1 | [设置、阅片和数据交换复核](docs/engineering/workflow-review-after-settings.md) | [已补验](docs/engineering/mrr-project-review-20261230.md)四类 CSV 缺列整批退回、选页与换档、打印预设竞争和导出恢复。保留旧终端与真实打印验收。 |
| P1 | [系统设置第二阶段](docs/engineering/settings-phase-two.md) | 核对全院阅片与打印模板、已有个人覆盖、真实打印机方向和边距。 |
| P1 | [系统设置第一阶段](docs/engineering/settings-phase-one.md) | 核对旧客户端、第三方设置写入方和院内代理的 DELETE 请求体。前后端一起升级，确认后刷新旧页面。 |
| P1 | [智能体指令和测试去重](docs/engineering/ai-assisted-development-governance.md) | 两项前端任务的三组盲测各通过 36 项。扩大精简范围时先复核领域规则和业务断言，保留打印调度覆盖。 |
| P1 | [影像档案袋高频操作](docs/engineering/archive-frequent-operations-20261228.md) | 连续查档、跨类选页、单页打印、全景工具栏和影像增强已随 1.2.17 发布。单独返回首张未稳定提速，工作站与真实出纸待 #350。 |
| P1 | [患者登记、统计导入及窄屏布局](docs/engineering/import-integrity-layout-20261228.md) · [回导与旧日期验证](docs/engineering/statistics-replay-and-legacy-dates-20261230.md) | T02、T04、T05 本地验证完成（0306d92c、fc4438d5），未发布。待 D2、D6 确认并复测缺证件查询，候选索引未启用。患者登记互斥校验、统计回执和窄屏布局已随 1.2.17 发布。待核对院内批次锁等待、历史冲突及 Windows 工作站。 |
| P1 | [导出创建回执与审计队列](docs/engineering/export-audit-reliability-20261228.md) · [第四周验收](docs/engineering/history-export-session-20261230.md) | T09（b501d528）固定异步建单范围，旧任务无来源版本须重新导出。升级前先排空旧进程。现场核对代理续传、告警签收、打印机与真实存储。在途撤权未决。 |
| P1 | [装箱删除、扫描导入与原生恢复](docs/engineering/phase-one-integrity-20261228.md) | 版本核对与扫描导入保护已随 1.2.17 发布。待 #350 核对客户端与代理版本头、同等规模批次锁等待、真实存储及 Windows 恢复。禁止批量改写历史数据。 |
| P1 | [CI 提速与超时治理](docs/engineering/ci-tiered-verification.md#标签页右键菜单首轮重试) | 1.2.18 的 Linux Chromium 三轮均首过。若再次重试，先保存首轮报告，核对同片并行访问与整页刷新。继续关注依赖安装耗时。 |
| P1 | [病案身份治理 A/B/C](docs/backend/archive-governance-abc.md) | 本地实现与合成回归完成。现场核实异号、旧文件及客户端兼容性，正式身份切换冻结。 |
| P1 | [病案归属与数据生命周期](docs/backend/relation-lifecycle-20261212.md) | 先确认权威来源、恢复、保留及维护窗口。正式关联写入、读取切换和历史批量修复保持冻结。各专项见[原 R1–R6 台账](docs/engineering/roadmap-history-20261214.md)。 |
| P1 | [医院环境验收 #350](https://github.com/weepwood/MRR/issues/350) | 现场核对 Windows 安装与恢复、等量数据性能、医疗审计容量、真实存储、外部访问及 Chrome 86。CI 演练不能代替现场验收。 |
| P1 | [身份证协议 #715](https://github.com/weepwood/MRR/issues/715) | #902 已关闭未合入。仓库前端已移除未使用的加密 GET 包装。院内调用方须逐入口确认，保留现有兼容开关和权限。 |
| P1 | [隐私 #137 与会话 #101](docs/engineering/privacy-session-20261222.md) | 本地回归完成，待复核部署配置、院内共享出口与终端，现场证据归 #350。 |
| P1 | [角色编辑并发 #903](https://github.com/weepwood/MRR/issues/903) | #904 已实现版本校验。本地已补验授权保留、变更审计与冲突恢复。待 #350 核对院内调用方及多终端表现。 |
| P1 | [功能审查与复现记录](docs/engineering/functional-review-20261214.md) | 已在本地修复分卷校验、打印状态、Mock 类型改写和迁移重复停止。已模拟阻塞上传，待 #350 核实真实存储长阻塞、告警投递和恢复。 |
| P2 | [侧栏展开回归 #893](docs/engineering/sidebar-login-menu-893.md) | 保留隔离测试，核对原 CI 失败与旧浏览器表现。 |
| P2 | [打印工作台](docs/engineering/print-development-roadmap-20261129.md) | 关注有复现证据的交互缺陷，暂停新增图像算法和扫描缺陷研究。 |
| P3 | [运行错误中心和日志管理的刷新入口](docs/design/desktop-layout-20261227.md#刷新入口取舍)（2026-12-27） | `integration/local-development` 基线 `ae2e2c27` 本地待验。去掉两页常驻刷新提示、时间和按钮，保留 30 秒静默更新、手动查询、异常提示、重试及日志审计。AI 自审，`vitest run --maxWorkers=1` 旧版 4 项失败，修复后两页 53 项通过。Chrome Mock 19683 `playwright test --workers=1` 5 项通过，含滚动位置、故障恢复和审计入口。1280、1366px 实测页头均约 90px。定向 ESLint、Stylelint 通过。未跑全量、真实后端或 Chrome 86。回退仅反向应用本轮两页和单测差异，保留用户操作审计和桌面表格改动。 |
| P3 | [网页端布局精简与验收计划](docs/design/desktop-layout-20261227.md)（2026-12-27） | `integration/local-development` 基线 `ae2e2c27` 本地待验。16 个视图在 1280、1366px 的 Chrome Mock 首轮检查完成。认证测试台共用数据交换页签布局，权限矩阵收紧列宽、按钮间距及底边。AI 自审，19683 `playwright test --workers=1` 13 项分别通过，含操作审计首轮超时、原断言单项重跑通过。另验四角色横滚与长字段提示。去除重复内边距后复测数据交换首屏。定向 `vitest run --maxWorkers=1` 37 项、ESLint、Stylelint、tsc 通过，定向 vue-tsc 补入已有审计类型声明后通过。未跑全量、真实后端或 Chrome 86。后续按计划分批验收，回退仅反向应用本轮差异。 |
| P3 | 全局搜索、运维表格与统计明细（2026-12-27） | `integration/local-development` 基线 `ae2e2c27` 用户认可后继续其他页面。搜索去掉回车图标，保留键盘导航。任务与审计改为最大高度，短表末行到外框实测 1px。统计明细移除页头操作，档案袋只留可访问的箭头，绿色导出移至筛选栏右端。AI 自审，Chrome Mock 19683 `playwright test --workers=1` 4 项修正前失败、修正后通过，另 7 项通过。`vitest run --maxWorkers=1` 定向 60 项通过，含导出拒绝、重复提交和迟到响应。未跑全量、Chrome 86 或真实后端。回退仅反向应用本轮前端及测试差异，保留既有运维页布局。 |
| P3 | 桌面端双页验收（2026-12-27） | `integration/local-development` 基线 `ae2e2c27` 本地待验。帮助页恢复双列和原阅读宽度。数据导入导出沿用标准页头，五个页签在卡片右侧垂直居中，随页滚动。仅改两页展示，接口、权限及确认写入不变。Chrome Mock `playwright test --workers=1`（19683）定向 16 项通过，字段列宽微调后复测 3 项和五个页签，1366×768 页头高度差由 27.8px 降至 0，覆盖滚动、键盘、筛选、导入失败及帮助重试。按验收反馈修正对齐后，5 项 Chrome 回归通过。1366×768 实测与患者管理的右边距（含边框 21px）、中心线一致。`vitest run --maxWorkers=1` 交换模块 44 项及定向 `tsc`、`vue-tsc` 通过，AI 自审完成。未跑全量、真实后端或 Chrome 86。验收前不推广，回退仅反向应用本次两页和关联测试的差异，保留上一轮其他工作。 |

## 冻结及非目标

[实验候选及发布阻塞](docs/backend/governance-stage-freeze-batch13.md) 是既有边界。自定义审计存储、双阶段分组、快照优化、条件OSS、外部严格候选保持默认关闭；不删除密文/账本/钥匙，不自动删除孤儿对象。无新生产证据不重复性能基准，不增加新框架、消息中间件或部署组件。

## 最近交付

- **2026-12-30 · P1 · [病案归属与三表一致性复核](docs/backend/archive-consistency-20261230.md)**　扫描和装箱核对改号前后主档，三类导入拒绝已有编号冲突，待核实样本不显示箱号。已提供分表只读核对工具和现场清单。医院确认差异、权威来源及恢复证据前，归属切换与回填继续冻结。
- **2026-12-30 · P1 · [当前版本、外调错档与跨账号操作复核](docs/engineering/mrr-project-review-20261230.md)**　指定住院记录不匹配时停止调阅，装箱与统计补齐会话和响应保护。已补验 CSV 缺列、打印预设与按时间恢复。病案归属和医院现场验收仍待确认。
- **2026-12-30 · P1 · [患者导出、会话与开发镜像检查](docs/engineering/mrr-audit-integration-20261230.md)**　按现版差异整合两份旧审计提交，补齐患者 CSV 请求体筛选、账号变更与影像导出校验。本地回归通过，Linux 镜像和现场验收待验证。

- **2026-12-29 · P3 · [项目审查与文档核对](docs/engineering/project-documentation-review-20261229.md)**　基于 `da27518c` 修订菜单、查档与输出、导入、运维和版本记录。增加两份发布摘要的版本检查。双站构建和本地回归范围见审查记录。仅本地，现场事项沿用 #350。
- **2026-12-29 · 已发布**　[#958](https://github.com/weepwood/MRR/pull/958) 合入 `da27518c`，发布 [v1.2.18](release-notes/1.2.18.md)。[三轮 Linux Chromium 报告](docs/engineering/ci-tiered-verification.md#标签页右键菜单首轮重试)均未出现重试。Windows 自动恢复演练通过，院内验收仍归 #350。
- **2026-12-28 · 已发布**　[#957](https://github.com/weepwood/MRR/pull/957) 合入 `5ae20b84`，发布 [v1.2.17](release-notes/1.2.17.md)，包括影像查阅、打印、导出、导入一致性和操作审计。

- **2026-12-28 · P1 · [审计预警、行为分析及变更追踪](docs/engineering/user-operation-audit-20261227.md#审计二期实现)**　统一基线 `3e135cd4` 上完成本地验证。日志页可按账号回查预警峰值、每日与分时统计、提交后的脱敏字段差异。复用日志权限，不迁移、不回填，不自动处置。本地验证中修正了跨页查询测试与窄屏运维排查区定位。后端 2052 项单测和 856 项集成、前端 2178 项单测、8 项真实 JAR 浏览器联调通过。全站首轮 1232 项通过、1 项失败，修复后相关 48 项复测通过。AI 自审，验证与回退见专题。阈值、现场性能及保留策略由 #350、#167 复核。

- **2026-12-28 · P1 · 前后端本地集成**　`integration/local-development` 由 `ae2e2c27` 分批纳入桌面表格与刷新交互 `506bf7c7`、页签与业务页 `5e471b3d`、[用户操作审计一期](docs/engineering/user-operation-audit-20261227.md) `f034e925`。66 个文件已按双方清单比对，排除审计二期提案。AI 自审，集成后日志和运行错误 `vitest run --maxWorkers=1` 61 项、Chrome Mock 19683 `playwright test --workers=1` 4 项通过，含请求号回查及异常恢复。复核一期既有后端报告 2047 项单测、854 项集成及 7 项真实 JAR 与临时 PG16 浏览器验证，未在集成提交重跑全量。隔离索引逆序撤回并重放三次提交，树一致。需要回退时按依赖逆序撤回相应提交，保留既有审计数据。未推送、合并主线或发布，未验真实医院环境及 Chrome 86。

- **2026-12-27 · P1 · [用户操作审计](docs/engineering/user-operation-audit-20261227.md)**　统一开发分支本地待验。日志管理可按账号查询 114 类操作、结果分布和时间线，支持按请求号回查。复用现有日志和权限。历史数据仅识别已有动作或明确接口模板。现场容量、代理和留存核查归 #350、#167。

- **2026-12-27 · P1 · [1.2.16 累计审查](docs/engineering/release-review-1.2.16.md)**　[PR #955](https://github.com/weepwood/MRR/pull/955) 整合档案查询和导出、调阅退出、迁移与质控、前端工作区和运行状态。无新增迁移。合并及发布以 GitHub 记录为准，院内验收归 #350。

- **2026-12-27 · P2 · [统计、患者与运行状态的七页交互复核](docs/design/frontend-statistics-and-status-20261227.md)**　修复筛选草稿混入翻页和重试、患者分组切换残留、统计缺测显示为零、状态页键盘失焦和运维历史单点缺失。129 项定向单测、43 项 Chrome 用例分批通过。未执行全量浏览器回归，现场验收仍归 #350。

- **2026-12-27 · P1 · [后端第三轮深入复核与验收](docs/engineering/backend-third-review-20261227.md)**　补齐上轮剩余 10 个条件分支，修复运维诊断、迁移与图源、病案清单、临时文件清理、分类草稿、数据浏览、质控样本和日志分页。后端 `ff8c01b3` 本地通过 2,038 项单测、852 项集成测试，无跳过。现场存储、Windows 和容量验收待确认。

- **2026-12-27 · P2 · [六个页面的设计与交互复核](docs/design/frontend-six-page-review-20261227.md)**　修复装箱查询混入草稿、历史识别末页丢失、数据表过滤超限和失败重试、OSS 与 Nginx 文件浏览失焦、帮助链接误导及窄屏分页遮挡。111 项定向单测通过，27 项 Chrome 用例分批复核通过。未运行全量浏览器矩阵，现场验收仍归 #350。

- **2026-12-27 · P1 · [后端第二轮深入复核与验收](docs/engineering/backend-second-review-20261227.md)**　修复迁移进度与中断、装箱和患者分页、统计查询、部署就绪、诊断与监控、运行错误历史及文件时间。后端 `6a465284` 本地通过 1,915 项单测、723 项集成测试，无跳过。现场存储、Windows 和容量验收待确认。

- **2026-12-27 · P2 · [前端窄屏、键盘与操作结果复核](docs/design/frontend-interactions-20261227.md)**　优化日志、影像审计、记录和运行错误的详情还焦，补齐人工决策历史键盘入口、导入错误提示、筛选与指标对齐和趋势图局部重试。低优先级串行验证，66 项定向单测、22 项 Chrome 用例分批通过。未跑全量矩阵和现场验收。

- **2026-12-27 · P1 · [后端可靠性与验收记录](docs/engineering/backend-reliability-20261227.md)**　修复 Excel 编号失真、异步导出状态未确认、普查漏写和 OCR 过期结果写入。前后端已核对导入错误回执。后端 `317db2a2` 本地通过 1,896 项单测、663 项集成测试，无跳过。医院存储、Windows 恢复和 OCR 试点待现场确认，默认开关不变。

- **2026-12-27 · P2 · [前端逐页设计复核与回归](docs/design/page-review-20261227.md)**　阶段 6 后本地完成 43 个页面场景与 22 个筛选场景检查，统一页头、导航、焦点、筛选布局与状态反馈。Vitest 2,111 项通过，生产和 Pages 构建通过。Chromium 完整运行 1,173 项通过、1 项点击超时，同一用例独立连续通过 5 次。按本机负载要求停止跨浏览器补测，保留 Firefox 未通过项。日常优先定向 Chromium，现场 Chrome 86 仍待 #350 验证。

- **2026-12-27 · P2 · [前端架构阶段 6 与总交接](docs/engineering/frontend-acceptance-phase6.md)**　阶段 0 至 6 本地实施完成。身份证查询收回影像工作区，跨页例外从初始 15 项降至仅首页装配。全量 Vitest 2103 项、专项 Mock 浏览器 85 项含预热、后端 Mockito 36 项通过。列表暖刷新首轮 P95 超出复审线，单独复测未复现。生产及 Pages 构建通过，现场验收仍归 #350。

- **2026-12-27 · P2 · [前端架构阶段 5](docs/engineering/frontend-workspaces-phase5.md)**　关系工作台与 OSS 迁移支持分区重试，监控和外观面板移出页面私有目录，首页隐藏暂停计时，设置读取异常禁止首次写回。全量 Vitest 2103 项通过，Mock 浏览器分轮 95、146 项通过，修复后复跑 OSS 32 项通过，均含预热。生产与 Pages 构建通过，阶段 6 未启动。

- **2026-12-27 · P1 · [前端架构阶段 4](docs/engineering/frontend-archive-phase4.md)**　档案袋共用检索、阅读与访问范围、ZIP 和 PDF 任务隔离、OCR 与分类分批落地。Vitest 2092 项、后端专项 36 项通过。浏览器分轮 199、7 项，外调隔离修复后重跑 35 项，均含预热。生产与 Pages 构建通过，现场验收仍归 #350。阶段 5 未启动。

- **2026-12-27 · P2 · [前端架构阶段 3](docs/engineering/frontend-query-phase3.md)**　普通分页与复合查询统一取消和结果归属，患者概况支持独立重试。全量 Vitest 2081 项、专项 Playwright 57 项含预热、生产构建与 Chrome 86 静态检查通过。阶段 4 未启动。

- **2026-12-27 · P1 · [前端架构阶段 2](docs/engineering/frontend-navigation-phase2.md)**　完成档案访问模式归位、在途校验失效处理和授权菜单别名投影。全量 Vitest 2071 项、专项 Chromium 75 项含预热、生产和 Pages 构建通过。前期 Mock 缺口已修复。现场权限与外调验收仍归 #350，未启动阶段 3。

- **2026-12-27 · P2 · Mock 覆盖修复**　外调注销按受限演示策略返回 503。OSS 新旧整案上传路由显式注册并复用相同处理，oss 与 oss-capabilities 加入严格检查。dev、pages 静态匹配各 265/265，扫描器单测 5 项、Mock Chromium 10 项和类型检查通过。未修改生产接口，回退本提交会恢复原覆盖缺口。

- **2026-12-27 · P2 · [前端架构阶段 0、1](docs/engineering/frontend-storage-pilot.md)**　[ADR-0012](docs/adr/0012-frontend-feature-boundaries.md) 落地，OSS 两页互引清零。19 项治理、160 项 Vitest、63 项 Playwright 检查及生产构建通过。全局 Mock 严格检查仍有基线缺口。阶段 2 未启动。

- **2026-12-27 · P1 · [外部调阅一键检查与离线分析](deploy/windows/external-access-check.md)**　#715、#350。中文风险分级、整改和退役清单已完成合成回归，Windows 实机与院内签认待办。[验证记录](docs/engineering/external-retirement-20261226.md)

- **2026-12-27 · P1 · [外部调阅现场只读检查](deploy/windows/external-access-check.md)**　#715、#350。本地工具及合成回归完成，Windows 实机和院内证据待核。[验证记录](docs/engineering/external-retirement-20261226.md)

- **2026-12-26 · P1 · [外部调用入口和退役计划](docs/engineering/external-retirement-20261226.md)**　#715、#350。本地已修复注销重试、联调清理和代理故障日志。院内调用清点、真实会话与代理验证待办，尚未停用接口。

- **2026-12-26 · P1 · [外部查询、授权和审计复核](docs/engineering/external-access-review-20261226.md)**　关联 #715、#350。补测加密查询拒绝、审计顺序、兼容模式及外部签发前置条件。保持旧 V2 未接入，Legacy 默认关闭，未变更原权限和审计策略。现场调用方迁移仍待验收。

- **2026-12-26 · P1 · 外部调阅注销回执（#350，ADR-0003）**　从 27b3afe7 修复外部会话撤销零行仍报成功。零行复查仅在会话已失效时接受；未确认返回业务码 503，已识别会话尝试记失败，保留 Cookie 供重试。审计故障不阻断撤销。临时 PostgreSQL 16 触发器下旧实现未拒绝，修复后 ld-consumer-regression 的 136 项单测、174 项集成通过。AI 自审核对重复注销、失败及重试，不变更表或授权。未验现场客户端；单独 revert 会恢复误报风险。

- **2026-12-26 · P3 · [36 个备份差异文件复核](docs/engineering/archive-history-review-20261226.md)**　身份回归已纳入 f7c59e2a，旧 V2 外部查询协议留作独立评估，其余沿用当前实现。仅文档，可单独回退。

- **2026-12-26 · P1 · 档案袋查询历史上架号（#469、#480）**　从 feb474ec 修复[历史写入](frontend-fantastic-admin/src/views/statistics/archive/composables/useArchiveImages.ts)。命中优先采用已核验的影像上架号，缺失、空结果和异常只回退到实际提交值。旧版三项单测和一项 Chromium 请求断言复现草稿误写。修复后相关 Vitest 107 项、Chromium Mock 16 项（含预热）、类型及改动文件 ESLint 通过。AI 自审核对权限拒绝、外部会话、前导零与高号补全；不改接口、存量记录或数据库，未验医院环境、真实持久化和 Chrome 86。可独立 revert 本次提交。

- **2026-12-26 · P3 · 侧栏动效采样**　[PR #955](https://github.com/weepwood/MRR/pull/955) 第 7 组四项中间帧断言失败。[侧栏测试](frontend-fantastic-admin/e2e/sidebar-selection-motion.spec.ts)在选中后计时并采样原生过渡，保留逐帧互斥与单调断言。延迟释放 1.3 秒旧测试四项失败，新测试正常四项通过，延迟复核三项通过、刻意禁用变换的对照组按预期失败。ESLint 通过，AI 自审。未改生产样式，远端门禁待重跑，单独回退该测试提交即可。

- **2026-12-26 · P3 · 导航搜索可见行数**　[共享面板](frontend-fantastic-admin/src/assets/styles/components/glass-surface.css)从固定 5 行调整为桌面 8、10 或 12 行，窄屏 6 行，短屏按高度收缩。保留 48px 行高。先复现翻页仍移动 5 行，再通过 Chromium Mock 18 项、样式单测 119 项、变更文件类型及 lint 检查。AI 自审，未实测 Chrome 86，可独立回退。

- **2026-12-26 · P2 · 分层导航搜索与拼音匹配**　顶栏和展厅复用[导航搜索](frontend-fantastic-admin/src/layouts/components/Topbar/Toolbar/NavSearch/search.vue)。输入卡和选中底板均为 46px，去掉列表标题与快捷键栏。先复现 `da` 漏搜，再验证词中首字母、全拼、汉字拼音混输和「影视档案袋」别名。仍只搜索授权菜单和已准入的旧入口。展厅仅预览。[专项测试](frontend-fantastic-admin/e2e/nav-search.spec.ts)覆盖输入法、键盘、拒绝路径、空态和焦点恢复。Chromium Mock 44 项、样式单测 119 项、类型与变更文件 lint 通过。AI 自审，未实测 Chrome 86 或院内终端。可独立回退本次提交。

- **2026-12-26 · P2 · 深色层级与暖色表单**　提亮经典和暖色深色表面，统一展厅浮层、导航与表格层次。暖色亮屏输入框三边改用浅暖灰，底边保留 3:1 定位线。按[设计规范](frontend-fantastic-admin/DESIGN.md)补测[文字对比度](frontend-fantastic-admin/e2e/text-token-contrast.spec.ts)，经典深色错误提示在三种表面上最低值由 2.48:1 提至 4.85:1。Chromium Mock 80 项、单测 166 项、类型与变更文件 lint 通过。AI 自审，未穷举所有页面或实测 Chrome 86 与现场终端。可独立回退本次提交。

- **2026-12-26 · P2 · 前端双向切换动效**　扫描 232 个 Vue 文件及相关样式与脚本。展厅与业务页共用[切换曲线及分档时长](frontend-fantastic-admin/DESIGN.md)，修复分段底板约 7.6px 回弹及快速切换主题时的取消异常。[专项回归](frontend-fantastic-admin/e2e/switch-motion.spec.ts)覆盖导航、开关、档案袋、减少动态效果和浏览器降级。Chromium Mock 91 项、单测 122 项、类型及变更文件 lint 通过。未逐页穷举或实测 Chrome 86。可独立回退本次提交。

- **2026-12-26 · P3 · 登录与注册切换**　[登录页](frontend-fantastic-admin/src/views/login.vue)在横移期间显示双侧 24px 柔边，表单与选中底板共用 220ms 双向切换曲线。未改认证与提交逻辑。[切换采样](frontend-fantastic-admin/e2e/login-switch-spacing.spec.ts)已复现旧版无柔边、前 20% 时间位移约 67% 的问题。修复后登录专项 Chromium Mock 33 项、动效与令牌单测 15 项、类型和变更文件 lint 通过，复核双主题、反向点击和减少动效。未实测 Chrome 86，可独立回退。

- **2026-12-26 · P3 · 前端复合字段审查**　扫描 232 个 Vue 文件，抽查 33 个入口或状态的明暗主题与桌面、窄屏布局。[档案袋](frontend-fantastic-admin/e2e/query-diagnostics.spec.ts)追踪编号按钮原越出内框 28px，改用后缀并保留全选、复制和 Tab 顺序。[展厅主题示例](frontend-fantastic-admin/e2e/ui-v12-deep.spec.ts)补齐无 `:has()` 时的只读底色。两例先失败后通过。基线业务布局 35 项、修复后控件和交互 110 项 Chromium Mock 通过，另通过样式归属单测 25 项、类型和变更文件 lint。未实测 Chrome 86，未穷举所有弹层和权限组合。可独立回退本次提交。

- **2026-12-26 · P3 · 组件展厅**　[复合字段](frontend-fantastic-admin/src/views/ui-components/components/SpecialExamples.vue)改用只读输入框后缀容纳操作按钮，移除双层边框。原按钮越出输入框 28px。[展厅回归](frontend-fantastic-admin/e2e/ui-components.spec.ts)在关闭演示会话的 Chromium Mock 下 14 项通过，覆盖双主题、五档宽度和键盘操作。ESLint、Stylelint 通过。未实测 Chrome 86，可独立回退。

- **2026-12-26 · P3 · AI 接手说明**　已补[业务索引与验证示例](docs/README.md#按业务追踪代码)、[交接模板](docs/engineering/ai-handoff.md#交接模板)和归档指引。在 `c20c4a28` 基线上核对文档及架构检查，45 项治理测试、导出示例 38 项 Vitest、7 项 JUnit 和 1 项 Chromium Mock 下载用例（另含预热）通过。仅改说明，可独立回退。未验真实存储、现场环境和 Chrome 86。

- **2026-12-26 · P3 · 本地分支维护**　已将发版合入后的自动归档、独立恢复验证和开发分支对齐写入 [AGENTS.md](docs/engineering/ai-assisted-development-governance.md#发版合并后自动归档开发历史并对齐主线)。1.2.15 已从 bundle 恢复核对 68 个提交，原开发基线由本地标签 `archive/local-development-1.2.15` 保留。

- **2026-12-26 · P1 · [1.2.15 累计审查](docs/engineering/release-review-1.2.15.md)**　整合写入一致性、权限刷新和中断恢复。合并和发布以 GitHub 记录为准，院内启用归 #350。

- **2026-12-26 · P1 · [查询历史编号与收藏并发保存](docs/engineering/archive-history-favorite-20261226.md)**　核验新增行数和编号，收藏等待对应查询回执，隔离换号与迟到响应。院内慢网、撤权和旧版终端复核归 #350。

- **2026-12-26 · P1 · [统计快照与明细访问拒绝](docs/engineering/statistics-snapshot-20261226.md)**　摘要和面板各自保持一致快照，首页与明细页被拒后清空旧数据。并发导入与拒绝恢复已本地验证，院内性能和账号复验归 #350。

- **2026-12-26 · P1 · [系统监控隐私与拒绝恢复](docs/engineering/monitoring-privacy-20261226.md)**　移除主机、运行参数和驱动异常明细，系统读取被拒时清除快照并阻止迟到回填。院内脚本兼容与实际撤权待 #350 验收。

- **2026-12-26 · P2 · [接口响应分析缺样与时间窗口](docs/engineering/response-samples-20261226.md)**　概览、趋势和排行排除未来记录，区分缺样与实测零耗时。本地全量回归完成，待现场核对时钟、年查询及旧终端。

- **2026-12-26 · P1 · [扫描更新与人工改类一致性](docs/engineering/scan-type-atomicity-20261226.md)**　扫描更新未确认时回滚改类与审计，档案袋拦截未确认和跨会话回显。影像重试与账号菜单补验完成，现场对账归 #350。

- **2026-12-26 · P1 · [扫描页批量下载与 ZIP 中断](docs/engineering/scan-batch-download-20261226.md)**　扫描页独立检查下载权，共用 ZIP 写入器在所有条目完成后才写目录，移除创建日志中的病案号。真实代理中断和院内撤权验收见 #350。

- **2026-12-26 · P1 · [患者登记并发与入院时间](docs/engineering/patient-edit-20261226.md)**　编辑时核对列表版本和写入回执，导入与手工保存共用严格日期解析。旧客户端版本要求待决策，现场并发与历史日期验收见 #350。保持 #142 归属切换冻结。

- **2026-12-26 · P1 · [装箱编辑并发与回执](docs/engineering/archive-box-edit-20261226.md)**　新表单保留原始详情，锁内拒绝旧箱号、状态和备注覆盖，写入后核对 ID。旧客户端升级及双终端现场核验待 #350，#142 归属切换继续冻结。

- **2026-12-26 · P1 · [建号与重置密码回执](docs/engineering/account-credentials-20261226.md)**　注册和建号核验单行写入，重置核对目标与版本，管理员显式选角，会话变化清除临时凭据。#87 关联，#350 现场交付与异常恢复待验。

- **2026-12-26 · P1 · [OSS 配置确认与数据表权限刷新](docs/engineering/oss-browse-review-20261226.md)**　本地修复配置版本不一致、弹窗会话竞争、重启误报和表级撤权后的数据残留。Windows 重启及跨终端权限验收待 #350。

- **2026-12-26 · P1 · [日志分区中断与进度核验](docs/engineering/ocr-import-migration-review-20261226.md#日志分区中断与进度核验)**　分区复制逐批检查中断，整月删除前再次检查。运维看板对缺少检查点的数据提示核对。#167 保全与 #350 现场验收待签核。

- **2026-12-26 · P1 · [OCR、患者导入、迁移与日志保全](docs/engineering/ocr-import-migration-review-20261226.md)**　本地修复分类漏写、患者导入少写、迁移恢复不完整和中断后继续清理，复核设置页与用户分页尺寸变化、影像解码等待。现场验收和人工决策见专题。

- **2026-12-26 · P1 · [1.2.14 累计审查](docs/engineering/release-review-1.2.14.md)**　整合十二次修复并准备发布，合并和发布结果以 GitHub 实际记录为准。医院启用另行验收。

- **2026-12-26 · P1 · [异步下载断流审计](docs/engineering/export-async-audit-20261226.md)**　导出流结束但无最终 MVC 分派时补充访问日志与医疗审计完成通知，逐类防止重复提交。真实 Tomcat 合成断流回归通过，代理和院内对账待 #350。

- **2026-12-26 · P1 · [工单回执与工作台迟到拒绝](docs/engineering/repair-session-boundary-20261226.md)**　按已锁定业务对象核对工单，拒绝提交人与历史同步偏移。隔离质量证据、主档、工单和完整性报告的迟到拒绝与跨会话响应。本地验证，医院验收归 #350。

- **2026-12-26 · P1 · [病案导出范围与续传恢复](docs/engineering/archive-export-recovery-20261226.md)**　整档允许重新核定页数，选页严格核对范围。访问模式切换后丢弃旧回执，续传恢复失败保留撤权提示。仅本地，现场待 #350。

- **2026-12-26 · P1 · [病案异步导出权限、撤权和取消](docs/engineering/archive-export-cross-review-20261226.md)**　统一服务层导出权限检查，核对取消是否落库，阻止异常任务回执触发下载，修复会话退出测试的路由隔离问题。

- **2026-12-26 · P1 · [OCR 批次取消、撤权与策略重试](docs/engineering/ocr-batch-cancellation-20261226.md)**　核对子任务取消落库，隔离翻页后迟到的拒绝响应，阻止跨验收策略复用请求号。

- **2026-12-26 · P1 · [档案袋撤权、导出与 OCR 写入复核](docs/engineering/archive-access-ocr-20261226.md)**　撤权后清除影像与导出状态，校验选页 PDF 规划，OCR 写入事务内复核授权和取消回执。

- **2026-12-26 · P1 · [五轮累计审查及档案查询复核](docs/engineering/cumulative-identity-review-20261226.md)**　统一档案袋与患者精确查询校验，处理切换住院后迟到的权限拒绝，补充真实跨会话联调。保留 v1.2.13，仅本地审查。

- **2026-12-26 · P1 · [#342 OCR 写入恢复与 #350 验收复核](docs/engineering/ocr-write-recovery-20261226.md)**　校验归档、任务结算与自动归类回执，阻止异常回退翻页。OCR 试点、#381 终端范围与 #555 项目许可待决定。

- **2026-12-25 · P1 · [#167 日志清理与复制检查点](docs/engineering/access-log-checkpoints-20261225.md)**　首批删除前复核策略，校验跨批复制进度，统一影像审计请求号查询。保全与索引预算待签核。

- **2026-12-25 · P1 · [#166 工单事件链与回执复核](docs/engineering/repair-history-integrity-20261225.md)**　核对历史审批、事件顺序、责任人和重开导出，保留旧单安全取消。独立请求号、原因码和留存期限待签核。

- **2026-12-25 · P1 · [#715 精确查询与旧链接恢复](docs/engineering/identity-lookup-recovery-20261225.md)**　拒绝混号响应，阻断旧地址残留时的提交，清理页面历史缓存中的查询状态。院内调用方清点和退役签核待完成。

- **2026-12-25 · P1 · [#142 病案候选与详情恢复](docs/engineering/archive-identity-recovery-20261225.md)**　补齐低号空上架号候选，隔离未核实信息，修复改号后的详情重试。生产切换仍受现场核对与签核阻断。

- **2026-12-25 · P1 · [1.2.13 累计复核](docs/engineering/release-review-1.2.13.md)**　核对病案身份、工单、日志与恢复，补齐分区详情识别和影像审计拒绝清理。发布状态以 GitHub Release 和候选制品校验为准。

- **2026-12-25 · P1 · [#342 OCR 恢复和 #350 验收复核](docs/engineering/ocr-terminal-review-20261225.md)**　防止取消提前结束和批次误报成功，校验预览范围与核验历史游标。#381 未知版本提示现场核验，#555 待权利人决定。

- **2026-12-25 · P1 · [#167 日志分区与工单证据](docs/engineering/access-log-preservation-20261225.md)**　保留过期日志中的结构化工单引用，核对复制回执，区分留存未知与关闭，支持请求号精确检索。生产保全、容量与索引决策待签核。

- **2026-12-25 · P1 · [#166 工单事务证据复核](docs/engineering/repair-evidence-20261225.md)**　写入后核对事件与状态，区分写入请求号和历史事件，校验跨工单证据。独立留存、原因码及保全期限待签核。

- **2026-12-25 · P1 · [#715 身份证查询兼容入口](docs/engineering/identity-migration-20261225.md)**　统一旧入口格式校验，清理旧深链与被拒查询，补充调用方登记表。退役顺序和院内兼容验收待确认。

- **2026-12-25 · P1 · [#142 病案三表只读核对](docs/engineering/archive-consistency-20261225.md)**　逐行提示历史样本冲突，隔离未确认患者信息，收紧影像跳转和撤权清理。生产启用与回填仍冻结。

- **2026-12-25 · P1 · [1.2.12 累计审查](release-notes/1.2.12.md)**　整合 #137、#167、#342、#350，补验 OCR 批次取消与子任务事务、派发计划对账、审核入口权限。院内验收及启用决策仍单独跟踪。

- **2026-12-25 · P1 · [#350 院内验收本地复核](docs/engineering/hospital-acceptance-20261225.md)**　修复影像核验登记、游标与恢复审计少写，收紧撤权清理和同版报告导出，纠正空样本覆盖率。现场九项与人工决策分别登记，尚未签核。

- **2026-12-25 · P1 · [#342 OCR 中断恢复与批次一致性](docs/engineering/ocr-recovery-20261225.md)**　修复登记少写、游标回滚、租约与重试、取消竞争及拒绝访问后全文残留。院内试点、独立质量复核与逐类授权待确认，自动归类继续冻结。

- **2026-12-24 · P1 · [#167 访问日志分区、容量与审计查询](docs/engineering/access-log-capacity-20261224.md)**　限定清理批次，修复导出漏行，展示双份占用并合并五类动作统计。候选索引仅做隔离实验。现场容量与回退验收归 #350 第 6 项，留存和索引决策待签核。

- **2026-12-24 · P1 · [#137 医疗影像访问隐私与审计](docs/engineering/image-privacy-20261224.md)**　补齐缩略图逐请求检查、类型审计零行回滚、撤权及受限终端清理。仅本地验证，院内对账归 #350 第 4 项。

- **2026-12-24 · P1 · [1.2.11 集成候选](release-notes/1.2.11.md)**　以 1.2.10 为基线复查下列五轮变更。补验账号切换时三个编号的清除、内部链接异常响应的拒绝及旧会话结果隔离。部署前核对新旧链接兼容、时钟同步及备份恢复。正式验证以对应提交的 GitHub Actions 和制品身份为准，保留 #350 现场验收。

- **2026-12-24 · P1 · [日志留存、OCR 恢复与运维隐私](docs/engineering/retention-ocr-recovery-20261224.md)**　#167 后续批次复核留存策略，#342 隔离子任务登记异常，#350 修复日志与运行错误详情拒绝后的旧数据残留。容量预算、OCR 独立评审与院内验收仍待签核。

- **2026-12-24 · P1 · [档案袋链接与身份查询](docs/engineering/archive-link-session-20261224.md)**　#101 本地增加 10 分钟时效和登录会话绑定，修复撤权与登录跳转残留。V1 链接须重新查询。#715 调用方、#137 分入口审计与 #350 现场验收仍待核实。

- **2026-12-24 · P1 · [修复工单撤权、流转与请求关联](docs/engineering/repair-orders-20261224.md)**　#166 本地修复。复核同一工单的 12 次请求，修复跨页操作丢失审计、旧确认提交和失效审批提示问题。补查异常预览、人工决策和普查来源，隔离旧批次和会话的响应。留存与原因记录待审计负责人确认，现场演练归 #350。
- **2026-12-24 · P1 · [下载传输与中断对账](docs/engineering/export-transfer-20261224.md)**　#171 本地修复。11 个合成请求核对 9 次下载尝试，断流按异常记录，分段中断后停止自动重发整包。院内验收归 #350。
- **2026-12-24 · P1 · [运维中心撤权与请求竞争](docs/engineering/operations-access-20261224.md)**　#137 运维子项本地修复。撤权清理敏感内容，隔离跨页签请求，修正只读刷新及审计失败提示。院内代理与终端验收保留 #350。
- **2026-12-24 · P1 · [1.2.10 发布候选](release-notes/1.2.10.md)**　基于 e2c8f3a9 复核以下五轮累计变更。复现并修复装箱页面与数据交换中文标签不一致，补齐旧名称兼容。授权、撤权和请求失效测试使用隔离数据。无新增数据库迁移，索引脚本不自动执行。候选验证与制品身份以 GitHub Release 工作流为准，现场验收保留 #350。

- **2026-12-24 · P1 · [角色编辑与权限变更审计](docs/engineering/role-edit-review-20261224.md)**　保留仅改描述时的显式授权，拒绝管理员角色修改与空白名称。冲突、回执异常或刷新失败后要求重新读取，防止旧权限继续参与编辑。

- **2026-12-24 · P1 · [迁移等待告警与任务状态恢复](docs/engineering/migration-stop-recovery-20261224.md)**　上传持续等待时保留执行租约并记录告警，轮询中断后回查原任务，已确认终态不再被迟到的停止回执覆盖。真实网络与告警平台待 #350 验收。

- **2026-12-23 · P1 · [图片访问审计与排行导出](docs/engineering/image-audit-export-20261223.md)**　精确限制用户和目标导出范围，避免旧下载和请求载荷重建标识，游标读取保持单次导出一致。仅本地回归，慢下载和连接占用待现场核对 #350。

- **2026-12-23 · P1 · [服务状态、可用率与历史事件](docs/engineering/status-availability-20261223.md)**　按监控时区统一自然日窗口，心跳超时停止累计，修复历史事件刷新及过期记录误报。仅本地合成回归，重启补录和真实探测配置待现场核对 #350。

- **2026-12-23 · P1 · [患者、统计与装箱查询导出一致性](docs/engineering/query-export-20261223.md)**　统一字面搜索、编号、日期及装箱反查，防止统计导出使用未查询条件。仅本地合成验证，等量性能及真实终端验收继续跟踪 #350、#171。

- **2026-12-22 · P1 · [1.2.9 发布候选](release-notes/1.2.9.md)**　主线基线 d8c39b9a，累计变更至 5c7ea84c。AI 自审核对患者分组、装箱关联、统计查询与导出、审计筛选、会话与状态页。无新增迁移，不自动执行索引脚本。版本基线及工程文档校验通过。PR #947 隔离 PG16 全量 1776 单测、541 集成测试通过。首轮 CI 发现 Pages 事件弹窗路径、滚动条占位、OCR 字段宽度及运维排查入口边框回归，已修复；开发镜像下载 Maven 失败随新提交重验。12 月 23 日同步 #948 的文档锁文件，定向修复前端构建依赖告警；本地两套依赖审计无已知漏洞，文档 20 项测试与双站构建通过。合并、主线门禁、预演和制品以 GitHub 为准，现场验收继续跟踪 #350、#142、#137、#171。

- **2026-12-22 · P2 · [服务状态页重新设计](docs/engineering/public-status-redesign-20261222.md)**　首屏展示当前状态与检查时间。90 天色条支持键盘选日，历史事件按日期分组，当天事件保留秒级时间，采样区间和实际中断时长分开显示。仅本地验证，未发布。

- **2026-12-22 · P1 · [认证测试、接口响应分析与服务状态](docs/engineering/auth-response-status-ui-20261222.md)**　窄屏认证页签和操作分组、切换测试会话前核验身份、分析排行定位、热力图最近日期及分时导航。支持状态分区失败后恢复。仅在本地验证，未发布。

- **2026-12-22 · P1 · [运维诊断、运行错误和系统监控](docs/engineering/operations-monitor-ui-20261222.md)**　统一状态与筛选展示，区分缺测、运行中和实际零值。异常样本按检查批次读取，手动检查入口与服务端管理权限对齐。仅在本地验证，未发布。

- **2026-12-22 · P1 · [病案图片访问审计与打印预览](docs/engineering/audit-print-ui-20261222.md)**　修正脱敏目标误拆和筛选导出范围，统一日志与审计布局。打印弹窗增加原页核对和撤销移除，保留阅览器与档案袋主布局。已在本地合成库验证，未发布。

- **2026-12-22 · P2 · [数据表、历史识别与存储管理页面统一](docs/engineering/data-storage-ui-20261222.md)**　授权表目录支持翻页和返回定位，识别范围可校验，文件浏览区分空目录与不可用状态，迁移复查失败后停用启动操作。仅在本地验证，未发布。

- **2026-12-22 · P2 · [病案工作台与关系总览样式统一](docs/engineering/archive-workbench-style-20261222.md)**　合并检索与候选面板，统一覆盖率卡片和工单间距。已在本地关联大库核对多次住院切换，未发布。

- **2026-12-22 · P1 · [24 万条合成病案压测与回归](docs/engineering/linked-load-20261222.md)**　优化患者分组、装箱检索和统计深分页，完成三表逐页核对、全部合成影像与分卷导出验证。大库索引仅在副本验证，未发布。

- **2026-12-22 · P1 · [本地关联样本业务回归](docs/engineering/linked-local-20261222.md)**　修复网关本地目录误降级、旧页入院时间缺失和统计关键词漏查编号。已在隔离副本验证调阅、换箱还原和 CSV，未发布。

- **2026-12-22 · P1 · [五轮统一候选 1.2.8](release-notes/1.2.8.md)**　基于 852cf36b，以下五轮记录的发布状态以 GitHub Release 为准。#99、#350 的本地全量验证补齐同名异实例检查（6d09ce58），保留 CI 容器路径。隔离 PG16 与 Java 21 完整 verify 通过 1775 单测和 538 集成测试，前端 1749 单测、生产构建及样式检查通过。合入前核对 CI，合入后按主线 SHA 预演和发布，现场与人工决策继续保留。

- **2026-12-22 · P0–P3 · [归属 #142、OCR #342、现场 #350、终端 #381 与许可 #555](docs/engineering/identity-ocr-terminal-20261222.md)**　修复非空率误判、异常验收报告、失效预览与旧版 Edge 识别。现场和人工决策分列，身份切换与自动归类继续冻结，未发布。

- **2026-12-22 · P1/P2 · [扫描查询 #99、日志分区 #167 与开发依赖 #389](docs/engineering/scan-log-dependencies-20261222.md)**　游标与留存保护、二次切换回退、依赖补丁已本地验证，四组审计为零。等量副本与保全授权待 #350，尚未发布。

- **2026-12-22 · P1 · [导出 #171、运维 #92 与运行参数 #120](docs/engineering/export-operations-settings-20261222.md)**　修复取消后下载、维护状态与备份误判，限制生产管理端点和通用设置键，核对事务写入和回读。发布前检查管理配置与院内脚本，现场验收归 #350。尚未发布。

- **2026-12-22 · P1 · [工单 #166、完整性 #144 和迁移 #230](docs/engineering/repair-manifest-migration-20261222.md)**　修复工单写入未确认、快照错配、迁移缓存和停止状态问题。隔离回归通过，待核对请求审计关联和 #350 现场证据。尚未发布。

- **2026-12-22 · P1 · [身份证查询、医疗日志与会话隔离](docs/engineering/privacy-session-20261222.md)**　保护拒绝响应、清理日志中的请求原文、修复跨标签退出和历史读取。尚未发布。

- **2026-12-21 · P1 · [装箱、扫描及患者导入 #90](docs/engineering/import-review-90-20261221.md)**　修复跨字段误判、装箱重复主档和损坏文件读取问题。隔离回归通过，待合入。Windows 路径与旧脚本停用由 #350 跟踪。

- **2026-12-21 · P2 · [第五轮前后端审查与回归](docs/engineering/fifth-round-review-20261221.md)**　合并连续翻页设置请求，修复统计导入误去重、质检连接异常、阅片批次和设置页布局循环。合成压力测试仍见堆增长，保留深分页与现场兼容验证。

- **2026-12-21 · P2 · [第四轮前后端审查与回归](docs/engineering/fourth-round-review-20261221.md)**　本地完成统计导出限量预检、NAS 排队回收、影像就绪隔离和后台暂停、监控布局与旧浏览器定位修复。后端 92 项、Vitest 1,708 项、Chromium 专项 129 项含预热通过。100 轮跳页后堆增长待核查，索引仅做隔离实验。

- **2026-12-21 · P2 · [第三轮前后端审查与回归](docs/engineering/third-round-review-20261221.md)**　已本地完成统计尾页计数优化、影像资源回收、连续阅读拆分、诊断任务恢复、混色兼容与演示配置修复。后端 81 项、Vitest 1,706 项、Chromium 144 项含预热通过。候选索引仅在隔离实例验证，现场压测与 Chrome 86 实机验证待做。

- **2026-12-21 · P2 · [第二轮前后端审查与回归](docs/engineering/archive-performance-review-20261221.md)**　已本地完成病案号可选分页、内部影像请求取消、迁移状态投影和缓存刷新、选页存储拆分与预览布局修复。后端 168 项、Vitest 603 项、Chromium 77 项含预热通过。调用方迁移与现场吞吐仍待核实。

- **2026-12-21 · P2 · [统计查询与页面请求审查](docs/engineering/statistics-review-20261221.md)**　本地修复同日拆分、首页类型计数和过期请求，合并总量查询。后端 39 项、前端 424 项、Chromium 5 项业务回归及预热通过。未推送，现场性能待验证。

- **2026-12-18 · P1/P2 · 合入与维护**　[统一集成 #932](https://github.com/weepwood/MRR/pull/932) 已 squash 合入 `main`（`d0037de6`），包含嵌入前端静态资源处理器位置修复、前端工作台优化、后端安全修复与测试完善；随后完成后续维护：缺失静态资源返回 404 且不记错误告警、稳定检索栏拖拽用例、`css-what` 覆盖到 8.1.0 与 `jsdom` 升级到 31.2.0、关闭过期 PR #712/#722/#866 及已完成提案 #933。本地验证：后端 1716 项、前端 1690 项、Chrome 86 校验与 live E2E 通过。未发布。全量浏览器测试保持 2 worker：试跑 4 worker 时高负载引发 7 项时序失败且未缩短总耗时，已回退。

- **2026-12-14 · P1 · 本地修复**　[架构、复用与交互审查](docs/engineering/architecture-reuse-review-20261214.md) 已修复 PDF 反向依赖、列表加载期间重复翻页、监控零值误显示及品牌默认值重复。已修复三处 ResizeObserver 循环，完成导入回执与影像路径映射去重，隔离专项验证通过。未发布。

- **2026-12-14 · P3 · 本地整理**　[文档与技能索引](docs/README.md)、Agent 入口、版本记录及工程检查。任务基线 `c1ef0a18`，保留[原任务池](docs/engineering/roadmap-history-20261214.md)。AI 自审完成。5 个技能格式、20 项文档测试及双站构建通过，仓库治理测试 333 项通过、8 项因环境跳过。许可入口仍待 [#555](https://github.com/weepwood/MRR/issues/555) 核对。独立于已发布版本，可撤销本次文档与检查提交。
- **2026-12-14 · 已发布**　[统一集成 #931](https://github.com/weepwood/MRR/pull/931) 已合入 `main`，标签 [v1.2.4](https://github.com/weepwood/MRR/releases/tag/v1.2.4) 对应 `6df30005`。[主线检查](https://github.com/weepwood/MRR/actions/runs/49137695564)及[发布和 Windows 恢复](https://github.com/weepwood/MRR/actions/runs/49138954904)通过。医院生产启用另行验收。
