# 患者住院来源只读展示收口（2026-12-10）

基线 6e9ad3a4；与未验收的 P1.4-B2-B 正式关联实现隔离提交。未发现新原生 PostgreSQL 测试入口的真实运行结果，不启动被安全检查拒绝的数据库命令，不执行历史回填。

本批为独立只读修正：
- 旧 DataRelationRepository.relatedPatients 仅按规范化 BAH 读取有界样本，并非按 archive_id 精确关联。DataRelationServiceImpl 不再取第一条患者样本作为 BAH、姓名、科室跨表比较依据；保留原样本列表、查询范围、权限和其他来源字段比较，更新过时的“没有 archive_id”提示。前端兼容旧服务返回的 mr_patient 比较项并过滤，标明同病案号患者样本的数量及匹配范围。Mock 同步删除不成立的比较。不改变病案查询、患者授权或来源信息。
- 原 RepairOrderPanel 明确区分患者住院、扫描、装箱及未知实体；仅已知旧扫描/装箱类型（含有 scanId 的旧响应）使用通用操作；患者及未知类型仅允许阅读，不提供通用审批/执行/复验/补偿/取消。患者 APPROVED 展示技术复核通过，来源展示患者材料复核，审计区说明专用流程。旧工单重开仅用于原支持的实体。没有开放专用患者写入接口。
- 新增单测覆盖同BAH多个住院来源不进入字段比较、旧服务比较项过滤、患者工单标签及通用操作拒绝。后端 DataRelationServiceImplTest、PatientLinkExecutionGuardTest、DiagnosticEndpointPermissionsTest、PatientServiceTest、PatientImportServiceTest 共50/50（/tmp/mrr-relation-readonly-backend.log）；其中包含工作区未提交实现的入口保护单测，不代表写入验收。前端 data-relations 6文件53/53（/tmp/mrr-relation-readonly-unit-final.log），首轮1失败因状态标签测试 stub 没有渲染，补真实标签属性渲染后通过。TypeScript、变更范围 ESLint/Stylelint 及 mock:check dev/pages 263/263 通过。已有 JaCoCo旧执行数据警告、Vue测试警告；未声明覆盖率、真实浏览器或PG集成验收。
- 不新增迁移，不改变数据库数据，不访问生产，不推送。待 P1.4-B2-B 真实PG验收后再迁移精确 archive_id 读取；原始患者样本查询与授权规则尚未切换。回滚可独立撤销本批提交。
