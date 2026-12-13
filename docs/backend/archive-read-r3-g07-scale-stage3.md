# G07 三千万扫描隔离规模验证第三阶段

2026-12-12（本机日志日期），基线 `4a52a245`，测试工具提交 `b904c1c7`。仅本机原生 PG16 新隔离库及合成数据，无真实病案、生产代码修改、部署、发布或 main 合并。

## 容量与运行结果

执行 `python3 scripts/local_backend_verify.py --scope r3-scale-stage3`，每百万主档预检22.5GiB（20GiB保留+2.5GiB增量预算），每1万主档事务前预检20.5GiB；不足则停止在已提交批次并测量实际规模。初始可用37.64GiB，最后100万批次准入23.67GiB，最终22.21GiB；全部10档准入，未触发停止分支（该分支未实测触发）。1000万主档/3000万扫描完成实际计数，数据生成累计1042.318s。此为达到目标，不是硬件最大值。

首轮生成、ANALYZE、表计数和EXPLAIN成功，但列表预热断言失败，Maven17:55、退出1：为保留前900万主档原编号分布，后100万中低号BAH回绕至未使用的1–100万，SJH仍大于1000万，产生80万低号BAH/SJH不一致。原解析器正确返回CODE_CONFLICT。不是生产缺陷，不修改生产解析/索引；保留该批全部合成事实，调整夹具期望为混合冲突场景。明确分页逐行状态，正常精确/关系查询按固定种子重抽冲突目标；另对冲突精确与关系路径各100次及边界2次拒绝断言，证实不可披露。80万为SQL精确计数，拒绝路径为抽样，不宣称全80万逐一查询。

复验仅重启上述已停止的私有合成集群，在离线模式轮换该临时库随机凭据（原runner临时凭据已失效），保持SCRAM及回环监听，用精确路径、所有者、PG16、首次完整计数日志及停止状态核对；测试额外要求合成actor、主档范围、边界夹具、明确replay开关与数据目录一致。未重生成或修补业务行，ANALYZE及读取后再次核对五表计数。复验Maven24.155s，规模集成10.69s，单测16/16，规模集成1/1，失败/错误/跳过0，退出0；Runner8/8、diff检查通过。集群停止、数据目录清理、原始日志保留。**不是一次全程无失败的clean verify**；生成阶段和修正后同库复验构成此次证据。

证据：`/tmp/mrr-g07-stage3-run.{log,exit}`、`/tmp/mrr-g07-stage3-replay.{log,exit}`、`/tmp/mrr-it-2zn5f_5m/maven.log`、`replay-maven.log`；本机临时复验脚本 `/tmp/mrr-g07-stage3-replay.py`（无静态凭据，不入库）。

## 查询口径及结果

Mac 10核/16GiB、Java21、Hikari池10、PG shared_buffers128MB、work_mem4MB、max_connections100。每主档3扫描（2活跃、1失活）、患者10%、统计20%、装箱5%；统计200万而非医院约20万，80万身份冲突属此夹具特有分布。每类10次预热+100次单线程；50线程每人60次，三类各1000次，半前1000热点半全域随机，页50。正常精确及关系查询排除冲突拒绝的廉价路径；列表保留冲突并断言全部50行（前两阶段仅检查首尾），故延迟非严格同负载比较。计时含借连接、服务及断言，不含HTTP/JWT、序列化和医疗审计；重启后未控制OS缓存，不是全冷盘或持续SLA。

| 查询 | 单线程P50/P95/P99 ms | 50并发P50/P95/P99 ms |
|---|---|---|
| 列表 | 3.294/4.193/4.723 | 14.398/54.472/71.594 |
| 精确 | 0.756/1.634/1.878 | 12.830/56.401/75.048 |
| 关系 | 2.154/4.633/5.228 | 5.825/54.761/68.223 |

50并发3000/3000、错误0、混合P50/P95=11.717/55.614ms，墙钟1.124s，2667.99ops/s，仅短突发。

## 存储体积与执行计划

