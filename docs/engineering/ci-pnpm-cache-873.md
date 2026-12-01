# #873：发布工作流 pnpm 缓存

状态：本地修正完成，依赖 #879 的产物排除修复；远端验证以 PR #876 的当前 SHA 为准。负责人：Codex。分支：`codex/873-ci-cache`；独立工作区：`D:/Project/MRR/.claude/worktrees/codex-873-ci-cache`；基线：`origin/integration/v1.2` 的 `de4241bdec694cb04cce1270f92b134e20769640`。关联 [Issue #873](https://github.com/weepwood/MRR/issues/873)；远端 PR 和 CI 状态以 GitHub 实际结果为准。

## 问题与范围

[#871](https://github.com/weepwood/MRR/pull/871) 和 [#872](https://github.com/weepwood/MRR/pull/872) 的 `integration / build` 报告缓存路径不存在，继而由 `pr-gate` 拒绝。原因是三个输入 `full`、`live_checks`、`frontend_checks` 均为假时，前端安装步骤被跳过，但 `actions/setup-node` 仍无条件保存 pnpm 缓存。

缓存修复让 pnpm 缓存使用与前端安装相同的条件。完整候选会共享构建的 JAR，因此还在共享前复用已有本地配置校验；该检查依赖 #879 的扩展与资源排除，发现不允许的配置时立即失败。Node 设置步骤仍无条件执行；前端安装、测试、构建和原有门禁的条件保持不变。显式关闭 `setup-node` 的包管理器自动缓存：该选项只关闭自动识别，显式指定的 pnpm 缓存仍按原方式工作，见 [setup-node v7 实现](https://github.com/actions/setup-node/blob/v7/src/main.ts)。不修改医疗数据、业务权限、数据库迁移、部署配置或分支保护。

## 本地验证与审查

- RED：新增缓存条件测试后，在未修改工作流的基线上执行定向 unittest；三个输入均为假时，实际 `pnpm` 与预期空值不符，1 项失败。
- GREEN：`python -m unittest scripts.tests.test_ci_build_reuse scripts.tests.test_ci_gate -v`：53 项通过。新增测试检查全部 8 种输入组合；已有范围选择及失败、取消、意外跳过的 gate 测试保留。
- 用项目已有 `yaml` 解析器解析工作流，确认 Node 设置步骤无条件执行、自动缓存关闭、缓存表达式包含三个输入。
- 离线使用缓存的 `actionlint` v1.7.7 检查工作流通过；本机未运行 ShellCheck 或 Pyflakes。
- `python scripts/test_inventory.py --fail-on-focused`：599 个测试文件，未发现聚焦或禁用测试；`python scripts/release_baseline.py validate`：通过；`python scripts/check_engineering_docs.py`：通过；`git diff --check`：通过。
- 候选产物校验先补失败测试，增加调用后 `scripts.tests.test_ci_build_reuse` 与 `scripts.tests.test_ci_gate` 合计 54 项通过；#879 使用合成 JAR 验证拒绝/允许路径并实际核对干净构建。远端候选尚须复验。
- AI 自审：直接核对 Issue、完整差异、`setup-node` 相关输入及对应测试。测试使用工作流中的表达式和前端步骤条件枚举输入，但不是 GitHub Actions runner 的执行模拟；它不证明远端缓存服务的命中、保存或 `pr-gate` 成功。

## 后续与回滚

修复经授权进入远端后，在实际 Actions 中分别验证无前端安装时不保存 pnpm 缓存，以及有前端安装时缓存恢复/命中与安装正常，检查两类 `pr-gate`；重新核对 #871、#872 的最终基线与差异。未验证的结果不计为通过。独立提交可通过 `git revert` 回滚；回滚会重新暴露原缓存路径错误，不涉及数据库或医疗数据。
