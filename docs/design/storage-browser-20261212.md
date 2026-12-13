# OSS 与 Nginx 文件浏览打磨

2026-12-12，P2，本地 integration/local-development，基线 f63d119e。依据用户任务开发，无远端 Issue/PR。AI 自审交互、代码和断言。

## 调整

- OssFileExplorer 与 nginx-browser 使用同一 MrrStorageBrowser。来源分别用云和服务器标识，页面保留只读标识，配置和文件操作权限保持原状。
- PageOverview 只统计当前页经过关键词过滤的条目，目录优先，图片使用原 isImage 判定，其余归入其他文件。未查询整个存储空间。仍由各页面提供总数、分页、重试、定位和授权。
- 表头吸顶，长列表内部滚动，大小右对齐，图标模式增加文件大小，新增信息不改变文件按钮的可访问名称。选中行和键盘焦点各自有标识。
- 选择文件后名称、复制路径、关闭与主要操作在预览前，长路径可换行。切换条目复位详情滚动，关闭后焦点返回原条目。保留原内联预览取消与对象 URL 释放机制。
- 窄屏压缩概览。占满模式分开滚动详情和列表。未改动后端、权限、凭据、数据库、分页协议或全局设计变量。

## 验收与回滚

- 新增概览交互用例在原版两页均因缺少本页概览失败。第一轮截图发现部分操作在详情栏下方，已上移并补充完整可见断言。调整中单测发现监听注册早于选中值初始化，已纠正并复跑。
- pnpm exec vitest run src/components/MrrStorageBrowser src/views/oss-migration/components/OssFileExplorer.test.ts src/views/nginx-browser src/assets/styles 通过 15 文件、135 项。pnpm lint:tsc、变更文件 ESLint 与 Stylelint、git diff --check 通过。
- 端口 9342，Playwright Chromium 单 worker 使用合成数据，最终 33 项通过（含预热），storage-browser-explorer、storage-inline-preview、storage-path-pagination、oss-browser-recovery、nginx-browser-recovery、nginx-blob-lifecycle。覆盖排序导航、筛选、预览、焦点、路径翻页、权限撤销与过期请求、长列表、深色窄屏和占满退出。MRR_STORAGE_SHOTS=1 可在测试输出生成局部截图。
- 未验证真实医院存储、Windows、Chrome 86 实机或全量发布套件。可 git revert 本批独立提交，不涉及数据恢复。
