# 日志清理响应契约

基线 v1.2.2 `e5db3fcd`，P2，本地独立分支 `fix/log-retention-result-contract`。

现有 Java DTO 已明确区分外层 API 成功、内层执行成功、跳过、已确认删除数量、最后一次删除结果未知及剩余数未知。但前端 `runLogRetentionCleanup` 仍声明 `void` 返回和任意对象参数，尚无页面调用方。

同步现有 DTO 为 TypeScript `LogRetentionCleanupResult`，请求参数仅允许可选 ISO cutoff，保留响应对象原样，显式 `retry: false`，避免将不确定的写操作作为可自动重放请求。并非证实旧默认策略曾重放 POST。未知字段兼容旧服务端：只有 `remainingCountKnown === true` 才能把 remainingOlderThanCutoff 当作观测数量；不能把缺失的 deletionOutcomeUncertain 当成已知结果。外层 code 200 不能证明清理完成，success=true 也不保证剩余为零。未增加 UI、调度、权限、接口、数据库或保留策略，未运行实际清理。

验证：先行传输替身测试因未显式设置 retry:false 失败；修复后 API modules 11文件通过。覆盖部分成功/不确定删除、跳过、未知剩余量和 cutoff 传参，ESLint、vue-tsc通过。全量远端门禁及医院现场未执行；不发布。
