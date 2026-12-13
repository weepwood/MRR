# G07 偏斜分布与真实HTTP医疗审计600秒隔离验收

2026-12-12（本机日志日期），基线 `a82f402e`，工具 `50419351`。Mac 10核/16GiB、PG16.16、Java21；Spring Boot全应用回环随机端口、实际JWT/权限/控制器/数据库/审计拦截器，非MockMvc。独立原生PG临时集群，仅合成事实，生产写入冻结、无生产代码/迁移/配置修改，不部署、不发布、不合并main。

执行 `python3 scripts/local_backend_verify.py --scope g07-http-soak`。首轮退出1：带新SJH的1万未匹配扫描触发既有自动建档，主档101万而非100万，夹具断言正确阻断，未开始600秒负载；改为无SJH且无匹配BAH，不绕过触发器，不更改生产规则。首轮集群停止、数据清理，保留 `/tmp/mrr-it-1rvh31ba/maven.log`、`/tmp/mrr-g07-http-soak-run.exit`。第二轮新集群 `/tmp/mrr-it-z_inpi7j`，PID57198实际退出0，697.99秒，Maven11:35、集成680.9秒；单测26/26、集成1/1、Runner8/8、最终零失败/错误/跳过，diff检查通过，集群停止并清理。证据 `/tmp/mrr-g07-http-soak-run2.{log,exit}`、该集群maven.log、stop.log。

## 合成分布

100万主档、401万扫描（400万已关联，1万无SJH未关联），20万统计、10万患者、5万装箱，已关联活跃368万、失活32万，50万主档无扫描。生成并对账73.697秒，库2062040087字节。这里是按风险选定的偏斜分布假设，不是从真实医院采样得到的统计分布，也不是上一轮3000万扫描库。

| 主档范围 | 每档扫描 | 总关联扫描 |
|---|---:|---:|
| 1–100 | 5000 | 500000 |
| 101–1000 | 1000 | 900000 |
| 1001–10000 | 100 | 900000 |
| 10001–100000 | 10 | 900000 |
| 100001–500000 | 2 | 800000 |
| 500001–1000000 | 0 | 0 |

20个合成管理员JWT客户端，闭环限速每客户端10次/秒（总上限200/s），连接池10、借池超时3000ms；固定随机种子，70%请求指向前1000主档、20%指向随后99000、10%指向余下90万。实际热78093、温22354、冷11164；五端点按25/25/25/20/5比例轮转。列表50行逐条核对，精确验证患者关联状态/数据，支持证据验证候选状态，扫描分页验证上限/归属/活跃及游标，完整关系验证活跃及失活计数。先60次边界预热（含36次审计）。600.103秒内111611/111611成功，185.99次/s，错误0；每类每分钟有成功样本，连接池采样间隔100ms，活跃峰值8/10，等待峰值0，最终活跃0。限速稳态非饱和容量，未设置医院SLA。P95为1ms直方图上界，含客户端HTTP、序列化、断言和调度，不是纯SQL。

| 查询 | 成功 | P95上界ms |
|---|---:|---:|
| 列表 | 27903 | 8 |
| 精确 | 27904 | 3 |
| 关系支持证据 | 27906 | 5 |
| 影像分页 | 22319 | 2 |
| 完整关系 | 5579 | 68 |

| 分钟 | 请求 | 列表 P95 | 精确 P95 | 支持 P95 | 影像分页 P95 | 完整关系 P95 |
|---|---:|---:|---:|---:|---:|---:|
| 1 | 11191 | 8 | 4 | 6 | 3 | 70 |
| 2 | 11168 | 8 | 3 | 5 | 2 | 68 |
| 3 | 11152 | 8 | 3 | 5 | 2 | 66 |
| 4 | 11153 | 9 | 3 | 5 | 3 | 73 |
| 5 | 11164 | 8 | 3 | 5 | 2 | 68 |
| 6 | 11153 | 8 | 3 | 5 | 2 | 71 |
| 7 | 11148 | 7 | 3 | 5 | 2 | 64 |
| 8 | 11164 | 7 | 3 | 5 | 2 | 63 |
| 9 | 11159 | 8 | 3 | 5 | 2 | 69 |
| 10 | 11159 | 8 | 3 | 5 | 2 | 70 |

各分钟请求数11148–11191，完整关系P95上界63–73ms，未见明显吞吐衰减；前五分钟55828、后五分钟55783。按发起时刻归桶，进度行按完成时刻快照，两者边界可不同。

## 审计与体积

