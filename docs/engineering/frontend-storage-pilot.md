# 前端架构阶段 0、1 验收记录

P2，Mac 统一工作区 integration/local-development，基线 e9a36d8c。执行与自审均由 Codex 完成，无独立审批。本地任务无远端 Issue 或 PR。依据 [ADR-0012](../adr/0012-frontend-feature-boundaries.md)，只调整既有业务组件层内的归属，不改存储协议、写入确认、后端权限、数据库或部署。

## 阶段 0

- 原检查未覆盖页面之间、业务模块与应用入口的依赖。原测试选取规则不会因两个 OSS 页面或新存储目录单独变更触发 E2E。新增测试在旧规则下出现 13 个失败子项，补查 main.ts 和反引号动态导入又复现两项。修复后运行以下命令，19 个测试通过，架构与文档检查通过。
- [逐文件清单](../../quality/frontend-page-imports.json)初始 15 条导入，含 3 条应用外壳引用，12 条页面引用合并为 10 对目录依赖。首页组合保留。监控、身份证入口、设置、访问模式、检索与 OCR 由各自业务迁移时复核。清单按调用文件和目标路径匹配，禁止新增未登记引用，已失效例外也会使检查失败。
- 自审核对别名、相对路径、类型导入、转出、动态路由、同模块引用及已删除例外。沿用静态文本扫描，可能匹配注释，无法替代对拼接路径、自动导入和运行时依赖的审查。

```bash
python3 -m unittest scripts.tests.test_architecture_boundaries scripts.tests.test_frontend_test_scope
python3 scripts/check_architecture_boundaries.py
python3 scripts/check_engineering_docs.py
```

## 生产构建基线

在 frontend-fantastic-admin 中运行 `pnpm lint:tsc` 和 `pnpm exec vite build --manifest --outDir "$OUT"`，OUT 每次指向新的仓库外目录。以 .vite/manifest.json 的 index.html 和相应页面为起点，递归遍历 imports，按产物文件去重，排除 dynamicImports 与非 JS 资源。每个文件独立 gzip 9 级压缩后求字节总和。这里度量静态依赖，浏览器实际请求另测。

| 入口 | 前后 JS 文件数 | 初始 gzip 字节 | 迁移后 gzip 字节 |
| --- | ---: | ---: | ---: |
| index.html | 11 | 208738 | 208729 |
| 登录 | 27 | 285627 | 285610 |
| 首页 | 49 | 303273 | 303254 |
| 档案袋 | 67 | 386982 | 386967 |
| OSS 浏览 | 53 | 299716 | 299719 |
| OSS 迁移 | 66 | 355630 | 355618 |

## Mock 浏览器基线

Chromium 159.0.8154.6，Vite mock 独立端口，关闭演示自动登录，使用 Playwright 合成管理员状态。每页预热一轮再采 30 对。冷样本使用新浏览器上下文，暖样本在同页再次导航。从发起导航到“存储能力检测”按钮可见，统计中位数和第 29 个有序样本（P95），单位毫秒。监听请求检查另一页 index.vue 是否被提前加载。此指标包括开发服务器开销，不能代表生产用户耗时。

| 入口 | 初始冷中位数 / P95 | 初始暖中位数 / P95 | 迁移后冷中位数 / P95 | 迁移后暖中位数 / P95 |
| --- | ---: | ---: | ---: | ---: |
| OSS 浏览 | 957 / 990 | 901 / 915 | 955 / 989 | 900.5 / 908 |
| OSS 迁移 | 955 / 978 | 892 / 900 | 953 / 981 | 890 / 899 |

迁移前后类型检查和生产构建通过，两个入口均未请求另一页面入口。回滚时先撤销后续迁移，再 revert 阶段 0 治理提交。

## 阶段 1 规格、代码和测试自审

阶段 0 提交 43e9a4f7，文件浏览器迁移 67e9ad1c，能力检测弹窗迁移 cd94234b。两页的导入方向均为 views → features/storage，清单由 15 条缩减为 13 条，跨页面目录依赖从 10 对降至 8 对。未推进阶段 2。

- 对照 e9a36d8c 逐字节检查 OssFileExplorer.vue、OssFileExplorer.test.ts 和 OssCapabilityDialog.vue。三者内容不变。过滤这两个组件的导入语句后，两页与原提交一致。浏览器仍只由浏览入口使用，弹窗由两个入口按原管理员条件挂载。没有新增请求、自动重试或权限。
- 复核已有 KeepAlive 停用、签名与目录乱序、预览清理、轮询恢复和导航权限矩阵。新增 Mock Chromium 用例用 503 分别模拟配置与写入检测失败，检查三次配置读取、关闭后重置确认、失败后按钮禁用与唯一一次确认请求。初次误判原生 input 可见性，依据 Element Plus DOM 改查可见标签及原生勾选状态。迁移前 3 个探测用例通过，迁移后再次通过。测试使用合成数据，未向真实存储写入。
- 迁移前、移动文件浏览器后、移动弹窗后，以下相同范围每次各 160 项 Vitest 通过。Mock Chromium 端口 19329，62 项业务用例和 1 项预热通过。类型、相关 ESLint、生产构建、Chrome 86 校验器 11 项测试和产物检查通过。校验器仍提示 7 处 Selectors Level 4 用法。未跑全库 E2E、Windows 或真实 Chrome 86、院内存储和服务端集成。
- 复查架构、工程文档、main 引用、测试清单及 diff 空白检查。回退按弹窗、浏览器、阶段 0 逆序逐个 revert，检查每一步的依赖清单、测试和构建。不涉及数据回滚。

以下命令从前端目录执行，端口需空闲，OUT 指向本轮生产产物。浏览器输出目录使用每次独立的临时目录。

```bash
pnpm exec vitest run src/features/storage src/components/MrrStorageBrowser src/views/oss-browser src/views/oss-migration src/mock-support/oss-browser.test.ts src/assets/styles/component-ownership.test.ts
MRR_E2E_PORT=19329 MRR_E2E_REUSE_SERVER=false pnpm exec playwright test e2e/oss-*.spec.ts e2e/storage-*.spec.ts e2e/migration-polling-performance.spec.ts --workers=3 --output="$(mktemp -d)"
node --test scripts/verify-chrome86-build.test.mjs
node scripts/verify-chrome86-build.mjs "$OUT"
```

### 未通过项及范围

以下为阶段 1 原始结果。两项均已在后续提交 d78a4e1f 修复，见[阶段 2 验收](frontend-navigation-phase2.md)。

- `pnpm mock:check:strict` 在 dev 和 pages 都报告缺少 POST /api/v1/external/archive/logout。隔离 Mock 服务实际返回 404。用 git archive 提取 e9a36d8c 的 src/api/modules 和 src/mock 后调用同一 audit，完整报告与本轮深比较一致，检查器也无差异。此项需按外调协议单独修复，不得把本轮结果当作全局门禁通过。
- 另行将 OSS 纳入静态扫描时，`node scripts/mock-coverage.mjs --strict=oss,oss-capabilities` 对整案上传 v2 报缺失。src/mock/oss-migration.ts 使用数组 map 注册该路由。向本地 Mock 发送缺少上架号的合成请求，实际命中预期业务码 400 和对应提示。仅验证拒绝分支。单独扫描 oss-capabilities 通过。未修改 Mock 或降低检查要求。
