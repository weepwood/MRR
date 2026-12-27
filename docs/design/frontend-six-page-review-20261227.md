# 六个页面的设计与交互复核

2026-12-27 · P2 · `integration/local-development` · 本地交付与 AI 自审

接续[窄屏、键盘与操作结果](frontend-interactions-20261227.md)，从 `e320936d` 开始。选取上一轮没有深入验证的装箱、历史影像识别、数据表浏览、OSS、Nginx、帮助六个入口，从进入、操作、等待、失败一直查到返回原位置。按维护者要求，使用单个 Google Chrome 工作进程、合成样本和隔离 Mock。没有新建 Issue 或 PR。

## 六个入口与共享组件

| 入口和提交 | 此前怎样复现 | 通过条件 |
| --- | --- | --- |
| [档案装箱](../../frontend-fantastic-admin/src/views/archive-boxes/index.vue) · `9e4d6e06` | 在明细输入无匹配的草稿，切到箱号视图再按箱号查询。原来会同时提交隐藏的旧条件。分组页也可能在按返回或重试时误提交草稿。 | 以选中箱号从明细第一页查起，清空无关的明细条件。返回时按上次提交的分组条件、页码和每页条数刷新，保留未提交的箱号草稿，焦点回原行。原行不存在时定位到错误重试或搜索框。320、390、1100、1440 像素下样例编号完整。 |
| [历史影像识别](../../frontend-fantastic-admin/src/views/ocr-batches/index.vue) · `226882b0` | 批次恰满 20 条或任务恰满 50 条时，点下一页得到空数组，列表和选中项会消失。空任务和未选批次也难区分。 | 保留当前结果和选择，显示已到最后一页。焦点先移至翻页状态，再禁用按钮。区分当前批次、无任务、读取失败及未选择。可从审核区返回原行，窄屏还能回到原操作菜单。 |
| [数据表浏览](../../frontend-fantastic-admin/src/views/database-browse/index.vue) · `0015ee56` | 键盘从目录进入或重试后失焦。填写第六项时静默忽略该项。翻页失败需要回到页首重试。 | 结构等待时有独立加载提示。目录和结构失败后，Enter 重试回到可操作项或首个过滤字段。超出五个非空条件时按钮和 Enter 均不提交，保留上次成功页和全部草稿。翻页或改变条数失败在页脚原处重试。第二页重新查询或重置失败仍在筛选区重试。 |
| [OSS 和 Nginx 文件浏览](../../frontend-fantastic-admin/src/components/MrrStorageBrowser/index.vue) · `948d593f` | 从详情按回车打开文件夹或清掉无匹配筛选，原按钮卸载，方向键失去作用。 | 焦点优先回到选中项，其次是首个条目，空目录则回内容区。加载期间已移到路径栏时不抢焦点。列表和图标视图分别检查。`cfccabcb` 在窄屏为路径框留出空间，目录名最多用两行显示。 |
| [帮助与文档](../../frontend-fantastic-admin/src/views/help/index.vue) · `23254b22` | 文档配置服务失败后，页面仍生成三个可点击的本地默认链接。 | 依赖配置的入口显示失败与重试。实时 API 入口独立保留，仍由后端授权。正常配置中留空的项目禁用，部分配置继续沿用既有规范化规则。重试成功后键盘可接着操作。 |
| [表格和分区卡](../../frontend-fantastic-admin/src/components/MrrDataTablePanel/index.vue) · `ca4ba794`、`da20d2de` | 动态动作插槽在请求结束后出现，卡头却没有更新。390 像素页尾跳页框中心被悬浮按钮覆盖。 | 每次渲染读取操作插槽，标题有无两种情况都保持表体实例。页尾分页面板在 760 像素及以下给右侧多留 24 像素，滚动中也能点击跳页输入和条数选择器。 |

## 规格与代码审查

- 仅调整交互与呈现。沿用现有 Store、请求封装、组件和设计令牌。没有修改后端、接口字段、权限、审计、分类、写入、数据表或部署流程。并行后端工作独立提交，写入在同一仓库内用短锁串行处理。
- 按箱号查询沿用分页接口的包含匹配。保留 [useCrudList](../../frontend-fantastic-admin/src/composables/useCrudList.ts) 原有提交快照，新增可选 `reuseSubmitted` 供返回和重试使用。保留前台加载反馈，静默轮询和普通查询行为不变。会话清空后不能重放，切换视图或会话后不向旧页面还焦。
- 历史识别沿用后端 `id > after` 及定长批次和任务查询。没有总量或下一页标记，整页时仍需一次请求才能确定末页。核对空尾页、前一页、同页轮询、读取异常、撤权及迟到响应。保留批次、任务与人工审核的归属检查。
- 数据表过滤限制与后端 `MAX_FILTERS = 5` 一致。装箱记录表允许过滤的字段可超过该数量。复核空白、掩码等值、前缀和逗号编码。重试位置由请求来源判定，`fromPager` 只在页面内使用，未进入 API。拒绝访问时原有清理仍生效。
- 两个存储页面共用文件浏览器。核对了上海时区下合成 ISO 时间的显示和空值占位。帮助页仍使用文档会话接口，不改实时 API 访问权限。

## 测试审查与复现

本轮由 AI 自审。逐组核对规格、生产与测试差异、提交钩子改动和分批日志。检查使用同一合成样本下的独立预期值、请求参数和焦点位置，未放宽原有超时、角色或断言。按用例保留已有的正常路径，新增失败与边界覆盖。

