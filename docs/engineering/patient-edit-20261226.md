# 患者登记编辑与入院时间一致性

2026-12-26，P1。Codex 在统一分支 `integration/local-development` 从 `d4360314` 接续。关联 [#87](https://github.com/weepwood/MRR/issues/87)、[#142 病案归属](https://github.com/weepwood/MRR/issues/142) 与 [#350 现场验收](https://github.com/weepwood/MRR/issues/350)。本轮为本地 AI 自审，无独立审批或发布。

## 复现与修复

1. 患者列表到编辑弹窗的旧链路没有版本前置条件。隔离数据库改变科室后旧服务仍接受过期请求。SearchMapper 在分页、按 ID 锁定和保存回读时按登记字段、ID 和 PostgreSQL xmin 生成 editVersion。PatientEditDialog 以打开时的列表副本提交 expectedVersion，PatientService 在原行锁内比较，差异返回 409。冲突后保留草稿，重新查询并核对后再保存。旧客户端省略版本时仍沿用原逻辑。
2. 手工编辑曾将非闰年 2 月 29 日、4 月 31 日、24:00 送入写入路径。提取 PatientAdmissionTime，导入和手工编辑共用严格解析，继续支持现有分隔符和分钟精度。实际测试有效闰日。不批量改历史值，不强制入院日期与入院时间同日。
3. 写入条数异常、回读为空或错位时退出事务。前端核对回执目标后才提示成功、通知列表与关闭。日期控件清空产生 null 时允许提交空值。旧实现 6 项服务测试、1 项 PostgreSQL 测试和 2 项前端测试失败，修复后补充用真实列表版本验证冲突和恢复。

## 跨模块边界

- 沿用 PatientEditController 读写权限、服务层当前写权限、已关联患者禁止普通编辑、重复记录检查及上架号省略与明确清空的区别。版本只用于识别数据变化，不能替代授权。未改正式关联、历史迁移、数据库结构、审计或部署。
- 患者列表和保存结果增加版本字段。列表与导出复用 PATIENT_FILTER，导出保留原查询列，避免为最多十万条导出记录计算版本。旧身份证查询等未读取版本的接口省略该字段。测试继续验证响应不包含内部 archiveId。
- 审查覆盖控制器协议、MyBatis 查询、事务、导入错误收集和表单失效清理。真实联调使用独立合成数据，按先后顺序模拟在途变更，未模拟两个数据库事务同时等待锁。

## 本地验证

- `pnpm lint`、`pnpm exec vitest run --maxWorkers=3`、`pnpm build` 和 `pnpm test:compat:chrome86` 通过。前端 2027 项单测，患者编辑专项 12 项，兼容检查 11 项。保留 7 处生产 CSS 选择器提示。
- 分离列表与导出查询后重跑 `python3 scripts/local_backend_verify.py --scope all`，Java 21 单测 1857 项、隔离 PostgreSQL 16 集成 611 项通过，无跳过。验证导出无编辑版本、有效闰日、过期版本拒绝和刷新后保存。使用最终 JAR 执行 `python3 -m scripts.run_live_e2e`，5 项通过，包含患者导入后由另一请求修改科室，页面提交返回 409 且保留草稿，重新查询后保存并复查。
- `MRR_E2E_PORT=19932 pnpm exec playwright test --workers=4 --reporter=list` 全部 1046 项通过，14.2 分钟。无超时或 ResizeObserver 循环，日志中仍有一条 Vite Unknown Error [object Event] 提示。
- 工程文档、架构边界、测试清单、v1.2.14 发布基线通过。scripts/tests 共 371 项，363 通过，8 项依赖 Windows 或 PowerShell 的检查跳过。未执行正式发布候选。

## 现场验收

- 在获批演练环境验证两终端编辑同一患者、在途撤权、超时后重查、审计与已关联患者拒写。核对大列表翻页和 Excel 导出耗时。
- 在 Windows、Nginx 和 Chrome 86 上检查日期选择、清空、历史日期格式及失败提示。只读统计异常历史值，处理规则未签核前不回填。

## 人工决策与回滚

接口负责人清点旧客户端，决定何时强制提交版本。病案室确认历史无效入院时间的复核流程，#142 归属签核独立保留。

暂停多端同时编辑后，在统一分支执行 `git revert <本轮提交>` 并同步重建前后端。无需数据库回退，代码回退不会恢复已保存的登记内容。
