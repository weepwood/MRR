# `mr_statistics` 统计数据导入

本文对应整理后的统计 CSV：

```csv
bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate,brxh
```

新增或实际更新 `mr_statistics` 时，数据库触发器负责同步 `mr_archive` 和处理 `archive_id`。相同内容重放不会补挂历史记录。不要在 CSV 中自行提供 `id` 或 `archive_id`。

## 字段映射

| CSV 列 | 目标列 | 处理规则 |
| --- | --- | --- |
| `bah` | `bah` | 只去除首尾空格，不补零 |
| `cid` | `cid` | 设备 ID |
| `openerno` | `openerno` | 操作人编号 |
| `date` | `date` | 转为 `YYYY-MM-DD` 文本 |
| `type` | `type` | 空值写为 `未扫描` |
| `pages` | `pages` | 空值允许为 `NULL`，非空时必须为非负整数 |
| `sjh` | `sjh` | 上架号；空字符串转 `NULL`，非空值应一对一 |
| `patientname` | `patientname` | 病人姓名 |
| `inpatientdepartment` | `inpatientdepartment` | 住院科室 |
| `patientid` | `patientid` | 病人 ID |
| `dischargedate` | `dischargedate` | 转为 `YYYY-MM-DD` 文本 |
| `brxh` | 不导入 | 当前 `mr_statistics` 没有该列；不要因多一列造成错位 |

## 导入顺序

推荐在 `mr_scan` 和装箱数据之前导入本表：

1. 导入 `mr_patient`。
2. 导入 `mr_statistics`，建立 `mr_archive` 主档。
3. 导入 `mr_archive_box_record`。
4. 小批扫描通过数据交换中心处理。历史大批量扫描单独走普查、复核和恢复演练。

## 导入前检查

```sql
SELECT column_name, data_type
FROM information_schema.columns
WHERE table_schema = 'app'
  AND table_name = 'mr_statistics'
ORDER BY ordinal_position;

SELECT tgname, tgenabled
FROM pg_trigger
WHERE tgrelid = 'app.mr_statistics'::regclass
  AND NOT tgisinternal;
```

应存在 `trg_mr_statistics_sync_archive`。如果触发器缺失，应先修复 Flyway 迁移，不能继续生产导入。

## 数据交换中心导入

原直接写表脚本会绕过应用的权限复核、跨表事务锁、冲突检查和缓存失效。已保存该脚本的现场请停用旧副本，保留历史执行证据。不要通过修改旧 Flyway 迁移或关闭触发器处理冲突。

1. 使用具备 `record:edit` 的账号，进入数据交换中心，选择统计数据导入，按模板整理后先预演。单文件上限 50 MiB、10 万行。
2. 对同一上架号的多条历史登记、上架号别名或与主档原始病案号不一致的记录，先核实原始资料。不要自行去掉前导零或任选一行。文件有冲突时整批拒绝。
3. 预演通过后再确认提交，正式写入会重新校验。成功回执的 `matchedRows` 表示按上架号匹配的登记数，兼容字段 `updatedRows` 与其相同。`changedRows` 是其中内容变化的行数，预检为预计值，正式提交由实际更新行数核对。所有导入字段完全相同时跳过数据库更新，避免旧登记再次覆盖已修正的主档内容。未提供上架号的重复登记仍按原规则计入重复数。
4. 登记内容确有变化时旧同步触发器仍会更新主档兼容字段。发现错误归属时暂停后续批次，按原工单核实，禁止用旧文件覆盖恢复。

### 处理“统计同步将覆盖主档已有差异”

对有上架号的登记，预演和提交都会检查同步可能改写的九个字段。比如只改登记页数，旧文件中的姓名也会随触发器同步。如果主档姓名已经更正，整批将被拒绝。按提示行号回到受控系统核对原始材料，不要直接复制主档、删除冲突值或清空字段来通过检查。

| 情形 | 同步检查 |
| --- | --- |
| 首次登记，导入值会替换主档已有的不同值 | 拒绝整批，先复核来源 |
| 既有登记，主档与旧登记不一致，导入值仍要替换该主档值 | 拒绝整批，即使此次只想修改其他字段 |
| 旧登记与主档一致，或本次导入值与主档一致 | 该字段通过，仍须通过其他检查 |
| 主档为 NULL，或导入值规范化后为 NULL | 允许补空，导入 NULL 时触发器保留原主档值。类型留空会转成“未扫描”，仍参与检查 |

### 分批核对主档与统计登记

在授权的固定 PostgreSQL 16 副本使用只读账号。以下合成示例按统计登记 ID 分页，上界需根据本次副本事先核定。

```sh
psql -XwqAt -v kind=STATISTICS -v summary=1 -v after_id=-2147483649 -v upper_id=10000 -v batch_size=100 -f mrr-db/diagnostics/archive-source-reconciliation.sql
```

每批 1 至 1000 行。保存副本标识、上界和成功批次的 `lastId`，下一批将其传入 `after_id`。失败从上一成功游标重试。`rows` 为零才结束。跨批使用同一固定副本，避免统计时点混杂。

- `links` 按当前关联状态计数。未关联、孤立、错目标或身份无法确认时，先复核归属。
- `compared` 只统计已关联且当前唯一候选指向同一主档的登记。以登记为单位，同一主档的多条登记分别计数。
- `fields` 输出九个字段各自的匹配、不同、主档空、来源空、双方空和来源无效计数。不会输出患者字段值。差异不代表某一方必然正确，不能作为自动回填依据。

## 导入后校验

1. 逐文件核对预演与提交的新增、匹配、变化、重复和失败数。原样重放一条带上架号的记录应显示匹配 1、变化 0。变化数不再与匹配数相加。旧服务及历史日志的“更新”包含内容相同的登记，不能据此推算统计表或主档改写量。
2. 在导入后的固定副本上按上述步骤分批核对。每批关联状态计数之和应等于 `rows`，每个字段的状态计数之和应等于 `compared`。游标大于上界时检查参数，不能按空页结案。
3. 发现错挂或计数不符时暂停后续批次，保留批次号、游标和汇总数供复核。不要将患者明细写入日志或工单。

`mr_statistics.type` 是业务文本，图片分类的数值范围属于 `mr_scan.btype`，不要混用两套类型字段。
