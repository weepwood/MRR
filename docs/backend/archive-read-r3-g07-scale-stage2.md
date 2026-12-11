# G07 阶梯规模隔离验证第二阶段

2026-12-12（本机日志日期）；工具提交 `b0477af2`，基线 `4c3375f9`。执行 `python3 scripts/local_backend_verify.py --scope r3-scale-stage2`，退出0；Java单测16/16、PG16规模集成1/1（包含两档全部断言）、Runner 8/8，Maven 08:19、规模实验486.7s。临时集群停止、数据目录清理；原始证据 `/tmp/mrr-g07-stage2-run.exit`、`/tmp/mrr-g07-stage2-run.log`、`/tmp/mrr-it-4khiiu6u/maven.log`。无生产数据/写入、部署、发布或main合并。

## 方法与容量边界

沿用第一阶段真实迁移、索引、服务、逐批1万合成插入及ANALYZE；Mac 10核/16GiB、Java21、PG16，Hikari池10、shared_buffers=128MB、work_mem=4MB、max_connections=100。启动可用37.67GiB，基础档需32GiB；预留20GiB、增量每百万主档预算4GiB，每批前检查余量。3M档后32.28GiB>扩展所需28GiB，故继续至本次代码硬上限5M/15M；最终29.37GiB。不是硬件最大容量，未试图耗尽磁盘。每主档3扫描（2活跃、1失活），80%低号/20%高号，患者10%、统计20%、装箱5%；统计实际60万/100万，不冒充医院约20万的分布；缺大病案及多源冲突代表性。

每类10次预热、100次单线程，固定种子、半热点半全域随机，页50；50线程每线程60次、三类各1000次/档（共6000次），含借池、服务及断言，短突发非稳态SLA。无HTTP/JWT、序列化及审计写入；未控制OS/PG冷缓存。计划为中部ID单点，探针不是完整关系候选SQL。无生产索引修改。

| 主档/扫描/统计 | 增量生成秒 | 数据库GiB | 单线程列表P50/P95/P99 ms | 精确 | 关系 |
|---|---:|---:|---|---|---|
| 300万/900万/60万 | 293.854 | 4.287 | 2.851/2.972/3.025 | 0.642/0.797/0.866 | 1.519/3.508/4.568 |
| 500万/1500万/100万 | 177.746 | 7.124 | 2.602/2.788/2.797 | 0.473/0.647/0.780 | 1.709/3.387/3.601 |

| 主档 | 并发成功/尝试 | ops/s | 混合P50/P95 ms | 列表P95/P99 | 精确P95/P99 | 关系P95/P99 |
|---|---:|---:|---|---|---|---|
| 300万 | 3000/3000 | 2960.70 | 5.697/54.777 | 55.923/94.477 | 53.778/83.252 | 55.591/95.227 |
| 500万 | 3000/3000 | 3777.60 | 3.824/50.389 | 53.615/96.104 | 47.883/81.902 | 49.187/89.003 |

两档错误0；短突发墙钟1.013/0.794s，不与长期吞吐直接比较，也不据此声称规模增长会提高速度。

## 关系表及索引体积（字节）

| 主档规模 | 表 | 行数 | heap | 索引 | total |
|---|---|---:|---:|---:|---:|
| 3000000 | mr_archive | 3000000 | 251174912 | 743710720 | 994983936 |
| 3000000 | mr_patient | 300000 | 22970368 | 37142528 | 60153856 |
| 3000000 | mr_statistics | 600000 | 45940736 | 103292928 | 149282816 |
| 3000000 | mr_scan | 9000000 | 1053261824 | 2286657536 | 3340238848 |
| 3000000 | mr_archive_box_record | 150000 | 16384000 | 28491776 | 44916736 |
| 5000000 | mr_archive | 5000000 | 410886144 | 1238523904 | 1649557504 |
| 5000000 | mr_patient | 500000 | 38281216 | 61833216 | 100163584 |
| 5000000 | mr_statistics | 1000000 | 76562432 | 169910272 | 246530048 |
| 5000000 | mr_scan | 15000000 | 1755430912 | 3808755712 | 5564694528 |
| 5000000 | mr_archive_box_record | 250000 | 27312128 | 47316992 | 74670080 |

