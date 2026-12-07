# #893 侧栏目录回归隔离复核（2026-12-06）

- 风险：P2，范围仅为 Playwright 测试隔离，不改变生产菜单、路由、授权或全站同步语义。
- 基线：`04ca545aa45c13f3d08b713df700c634e79b43d2`（v1.2.1）；独立 worktree `sidebar-893`。使用合成 Mock，回环端口 19093，不连接医院数据。
- 原始证据：GitHub Actions 47122380442，候选 736313aa；点击业务后记录管理仍隐藏，重试通过。

## 调查和最小改动

`sidebar-login-menu.spec.ts` 通过 localStorage 设置 single/non-accordion。管理员登录后 `installUiSettingsSync` 会请求 `/api/v1/settings/ui`；`loadUiSettings` 将服务端值优先合并，其中 `menu.subMenuUniqueOpened` 属于全站同步白名单。Mock 的设置可被其他测试写入。用临时复现用例在登录和刷新时注入 `subMenuUniqueOpened: true`，原测试真实失败（记录管理仍可见，15 秒未关闭）；这是同类断言失效，但与原始 CI 失败的具体断言不同，不能据此证明根因相同。

在测试中复用 `isolateLocalVisualSettings(page)`，隔离全站外观读取和纯外观写入；不修改测试断言、超时或生产逻辑。临时复现用例及隔离端口配置只用于本地验证，不提交。

## 验证

| 验证 | 结果 |
| --- | --- |
| 受控冲突配置、原用例 | RED，1/1 失败（记录管理仍可见） |
| 修复后原用例 + 受控冲突复现，各重复 3 次 | 6/6 通过，零重试，27.0s |
| `vitest run src/layouts/components/Menu/__tests__/index.test.ts` | 4/4 通过 |
| `eslint e2e/sidebar-login-menu.spec.ts` | 通过 |
| 扩大 Chromium：登录/刷新、快速反向展开、箭头减少动效、两主题两调色板选择动画 | 7/7 通过，2 workers，零重试，17.4s |

扩大回归第一次因本地临时端口 19093 与合成 storageState 9000 的 origin 不一致，6 个预登录用例跳回登录页；正确复制并替换合成 origin 后 7/7 通过。未修改仓库原 auth fixture。此次扩大回归跳过全路由预热，仅为定向验证；不是完整 CI。原 CI 根因、Chrome 86 实机及后续 Linux 完整并发回归仍未确认。#893 保持开放，后续以真实 trace 与完整门禁收口，不关闭 Issue、不推送、不发布。

自审：仅新增既有 helper 的调用，保留原有非手风琴行为断言，组件测试验证异步菜单与手风琴、键盘、焦点恢复。回滚此独立提交即可；无生产数据影响。

提交环境：共享 Git Hook 仍调用本机不存在的 Corepack，当前主线已声明原生 pnpm。仅本次提交使用临时 hooksPath 执行当前 package.json 声明的 pre-commit、commit-msg，不改共享 Hook 或跳过检查。
