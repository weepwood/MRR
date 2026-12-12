# P1：OCR 自动归类回退绑定预览页

基线 adc6e364，Mac 本地开发。沿用 ADR-0001/0004、OCR 变更提案与 #342 历史背景；本次未新建远端 Issue，远端集成前须关联并补正式门禁。无生产读写、表结构、存储、权限放宽或启用开关更改。

## 变更与边界

- 原 POST 只提供游标与数量，用户看见一行后若又产生一行，暂停批次再提交会选入第二行。原查询和逐行锁没有绑定预览集合。只测试合成情景，不证明现场发生过。
- GET 预览不变。新 POST /api/v1/ocr/batches/{id}/rollback/v2 提交 afterAuditId、limit、expectedRows。应用层按既有归属与权限重新取有界候选（前端 50，服务端最多 100），以审计编号、影像编号、自动类型、类型版本、可撤销状态逐项、按序比对整页，包括不可撤销行。变化、无预览均拒绝继续写入并要求重新预览；实际操作对象一律取自服务端。不是签名票据，不能证明操作者看过界面。
- 保留逐条事务和审计、当前授权、批次与影像锁、最近审计和状态检查；增加锁定批次后总开关重检。预检后发生的人工变更仍以逐行检查跳过；后续失权或异常时前面已提交的部分不撤销，需核对结果并重新预览，不自动重放。绝不把整页称为原子事务。
- 新服务拒绝旧路由写入（有权用户 409）；新页面不向旧服务降级。上线前须排空旧实例并前后端配套，旧服务与旧页面同时存在时仍有旧行为。回滚先停用回退入口并核对在途记录，再撤回本提交；不要直接恢复有风险的旧写入。无数据库回迁，不自动反向修改历史审计。
- 验证：原 PG16 过期页用例 1 项按预期失败，前端缺预览行用例 1 项按预期失败。Java 21 离线 clean verify，复用 scripts/local_backend_verify.py 的临时 PG16、清洁环境和结果校验；单测 ControllerAccessPolicyTest、AuthorizationInterceptorTest、ClassificationBoundaryTest、OcrRollbackContractTest 19/19（314 条路由、1277 次权限探测，MockMvc 覆盖新旧端点）。PG16 AutomaticClassificationPostgresqlIT、OcrBatchPostgresqlIT、ClassificationAuditPostgresqlIT 26/26，包括预览新增、顺序/版本/可撤销性变动、开关变化、部分成功后的拒绝重放及复验。权限切换由测试替身模拟；未连接医院服务。Vitest OCR 页面与批次 Mock 13/13，ESLint、vue-tsc 通过。mock:check:strict 退出 0，动态注册的既有 OSS 路由未被静态检查识别（263/264），不是 OCR 缺口。
- 独立 Vite Mock 端口 65459，Chromium ocr-batch-actions 与 ocr-batch-demo 共 6 项业务及 1 项预热通过；冲突请求检查完整请求体、单次调用、不降级。未验证 Windows、Chrome 86 实机、全量回归及真实并发联调。