五表索引合计：3000000主档：3199295488字节（2.980GiB）；5000000主档：5326340096字节（4.961GiB）。此为五表索引和，不是全库全部索引。

## EXPLAIN ANALYZE BUFFERS

| 主档 | 查询 | ms | 根节点 shared hit/read | 可见索引 |
|---|---|---:|---|---|
| 3000000 | page | 1.372 | 411/11 | idx_mr_archive_bah_match_key, idx_mr_archive_sjh_match_key, mr_archive_pkey |
| 3000000 | exact | 0.135 | 11/4 | idx_mr_archive_bah_match_key, idx_mr_archive_sjh_match_key, mr_archive_pkey, ux_mr_patient_archive_id |
| 3000000 | statistics | 5.164 | 167/49 | idx_mr_archive_bah_match_key, idx_mr_archive_sjh_match_key, idx_mr_statistics_archive_id, mr_archive_pkey |
| 3000000 | scan_probe | 0.029 | 0/6 | idx_mr_scan_archive_pages |
| 3000000 | box_probe | 0.005 | 4/0 | idx_archive_box_record_archive_id |
| 3000000 | key_probe | 0.005 | 4/0 | idx_mr_archive_sjh_match_key |
| 5000000 | page | 1.41 | 411/11 | idx_mr_archive_bah_match_key, idx_mr_archive_sjh_match_key, mr_archive_pkey |
| 5000000 | exact | 0.348 | 11/4 | idx_mr_archive_bah_match_key, idx_mr_archive_sjh_match_key, mr_archive_pkey, ux_mr_patient_archive_id |
| 5000000 | statistics | 5.417 | 96/29 | idx_mr_archive_bah_match_key, idx_mr_archive_sjh_match_key, idx_mr_statistics_archive_id, mr_archive_pkey |
| 5000000 | scan_probe | 0.679 | 0/6 | idx_mr_scan_archive_pages |
| 5000000 | box_probe | 0.004 | 4/0 | idx_archive_box_record_archive_id |
| 5000000 | key_probe | 0.004 | 4/0 | idx_mr_archive_sjh_match_key |

## 结论

G07第二阶段隔离规模子项通过，正式G07仍NO-GO。1500万扫描仅为三千万的一半；3000万代表性合成数据、可控冷盘、长稳态、HTTP+审计、连接池/锁竞争及Windows现场、批准性能预算仍待。保留D1–D8与正式写入冻结，不外推代替验收。

## 原始逐索引体积

