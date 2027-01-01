# MRR 功能与工程审查 · 2026-12-14

下文先记录原始问题，修复及剩余风险见文末。原审查基线为 integration/local-development 的 9ab119ee。按《软件设计与工程术语库》第 24 节抽查数据交换、导出恢复、迁移、阅片和打印。AI 自审，仅提交审查记录，未修改业务行为。以下优先级按影响排序。

## P1 · 导出回执有两种不一致仍能续卷

[文件校验](../../frontend-fantastic-admin/src/views/data-exchange/scan-volume.ts)第 22–60 行 → [下载与回执](../../frontend-fantastic-admin/src/views/data-exchange/index.vue)第 205–225 行 → 用户点击下一卷。[服务端分页](../../backend-repo/src/main/java/com/weepwood/imgapi/service/DataExchangeExportService.java)第 310–340 行按 id 升序取前十万条，以末行 id 续查。

复用 scan-volume.test.ts 的 header、row 和 meta，各自单独执行以下合成输入。两例都返回 count 为 100000 的有效回执。

| 输入 | 实测 | 影响与验收标准 |
|---|---|---|
| 正确表头、99999 条合法记录、末条仅含两个字段和换行，next 为 307901 | 返回 next 307901 | 仅统计引号外换行会漏检缺列。应在分块读取中校验每条字段数，保留带逗号、双引号、跨块换行的合法值。 |
| 起点 20，十万条格式正确的记录，next 为 21 | 返回 next 21 | 唯一整数主键在 (20, 21] 最多一条。异常回执可能导致重复导出。续卷应校验主键跨度至少等于条数，允许跳号，64 位 ID 保持精确。 |

两例应在下载前报错并保留上次可重试游标。跨度只是必要条件，不能据此推算下一卷起点。首卷无显式起点时应先确认主键下界。未发现正常服务端实际产生上述异常响应，也未观察到生产数据丢失。

## P2 · 打印显示空闲时再次确认被丢弃

[打印控制器](../../frontend-fantastic-admin/src/views/statistics/archive/composables/useArchivePrint.ts)第 58、78–85、115–125 行与[工作台](../../frontend-fantastic-admin/src/views/statistics/archive/components/print/PrintStudio.vue)第 379–381 行使用不同的忙碌条件。

在 archive-print-readiness.test.ts 的 printer([true]) 中让原生打印返回且不触发 afterprint。第一次返回后 printing 已为 false，立即再次确认仍只有一次原生调用，无提示。模拟时间推进 2001 毫秒再试，调用次数变为两次。建议让界面和执行入口共享同一忙碌状态，清理后一起解锁。回归需覆盖立即回调、缺失回调、异常、关闭和离页。此项为模拟时序复现，未验证医院打印驱动。

## P3 · Mock 启动改写已跟踪的类型声明

[Vite 插件](../../frontend-fantastic-admin/vite/plugins.ts)第 46–48 行固定写入 src/types/env.d.ts。干净工作树启动下述 Playwright 套件后该文件增加 4 行、删除 33 行，包含 VITE_BUILD_SOURCEMAP 等声明的移除。已按生成文件哈希核对并还原。建议把各模式共享声明固定下来，临时生成物单独输出。验收时依次启动 Mock、执行类型检查并确认 git diff 为空。

## 迁移活性尚需故障验证

[迁移协调器](../../backend-repo/src/main/java/com/weepwood/imgapi/service/impl/MigrationBatchExecutor.java)第 457–465、485–495 行等待全部在途写入结束后才释放执行租约。单次等待一秒的循环没有总时限，Future.get 也没有时限。若底层调用持续不返回，停止操作可能长期等待。未证明发生死锁。应在隔离存储中模拟迟迟不返回的上传，观察停止反馈、告警和恢复，确认旧写入结束前没有第二个写者。不要靠提前释放租约解决。

## 验证范围

