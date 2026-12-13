# G07 阶梯规模隔离验证第一阶段

2026-12-11；工具提交 `c8a9247a`。仅原生PG16临时新集群，Java21，Mac 10核/16GiB，初始可用磁盘约39GiB；shared_buffers=128MB、work_mem=4MB、max_connections=100、Hikari最大10连接。执行 `python3 scripts/local_backend_verify.py --scope r3-scale`；PID79478退出0，墙钟98.69s，Java单测16/16、规模集成1/1，实验内各数据行数与查询结果均断言。隔离集群已停止且数据目录清理，原始证据 /tmp/mrr-g07.kOfd6y/verify.exit、/tmp/mrr-it-gniwbib3/maven.log。

## 数据与方法

逐批1万插入、真实迁移/索引/触发器保留；80%低号、20%高号（共享BAH、不同SJH）；每主档3扫描（2活跃、1失活），10%患者、20%统计、5%装箱。无真实病案，无历史多源冲突/大病案分布；不是生产数据模型比例承诺。每种查询每阶梯10次预热+100次单线程，半数前1000热点、半数全域均匀随机，固定种子；页50、固定upper。精确读取调用真实服务+授权RR事务；列表与关系候选调用实际服务。并发混合等比例三查询，每worker12次，10/50线程共120/600，计时包含借连接、业务、返回断言；短时突发不是稳态压测。仅后端服务，无HTTP/JWT/响应序列化/医疗审计写入。索引统计为累计计数含生成、ANALYZE及负载，非单查询专属命中率。未控制OS/PG冷缓存。EXPLAIN在预热前取单一中部ID，scan/box/key为访问路径探针而非完整候选SQL，统计函数计划内部部分不透明。

| 主档/扫描/统计 | 增量生成秒 | 数据库MiB | 分页P50/P95/P99 ms | 精确P50/P95/P99 ms | 关系P50/P95/P99 ms |
|---|---:|---:|---|---|---|
| 10万/30万/2万 | 5.970 | 163.65 | 2.115/2.376/2.610 | 0.575/0.740/0.895 | 1.238/2.822/4.736 |
| 100万/300万/20万 | 69.636 | 1484.26 | 2.942/3.681/4.034 | 0.385/0.588/0.724 | 1.776/5.000/6.712 |

| 主档 | 并发 | 成功/尝试 | ops/s | P50/P95 ms |
|---|---:|---:|---:|---|
| 10万 | 10 | 120/120 | 1023.68 | 8.630/15.391 |
| 10万 | 50 | 600/600 | 2020.70 | 7.659/67.253 |
| 100万 | 10 | 120/120 | 1269.51 | 6.242/16.662 |
| 100万 | 50 | 600/600 | 2458.09 | 4.783/79.908 |

## 查询计划（实际执行时间与根节点shared blocks）

| 主档 | 查询 | ms | hit/read | 可见索引 |
|---|---|---:|---|---|
| 100000 | page | 1.513 | 440/2 | idx_mr_archive_bah_match_key, idx_mr_archive_sjh_match_key, mr_archive_pkey |
| 100000 | exact | 0.151 | 18/0 | idx_mr_archive_bah_match_key, idx_mr_archive_sjh_match_key, mr_archive_pkey, ux_mr_patient_archive_id |
| 100000 | statistics | 4.633 | 192/17 | idx_mr_archive_bah_match_key, idx_mr_archive_sjh_match_key, idx_mr_statistics_archive_id, mr_archive_pkey |
| 100000 | scan_probe | 0.009 | 6/0 | idx_mr_scan_archive_pages |
| 100000 | box_probe | 0.004 | 3/0 | idx_archive_box_record_archive_id |
| 100000 | key_probe | 0.006 | 6/0 | idx_mr_archive_sjh_match_key |
| 1000000 | page | 1.347 | 414/8 | idx_mr_archive_bah_match_key, idx_mr_archive_sjh_match_key, mr_archive_pkey |
| 1000000 | exact | 0.3 | 13/1 | idx_mr_archive_bah_match_key, idx_mr_archive_sjh_match_key, mr_archive_pkey, ux_mr_patient_archive_id |
| 1000000 | statistics | 5.716 | 122/13 | idx_mr_archive_bah_match_key, idx_mr_archive_sjh_match_key, idx_mr_statistics_archive_id, mr_archive_pkey |
| 1000000 | scan_probe | 0.315 | 1/5 | idx_mr_scan_archive_pages |
| 1000000 | box_probe | 0.003 | 3/0 | idx_archive_box_record_archive_id |
| 1000000 | key_probe | 0.004 | 4/0 | idx_mr_archive_sjh_match_key |

