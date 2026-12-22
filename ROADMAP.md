# MRR 唯一活跃任务池

维护当前任务、阻塞和下一步。长篇实施记录放在专题文档，由[交接索引](docs/engineering/ai-handoff.md)导航。旧任务归档不代表通过验收或关闭 Issue。

## 待处理与验收边界

| 风险 | 工作项 | 下一步与停止条件 |
|---|---|---|
| P0 | [精确患者与影像访问](docs/backend/archive-route05-decision-brief-20261211.md) | 隔离验证已有记录。实际 HIS 票据、在途撤权和现场身份规则仍须核验，不能据此扩大访问范围。 |
| P1 | [CI 提速与超时治理](docs/engineering/ci-tiered-verification.md) | #939–#941 已合入。Codex 在 MRR 的 `codex/playwright-runtime` 分支验证浏览器回归提速、偶发失败与完整性。 |
| P1 | [病案身份治理 A/B/C](docs/backend/archive-governance-abc.md) | 本地实现与合成回归完成。现场核实异号、旧文件及客户端兼容性，正式身份切换冻结。 |
| P1 | [病案归属与数据生命周期](docs/backend/relation-lifecycle-20261212.md) | 先确认权威来源、恢复、保留及维护窗口。正式关联写入、读取切换和历史批量修复保持冻结。各专项见[原 R1–R6 台账](docs/engineering/roadmap-history-20261214.md)。 |
| P1 | [医院环境验收 #350](https://github.com/weepwood/MRR/issues/350) | 现场核对 Windows 安装与恢复、等量数据性能、医疗审计容量、真实存储、外部访问及 Chrome 86。CI 演练不能代替现场验收。 |
| P1 | [身份证协议 #715](https://github.com/weepwood/MRR/issues/715) | #902 已关闭未合入。仓库前端已移除未使用的加密 GET 包装。院内调用方须逐入口确认，保留现有兼容开关和权限。 |
| P1 | [隐私 #137 与会话 #101](docs/engineering/privacy-session-20261222.md) | 本地回归完成，待复核部署配置、院内共享出口与终端，现场证据归 #350。 |
| P1 | [角色编辑并发 #903](https://github.com/weepwood/MRR/issues/903) | #904 已实现并发前置条件，复核验收及现场状态，避免重复实现。 |
| P1 | [功能审查与复现记录](docs/engineering/functional-review-20261214.md) | 已在本地修复分卷校验、打印状态、Mock 类型改写和迁移重复停止。待隔离存储模拟上传长期无响应，核实现场告警、停止与恢复。 |
| P2 | [侧栏展开回归 #893](docs/engineering/sidebar-login-menu-893.md) | 保留隔离测试，核对原 CI 失败与旧浏览器表现。 |
| P2 | [打印工作台](docs/engineering/print-development-roadmap-20261129.md) | 关注有复现证据的交互缺陷，暂停新增图像算法和扫描缺陷研究。 |

## 冻结及非目标

[实验候选及发布阻塞](docs/backend/governance-stage-freeze-batch13.md) 是既有边界。自定义审计存储、双阶段分组、快照优化、条件OSS、外部严格候选保持默认关闭；不删除密文/账本/钥匙，不自动删除孤儿对象。无新生产证据不重复性能基准，不增加新框架、消息中间件或部署组件。

## 最近交付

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
