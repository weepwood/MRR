# 患者住院身份读取链路审查（2026-12-10）

基线 fe09db9c。正式关联 P1.4-B2-B 仍待实际 PostgreSQL 事务验收，本批为 P1.6 读取迁移的独立审查与统计展示修正，不切换授权或写入逻辑。

## 读取入口与风险

| 入口 | 当前事实 | 目标及验收 |
|---|---|---|
| SearchMapper.findPatientByBah / PatientController / SearchService.getPatientByBah | BAH 原值或 numeric_code_key 匹配，返回所有候选；未按 archive_id 查找 | 保留候选用途；不能据列表首行确认住院。正式读模型单独按已确认 archive_id 查询，不按 BAH、姓名或身份证补齐 |
| SearchServiceImpl.getArchiveCasesByID | 每条身份证匹配患者行查询同 BAH 全部扫描 SJH，再复制姓名、科室、日期、病区床位；同 BAH 不同住院可能形成交叉组合 | 拆分候选和已核实住院结果；高位 BAH 需可靠 SJH 及明确目标，冲突/缺失不提供精确住院属性 |
| ExternalArchiveAccessService.resolveCases | 身份证选择器复用上述结果，将 BAH/SJH 加入票据授权范围；显式 BAH/SJH 选择器已有不同校验 | **优先安全门禁**：不得把候选扩展为授权；独立的可信住院范围解析器，真实角色与撤权/票据回放测试，明确旧票据兼容和失效策略。不得把人工录入 SJH 或单一编号候选直接视为授权。当前只发现静态风险，未核实生产利用情况，未修改或宣称修复授权 |
| scan-img/selectRecord / statistics/archive / home | 旧身份证和病案号调用方、影像选择及恢复路由需逐一验证；前端判断不是后端授权 | 高位 BAH 不能自动选择其他住院，缺失或冲突需要核对；所有路由最终重新检查权限 |
| DataRelationRepository.relatedPatients | 已完成只读同BAH样本标识，非精确关联 | 精确关系独立查询；保留明确标识的有限候选样本 |
| PatientAnalyticsService | count(distinct btrim(bah))；按日期/科室和同证件号/姓名分组；同高位 BAH 多次住院会合并，前导零不同的同一编号可能分开 | 区分来源行数、历史BAH字符串计数、已确认住院数、待核实来源及患者分组；分母/去重规则、历史对账、不同入院日期、同名与缺证件边界须在PG16和真实授权场景验收 |

## 本批落地

- 患者统计面板保留现有 SQL/API 数值及字段，明确年度不同病案号、历史口径、非住院份数；多BAH分组不冒充同一患者的真实住院次数，缺失身份证号按来源记录展示。API DTO 注释明确兼容字段的历史统计语义。
- 统计列表只有 BAH，没有可靠 SJH 或已确认 archive_id。复用 medical-record-code 工具，正整数低位 BAH 保留旧跳转，高位或无效编号显示原值及核对提示，不进入无法唯一定位的影像路径。此项不是权限修复，其他调用方仍待专项迁移。
- 单测覆盖年度指标语义、9999999/10000000 边界、前导零、无效编号；既有生命周期、导入编辑、Mock 与编号工具回归。浏览器测试选择器同步；Chromium 两项合成演示测试及预热一项全部通过（/tmp/mrr-patient-analytics-readonly-e2e.log）。

## 验收与阻塞

实际远程只读连接确认 192.168.1.11:5432/mrr_test，PG18.7，postgres 具 CREATEDB/超级用户权限、当时业务表计数0、pg_stat_statements/pg_trgm已安装；密码不提交。此前远程 Maven PG18 专项执行被工具安全检查拒绝，本轮未发现执行日志，不再重复或间接执行被拒绝的命令。PG18兼容性测试与生产基线PG16验收分别记录，不以PG18替代PG16。未访问生产、不回填、不切换旧授权、不发布；原执行代码及原生测试工具保持未提交。回滚本批独立提交即可。

- 前端专项 6 文件 31/31（/tmp/mrr-patient-analytics-readonly.log），TypeScript、变更范围 ESLint/Stylelint、Mock 静态覆盖 dev/pages 各263/263通过。已有 Vue 测试组件解析警告和 Vite 配置兼容提示，未执行后端数据库集成或覆盖率验收。