- 前端目录运行 pnpm exec vitest run --no-cache，覆盖 scan-volume、scan-continuation、archive-print-readiness、useArchiveExportJob、oss-migration/task-monitoring、print-document 六组，共 72 项。另有 3 项临时反例断言当前异常行为，已移出源码树。
- 在隔离端口运行 Playwright 的 design-vocabulary-workbench 和 archive-workbench-controls，Chromium Mock 通过 6 个功能用例及 1 个预热。覆盖亮暗主题窄屏摘要、影像定位与焦点保持、只读入口、Escape 返回、检索栏键盘调整和审计慢请求独立重试。未逐组件测量圆角、内间距和图标比例。
- 仓库根目录运行 python3 -B scripts/local_backend_verify.py --scope export-ownership，Java 21、隔离 PostgreSQL 16 通过 49 个单测及 66 个集成用例，覆盖临时文件、任务归属、失败与恢复。
- 同一脚本运行 `--scope scan-csv`，17 个单测及 46 个集成用例通过，覆盖数据交换及访问策略。
- 未连接医院系统，未验真实 HIS、NAS、OSS、Windows、Chrome 86 或全量压力场景。此记录不改变现场门禁。回滚只需撤销本次文档提交。

## 修复与复核 · 2026-12-14

开发分支 integration/local-development，起点 1947cf21，业务变更截至 2d6f06eb。AI 自审。导出关联 [#87 数据交换与校验](https://github.com/weepwood/MRR/issues/87)。未改服务端、授权、存储、数据库和部署。

| 提交 | 变更及边界 |
|---|---|
| b4689a43 | 逐条校验 CSV 列数，保留跨块转义引号和带换行字段。显式起点用 BigInt 精确校验最小跨度，允许主键跳号。首卷无下界时不推测起点。失败不下载、不推进，旧版无元数据仍禁止续卷。不能证明每个字段内容正确。 |
| 4915e521 | 打印忙碌状态持续到 afterprint、取消、异常或两秒兜底清理。仅当前窗口可释放锁，防止过期回调干扰新打印。 |
| da2c56f4 | 共享声明固定在 src/types/env.d.ts，模式声明输出到被忽略的 node_modules/.mrr-env.d.ts。后续新增环境变量须维护共享声明。 |
| 2d6f06eb | 迁移进入 cancelling 后禁用重复停止，确认返回时再次核验。显示在途等待和运维提示，轮询确认终态后才允许开始新任务。 |

### 实测与回退

- 修改前 Vitest 新增 4 个用例失败，Playwright 模拟停止中时按钮仍可点击。修复后在前端目录运行 `pnpm exec vitest run --no-cache src/views/data-exchange/ src/views/oss-migration/ src/views/statistics/archive/composables/__tests__/ src/views/statistics/archive/utils/__tests__/`，35 文件 385 项通过。加强零起点及超过安全整数的临界断言后重跑分卷与续卷 21 项通过。
- Playwright Chromium Mock 端口 61480 运行 archive-print-studio、archive-workbench-controls、design-vocabulary-workbench、oss-automatic-migration、radius-geometry、scan-volume、workbench-ui-layout，41 个用例和 1 次预热全部通过。复核打印预览截图，覆盖窄屏侧栏、设置焦点、空选页、失败重试、亮暗主题指标卡圆角及图标尺寸。未逐页覆盖所有控件。
- 端口 61481 独立重启 Mock 并重跑 scan-volume 后，`git diff --exit-code HEAD -- src/types/env.d.ts` 无差异。变更文件 ESLint、`pnpm lint:tsc` 及 `git diff --check` 通过。
- Java 21 临时实验向 drainImages 传入未完成的 Future，中断协调线程后观察到再次等待，未取消写入。模拟完成后两秒内返回并保留中断标记。仅核实协调器行为，未模拟真实 OSS/NAS 故障。仍需隔离存储验证长时间无响应时的告警、确认与恢复。未验现场打印驱动、Chrome 86 或全量发布门禁。
- 如需回退，在开发分支以 git revert 撤销对应提交并重跑相关测试。整体撤销按表格逆序执行，恢复旧行为会重新暴露原问题。无数据回滚步骤。