111671个HTTP响应回执含60次预热；现有强制披露审计覆盖列表、精确、支持证据三路：83749个（压测83713+预热36）。另外27922个影像分页/完整关系请求按既有契约不产生该医疗账本事件，不声称五端点全部强制审计。对全部回执建临时表，逐request_id全连接对账，要求每个受审计请求恰好一INTENT一OUTCOME、同correlation/actor/method/route/目标HMAC、HTTP_COMPLETED/200、时间顺序正确；83749/83749匹配、缺失0、多余0、未配对0、gap表0。167498条医疗事件，表含索引83419136字节（79.55MiB），索引31555584字节。最终库2326158359字节，剩余37038686208字节（34.50GiB），20GiB磁盘预留未触发。五业务表最终计数不变。此处验证直接SQL医疗披露审计，非候选加密spool、异步普通日志完整对账或已启用gap监控；gap监控保持OFF，独立账本对账才是缺口证据。

## 结论

偏斜分布、热点、大病案、缺失来源和600秒真实HTTP直接医疗审计隔离子项通过。正式G07仍NO-GO：没有在同一3000万扫描代表性分布库上执行上述600秒；真实医院比例/阈值、全冷盘、超负载/故障压力、长时审计增长/容量、完整医疗审计覆盖、Windows/Nginx现场与审批仍待。D1–D8、LD、G07/G08正式门禁不变；生产开关冻结。AI自审不代替独立验收，独立revert实验与报告即可回退。

## 原始实测摘录

```text
G07S_TABLE name=mr_archive rows=1000000 bytes=343056384 indexes=248078336
G07S_TABLE name=mr_scan rows=4010000 bytes=1615749120 indexes=1077231616
G07S_TABLE name=mr_patient rows=100000 bytes=21815296 indexes=12460032
G07S_TABLE name=mr_statistics rows=200000 bytes=52895744 indexes=37535744
G07S_TABLE name=mr_archive_box_record rows=50000 bytes=15097856 indexes=9592832
G07S_DISTRIBUTION from=1 to=100 linked=500000 each=5000
G07S_DISTRIBUTION from=101 to=1000 linked=900000 each=1000
G07S_DISTRIBUTION from=1001 to=10000 linked=900000 each=100
G07S_DISTRIBUTION from=10001 to=100000 linked=900000 each=10
G07S_DISTRIBUTION from=100001 to=500000 linked=800000 each=2
G07S_DISTRIBUTION from=500001 to=1000000 linked=0 each=0
G07S_FIXTURE seconds=73.697 db_bytes=2062040087 free_bytes=37325611008
G07S_WARMUP http=60 audited=36
G07S_PROGRESS minute=1 ok=11191 errors=0 audit_events=16866 pool_active_peak=7 pool_wait_peak=0
G07S_PROGRESS minute=2 ok=22357 errors=0 audit_events=33607 pool_active_peak=7 pool_wait_peak=0
G07S_PROGRESS minute=3 ok=33511 errors=0 audit_events=50332 pool_active_peak=7 pool_wait_peak=0
G07S_PROGRESS minute=4 ok=44664 errors=0 audit_events=67049 pool_active_peak=7 pool_wait_peak=0
G07S_PROGRESS minute=5 ok=55828 errors=0 audit_events=83801 pool_active_peak=8 pool_wait_peak=0
G07S_PROGRESS minute=6 ok=66982 errors=0 audit_events=100540 pool_active_peak=8 pool_wait_peak=0
G07S_PROGRESS minute=7 ok=78130 errors=0 audit_events=117262 pool_active_peak=8 pool_wait_peak=0
G07S_PROGRESS minute=8 ok=89292 errors=0 audit_events=134013 pool_active_peak=8 pool_wait_peak=0
G07S_PROGRESS minute=9 ok=100452 errors=0 audit_events=150754 pool_active_peak=8 pool_wait_peak=0
G07S_PROGRESS minute=10 ok=111611 errors=0 audit_events=167498 pool_active_peak=8 pool_wait_peak=0
G07S_KIND kind=list ok=27903 errors=0 p95_ms_upper=8
G07S_KIND kind=exact ok=27904 errors=0 p95_ms_upper=3
G07S_KIND kind=support ok=27906 errors=0 p95_ms_upper=5
G07S_KIND kind=scan ok=22319 errors=0 p95_ms_upper=2
G07S_KIND kind=relation ok=5579 errors=0 p95_ms_upper=68
G07S_SOAK seconds=600.103 ok=111611 errors=0 ops_s=185.99 hot=78093 warm=22354 cold=11164 warmup=60 pool_active_peak=8 pool_wait_peak=0 types={}
G07S_LEDGER http=111671 expected=83749 matched=83749 unexpected=0 missing=0 events=167498
G07S_AUDIT events=167498 gaps=0 bytes=83419136 indexes=31555584
G07S_FINAL db_bytes=2326158359 free_bytes=37038686208 active_connections=0
```