| 表 | 行数 | heap字节 | 索引字节 | 总字节 |
|---|---:|---:|---:|---:|
| mr_archive | 10000000 | 831299584 | 2648670208 | 3480223744 |
| mr_patient | 1000000 | 76562432 | 126935040 | 203554816 |
| mr_statistics | 2000000 | 153124864 | 348889088 | 502087680 |
| mr_scan | 30000000 | 3510861824 | 7435763712 | 10947608576 |
| mr_archive_box_record | 500000 | 54616064 | 97968128 | 152633344 |

全库15299468311字节（14.249GiB），五表索引10658226176字节（9.926GiB），扫描表索引7435763712字节（6.925GiB）。不等同实际影像文件容量。

| 查询探针 | 执行ms | 根节点shared hit/read | 可见索引 |
|---|---:|---|---|
| page | 1.904 | 412/10 | idx_mr_archive_bah_match_key, idx_mr_archive_sjh_match_key, mr_archive_pkey |
| exact | 0.452 | 11/4 | idx_mr_archive_bah_match_key, idx_mr_archive_sjh_match_key, mr_archive_pkey, ux_mr_patient_archive_id |
| statistics | 10.523 | 338/57 | idx_mr_archive_bah_match_key, idx_mr_archive_sjh_match_key, idx_mr_statistics_archive_id, mr_archive_pkey |
| scan_probe | 0.578 | 0/7 | idx_mr_scan_archive_pages |
| box_probe | 0.005 | 4/0 | idx_archive_box_record_archive_id |
| key_probe | 0.005 | 4/0 | idx_mr_archive_sjh_match_key |

中部ID单点计划保留原路径，统计候选10.523ms；探针非全关系服务SQL。正式G07仍NO-GO：三千万行数已实测但真实比例/大病案/多源缺失、可控冷盘、持续负载、HTTP+审计及Windows现场、批准预算仍待；本轮不修改生产索引或启用任何写入。D1–D8及LD正式门禁不变。

## 原始数值摘录

