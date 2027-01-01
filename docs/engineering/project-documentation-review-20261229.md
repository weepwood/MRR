# MRR 项目审查与文档核对

2026-12-29，以 `v1.2.18`（`da27518c`）为基线，在 `integration/local-development` 对照代码、测试和发行记录自审。本轮只调整文档、仓库检查及其测试，未改动业务代码、配置、数据库、授权或发布方式。代码按下列流程抽查，Markdown 全库扫描只覆盖可识别的本地链接。

## 哪些说明会影响操作

| 环节 | 发现和处理 | 复核依据 |
| --- | --- | --- |
| 菜单和权限 | 旧手册把扫描、工作台、文件浏览和监控的视图列成独立菜单。按权限合并后，部分账号只会看到其中一项。已按实际入口改写[任务导航](../../vitepress-doc/user-guide/getting-started.md) | [路由](../../frontend-fantastic-admin/src/router/routes.ts)和[菜单合并](../../frontend-fantastic-admin/src/store/menu-workspaces.ts) |
| 查档 | README 推荐拼接明文身份证号，旧链接可能留在历史记录。改为表单查询并说明短期令牌的会话和时间限制 | [查询协议](../../vitepress-doc/internal/api.md#身份证查询)、[关联住院查询](../../backend-repo/src/main/java/com/weepwood/imgapi/controller/SearchController.java) |
| 影像、打印与导出 | 已移除的跨分类提示会误导选页。清单仍包含其他分类。明确单张打印、批量上限、屏幕与打印增强、创建回执丢失和进度中断的不同操作 | [影像档案袋](../../vitepress-doc/user-guide/images.md)、[创建结果丢失测试](../../frontend-fantastic-admin/e2e/archive-export-recovery.spec.ts) |
| 存储排障 | 多处把后台 ZIP 写成只读本地目录。实际按影像选源，显式 NAS 或 HTTP 不跨节点。已区分打开失败、读取中断及本地保存失败 | [来源选择](../../vitepress-doc/internal/backend.md#图片存储边界)、[导出读取](../../backend-repo/src/main/java/com/weepwood/imgapi/service/impl/ArchiveExportServiceImpl.java) |
| 导入和审计 | 旧患者页入口、统计匹配数与更新数、历史文件与日常模板容易混淆。补充整批退回条件，明确统计原样重放可匹配 1 行、变化 0 行 | [回执字段](../../backend-repo/src/main/java/com/weepwood/imgapi/dto/resp/DataExchangeImportResult.java)、[核对示例](../../vitepress-doc/user-guide/data-exchange.md#如何看统计导入回执) |
| 版本与交付 | 核对 19 个 1.2 系列正式版本的日期，补齐 1.2.5 至 1.2.18。历史任务中待复核的菜单重试已取得[三轮 Linux 报告](ci-tiered-verification.md#标签页右键菜单首轮重试) | [更新日志](../../CHANGELOG.md)、[发布流程](../../vitepress-doc/internal/release.md)、[仓库检查](../../scripts/check_engineering_docs.py) |

原检查对缺少当前版本标题的两份摘要均放行。新增检查在原版文件上分别报错，补齐后通过。测试覆盖文件缺失、相似版本号、正文提及旧版本、候选与正式标题。标题检查无法验证内容是否准确，也不能证明正式发布。

## 本轮本地验证

使用 macOS、Node.js 24.15.0、Java 21、合成数据和 Chromium。以下结果与此前发布 CI 分开记录。

| 范围 | 命令或方法 | 结果 |
| --- | --- | --- |
| 仓库根目录 | `python3 -m scripts.check_repository`、`python3 scripts/check_main_branch_references.py`、`python3 scripts/release_baseline.py validate`、`python3 scripts/test_inventory.py --fail-on-focused` | 通过 |
| 仓库脚本 | `python3 -B -m unittest discover -s scripts/tests -p 'test_*.py'` | 403 项中 395 通过，8 项需要 Windows 或 PowerShell。沙箱限制本机端口和进程检查，改在本机重跑全组 |
| 后端与前端 | 后端 `./mvnw -o -B -ntp test`，前端 `./node_modules/.bin/vitest --run --maxWorkers=3` | 后端 2,058 项、前端 2,231 项通过 |
| 业务页面 | 前端按专题分两批运行 `pnpm exec playwright test --project=chromium --workers=2 --retries=0 --forbid-only`，使用独立端口 19281 | 24 个业务规格文件，105 + 42 项业务用例和 2 次预热全部首过。深色标签菜单首次 3.526 秒，浅色 3.537 秒 |
| 文档 | `vitepress-doc` 执行 `npm test`，用临时目录副本和本地 `origin/main` 历史执行[双站离线构建](../../vitepress-doc/README.md#更新日志) | 20 项测试通过。两站构建成功，保留构建器的大文件体积警告，未改写仓库的自动生成记录 |
| 构建页面 | 检查站内资源和页内锚点，用 Chromium 从本地构建产物逐页加载，视口宽 1440 和 375 像素 | 用户站 19 页、内部站 52 页，共 142 次。无页面横向溢出或图片解码失败。另抽验两站搜索、键盘跳转、SVG 原图打开 |

## 仍需独立验证

- 原有 702 个 Markdown 文件中，33 处无法解析的相对或站内路径均位于[已排除的历史目录](../../vitepress-doc/.vitepress/config.full.mts)。保留原始快照，恢复历史站点前需重新映射链接。未逐一访问外部网址。
- 本轮只预检了 PostgreSQL 16 隔离运行环境，未启动数据库集成套件。未重跑完整业务 E2E、远端 CI、Windows 恢复或真实设备验收。终端、打印机、代理和存储验证沿用 [#350](https://github.com/weepwood/MRR/issues/350)。
- 需要撤销本轮时，按提交逆序撤销版本检查与文档改动。无需变更应用制品、存量病案或迁移记录。
