# CI 只读观测与故障分类（2026-12-07）

目标：以可复核运行元数据减少主观归因，不新增自动工作流、不改变门禁、不收集生产数据。`scripts/ci_run_report.py` 只读本地 JSON；采集由维护者使用已授权 gh 完成。

```bash
gh run list --limit 60 --json databaseId,workflowName,status,conclusion,event,createdAt,updatedAt > /tmp/ci-runs.json
gh run view RUN_ID --json databaseId,attempt,jobs > /tmp/ci-jobs.json
python3 -m scripts.ci_run_report --runs /tmp/ci-runs.json --jobs /tmp/ci-jobs.json
```

`RUN_ID` 必须在运行列表中；可重复提供 `--jobs`。报告保留每个采样 run/attempt 的结果，不把 skipped 当成功，不把尚未完成的任务计入耗时。运行 elapsed 为 createdAt 至 updatedAt 的代理量，包括排队及其他开销；P50/P95 使用 nearest-rank，包含失败/取消，不代表成功构建 SLA；job 秒数为实际有时戳的已结束非跳过任务墙钟和，并非计费分钟、关键路径或用户等待时间。缺失时戳单独计数，重复 ID、无结论的 completed 及逆序时戳拒绝。元数据不证明缓存完整性或故障根因，需另核对日志。不同工作流并发及历史尝试不可直接推导节约金额。

## 初始样本

2026-12-06 05:27:14 UTC 至 12-07 13:39:31 UTC 最近60次运行：38 success、18 failure、3 cancelled、1 in_progress。Quality Gate 16次（12 success、2 failure、2 cancelled），elapsed P50=402s/P95=2956s。Release 已结束4次，P50=2309s/P95=2914s。Pages 9次，P50=135s/P95=145s；历史成功包含部署被跳过，不可视为发布成功。Governance 11次，P50=10s/P95=15s。Dependabot 17次，12 failure。样本非随机、任务类型混合，不能外推长期稳定性。

真实 job 样本：47832947807 (attempt 1) 146s/5 timed jobs，3个失败 job 来自同一 Maven 429 上游错误；47829708271 (attempt 1) 770s/6 jobs；47726356101 (attempt 1) 2892s/6 jobs。原始 JSON 和报告保存在维护者本地 CI 验收目录，不进入产品仓库。新运行 47836847917 冷缓存已解析 Maven 依赖，后端1446项有1个失败 ImageContentTomcatTest:89 (expected 2 but was 1)；不能把它归为429或把新缓存判为完整成功。该测试的资源释放断言需独立调查。正式发行固定 b5d13a12 不随诊断变更。

## 依赖与 Runner 决策

47725495610 的 Dependabot 日志：尝试 jsdom 30.1.3 → 31.0.1，执行 pnpm update ... --config.minimum-release-age=20160，postcss 8.5.34 发布9天而被拒绝。仓库 pnpm-workspace.yaml 为10080分钟（7天），机器人本次命令20160分钟（14天），不可混为一谈。成熟期策略保持，不通过降低安全限制消除红灯；后续核实机器人命令来源及成熟后真实兼容性。不把所有12次机器人失败归为该原因。

主线47829708271的实际 Ubuntu image 为 ubuntu-26.04；目前保留现有 runner 标签，后续独立验证固定版本和 Windows/Playwright 支持，避免无证据迁移造成新故障。
