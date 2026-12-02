# 敏感下载响应缓存控制

风险 P1；关联 #98。负责人 Codex；分支 `codex/98-download-no-store`，工作区 `D:/Project/MRR/.claude/worktrees/codex-98-download-cache`。整理本地提交 `11b808d1` 中三条下载响应的缓存修复，并补充异步 HTTP 和权限拒绝验证。

## 范围与实现

病案 ZIP、批量扫描 ZIP 和影像访问审计 CSV 的成功响应原本未明确声明禁止缓存。三个已有控制器各自设置 `Cache-Control: private, no-store`、`Pragma: no-cache` 和 `Expires: 0`；沿用项目已有的私有响应策略，不改变权限、流内容或审计逻辑。

#98 还覆盖其他影像入口、异常信息及审计，本次不声称全部完成；现场 Nginx 等中间层也可能影响最终响应，仍需按实际部署核对。

## 验证与审查

- 新增 MockMvc 测试使用真实 `AuthorizationInterceptor` 和合成会话，检查三个端点在异步传输前后的响应头及字节内容。旧实现运行 5 项时，3 条成功响应因缺少 `Cache-Control` 失败，未登录、无权限和空批次拒绝通过。
- 修复后，下载、CSV 防注入、既有权限及控制器相关测试 57 项通过、0 失败、0 跳过；新增的 6 项缓存测试在补充流式写入失败后的响应头断言后再次全部通过。测试使用合成数据和模拟服务，不连接现场数据库或存储。
- `mvn -o -B -ntp -Dtest=SensitiveDownloadCacheHttpTest,LegacyExportPermissionTest,ImageAuditExportControllerSpreadsheetSafetyTest,ImageControllerTest,ScanControllerTest,AuthorizationInterceptorTest -Dlocal.config.exclude=true -Djacoco.skip=true test`。
- 对完整差异、原权限注解、测试输入输出、拒绝路径和异步失败进行了 AI 自审；这不是独立人工审批。未验证真实 Nginx、代理缓存或医院现场；远端门禁以最新 PR SHA 为准。

## 回滚

按任务独立 revert 本次改动可恢复原响应；回滚会重新失去这些显式缓存限制，应先评估患者隐私风险。无需回退数据库或存储数据。
