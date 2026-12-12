# 本地 P1 提案与验收：迁移、档案袋与后台任务的请求归属

基线 integration/local-development @ 3dc1fd51。用户授权本地前端审查与修复，风险取 OSS 写操作和病案导出的最高等级 P1。未新建远端 Issue/PR，远端集成前另行关联。未改变后端、权限、API、数据库、存储或部署。仅以合成请求复核，未发现或证明真实误写、错误下载或数据泄露。

## 已证实的边界

- OSS 迁移：原先自动及高级创建、故障后继续和停止，页面卸载后确认才结束仍会调用写入接口；高级批次确认 10 本后表单变化，提交可采用新值。创建改为确认前固定有效载荷，确认后检查页面代次、可启动条件及有效范围。继续复核任务、状态和暂停原因，停止复核当前任务。确认中即互斥，关闭/取消释放。回执无效不报成功；已发出的操作不因离页重放或撤回，过时反馈也不再刷新当前页。服务器上的实际结果仍以任务记录为准。
- 档案袋：原先只验证本地任务，轮询或取消回执的其他编号能替换当前任务；错误成功回执还可能令下载一直忙碌。创建拒绝空编号，状态回执缺失或错号时沿用查询失败分支，保留已知任务、停止轮询且不进入下载；无效取消回执只恢复原任务轮询，不重新提交取消。保留选页切换自动清理旧任务及同任务下载重试。未新增后台接管逻辑。
- 运维中心：后台任务首次读取未返回时切走再返回，第二次读取可能更早完成。旧结果会覆盖新结果，旧 finally 也会提前解除新加载态。复用现有操作上下文和任务读取代次，丢弃过期结果，只有最后一次读取能释放自己的忙态。角色变更按原上下文实际监听的管理与快照权限测试，不宣称覆盖所有权限。

## 本机验证与回滚

- 在工作区外用同一组 Vue/Vitest 夹具接入原组件，原有 51 项通过，新增 25 项按预期失败（迁移 14、导出 7、后台任务 4）。候选三文件 76/76。AI 自审包括确认与已发请求的区分、KeepAlive 离开再返回、编号不匹配、角色及会话变化、在途返回顺序、未发额外写入及正常下载。此组不与下列专项累加。
- 前端目录：`pnpm exec vitest run src/views/oss-migration src/views/statistics/archive/composables src/views/statistics/archive/utils src/views/operations-center src/api/modules/__tests__/archive-export-download.test.ts src/mock-support/archive-exports.test.ts --no-cache`，46 文件 428/428。定向 ESLint、`pnpm lint:tsc`、`git diff --check` 通过。
- 隔离 Mock 端口 65441，Playwright Chromium 单 worker：oss-automatic-migration、oss-dialog-normalization、archive-exports-demo、archive-search-and-actions、operations-dashboard 共 29 项业务及 1 项预热通过。另用独立 Chromium 上下文切换后台任务→总览→后台任务，按新旧逆序返回两次合成查询，页面仅保留最新行。未触及用户预览。未验证真实存储、医院环境、Windows、Chrome 86 实机或全量套件。
- 仅本地候选。反向补丁已做 `git apply -R --check`；需回滚时先停止新迁移操作并核对在途任务，再单独 `git revert` 本提交。前端回滚不会撤销已发出的写入或停止服务器作业。
