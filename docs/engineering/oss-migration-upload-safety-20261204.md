# OSS 迁移上传安全与候选查询专项（本地）

## 边界

- 当前 PR 895 本地工作区，仅合成数据、临时 PostgreSQL 16、loopback S3 协议夹具，无真实 OSS/Nginx 请求，不提交、不推送、不触发 CI。
- 原始影像、既有对象键、现有迁移领取/完成 SQL 围栏保持不变，不删除对象，不改重启专项。
- 单文件默认 128 MiB，上架号/病案关联规则不变；常见影像文件头验证不等于完整图像解码。未知格式仅作有界非空下载与长度校验。
- 同 JVM 分段锁防止服务内部同对象键 HEAD/PUT 竞态。实际对象字节 MD5 校验替代仅信任元数据。
- 可选 S3 If-None-Match: * 不自动回退为无条件 PUT；412 时核对已有对象，409 保持失败/重试语义，400/405/501 暂停并诊断条件请求被拒绝。保留原来的兼容模式默认值，不假定真实服务支持。
- 阿里云 OSS 原生 PutObject x-oss-forbid-overwrite 与 S3 条件写入不是同一个协议契约。阿里云文档说明开启/暂停版本控制时禁止覆盖规则不生效；实际目标及策略须独立核对。
  - https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes.html
  - https://www.alibabacloud.com/help/en/oss/developer-reference/putobject
  - https://www.alibabacloud.com/help/en/oss/user-guide/prevent-file-overwrite

## 合成查询执行计划

使用两次独立本地 PostgreSQL 16 临时集群，完整 Flyway schema，5000 本合成病案、每本 40 张影像，合计 200000 张；最大上架号的 500 本已迁移，剩余 4500 本待处理（少量到期 retry_wait）。执行 ANALYZE 后使用 EXPLAIN (ANALYZE, BUFFERS) 检查初始 100 本候选查询。用同一分布比较原 decorrelated EXISTS 与相关标量 SELECT 1 LIMIT 1 IS NOT NULL；EXPLAIN 中用 MAX(id) 子查询模拟已绑定快照 ID，实际应用直接绑定。

| 指标 | 原查询 | 新查询 |
|---|---:|---:|
| 执行时间（单次暖缓存样本） | 112.497 ms | 5.469 ms |
| shared hit | 4615 | 21993 |
| 候选返回 | 100 | 100 |
| 图片访问形态 | pending_id 索引扫描 180000 待迁移行并聚合 | 按病案 archive_pages 索引查找，601 次相关探测 |
| 病案顺序 | top-N heapsort | idx_mr_archive_migration_sjh_desc |

在该样本中约 20.6 倍延迟改善（非统计压测），但新查询访问更多缓存页；冷缓存、已完成占比很高、数据分布变化或不同磁盘可能改变收益。实际三千万级数据库仍需 EXPLAIN 与重复测量，不据此新增大表索引。单本图片读取原查询约 0.1 ms，复用 archive_pages。没有持久化这些合成病案，测试事务回滚且临时集群停止清理。

## 后续门槛

实际存储协议验收须获得明确授权并使用独立测试 Bucket/前缀和非医疗合成内容：同名不同内容并发、同内容重试、服务端忽略条件、权限拒绝、网络中断/回执丢失、版本控制策略、完整性复查。禁止对现有医疗影像执行探测写入或删除。在真实目标契约确认前保持单 worker、串行图片处理。后续考虑有限并发、实际 PUT 载荷和源下载统计，以及生产规模执行计划，不将逻辑处理字节当成网络流量。

## 本轮验收

后端专项 127 项（其中真实 PostgreSQL 27 项）、前端单元 50 项、Chromium E2E 2 项、TypeScript 类型检查全部通过。新增源异常、同键竞争、实际字节核对、条件写入拒绝暂停及候选索引回归覆盖。
