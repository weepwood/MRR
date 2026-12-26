# 前端阶段 4 档案袋变更提案与验证

2026-12-27，P1，本地分支 integration/local-development，基线 ac2f9c42。关联 [#350 现场验收](https://github.com/weepwood/MRR/issues/350)，已复核已关闭的 [#853 阅读与打印](https://github.com/weepwood/MRR/issues/853)，未创建远端提案。

首页、数据关系和 OCR 批次直接引用档案袋页面内部实现。整案 ZIP 创建与查询共用 useArchiveImages，阅读、撤权与打印失效规则散落在 archive.vue。按 ADR-0012 迁移共用检索与 OCR，保留原路由布局。依次锁定检索历史、阅读与访问范围、整案和选页导出、OCR 与分类的失败路径。每批单独提交，保留已有任务管理、身份判定与窗口化策略，避免新增全局 Store 或全量读取。

只使用合成数据，不改变身份映射、后端权限、审计、登录、数据库、存储、部署与外调协议。验收检查同号不同就诊切换、撤权与迟到结果、选页及资源释放、导出取消与下载、OCR 全文和分类隔离、首页依赖。执行 Vitest、隔离 Mock 浏览器、构建和治理检查。按依赖逆序撤销本地提交，无数据回填。

## 分批实施和 AI 自审

- `8b3b7aa3` 把检索栏、查询规则、最近记录和历史实现迁到 [archive/lookup](../../frontend-fantastic-admin/src/features/archive/lookup/)。首页和档案袋复用同一历史实例与清除事件。新增 4 个路径样例在原测试选择脚本下均失败，现已覆盖业务目录、档案袋页面与内部实现。迁移前后同组 Vitest 各 433 项通过。
- `52520fb8` 在 [useArchiveAccessScope](../../frontend-fantastic-admin/src/views/statistics/archive/composables/useArchiveAccessScope.ts) 集中处理模式、会话和读取能力变化。先解除输出任务的本地绑定，再清除查询和选择，避免换号后误取消前一个账号的后台任务。选页键仍取自已载入的病案号和上架号。修复同号切换时旧选择和相邻预载延续到下一次渲染的问题，两个同步断言在原实现失败。持久化仍在恢复选页后执行，不清空下一次就诊已保存的选择。
- `575e6578` 将整案 ZIP 从影像读取拆到 [useArchiveZip](../../frontend-fantastic-admin/src/views/statistics/archive/composables/useArchiveZip.ts)。查询草稿不参与下载。整案 ZIP、选页 ZIP 和 PDF 各自持有任务实例，沿用 useArchiveExportJob 的创建、轮询、取消与下载校验。选页比较加入病案号和上架号。保留打印确认、水印和原有预算。旧实现有 3 项失败，修复后 101 项通过，含切换就诊后旧创建失败、旧规划和相同影像编号。失效只禁止旧结果写回，隐藏任务不证明后台取消成功。
- `540e1878` 将 [OCR 和分类](../../frontend-fantastic-admin/src/features/archive/ocr/) 迁到独立的跨页入口，数据关系和批次按需导入。修复同一影像、同一审核任务与恢复可见后的同一轮询任务忽略迟到拒绝的 3 条路径。保留切换影像、任务和会话的隔离，正式改类和审核仍使用原有权限与服务端结果。相关 Vitest 251 项通过。同步修正动态面板浏览器夹具和控件归属断言。
- 自审重新检查受影响的 API、导入路径、权限拒绝、旧 finally、后台任务、选页恢复、预览清除和测试清理。测试刻意让请求在取消后仍然返回。跨页例外从 11 条减到 6 条。未新增反向依赖。此处为 AI 自审，无独立审批。

## 权限与输出核对

核读 ArchiveManifestController、ImageContentController、ExternalArchiveController、ArchiveExportController。保留原有读取、ZIP 下载与 PDF 导出权限，以及外部票据的授权范围和审计意图检查。JDK 21 下在 backend-repo 执行以下 Mockito 专项，共 36 项通过，未连接业务库。

```sh
./mvnw -B -ntp -o -Dtest=ArchiveManifestServiceTest,ImageContentControllerTest,ExternalArchiveControllerDownloadAuditTest,ExternalArchiveControllerImageTest,ArchiveExportControllerTest test
```

## 自审补充与回归范围

在复核 `540e1878` 时发现外调模式下内部 ZIP、PDF 权限变化仍会触发输出清理。新增断言在旧版本失败。`b271f486` 对未变化的外部票据模式跳过内部权限通知，票据本身失效仍由外部会话监听同步清理，切换到其他模式也会清空。此次一并补充阅读静置采样。

- Playwright 使用内置 Mock 和合成数据，`MRR_E2E_REUSE_SERVER=false`，三个 worker，临时输出目录，未复用 9138。首轮 19541 端口运行 archive-*、ocr-*、external-logout、mock-archive-integrity、image-slow-loading、dashboard-bento，199 项通过。19542 端口另跑 dynamic-scan-overlays，7 项通过。每轮各含一次预热。
- 资源用例首轮将缩略图和全景墙误判为全量页壳，按 useThumbLayout 与 useArchiveWallPages 的加载方式，在固定 1440 × 900 视口分别验证首批 20 和 60 个容器，连续阅读验证全部页壳。每种布局执行同病案号不同上架号的 20 次 SPA 切换，循环 99、100、101、500 张合成图。检查首张可解码、挂载数、网络请求及 JS 堆。另保留 600 页远距跳转与回收测试。
- 199 项运行中，99 张时缩略图、连续预览、全景墙分别挂载 20、99、60 张。100 张及以上时分别最多 5、2、48 张。标准布局与全景墙首屏合成图请求分别最多 5、48 次。首次快速切换时标准布局 JS 堆曾达到 36.0 MiB。补测每四次切换强制回收，标准布局首样 14.7 MiB，全景墙首样 13.1 MiB，末次静置 5 秒再回收分别为 16.4 和 15.3 MiB。该采样不覆盖原生解码内存或长时运行。
- 在前端目录使用 `pnpm exec vite build --manifest --outDir "$OUT"`，从 index.html 与路由入口递归遍历 imports，去重后逐份 JS 用 gzip 9 级压缩。下表比较 ac2f9c42 与 b271f486。另在 Mock 开发服务器实际打开五个入口，首页加载共用检索与最近记录，未请求打印工作台、ZIP、PDF 或 OSS 文件浏览器。开发请求与生产静态依赖分开统计。

| 入口 | 基线 KiB | 最终 KiB | 静态 JS 文件数（前后相同） |
| --- | ---: | ---: | ---: |
| 登录 | 279.17 | 279.18 | 27 |
| 首页 | 296.43 | 296.43 | 49 |
| 档案袋 | 378.16 | 378.48 | 67 |
| OSS 浏览 | 293.02 | 293.03 | 53 |
| OSS 迁移 | 347.64 | 347.64 | 66 |

## 最终验证与边界

- `b271f486` 执行 `pnpm exec vitest run --maxWorkers=4`，250 个文件、2092 项通过。改动文件 ESLint、`pnpm lint:tsc`、生产与 Pages 模式构建通过。Mock 扫描器 5 项通过，`pnpm mock:check:strict` 的 dev、pages 各 265/265 个静态调用点匹配。Chrome 86 校验脚本 11 项及生产构建静态检查通过，仍有 7 处 CSS Selectors Level 4 提示。
- 最终在 19542 端口重跑下列相关浏览器用例，35 项含预热全部通过。与前两轮有重叠，不累加。标准阅读在 20 次切换后 JS 堆为 35.9 MiB，静置回收后为 16.4 MiB，全景墙静置回收后为 15.5 MiB。首屏挂载和请求上界与前一轮一致。

```sh
MRR_E2E_PORT=19542 MRR_E2E_REUSE_SERVER=false pnpm exec playwright test --workers=3 --output="$OUT/browser" e2e/{external-logout,archive-encounter-identity,archive-exports-demo,archive-resource-window,archive-session-privacy,archive-search-and-actions,dynamic-scan-overlays,ocr-workflow}.spec.ts
```

- 架构边界、主分支引用、工程文档、测试清单及差异检查通过，架构与前端测试范围脚本单测 20 项通过。未跑全量浏览器、真实 Chrome 86、Windows、PostgreSQL 集成、医院票据、存储或实体打印。现场验收仍归 #350，未推送、合并或部署。

## 回退

在临时 Git 索引中从 b271f486 逐批逆向应用代码和测试变更，每步均与父提交树完全一致，最终回到 ac2f9c42。整体回退先核实后续依赖，先撤销最终验收文档提交，再执行 `git revert b271f486 540e1878 575e6578 52520fb8 8b3b7aa3`，复跑上述测试。服务端已经接受的任务或分类不随前端回退，须查实际状态与审计，不自动重放。