## 瓶颈与三千万扫描规模外推（未实测）

- 百万阶梯共计生成75.606s（不含ANALYZE）；按最近90万主档/270万扫描增量斜率，生成3000万扫描约13分钟量级，不含建索引、分析、备份、争用及冷缓存，不能作为承诺。扫描表300万行总1,112,940,544字节、索引761,724,928字节（68.4%）；线性外推3000万扫描约10.36GiB，其中索引7.09GiB。真实字段宽度、TOAST、膨胀、WAL和维护空间可能明显增大。若沿用本实验3扫描/主档比例，1000万主档+3000万扫描会额外生成200万统计而非医院约20万；全库约14.5GiB仅为该比例线性估计，不能混同正式目标。若统计维持20万则另设计固定统计规模、宽字段和热点/冷数据分布。
- 查询延迟没有随10倍行数线性增加；主键/规范编号表达式索引路径均可见。关系P95从2.822到5.000ms；统计候选预演单点5.716ms，需拆分内部函数成本；scan probe出现5读块、0.315ms，冷数据风险明显。50并发的P95约80ms，固定10池下存在排队/调度与I/O混合影响，尚未分离借连接时间；吞吐2458/s仅244ms短突发，不是持续SLA。
- 不盲目增大池或加索引。优先测已有扫描复合索引对活跃过滤的选择性；对照候选部分覆盖索引(archive_id) INCLUDE(bah,sjh) WHERE uploadflag<>0 AND archive_id IS NOT NULL，评估页读、写放大、空间及1001上限；统计预演优化需保留候选冲突语义；不修改生产索引。推荐下一阶段独立NVMe测试盘至少100GiB空闲、32GiB RAM/8–16核作为起点（不是已验证最低规格）；采用代表性字段宽度后重新预检，留WAL/临时空间/维护和系统余量。当前39GiB空间不继续盲目上探：百万阶段末可用36.9GiB，现有实验单独的WAL/数据目录曾观察约2.6GiB，不是峰值采样。
- G07第一阶段隔离子项通过；完整门禁未关闭：3000万扫描、真实比例/大病案/碰撞/混合缺失、可控冷缓存、长稳态、连接借用分解、审计+HTTP压力、锁竞争、实际Windows环境、阈值及硬件验收仍待。没有发布、生产写入、部署或main合并。

## 原始数值摘录（非完整执行计划）

