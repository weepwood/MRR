# P1.6-B 病案详情患者外键精确读取（2026-12-10）

基线 809e96f4。本批仅治理工作台原有双权限详情接口；不依赖未验收的 P1.4-B2-B 新执行迁移，也不扩大读取授权或切换普通病案搜索、外部票据、分析统计。

- DataRelationRepository.patientRelationRows 使用同一SQL语句快照读取当前主档及两条独立有界分支：archive_id精确关联最多2条用于发现违反唯一性的异常；同BAH规范键仅取 archive_id IS NULL 的最多51条，按ID倒序返回前50条及截断标记。已关联其他住院的记录不能进入候选；精确关联不会被大量候选挤掉。没有回退姓名/证件/日期/BAH推断关系，没有写入。查询利用既有患者archive_id唯一索引和编号键索引；执行计划/代表性性能仍待实际PG验证。
- 增量响应 patientRelation:{state,patient,candidateTruncated}，LINKED只表示观察到唯一且属于当前主档的外键，不证明来源编号正确、复核材料权威或获得访问授权。UNLINKED表示本次语句未见关联，CONFLICT不选任一行。新增外键ID用字符串，旧主档ID契约未全面迁移。patients保留原数组字段但语义收窄为未关联样本，排除其他主档已关联行；不把患者样本或精确行自动作为主档字段事实。其它详情查询仍为原有多语句，非整体一致性快照。
- 前端患者住院页签分开展示精确关系与候选，四种显示状态（已关联、未关联、关联冲突、未知）；旧服务没有patientRelation时未知；核对当前详情archiveId、relationMode，错主档不渲染为已关联。50条为样本上限非总数。Mock没有真实患者FK字段，不凭相同ID生成关系。
- 详情接口维持system:read及record:read双权限，补Cache-Control: private, no-store；既有数据访问范围及字段保留，未新增公开接口。概览旧文案不再声称mr_patient无archive_id；患者覆盖率未测量，不虚报已关联0/未关联全量，不纳入健康分数。正式覆盖率统计需后续受控验收。
- 后端 DataRelationServiceImplTest、DataRelationControllerTest、DiagnosticEndpointPermissionsTest、PatientLinkExecutionGuardTest 41/41，零失败/错误/跳过（/tmp/mrr-patient-precise-read-final.log）；后者含未提交写入入口Mock单测，不代表事务验收。首轮反射权限测试需同步新方法签名；修复后原匿名/单权限/双权限测试通过。新增真实PG用例覆盖同高位BAH两个住院和51个候选，测试源码已编译但未运行。
- 前端 data-relations 6文件54/54（/tmp/mrr-patient-precise-read-frontend-final.log），变更范围ESLint/Stylelint、TypeScript、Mock静态覆盖dev/pages各263/263通过；首轮测试同一病案重复打开触发既有详情复用，改为切换不同合成病案后通过。已有Vue测试警告；未执行真实浏览器或真实PG验收。不声明JaCoCo覆盖率。
- 原PG18.7远程连接已确认，集成测试命令仍受工具限制；不重复执行被拒绝命令。未访问生产，不发布，不回填；原P1.4-B2-B和原生测试工具保持未提交。本批可独立撤销，发布须先核实PG16、真实权限、实际查询性能和兼容调用方。