```text
G07_STAGE2_PREFLIGHT free_bytes=40447217664 required_bytes=34359738368 reserve_bytes=21474836480 max_master=5000000 max_scan=15000000
G07_DATABASE n=3000000 bytes=4602960919
G07_INDEX_SIZE n=3000000 table=mr_archive index=idx_mr_archive_bah bytes=72572928
G07_INDEX_SIZE n=3000000 table=mr_archive index=idx_mr_archive_bah_match_key bytes=72572928
G07_INDEX_SIZE n=3000000 table=mr_archive index=idx_mr_archive_migration_sjh_desc bytes=169893888
G07_INDEX_SIZE n=3000000 table=mr_archive index=idx_mr_archive_patient_id bytes=8192
G07_INDEX_SIZE n=3000000 table=mr_archive index=idx_mr_archive_sjh_match_key bytes=133062656
G07_INDEX_SIZE n=3000000 table=mr_archive index=mr_archive_pkey bytes=133193728
G07_INDEX_SIZE n=3000000 table=mr_archive index=uq_mr_archive_source_statistics bytes=29212672
G07_INDEX_SIZE n=3000000 table=mr_archive index=ux_mr_archive_sjh bytes=133193728
G07_INDEX_SIZE n=3000000 table=mr_archive_box_record index=idx_archive_box_bah_match_key bytes=4751360
G07_INDEX_SIZE n=3000000 table=mr_archive_box_record index=idx_archive_box_record_archive_id bytes=3391488
G07_INDEX_SIZE n=3000000 table=mr_archive_box_record index=idx_archive_box_record_bah bytes=4751360
G07_INDEX_SIZE n=3000000 table=mr_archive_box_record index=idx_archive_box_record_box_no bytes=991232
G07_INDEX_SIZE n=3000000 table=mr_archive_box_record index=idx_archive_box_record_expected_box_no bytes=983040
G07_INDEX_SIZE n=3000000 table=mr_archive_box_record index=idx_archive_box_record_status bytes=983040
G07_INDEX_SIZE n=3000000 table=mr_archive_box_record index=idx_archive_box_record_updated_at bytes=2465792
G07_INDEX_SIZE n=3000000 table=mr_archive_box_record index=idx_archive_box_sjh_match_key bytes=3391488
G07_INDEX_SIZE n=3000000 table=mr_archive_box_record index=mr_archive_box_record_pkey bytes=3391488
G07_INDEX_SIZE n=3000000 table=mr_archive_box_record index=mr_archive_box_record_sjh_key bytes=3391488
G07_INDEX_SIZE n=3000000 table=mr_patient index=idx_mr_patient_bah bytes=7462912
G07_INDEX_SIZE n=3000000 table=mr_patient index=idx_mr_patient_bah_match_key bytes=7462912
G07_INDEX_SIZE n=3000000 table=mr_patient index=idx_mr_patient_idcard bytes=1941504
G07_INDEX_SIZE n=3000000 table=mr_patient index=idx_mr_patient_sjh_match_key bytes=6758400
G07_INDEX_SIZE n=3000000 table=mr_patient index=mr_patient_pkey bytes=6758400
G07_INDEX_SIZE n=3000000 table=mr_patient index=ux_mr_patient_archive_id bytes=6758400
G07_INDEX_SIZE n=3000000 table=mr_scan index=idx_mr_scan_archive_pages bytes=376569856
G07_INDEX_SIZE n=3000000 table=mr_scan index=idx_mr_scan_bah bytes=182181888
G07_INDEX_SIZE n=3000000 table=mr_scan index=idx_mr_scan_bah_cover bytes=478511104
G07_INDEX_SIZE n=3000000 table=mr_scan index=idx_mr_scan_brxh bytes=57999360
G07_INDEX_SIZE n=3000000 table=mr_scan index=idx_mr_scan_folder_filename bytes=57999360
G07_INDEX_SIZE n=3000000 table=mr_scan index=idx_mr_scan_folder_id bytes=283885568
G07_INDEX_SIZE n=3000000 table=mr_scan index=idx_mr_scan_migration_status bytes=58400768
G07_INDEX_SIZE n=3000000 table=mr_scan index=idx_mr_scan_oss_url bytes=8192
G07_INDEX_SIZE n=3000000 table=mr_scan index=idx_mr_scan_pending_folder_id bytes=189267968
G07_INDEX_SIZE n=3000000 table=mr_scan index=idx_mr_scan_pending_id bytes=134791168
G07_INDEX_SIZE n=3000000 table=mr_scan index=idx_mr_scan_sjh bytes=206848000
G07_INDEX_SIZE n=3000000 table=mr_scan index=idx_mr_scan_source_node bytes=8192
G07_INDEX_SIZE n=3000000 table=mr_scan index=idx_mr_scan_source_type bytes=57999360
G07_INDEX_SIZE n=3000000 table=mr_scan index=idx_ocr_unclassified_archive bytes=8192
G07_INDEX_SIZE n=3000000 table=mr_scan index=idx_ocr_unclassified_id bytes=8192
G07_INDEX_SIZE n=3000000 table=mr_scan index=mr_scan_pkey bytes=202170368
G07_INDEX_SIZE n=3000000 table=mr_statistics index=idx_mr_statistics_archive_id bytes=13500416
G07_INDEX_SIZE n=3000000 table=mr_statistics index=idx_mr_statistics_bah bytes=8839168
G07_INDEX_SIZE n=3000000 table=mr_statistics index=idx_mr_statistics_bah_match_key bytes=8839168
G07_INDEX_SIZE n=3000000 table=mr_statistics index=idx_mr_statistics_date bytes=3883008
G07_INDEX_SIZE n=3000000 table=mr_statistics index=idx_mr_statistics_date_normalized bytes=3883008
G07_INDEX_SIZE n=3000000 table=mr_statistics index=idx_mr_statistics_dischargedate bytes=3883008
G07_INDEX_SIZE n=3000000 table=mr_statistics index=idx_mr_statistics_inpatientdepartment bytes=3883008
G07_INDEX_SIZE n=3000000 table=mr_statistics index=idx_mr_statistics_keyword_trgm bytes=4407296
G07_INDEX_SIZE n=3000000 table=mr_statistics index=idx_mr_statistics_patientid bytes=3883008
G07_INDEX_SIZE n=3000000 table=mr_statistics index=idx_mr_statistics_patientname bytes=3883008
G07_INDEX_SIZE n=3000000 table=mr_statistics index=idx_mr_statistics_sjh bytes=13500416
G07_INDEX_SIZE n=3000000 table=mr_statistics index=idx_mr_statistics_sjh_match_key bytes=13500416
G07_INDEX_SIZE n=3000000 table=mr_statistics index=idx_mr_statistics_type bytes=3883008
G07_INDEX_SIZE n=3000000 table=mr_statistics index=mr_statistics_pkey bytes=13500416
G07_STAGE_COMPLETE n=3000000 free_bytes=34654658560
G07_STAGE2_EXTENSION from=3000000 to=5000000 free_bytes=34654658560 required_bytes=30064771072
G07_DATABASE n=5000000 bytes=7649000471
G07_INDEX_SIZE n=5000000 table=mr_archive index=idx_mr_archive_bah bytes=119988224
G07_INDEX_SIZE n=5000000 table=mr_archive index=idx_mr_archive_bah_match_key bytes=119988224
G07_INDEX_SIZE n=5000000 table=mr_archive index=idx_mr_archive_migration_sjh_desc bytes=283140096
G07_INDEX_SIZE n=5000000 table=mr_archive index=idx_mr_archive_patient_id bytes=8192
G07_INDEX_SIZE n=5000000 table=mr_archive index=idx_mr_archive_sjh_match_key bytes=221741056
G07_INDEX_SIZE n=5000000 table=mr_archive index=mr_archive_pkey bytes=221978624
G07_INDEX_SIZE n=5000000 table=mr_archive index=uq_mr_archive_source_statistics bytes=49700864
G07_INDEX_SIZE n=5000000 table=mr_archive index=ux_mr_archive_sjh bytes=221978624
G07_INDEX_SIZE n=5000000 table=mr_archive_box_record index=idx_archive_box_bah_match_key bytes=7905280
G07_INDEX_SIZE n=5000000 table=mr_archive_box_record index=idx_archive_box_record_archive_id bytes=5627904
G07_INDEX_SIZE n=5000000 table=mr_archive_box_record index=idx_archive_box_record_bah bytes=7905280
G07_INDEX_SIZE n=5000000 table=mr_archive_box_record index=idx_archive_box_record_box_no bytes=1630208
G07_INDEX_SIZE n=5000000 table=mr_archive_box_record index=idx_archive_box_record_expected_box_no bytes=1622016
G07_INDEX_SIZE n=5000000 table=mr_archive_box_record index=idx_archive_box_record_status bytes=1622016
G07_INDEX_SIZE n=5000000 table=mr_archive_box_record index=idx_archive_box_record_updated_at bytes=4120576
G07_INDEX_SIZE n=5000000 table=mr_archive_box_record index=idx_archive_box_sjh_match_key bytes=5627904
G07_INDEX_SIZE n=5000000 table=mr_archive_box_record index=mr_archive_box_record_pkey bytes=5627904
G07_INDEX_SIZE n=5000000 table=mr_archive_box_record index=mr_archive_box_record_sjh_key bytes=5627904
G07_INDEX_SIZE n=5000000 table=mr_patient index=idx_mr_patient_bah bytes=12410880
G07_INDEX_SIZE n=5000000 table=mr_patient index=idx_mr_patient_bah_match_key bytes=12410880
G07_INDEX_SIZE n=5000000 table=mr_patient index=idx_mr_patient_idcard bytes=3244032
G07_INDEX_SIZE n=5000000 table=mr_patient index=idx_mr_patient_sjh_match_key bytes=11255808
G07_INDEX_SIZE n=5000000 table=mr_patient index=mr_patient_pkey bytes=11255808
G07_INDEX_SIZE n=5000000 table=mr_patient index=ux_mr_patient_archive_id bytes=11255808
G07_INDEX_SIZE n=5000000 table=mr_scan index=idx_mr_scan_archive_pages bytes=628121600
G07_INDEX_SIZE n=5000000 table=mr_scan index=idx_mr_scan_bah bytes=302915584
G07_INDEX_SIZE n=5000000 table=mr_scan index=idx_mr_scan_bah_cover bytes=798212096
G07_INDEX_SIZE n=5000000 table=mr_scan index=idx_mr_scan_brxh bytes=96649216
G07_INDEX_SIZE n=5000000 table=mr_scan index=idx_mr_scan_folder_filename bytes=96649216
G07_INDEX_SIZE n=5000000 table=mr_scan index=idx_mr_scan_folder_id bytes=473137152
G07_INDEX_SIZE n=5000000 table=mr_scan index=idx_mr_scan_migration_status bytes=97304576
G07_INDEX_SIZE n=5000000 table=mr_scan index=idx_mr_scan_oss_url bytes=8192
G07_INDEX_SIZE n=5000000 table=mr_scan index=idx_mr_scan_pending_folder_id bytes=315432960
G07_INDEX_SIZE n=5000000 table=mr_scan index=idx_mr_scan_pending_id bytes=224632832
G07_INDEX_SIZE n=5000000 table=mr_scan index=idx_mr_scan_sjh bytes=342081536
G07_INDEX_SIZE n=5000000 table=mr_scan index=idx_mr_scan_source_node bytes=8192
G07_INDEX_SIZE n=5000000 table=mr_scan index=idx_mr_scan_source_type bytes=96649216
G07_INDEX_SIZE n=5000000 table=mr_scan index=idx_ocr_unclassified_archive bytes=8192
G07_INDEX_SIZE n=5000000 table=mr_scan index=idx_ocr_unclassified_id bytes=8192
G07_INDEX_SIZE n=5000000 table=mr_scan index=mr_scan_pkey bytes=336936960
G07_INDEX_SIZE n=5000000 table=mr_statistics index=idx_mr_statistics_archive_id bytes=22487040
G07_INDEX_SIZE n=5000000 table=mr_statistics index=idx_mr_statistics_bah bytes=14721024
G07_INDEX_SIZE n=5000000 table=mr_statistics index=idx_mr_statistics_bah_match_key bytes=14721024
G07_INDEX_SIZE n=5000000 table=mr_statistics index=idx_mr_statistics_date bytes=6463488
G07_INDEX_SIZE n=5000000 table=mr_statistics index=idx_mr_statistics_date_normalized bytes=6463488
G07_INDEX_SIZE n=5000000 table=mr_statistics index=idx_mr_statistics_dischargedate bytes=6463488
G07_INDEX_SIZE n=5000000 table=mr_statistics index=idx_mr_statistics_inpatientdepartment bytes=6463488
G07_INDEX_SIZE n=5000000 table=mr_statistics index=idx_mr_statistics_keyword_trgm bytes=5251072
G07_INDEX_SIZE n=5000000 table=mr_statistics index=idx_mr_statistics_patientid bytes=6463488
G07_INDEX_SIZE n=5000000 table=mr_statistics index=idx_mr_statistics_patientname bytes=6463488
G07_INDEX_SIZE n=5000000 table=mr_statistics index=idx_mr_statistics_sjh bytes=22487040
G07_INDEX_SIZE n=5000000 table=mr_statistics index=idx_mr_statistics_sjh_match_key bytes=22487040
G07_INDEX_SIZE n=5000000 table=mr_statistics index=idx_mr_statistics_type bytes=6463488
G07_INDEX_SIZE n=5000000 table=mr_statistics index=mr_statistics_pkey bytes=22487040
G07_STAGE_COMPLETE n=5000000 free_bytes=31532756992
```
