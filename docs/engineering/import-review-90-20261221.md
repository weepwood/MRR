# 装箱、扫描及患者导入复核 · 2026-12-21

[#90](https://github.com/weepwood/MRR/issues/90) · P1 · integration/local-development · 基线 542d3813 · 文件读取 6ea0033d · 导入服务 e642c4db。AI 自审，尚未合入主线。只用合成数据，未改表结构、接口、权限、审计或编号规则。

## 原因与验收

使用 MockMultipartFile 提交含真实控制字符的 CSV 字节，经 TabularImportFileReader、Spring 服务和隔离 PostgreSQL 16。下表 d 表示 U+0001，测试中使用 Java 八进制转义。旧实现以同一字符拼接字段，无法区分字段内部字符和边界。

| 场景 | 旧实现复现 | 当前断言 |
|---|---|---|
| 同一病案的实际箱号和预期箱号分别为 (AdB,C) 和 (A,BdC) | 预检误通过 | 第 4 行报冲突，重复数为零，其他有效行和主档均不落库 |
| 两行分别按病案号和上架号匹配同一主档 | 预检和正式导入均放行 | 暂存表解析后检查非空 archive_id，第 2、4 行均报错，不写入中间的有效行 |
| 扫描目录与文件名分别为 (AdB,C.jpg) 和 (A,BdC.jpg) | 路径键和整行指纹同时相同，三行判重两次 | 分别保存两个路径，真正重复一行。相同路径不同类型整批拒绝 |
| 患者科室和病区分别为 (AdB,C) 和 (A,BdC) | 三行判重两次 | 保存两条登记，第三行重复。九个规范化字段参与比较，源行号单独保存 |
| 无法按所选编码解码、CSV 或 Excel 含 NUL | 可能替换字符、丢失信息或延迟至写库时报错 | 在读取阶段拒绝，错误不附原文。无 BOM 编码自动识别仍可能存在歧义 |

预检和正式导入分别验证。装箱相同记录保留首个源行号。重导已有装箱记录按更新计数，扫描和患者重导不新增。旧上架号搭配不同病案号、65 字符箱号、无法解析主档均拒绝。通过隔离约束强制后续插入失败，核对前一条更新和新主档同步回滚。文件内装箱和扫描冲突不再回显编号或路径。保留原始身份声明校验和事务内写入授权检查。

## 手册对照

用 PostgreSQL 16 的 psql 对基线装箱脚本依次验证初次、重复、旧行冲突、同文件重复上架号、超长和混合失败。重复执行保持一行，但同一上架号换病案号和箱号后，旧脚本成功覆盖两者。其余三种异常均失败并保留原记录。

[新版装箱手册](../../vitepress-doc/internal/data-import/mr-archive-box-record.md)改走应用预检和确认。录入两行合成 CSV，临时检查返回总数 2、超长 1，错序表头被拒绝，前后正式表行数一致。患者与扫描历史迁移脚本仅供隔离评审，本轮未执行大批量迁移。

## 回归范围

- Java 21 和 PostgreSQL 16，使用 scripts/local_backend_verify.py 临时指定 Maven 选集，未改变默认门禁。84 项单测和 84 项集成测试全部通过，无跳过。
- 单测覆盖 TabularImportFileReaderTest、DataExchangeSpreadsheetSafetyTest、DataExchangeDateValidationTest、ControllerAccessPolicyTest、PatientControllerTest、ArchiveImportFileConflictTest、PatientImportServiceTest、ScanDataExchangeServiceTest、StatisticsDataExchangeServiceTest、ArchiveImportClaimCheckTest、ArchiveIdentityCacheInvalidationTest。
- 集成测试覆盖 MedicalRecordImportBoundaryPostgresqlIT、CoreDataExchangePostgresqlIT、MedicalImportAuthorizationPostgresqlIT、ArchiveGovernancePostgresqlIT、DataExchangeValidationPostgresqlIT、ScanImportCacheInvalidationPostgresqlIT。
- Vitest 数据交换、患者导入对话框、装箱页面与模拟数据 6 个文件 52 项通过。Chromium import-ownership.spec.ts 1 项通过，验证患者确认单次提交，使用模拟回执，未做三条链路的浏览器直连数据库验收。
- 内部文档 4 项测试与构建通过。脚本回归 369 项中 8 项跳过，其他通过。测试清单和 v1.2.6 基线校验通过。

## 后续与回退

合入前核对实际合并树与 CI，附证据后再处理 #90。由 [#350](https://github.com/weepwood/MRR/issues/350) 跟踪 Windows 路径、既有文件编码、现场等量数据和已分发脚本停用。若历史批次疑似误合并，暂停受影响入口，保全文件、批次和审计记录，在授权副本上核实归属。禁止自动反写历史数据。

代码回退可在隔离分支逆序撤销上述提交并重新验证。回退会重新暴露旧行为，须保持入口停用，不能恢复旧手册直接写入流程。已部署环境按发布基线前向修复。
