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

| 入口 | 初始 JS 文件 | 初始 gzip 字节 |
| --- | ---: | ---: |
| index.html | 11 | 208738 |
| 登录 | 27 | 285627 |
| 首页 | 49 | 303273 |
| 档案袋 | 67 | 386982 |
| OSS 浏览 | 53 | 299716 |
| OSS 迁移 | 66 | 355630 |

## Mock 浏览器基线

Chromium 159.0.8154.6，Vite mock 独立端口，关闭演示自动登录，使用 Playwright 合成管理员状态。每页预热一轮再采 30 对。冷样本使用新浏览器上下文，暖样本在同页再次导航。从发起导航到“存储能力检测”按钮可见，统计中位数和第 29 个有序样本（P95），单位毫秒。监听请求检查另一页 index.vue 是否被提前加载。此指标包括开发服务器开销，不能代表生产用户耗时。

| 入口 | 初始冷中位数 / P95 | 初始暖中位数 / P95 |
| --- | ---: | ---: |
| OSS 浏览 | 957 / 990 | 901 / 915 |
| OSS 迁移 | 955 / 978 | 892 / 900 |

基线类型检查和生产构建通过，两个入口均未请求另一页面入口。回滚时先撤销后续迁移，再 revert 阶段 0 治理提交。