```text
G07_ENV pool=10 shared_buffers=128MB max_connections=100 work_mem=4MB
G07_GENERATE n=100000 delta=100000 seconds=5.970
G07_TABLE n=100000 name=mr_archive rows=100000 heap=9494528 indexes=27541504 total=37068800
G07_TABLE n=100000 name=mr_patient rows=10000 heap=770048 indexes=1359872 total=2162688
G07_TABLE n=100000 name=mr_statistics rows=20000 heap=1531904 indexes=4104192 total=5668864
G07_TABLE n=100000 name=mr_scan rows=300000 heap=35110912 indexes=76644352 total=111796224
G07_TABLE n=100000 name=mr_archive_box_record rows=5000 heap=548864 indexes=1122304 total=1703936
G07_DATABASE n=100000 bytes=171596823
G07_LATENCY n=100000 work=page samples=100 p50_ms=2.115 p95_ms=2.376 p99_ms=2.610
G07_LATENCY n=100000 work=exact samples=100 p50_ms=0.575 p95_ms=0.740 p99_ms=0.895
G07_LATENCY n=100000 work=relations samples=100 p50_ms=1.238 p95_ms=2.822 p99_ms=4.736
G07_CONCURRENT n=100000 workers=10 attempts=120 success=120 errors=0 types=[] seconds=0.117 ops_s=1023.68 p50_ms=8.630 p95_ms=15.391
G07_CONCURRENT n=100000 workers=50 attempts=600 success=600 errors=0 types=[] seconds=0.297 ops_s=2020.70 p50_ms=7.659 p95_ms=67.253
G07_INDEX_STATS n=100000 [{relname=mr_archive, indexrelname=idx_mr_archive_bah_match_key, idx_scan=8566, idx_tup_read=6792, idx_tup_fetch=6792}, {relname=mr_archive, indexrelname=idx_mr_archive_sjh_match_key, idx_scan=8567, idx_tup_read=10054, idx_tup_fetch=8567}, {relname=mr_archive, indexrelname=mr_archive_pkey, idx_scan=656342, idx_tup_read=1250623, idx_tup_fetch=664052}, {relname=mr_archive, indexrelname=ux_mr_archive_sjh, idx_scan=5000, idx_tup_read=10000, idx_tup_fetch=5000}, {relname=mr_archive_box_record, indexrelname=idx_archive_box_bah_match_key, idx_scan=39, idx_tup_read=0, idx_tup_fetch=0}, {relname=mr_archive_box_record, indexrelname=idx_archive_box_record_archive_id, idx_scan=197, idx_tup_read=22, idx_tup_fetch=22}, {relname=mr_archive_box_record, indexrelname=idx_archive_box_sjh_match_key, idx_scan=39, idx_tup_read=11, idx_tup_fetch=11}, {relname=mr_archive_box_record, indexrelname=mr_archive_box_record_pkey, idx_scan=11, idx_tup_read=11, idx_tup_fetch=11}, {relname=mr_patient, indexrelname=ux_mr_patient_archive_id, idx_scan=307, idx_tup_read=40, idx_tup_fetch=40}, {relname=mr_scan, indexrelname=idx_mr_scan_archive_pages, idx_scan=158, idx_tup_read=474, idx_tup_fetch=474}, {relname=mr_scan, indexrelname=idx_mr_scan_migration_status, idx_scan=1, idx_tup_read=0, idx_tup_fetch=0}, {relname=mr_statistics, indexrelname=idx_mr_statistics_archive_id, idx_scan=197, idx_tup_read=78, idx_tup_fetch=78}, {relname=mr_statistics, indexrelname=idx_mr_statistics_bah_match_key, idx_scan=39, idx_tup_read=0, idx_tup_fetch=0}, {relname=mr_statistics, indexrelname=idx_mr_statistics_sjh_match_key, idx_scan=39, idx_tup_read=39, idx_tup_fetch=39}, {relname=mr_statistics, indexrelname=mr_statistics_pkey, idx_scan=117, idx_tup_read=117, idx_tup_fetch=117}]
G07_STAGE_COMPLETE n=100000 free_bytes=41743781888
G07_GENERATE n=1000000 delta=900000 seconds=69.636
G07_TABLE n=1000000 name=mr_archive rows=1000000 heap=93511680 indexes=248332288 total=341901312
G07_TABLE n=1000000 name=mr_patient rows=100000 heap=7659520 indexes=12460032 total=20160512
G07_TABLE n=1000000 name=mr_statistics rows=200000 heap=15319040 indexes=37535744 total=52895744
G07_TABLE n=1000000 name=mr_scan rows=3000000 heap=351092736 indexes=761724928 total=1112940544
G07_TABLE n=1000000 name=mr_archive_box_record rows=50000 heap=5464064 indexes=9592832 total=15097856
G07_DATABASE n=1000000 bytes=1556364311
G07_LATENCY n=1000000 work=page samples=100 p50_ms=2.942 p95_ms=3.681 p99_ms=4.034
G07_LATENCY n=1000000 work=exact samples=100 p50_ms=0.385 p95_ms=0.588 p99_ms=0.724
G07_LATENCY n=1000000 work=relations samples=100 p50_ms=1.776 p95_ms=5.000 p99_ms=6.712
G07_CONCURRENT n=1000000 workers=10 attempts=120 success=120 errors=0 types=[] seconds=0.095 ops_s=1269.51 p50_ms=6.242 p95_ms=16.662
G07_CONCURRENT n=1000000 workers=50 attempts=600 success=600 errors=0 types=[] seconds=0.244 ops_s=2458.09 p50_ms=4.783 p95_ms=79.908
G07_INDEX_STATS n=1000000 [{relname=mr_archive, indexrelname=idx_mr_archive_bah_match_key, idx_scan=26320, idx_tup_read=20938, idx_tup_fetch=20938}, {relname=mr_archive, indexrelname=idx_mr_archive_sjh_match_key, idx_scan=26322, idx_tup_read=29685, idx_tup_fetch=26322}, {relname=mr_archive, indexrelname=mr_archive_pkey, idx_scan=6555326, idx_tup_read=12426871, idx_tup_fetch=10178776}, {relname=mr_archive, indexrelname=ux_mr_archive_sjh, idx_scan=50000, idx_tup_read=99680, idx_tup_fetch=50000}, {relname=mr_archive_box_record, indexrelname=idx_archive_box_bah_match_key, idx_scan=101, idx_tup_read=0, idx_tup_fetch=0}, {relname=mr_archive_box_record, indexrelname=idx_archive_box_record_archive_id, idx_scan=575, idx_tup_read=52, idx_tup_fetch=52}, {relname=mr_archive_box_record, indexrelname=idx_archive_box_record_status, idx_scan=1, idx_tup_read=50000, idx_tup_fetch=10550}, {relname=mr_archive_box_record, indexrelname=idx_archive_box_sjh_match_key, idx_scan=101, idx_tup_read=26, idx_tup_fetch=26}, {relname=mr_archive_box_record, indexrelname=mr_archive_box_record_pkey, idx_scan=26, idx_tup_read=26, idx_tup_fetch=26}, {relname=mr_patient, indexrelname=ux_mr_patient_archive_id, idx_scan=946, idx_tup_read=106, idx_tup_fetch=106}, {relname=mr_scan, indexrelname=idx_mr_scan_archive_pages, idx_scan=474, idx_tup_read=1422, idx_tup_fetch=1422}, {relname=mr_scan, indexrelname=idx_mr_scan_migration_status, idx_scan=1, idx_tup_read=0, idx_tup_fetch=0}, {relname=mr_statistics, indexrelname=idx_mr_statistics_archive_id, idx_scan=575, idx_tup_read=202, idx_tup_fetch=202}, {relname=mr_statistics, indexrelname=idx_mr_statistics_bah_match_key, idx_scan=101, idx_tup_read=0, idx_tup_fetch=0}, {relname=mr_statistics, indexrelname=idx_mr_statistics_dischargedate, idx_scan=1, idx_tup_read=200000, idx_tup_fetch=4083}, {relname=mr_statistics, indexrelname=idx_mr_statistics_sjh_match_key, idx_scan=101, idx_tup_read=101, idx_tup_fetch=101}, {relname=mr_statistics, indexrelname=mr_statistics_pkey, idx_scan=303, idx_tup_read=303, idx_tup_fetch=303}]
G07_STAGE_COMPLETE n=1000000 free_bytes=39615877120
```
