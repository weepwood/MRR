# P1.6-C 身份证查询与影像住院读取边界（2026-12-10）

基线 9745dd0a。本批内部读取迁移，不依赖 P1.4-B2-B 未验收执行迁移；不恢复外部身份证授权，不新增数据写入。

- SearchMapper 新增内部投影 PatientArchiveSource，以单条SQL从身份证对应的患者来源 LEFT JOIN 自己的 archive_id 主档。每条患者来源只产生一条观察记录，不再通过 BAH 查询扫描SJH列表并复制患者住院属性。老 getBAHByID、findPatientByBah、findSjhByBah 的兼容调用/患者列表契约不变；本次未删除方法。
- 身份证检索/令牌恢复共用服务。LINKED 仅表示外键与来源/主档规范化编号一致；高位要求来源和主档可靠正整数SJH一致，低位按既定隐式SJH=BAH规则校验。当前可定位查询支持8位数字比较键，超过范围进入待核实；此限制不代表导入来源允许长度改变。未关联低位且无冲突的 LEGACY_LOW 保留编号查询；其余 REVIEW_REQUIRED 不可直接打开身份证候选影像。观察不等于材料权威或访问授权。仍返回原来源属性供内部核对，不将其复制到其他住院。
- 新增 relationState 与字符串 archiveId 字段（仅一致外键返回）。前端共用选择器：未知旧响应仅允许低位合法候选，高位必须有新外键观察；规范化重复身份拒绝选取；显式URL不匹配不回退首项，无指定编号时才可选首个无歧义候选。全部待核实仍保留令牌及候选列表供核对，禁用直接打开。外部票据沿用独立明确范围，不依赖此候选规则。
- 影像接口新增 linkedArchiveId 元数据：仅主档快速路径、非空结果且每条扫描archive_id与目标一致时返回，字符串避免大整数精度损失；遗留扫描回退不提供证明。身份证已关联记录仅在返回编号及 linkedArchiveId 匹配时展示影像/患者头部；空/失败/错配不恢复患者头部。低位身份证候选不将来源属性当正式患者头部。普通编号查询仍保留历史影像能力，低位BAH查询患者只接受一个编号匹配来源、不从多个结果取首行；高位普通查询仍未接入精确患者头部。此项为防错配展示，不是新增后端权限机制或跨请求事务一致性承诺。
- 兼容性：既有高位身份证候选无确认关系时不再直接打开；已关联患者而扫描尚未完成主档关联时也不在身份证路径中回退。需向用户说明并保留独立明确编号查询、待核实处理入口；旧前端仍可能误用新字段，发布须配套更新并联调。真实外部/HIS授权仍保持上一批待验收策略。
- 后端 SearchServiceImplTest、SearchControllerTest、DiagnosticEndpointPermissionsTest、ExternalArchiveAccessServiceTest、ImageControllerLookupTest、ScanServiceArchiveLookupTest 54/54（/tmp/mrr-idcard-source-final.log）；新增 NumericCodeLookupPostgresqlIT 同身份证两住院实际JOIN用例已编译未运行。前端43文件314/314（/tmp/mrr-idcard-source-front-final.log），含高位待核实、重复低位、URL错误、空影像、错主档和并发回归，TypeScript、变更范围ESLint/Stylelint、Mock静态覆盖dev/pages263/263通过。首轮旧测试要求空影像仍显示患者，按新契约修正并增加负例。
- 原PG18.7可连接、集成执行受工具限制，不重试被拒绝命令，不访问生产、不回填、不发布；原未验收写入和测试入口保留独立工作区。实际PG16/18 SQL、索引性能、权限及配套发布兼容性仍待验收；不声明覆盖率。下一步普通高位编号的精确患者读取及统一授权/主档读取契约。

- Chromium 首页身份证 POST 换令牌与路由回归1/1，Mock预热1/1（/tmp/mrr-idcard-source-e2e.log）；仅合成数据，未执行高位真实住院的端到端验收。
