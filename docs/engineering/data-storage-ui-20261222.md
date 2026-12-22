# 数据表、历史识别与存储管理页面统一

2026-12-22，分支 `integration/local-development`，基线 `8de7c64a`。以病案工作台、患者管理和统计页的公共样式为基准。仅改动前端和回归用例，未修改后端、权限、识别策略及存储配置。未关联新 Issue 或 PR，未发布。

## 页面与操作

- 数据表浏览按表名、标识和行数、说明分列，每页 8 张。使用授权清单做本地分页，浏览目录不预取表内数据。返回时取消未完成的查询，清除筛选和结果并回到所选表。
- 历史影像识别将预览操作与范围输入对齐。拦截非整数和逆序范围，保留终点 0 的语义。预览和列表用中文显示已知运行条件，原始代码可通过悬停查看。空批次不显示横向滚动表格。
- OSS、Nginx 文件浏览共用标题栏底色。没有可浏览的数据时收起空详情和无效分页，保留有上页或下页的目录导航。首次加载预留列表和分页高度，修复短目录加载完成后占满模式还原高度变化 120 像素的问题。
- OSS 迁移管理区分检查中、无结果、需要处理和可开始四种状态。建议与检查结论分别显示。检查期间停用启动操作，当前检查请求失败后清除旧结果，重新通过后才恢复。

## 验证边界

本地隔离副本含 241,182 条合成病案。Chromium 逐页核对 30 张授权表无重复，打开影像记录并翻页、返回，在 320 和 390 像素宽度验证新页首行定位。识别范围预览返回上界 60,117、候选 4,207 页。五个页面均检查 1440 和 390 像素下的页面宽度，并用暗色主题复测 1280、768 和 320 像素布局。

本地未配置 OSS 和 Nginx 节点，只验证未配置提示与迁移检查。正常目录、预览、异常恢复、创建批次、迁移启停及复查失败使用模拟接口。未向真实存储写入，未执行院内终端验收。目标终端仍需确认浏览器缩放及文件预览。撤回时对本次提交执行 `git revert` 即可。

## 复跑

在仓库根目录执行以下命令，使用支持花括号展开的 shell。

```sh
python3 scripts/check_engineering_docs.py
python3 scripts/test_inventory.py --fail-on-focused
git diff --check
cd frontend-fantastic-admin
pnpm exec vitest run
pnpm run build
pnpm run test:compat:chrome86
MRR_E2E_PORT=19498 pnpm exec playwright test e2e/{database-browse-demo,ocr-*,oss-*,nginx-*,storage-*,v11-entry-quality,v11-loaded-states,business-table-style,svg-workbench,table-control-overflow}.spec.ts --project=chromium --workers=4
```

最终单测 243 个文件、1,752 项通过。Chromium 覆盖 100 项，复跑时发现两处存储高度回归，修复后对包含这两项的 48 项存储及空状态用例加测，全部通过。类型检查、构建、ESLint、Stylelint、工程文档及测试清单检查通过。Chrome 86 构建校验通过，仍提示 7 处现代 CSS 选择器用法。
