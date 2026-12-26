# 扫描更新与人工改类一致性

2026-12-26，P1。Codex 在 integration/local-development 基于 df178423 串行开发。按 [#137 已关闭的改类审计要求](https://github.com/weepwood/MRR/issues/137) 复核，现场归 [#350 第 4 项](https://github.com/weepwood/MRR/issues/350)。本地 AI 自审，未发布。

## 变更与失败证据

- 28897116。通用扫描更新经 ScanServiceImpl.update 调用 ImageTypeService.manual，再更新元数据。旧版在 PostgreSQL 16 测试事务内用触发器抑制文件名写入后，未按预期抛错。旧版回读缺失单测也失败。现在 ScanMapper.xml 不再重复写 btype。已改类但后续零行、更新行数异常、回读缺失、ID 或类型不符会抛出业务异常，事务回滚。无改类且未找到记录仍返回空。仅改类时保留原空补丁 pages 自赋值，触发器验证没有第二次类型写入。无迁移，不变更创建、导入、OCR 策略及 record:edit 权限。
- 89cecbc6。档案袋通过独立的 updateImageType 接口调用相同改类服务。旧版在模拟返回 409 或切换会话后仍显示新类型，两项测试失败。现在核对响应码、会话、查询、编辑权及影像对象。保留拒绝访问时清理与失败解锁，成功样本按真实接口返回 200。页面另有同步会话清理。网络结果不明时应重新查询后核对。
- 22d7e69d。旧重试测试人工派发冒泡事件，单独重复三次均产生 Vite 未处理错误。改由浏览器解码损坏的合成 PNG，三次均验证占位、重试及自然宽度恢复，未再出现全局异常。
- 2bef0b31。首轮 Chromium 1045 通过，账号菜单 Escape 关闭超时一次。菜单可见早于 Element Plus 完成聚焦。分别在按钮和菜单内验证 Escape 及归焦，专项重复 10 轮通过。未调整超时，未改生产菜单，无法据此确定首轮事件实际目标或排除现场快速按键问题。

## 验收记录

使用合成数据与隔离端口。复核服务、SQL、现有权限拒绝与缓存提交测试以及新增失败断言。分类集成测试用真实 Mapper 和外层 TransactionTemplate，权限使用模拟操作者，未经过 HTTP 代理。失败后核对原类型、版本及零审计，成功核对版本加一和单条人工审计。

- python3 scripts/local_backend_verify.py --scope all 通过，Java 21 单测 1862、PostgreSQL 16 集成 613，均无跳过。python3 -m scripts.run_live_e2e 使用本地构建 JAR 和原生 PG16，6 项通过。
- pnpm lint、pnpm exec vitest run --maxWorkers=3（245 文件 2032 项）、pnpm build、pnpm test:compat:chrome86 通过。兼容检查保留 7 处 CSS 选择器提示。
- MRR_E2E_PORT=19932 pnpm exec playwright test --workers=4 --reporter=list 最终 1046 项通过，日志未见 ResizeObserver 循环及未处理异常。
- 工程文档、架构边界、测试清单、发布基线和 git diff --check 通过。Python 治理测试 371 项中 363 通过，8 项依赖 PowerShell、Windows CMD 或 NTFS，未执行。

## 现场验收

在院内隔离环境用合成账号核对普通编辑、撤权及并发冲突，按请求号区分 TYPE_CHANGE 请求与实际落库的人工审计。验证 Windows 权限与启动脚本、Chrome 86 实机快速 Escape、影像失败重试和主题样式。

## 人工决策与回退

本轮无新增阻塞决策。未改变自动分类启用范围或历史数据策略。代码按需单独 git revert 对应提交，整体按 2bef0b31、22d7e69d、89cecbc6、28897116 逆序回退。已检查反向补丁，未执行生产恢复。回退不会撤销已提交的业务改类。