```text
G07_STAGE3_PREFLIGHT free_bytes=40418451456 reserve_bytes=21474836480 step_budget_bytes=2684354560 batch_headroom_bytes=536870912 target_master=10000000 target_scan=30000000
G07_STAGE3_ADMISSION from=0 to=1000000 free_bytes=40418451456 required_bytes=24159191040
G07_GENERATE n=1000000 delta=1000000 seconds=55.655
G07_STAGE3_ADMISSION from=1000000 to=2000000 free_bytes=37724737536 required_bytes=24159191040
G07_GENERATE n=2000000 delta=1000000 seconds=72.198
G07_STAGE3_ADMISSION from=2000000 to=3000000 free_bytes=36142411776 required_bytes=24159191040
G07_GENERATE n=3000000 delta=1000000 seconds=93.975
G07_STAGE3_ADMISSION from=3000000 to=4000000 free_bytes=34611634176 required_bytes=24159191040
G07_GENERATE n=4000000 delta=1000000 seconds=82.351
G07_STAGE3_ADMISSION from=4000000 to=5000000 free_bytes=33069883392 required_bytes=24159191040
G07_GENERATE n=5000000 delta=1000000 seconds=125.176
G07_STAGE3_ADMISSION from=5000000 to=6000000 free_bytes=31492669440 required_bytes=24159191040
G07_GENERATE n=6000000 delta=1000000 seconds=94.338
G07_STAGE3_ADMISSION from=6000000 to=7000000 free_bytes=30033956864 required_bytes=24159191040
G07_GENERATE n=7000000 delta=1000000 seconds=137.496
G07_STAGE3_ADMISSION from=7000000 to=8000000 free_bytes=28438437888 required_bytes=24159191040
G07_GENERATE n=8000000 delta=1000000 seconds=66.366
G07_STAGE3_ADMISSION from=8000000 to=9000000 free_bytes=26868338688 required_bytes=24159191040
G07_GENERATE n=9000000 delta=1000000 seconds=79.908
G07_STAGE3_ADMISSION from=9000000 to=10000000 free_bytes=25414103040 required_bytes=24159191040
G07_GENERATE n=10000000 delta=1000000 seconds=234.855
G07_TABLE n=10000000 name=mr_archive rows=10000000 heap=831299584 indexes=2648670208 total=3480223744
G07_TABLE n=10000000 name=mr_patient rows=1000000 heap=76562432 indexes=126935040 total=203554816
G07_TABLE n=10000000 name=mr_statistics rows=2000000 heap=153124864 indexes=348889088 total=502087680
G07_TABLE n=10000000 name=mr_scan rows=30000000 heap=3510861824 indexes=7435763712 total=10947608576
G07_TABLE n=10000000 name=mr_archive_box_record rows=500000 heap=54616064 indexes=97968128 total=152633344
G07_DATABASE n=10000000 bytes=15299468311
G07_INDEX_SIZE n=10000000 table=mr_archive index=idx_mr_archive_bah bytes=314433536
G07_INDEX_SIZE n=10000000 table=mr_archive index=idx_mr_archive_bah_match_key bytes=314433536
G07_INDEX_SIZE n=10000000 table=mr_archive index=idx_mr_archive_migration_sjh_desc bytes=566272000
G07_INDEX_SIZE n=10000000 table=mr_archive index=idx_mr_archive_patient_id bytes=8192
G07_INDEX_SIZE n=10000000 table=mr_archive index=idx_mr_archive_sjh_match_key bytes=455458816
G07_INDEX_SIZE n=10000000 table=mr_archive index=mr_archive_pkey bytes=443932672
G07_INDEX_SIZE n=10000000 table=mr_archive index=uq_mr_archive_source_statistics bytes=98230272
G07_INDEX_SIZE n=10000000 table=mr_archive index=ux_mr_archive_sjh bytes=455901184
G07_INDEX_SIZE n=10000000 table=mr_archive_box_record index=idx_archive_box_bah_match_key bytes=15785984
G07_INDEX_SIZE n=10000000 table=mr_archive_box_record index=idx_archive_box_record_archive_id bytes=11255808
G07_INDEX_SIZE n=10000000 table=mr_archive_box_record index=idx_archive_box_record_bah bytes=15785984
G07_INDEX_SIZE n=10000000 table=mr_archive_box_record index=idx_archive_box_record_box_no bytes=3268608
G07_INDEX_SIZE n=10000000 table=mr_archive_box_record index=idx_archive_box_record_expected_box_no bytes=3244032
G07_INDEX_SIZE n=10000000 table=mr_archive_box_record index=idx_archive_box_record_status bytes=3244032
G07_INDEX_SIZE n=10000000 table=mr_archive_box_record index=idx_archive_box_record_updated_at bytes=8241152
G07_INDEX_SIZE n=10000000 table=mr_archive_box_record index=idx_archive_box_sjh_match_key bytes=12943360
G07_INDEX_SIZE n=10000000 table=mr_archive_box_record index=mr_archive_box_record_pkey bytes=11255808
G07_INDEX_SIZE n=10000000 table=mr_archive_box_record index=mr_archive_box_record_sjh_key bytes=12943360
G07_INDEX_SIZE n=10000000 table=mr_patient index=idx_mr_patient_bah bytes=24813568
G07_INDEX_SIZE n=10000000 table=mr_patient index=idx_mr_patient_bah_match_key bytes=24813568
G07_INDEX_SIZE n=10000000 table=mr_patient index=idx_mr_patient_idcard bytes=6463488
G07_INDEX_SIZE n=10000000 table=mr_patient index=idx_mr_patient_sjh_match_key bytes=25870336
G07_INDEX_SIZE n=10000000 table=mr_patient index=mr_patient_pkey bytes=22487040
G07_INDEX_SIZE n=10000000 table=mr_patient index=ux_mr_patient_archive_id bytes=22487040
G07_INDEX_SIZE n=10000000 table=mr_scan index=idx_mr_scan_archive_pages bytes=1256562688
G07_INDEX_SIZE n=10000000 table=mr_scan index=idx_mr_scan_bah bytes=550584320
G07_INDEX_SIZE n=10000000 table=mr_scan index=idx_mr_scan_bah_cover bytes=1475772416
G07_INDEX_SIZE n=10000000 table=mr_scan index=idx_mr_scan_brxh bytes=193265664
G07_INDEX_SIZE n=10000000 table=mr_scan index=idx_mr_scan_folder_filename bytes=193265664
G07_INDEX_SIZE n=10000000 table=mr_scan index=idx_mr_scan_folder_id bytes=946274304
G07_INDEX_SIZE n=10000000 table=mr_scan index=idx_mr_scan_migration_status bytes=194600960
G07_INDEX_SIZE n=10000000 table=mr_scan index=idx_mr_scan_oss_url bytes=8192
G07_INDEX_SIZE n=10000000 table=mr_scan index=idx_mr_scan_pending_folder_id bytes=630857728
G07_INDEX_SIZE n=10000000 table=mr_scan index=idx_mr_scan_pending_id bytes=449241088
G07_INDEX_SIZE n=10000000 table=mr_scan index=idx_mr_scan_sjh bytes=678182912
G07_INDEX_SIZE n=10000000 table=mr_scan index=idx_mr_scan_source_node bytes=8192
G07_INDEX_SIZE n=10000000 table=mr_scan index=idx_mr_scan_source_type bytes=193265664
G07_INDEX_SIZE n=10000000 table=mr_scan index=idx_ocr_unclassified_archive bytes=8192
G07_INDEX_SIZE n=10000000 table=mr_scan index=idx_ocr_unclassified_id bytes=8192
G07_INDEX_SIZE n=10000000 table=mr_scan index=mr_scan_pkey bytes=673857536
G07_INDEX_SIZE n=10000000 table=mr_statistics index=idx_mr_statistics_archive_id bytes=44941312
G07_INDEX_SIZE n=10000000 table=mr_statistics index=idx_mr_statistics_bah bytes=29425664
G07_INDEX_SIZE n=10000000 table=mr_statistics index=idx_mr_statistics_bah_match_key bytes=29425664
G07_INDEX_SIZE n=10000000 table=mr_statistics index=idx_mr_statistics_date bytes=12902400
G07_INDEX_SIZE n=10000000 table=mr_statistics index=idx_mr_statistics_date_normalized bytes=12902400
G07_INDEX_SIZE n=10000000 table=mr_statistics index=idx_mr_statistics_dischargedate bytes=12902400
G07_INDEX_SIZE n=10000000 table=mr_statistics index=idx_mr_statistics_inpatientdepartment bytes=12902400
G07_INDEX_SIZE n=10000000 table=mr_statistics index=idx_mr_statistics_keyword_trgm bytes=6381568
G07_INDEX_SIZE n=10000000 table=mr_statistics index=idx_mr_statistics_patientid bytes=12902400
G07_INDEX_SIZE n=10000000 table=mr_statistics index=idx_mr_statistics_patientname bytes=12902400
G07_INDEX_SIZE n=10000000 table=mr_statistics index=idx_mr_statistics_sjh bytes=51716096
G07_INDEX_SIZE n=10000000 table=mr_statistics index=idx_mr_statistics_sjh_match_key bytes=51716096
G07_INDEX_SIZE n=10000000 table=mr_statistics index=idx_mr_statistics_type bytes=12902400
G07_INDEX_SIZE n=10000000 table=mr_statistics index=mr_statistics_pkey bytes=44941312
G07_LATENCY n=10000000 work=page samples=100 p50_ms=3.294 p95_ms=4.193 p99_ms=4.723
G07_LATENCY n=10000000 work=exact samples=100 p50_ms=0.756 p95_ms=1.634 p99_ms=1.878
G07_LATENCY n=10000000 work=relations samples=100 p50_ms=2.154 p95_ms=4.633 p99_ms=5.228
G07_CONCURRENT n=10000000 workers=50 attempts=3000 success=3000 errors=0 types=[] seconds=1.124 ops_s=2667.99 p50_ms=11.717 p95_ms=55.614
G07_CONCURRENT_WORK n=10000000 workers=50 work=page samples=1000 p50_ms=14.398 p95_ms=54.472 p99_ms=71.594
G07_CONCURRENT_WORK n=10000000 workers=50 work=exact samples=1000 p50_ms=12.830 p95_ms=56.401 p99_ms=75.048
G07_CONCURRENT_WORK n=10000000 workers=50 work=relations samples=1000 p50_ms=5.825 p95_ms=54.761 p99_ms=68.223
G07_STAGE3_CONFLICT rows=800000 boundary_denials=2 separate_point_pairs=100
G07_STAGE3_RESULT target=10000000 reached=10000000 scans=30000000 full=true free_bytes=23847972864
```
