# MRR 架构决策记录（ADR）

ADR 用于记录会长期约束后续开发的重要技术与业务决策，避免人员或 AI 在缺少历史背景时反复推翻既有边界。

## 何时必须写 ADR

出现以下任一情况时，应在实现前或同一 PR 中新增 ADR：

- 改变模块职责、依赖方向或公共接口；
- 引入新的数据库、缓存、中间件、外部服务或部署组件；
- 改变认证、权限、审计、外部调阅或敏感数据策略；
- 改变数据库迁移、数据一致性、导入导出或大表处理策略；
- 建立将被多个模块复用的新基础设施；
- 明确放弃一个看似合理、未来可能被再次提出的方案；
- 修改本治理规范中列出的项目不变量。

普通 Bug 修复、局部 UI 调整、依赖补丁和不改变边界的内部重构通常不需要 ADR。

## 编号与文件名

使用四位递增编号：

```text
0001-use-modular-monolith.md
0002-proxy-medical-images-through-backend.md
```

标题使用简短英文文件名，正文使用中文。编号一旦合并不得复用。

## 状态

- `Proposed`：提案中；
- `Accepted`：已经接受并约束后续实现；
- `Superseded`：被新的 ADR 替代；
- `Deprecated`：不再推荐，但可能仍为兼容而保留；
- `Rejected`：经评估未采用，用于阻止重复讨论。

被替代的 ADR 不删除，在原文中链接新的 ADR。

## 审查要求

ADR 必须说明：

- 背景和问题；
- 决策；
- 不变量；
- 替代方案及未采用原因；
- 正面和负面影响；
- 迁移与回滚；
- 验证方式；
- 关联 Issue/PR。

模板见 `0000-template.md`。

## 已记录决策

下表包含补录条目：其实现已随对应版本合入 `main`，ADR 为事后补写。编号一经合并不得复用。

| 编号 | 标题 | 状态 | 对应实现 |
| --- | --- | --- | --- |
| ADR-0001 | 离线 OCR 与受控未分类影像自动归类 | Accepted | 见正文与 `docs/engineering/ocr-change-proposal.md` |
| ADR-0002 | 可恢复的隐私日志与请求诊断 | Accepted | 见正文 |
| ADR-0003 | 外部系统安全影像调阅（HMAC 一次性 Ticket 模型） | Accepted | `V20260718143000__external_archive_secure_access.sql` |
| ADR-0004 | OCR 文本、分类建议与正式类型分离（第一阶段，默认关闭） | Accepted；自动应用边界由 ADR-0001 扩展 | `V20260724220000` / `...24220100` / `...24220200` |
| ADR-0005 | 核心数据交换中心与三千万级大表分批策略 | Accepted | `V20260721193000` / `...21224000` / `...22110000` / `...23011000` |
| ADR-0006 | 只读降级模式（主动维护 + 自动降级） | Accepted | 主动维护设置 + 就绪检查快照 + `ReadOnlyDegradationInterceptor` |
| ADR-0007 | 受控只读数据库浏览（表数据查看） | Accepted（2026-11-19 修订：默认开启） | 32 张表注册表 + 三个只读端点，默认开启、可显式关闭；接口契约见 `docs/engineering/database-browse-contract.md` |
| ADR-0008 | 取消运行日志 journal 功能，错误中心承担 WARN/ERROR 展示 | Proposed | journal 链路删除 + `V20261119083000` 前向 DROP 三表；实时捕获常驻 + 文件日志保留 |
| ADR-0009 | 档案袋影像经内容网关下发（影像访问 Cookie） | Proposed | `archive.image-delivery.mode=direct\|gateway`（默认 `direct`）+ `ImageAccessCookieService`；无数据库变更 |

ADR-0007 已落地，初始默认关闭；2026-11-19 起修订为默认开启（`app.operations.db-browse-enabled=true`，可用环境变量 `APP_OPERATIONS_DB_BROWSE_ENABLED=false` 关闭，详见 ADR-0007 修订记录）。其接口契约、注册表字段定义与失败路径测试清单见 `docs/engineering/database-browse-contract.md`。

> 已知缺口（本应记录但尚未起草，后续视需要补充）：多来源影像解析与统一内容网关（OSS/Nginx/NAS/本地降级）、档案数据模型重构（`V20260715232228`）、用户凭证生命周期与强制改密（`V20260719053000` / `...19174500`）。

- [ADR-0010：访问日志按月分区](0010-access-log-monthly-partitions.md)

- [ADR-0011：病案身份核心与按需读取模型](0011-archive-identity-core.md)（Accepted；本地逐步实施，正式写入未切换）

- [ADR-0012：前端跨页业务组件归属](0012-frontend-feature-boundaries.md)（Accepted，OSS 试点）

- [ADR-0014 病案主档和来源写入的冲突检查](0014-archive-write-conflict-guard.md)（Proposed，本地验证）

- [ADR-0015 病案范围和交付前的授权复核](0015-archive-delivery-recheck.md)（Proposed，本地验证）
