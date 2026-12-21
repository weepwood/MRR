# MRR 第二轮前后端审查与回归

2026-12-21，P2。本地分支 `integration/local-development`，起点 `994f6c2c`。本轮为 AI 自审，覆盖病案号统计、内部影像查询、迁移状态读取、档案选页和工具栏布局。未连接医院数据、修改数据库结构或改变权限与审计策略。

## 1. 病案号汇总分页

原接口会忽略分页条件。在三组病案号的合成样本中，请求第 2 页且页长为 2，实际返回三组。现有前端只发现 API 封装和测试，无法据此排除其他客户端，保留无参数全量行为。

- `GET /api/v1/statistics/bah-summary?page=2&size=100` 仍返回列表。参数须成对传入，页码从 1 开始，每页 1 至 1000 组。残缺、空串、越界、偏移溢出会被拒绝。前端可调用 `getBAHStatistics({ page: 2, size: 100 }, signal)`。
- 复用现有病案号归一化与排序，先分组再分页。MockMvc 和 PostgreSQL 验证补零合并、尾页、空页、参数错误与旧协议。
- 20,001 条合成记录对应 20,000 个分组。PostgreSQL 16 的 `EXPLAIN ANALYZE` 验证第 20 页在 Limit 节点输出 1,000 行，与完整结果末尾 1,000 组逐项相同。
- 收益是限制分页调用的结果传输和 Java 对象数量。分组仍可能遍历全表，深页仍有偏移成本。并发数据变化时跨页查询不共享快照。后续先核实院内调用方和数据分布，再评估是否能收紧全量接口。

## 2. 内部影像查询

从影像列表到患者读取共用一次查询的取消信号。重新检索、条件失效及作用域销毁时中止旧请求，身份证检索与令牌恢复也接入取消。保留原有版本校验，防止忽略信号的迟到响应覆盖新结果。外部调阅、分类写入和下载流程保持原样。

Chromium 拦截旧住院记录的患者读取，再切换到新记录，验证旧请求出现 ERR_ABORTED 且页面只显示最新记录。Vitest 模拟不响应取消的底层请求，验证旧数据、错误和加载状态不能回写。浏览器中止不代表服务端 SQL 一定停止。

## 3. OSS 迁移

迁移执行器在逐批、逐本、逐图检查时只读取状态、取消标记和暂停标记，避免反复取回迁移计划与全量进度。保留逐项检查频率、执行租约、任务初始化及最终结果核对。

新增 PostgreSQL 测试在同一事务中直接通过 JDBC 改写暂停标记，复现 MyBatis 重复读取旧值。按现有迁移查询惯例关闭该语句的缓存复用并刷新会话缓存，确认 false → true → false 都可见。该测试验证缓存行为，未等同于现场多进程并发验收。

## 4. 档案工作台

- 从大页面拆出 `useArchiveSelectionStorage`。浏览器拒绝删除本地记录时仍执行刷新。若覆盖也被拒绝，当前页面停用选页记忆，仍可手动操作，但浏览器中原有数据可能保留。
- 切换档案时，等新档案的勾选恢复后再允许写入，避免旧选择的清空覆盖新档案。空选时不构建全部影像的键集合，1,000 项单测验证跳过逐个读取 ID。
- 档案页缩放到 760 像素时，原布局断言通过，但浏览器报 ResizeObserver 循环。逐项延迟观察回调定位到内联预览工具栏。已把尺寸更新合并到下一帧并在卸载时取消，跨宽度回归会监听真实窗口错误。

## 5. 验证范围

| 检查 | 结果 |
|---|---|
| Java 21、隔离 PostgreSQL 16，Maven clean verify | 102 项单测和 66 项集成测试通过，零跳过 |
| Vitest | 74 个文件、603 项通过，覆盖统计、首页、档案、迁移、API 与相关工具 |
| Chromium Mock | 77 项通过，含 76 项业务用例和 1 项预热，2 个 worker。另对 9 项档案回归重复执行两轮通过 |
| 生产构建 | Vite 构建通过，Chrome 86 静态校验及其 11 项测试通过 |
| 工程检查 | vue-tsc、变更文件 ESLint 与 Stylelint、测试清单和 git diff --check 通过 |

后端通过仓库的 `scripts.local_backend_verify` 临时选择范围。单测为 StatisticsControllerTest、StatisticsServiceImplTest、ControllerAccessPolicyTest、MigrationServiceImplTest、MigrationSummaryCacheTest、OssMigrationManagementControllerTest、MigrationSourceResolverTest、MigrationTempFilesTest 和 OssMigrationRoutePolicyTest。集成测试为 StatisticsDashboardPostgresqlIT、NumericCodeLookupPostgresqlIT、ScanMapperPostgresqlIT 和 OssMigrationManagementMapperPostgresqlIT。

Mock 启动时有 public-config.ts 加载警告。兼容检查仍提示部分依赖 CSS 及 color-mix 声明在旧浏览器上可能降级。未运行全量发布门禁、真实 Chrome 86、Windows、医院规模压测及真实 OSS/NAS 断连恢复演练。未据此推算现场耗时或吞吐增益。

## 6. 本地提交与回退


| 提交 | 内容 |
|---|---|
| `d012bc5a` | 迁移控制字段投影和缓存刷新 |
| `262c63e7` | 汇总分页及兼容性验证 |
| `e7b77981` | 内部影像和患者请求取消 |
| `4b22769e` | 拆分选页存储与刷新容错 |
| `c4ded7a7` | 工具栏按帧调整与布局回归 |

按需要在干净工作树上用 `git revert <提交>` 回退对应主题并复测。整轮回退按表格从下往上执行。若有调用方已使用分页，回退分页实现前先核实其行为，旧实现会忽略参数并返回全部分组。没有数据库迁移。以上仅为本地提交，未推送或发布。