1. 旧实现可复现帮助配置请求失败仍返回链接、识别末页丢失、装箱混入草稿、过滤超限和动态插槽不更新。初次修正后，又用失败测试定位了返回列表提交草稿、第二页新查询报错位置错误和键盘重试失焦。
2. 文件浏览先在 Chrome 复现失焦，后补入口、空目录、清除筛选、延迟响应和移焦验证。窄屏路径的原生输入可用宽度在 320、390 像素下分别只有 81、121 像素。调整后分别为 133、189 像素，样例路径和两条编号目录都可完整阅读。特殊长路径仍需在输入框内横向移动，超过两行的名称可在详情中核对完整路径。
3. 页脚初版只给面板底部加间距，首次通过后在开启动效的 390 像素用例中再次失败。距页底 32 像素时输入框中心命中悬浮按钮。换成右侧留空后，对 320、375、390、412、760 像素和距页底 0、32、60 像素的 15 种组合复核，控件与按钮矩形交叠面积均为 0。另对可见位置验证实际命中、焦点及多页页码间距。
4. 帮助用例首轮停在页面启动等待，未调高超时，单项复跑和后续抽查均通过。OCR 的条件插槽及禁用按钮失焦曾使测试失败，修复后重跑。过程中修正过模板分支、测试回调收窄、断言类型及测试依赖导入问题。临时检查脚本自身报错的运行不计入通过结果。

### 实际验证

前端目录下以 `taskpolicy -b` 与 `nice` 降低优先级，主机忙时延后启动。以下为命令主体，省略了临时报告路径与调度前缀。

- `node node_modules/vitest/vitest.mjs run --maxWorkers=1 --no-file-parallelism <所选文件>` 在同一次运行中通过 8 个文件、111 项测试。范围为 `documentation-settings`、`ocr-batches/ownership`、`archive-boxes/request-lifecycle`、`database-browse/__tests__/index`、`useCrudList`、`MrrDataTablePanel`、`MrrSectionCard`、`MrrTableActions`。随后仅为存储浏览器补充窄屏样式和 Chrome 用例。
- `MRR_E2E_PORT=19653 MRR_E2E_REUSE_SERVER=true node node_modules/@playwright/test/cli.js test --config=<临时配置> --workers=1 --retries=0 --reporter=list,json <spec 与名称过滤>`。临时配置派生自仓库的 [Mock 配置](../../frontend-fantastic-admin/playwright.config.ts)，复用独立 Mock 服务与已准备的合成登录态，保留 Chromium 项目断言和超时，指定 Google Chrome for Testing 159.0.8154.6，关闭视频。只运行 Chrome，结束后已停止 19653，未占用或关闭 9138。
- 10 个文件分批运行，按文件和用例标题去重后，27 项各自最后一次执行通过。具体条目见下表。该计数跨多个本地提交，未在最终提交重跑整套浏览器测试。另对离线对照页检查 27 张合成截图和 320、390、768、1440 像素下的键盘导航，无外部资源请求。
- `tsc --noEmit --skipLibCheck --ignoreConfig --strict --module ESNext --target es2022 --moduleResolution Bundler --types node` 定向检查 8 个改动 E2E 文件。另用 `vue-tsc --noEmit -p <临时配置>` 继承应用配置，覆盖 16 个改动的源码及单测文件和项目声明。均通过。最后一批存储样式由 Chrome 和提交样式检查覆盖，E2E 严格类型检查已再次通过。
- 提交时执行项目的 ESLint、Stylelint 和中文提交信息检查，复核自动排版后的差异。在仓库根目录串行运行 `python3 scripts/check_engineering_docs.py`、`python3 scripts/check_main_branch_references.py`、`python3 scripts/check_architecture_boundaries.py` 及 `git diff --check`，均通过。

| Chrome 用例文件（`e2e/*.spec.ts`） | 项数 | 本轮范围 |
| --- | ---: | --- |
| `help-surface-review` | 3 | 两套主题、配置读取失败和重试 |
| `ocr-batch-actions`、`ocr-batch-demo` | 4 | 首屏、末页、空态、拒绝、恢复与共享任务 |
| `storage-browser-explorer`、`nginx-browser-recovery` | 7 | 排序、方向键、目录焦点、两种视图、深色占满、异步路径与日期 |
| `list-workspace-ui` | 2 | 箱号独立查询、返回原行、草稿和错误重试 |
| `database-browse-demo`、`v11-loaded-states` | 7 | 目录、表结构、脱敏、游标、条件上限、两种主题的失败与重试 |
| `ui-design-quality`、`shared-ui-layout` | 4 | 筛选栏、页尾点击目标、大量分页、两页到数千页的间距 |

## 回退与现场验收

- 在独立临时 Git 索引中逐个读取八次前端提交，反向应用各自补丁，校验 `git write-tree` 等于对应父提交的文件树。另从 `cfccabcb` 在临时索引中连续撤销八个补丁，前端目录树与 `e320936d` 一致，前端以外的文件树保持原样。需要撤回时先检查最新工作区和后续修改，按需从新到旧逐项 `git revert`。本轮前端提交的逆序为 `cfccabcb`、`0015ee56`、`9e4d6e06`、`da20d2de`、`ca4ba794`、`948d593f`、`226882b0`、`23254b22`。共享分页后续调整应先于初版回退。保留穿插的后端提交，不重置分支。
- 本轮没有运行完整构建、全量 E2E、Firefox、WebKit 或真实后端联调。保留 [#350](https://github.com/weepwood/MRR/issues/350) 的 Windows、Chrome 86、院内字体缩放、真实存储及部署权限验收。未连接真实医院数据，未推送、发 PR、合并或发布。
