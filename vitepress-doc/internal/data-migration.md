# 数据导入与迁移

日常导入请走[数据交换中心](../user-guide/data-exchange.md)。文件要求、权限、预检和提交回执见[逐表导入教程](./data-import/)及[统计导入回执](./api.md#统计导入回执)。患者登记与扫描记录的既有归属、分类及迁移信息不能通过直接写表绕过校验。

本页讨论历史数据的大批量迁移评审。下方示例只用于隔离环境演练。涉及病案归属、历史关联回填或正式库写入时，按批准的专项方案执行。

## 基本原则

1. 原始文件只读保留，不直接覆盖。
2. CSV 使用 UTF-8、逗号分隔和明确表头。
3. 先进入临时或 staging 表，再校验并写入正式表。
4. 使用 `COPY`/`\copy` 处理大批量数据，不使用逐行 INSERT。
5. 每批独立记录行数、错误样本和处理时间。
6. 空上架号写入 `NULL`，不生成占位编号。
7. 病案号和上架号保留原始格式，不自动补零。
8. 高位病案号缺少上架号时拒绝自动关联。
9. 正式写入前备份；写入后执行总量、关联和抽样校验。

## 历史文件与字段映射

以下列出旧文件格式，便于按来源逐列核对。上传页面使用当前下载的模板。旧患者表头未包含可选的来源上架号 `sjh`，旧统计文件可能多出应用忽略的 `brxh`。按列位置读入临时表前必须核对列数和顺序。

### `mr_patient`

```csv
brxh,id,bah,name,idcard,ruyuan,admissiontime,department,chuangwei,bingqu,keshicode,bingqucode
```

当前正式表重点使用：

- `id`
- `bah`
- `name`
- `idcard`
- `ruyuan`
- `admissiontime`
- `department`
- `bingqu`
- `chuangwei`

导入转换程序应明确未落库字段，不要静默错列。病区字段使用 `bingqu`，不是 `binqu`。

### `mr_statistics`

```csv
bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate,brxh
```

字段是否可空、类型和冲突处理以当前数据库结构为准。日期建议转换为 ISO 格式后再导入。

### `mr_scan`

常见历史格式：

```csv
sjh,bah,brxh,folder,filename,btype,filesize
```

`mr_scan` 规模可能达到数千万行，必须拆分文件、使用 staging 和集合 SQL，并按主键或文件维护可恢复进度。

### `mr_archive_box_record`

```csv
bah,sjh,box_no,expected_box_no,status,remark
```

装箱记录应先解析目标 `archive_id`。病案号重复且缺少上架号时不得猜测目标病案。

## 隔离环境的迁移演练

```mermaid
flowchart LR
  C[CSV 原始文件] --> V[编码、表头和字段校验]
  V --> T[临时 / staging 表]
  T --> N[清理空格和日期转换]
  N --> R[解析或创建 mr_archive]
  R --> W[集合式写入正式表]
  W --> Q[数量、重复和关联校验]
  Q --> A[归档日志和异常文件]
```

### 1. 文件预检

检查：

- 编码是否为 UTF-8。
- 分隔符是否为逗号。
- 表头是否完整、无重复列。
- 每行列数是否一致。
- 日期是否可转换。
- 页数和类型是否在允许范围。
- `bah/sjh` 是否包含不可见字符。

### 2. 导入临时表

`psql` 示例：

```sql
CREATE TEMP TABLE import_statistics (
  bah text,
  cid text,
  openerno text,
  date_text text,
  type_text text,
  pages_text text,
  sjh text,
  patientname text,
  inpatientdepartment text,
  patientid text,
  dischargedate_text text,
  brxh text
);

\copy import_statistics FROM 'D:/MRR-Data/mr_statistics.csv' WITH (FORMAT csv, HEADER true, ENCODING 'UTF8')
```

Windows 路径建议使用正斜杠。`\copy` 在客户端读取文件；SQL `COPY` 在数据库服务器读取文件，两者路径权限不同。

### 3. 规范化

编号只清理空格：

```sql
NULLIF(btrim(bah), '')
NULLIF(btrim(sjh), '')
```

不要使用 `lpad(..., 8, '0')`。日期使用显式格式转换，无法转换的行先进入异常表。

### 4. 核对病案关联

按对应数据集的规则识别候选，保留原始编号。高位病案号必须结合上架号。候选不唯一、存在冲突或只有部分影像已关联时，先输出异常并核实，不自行选取或生成主档。患者导入不会自动建立病案关联。

### 5. 核对写入结果

日常文件由应用在提交时重新校验。直接用通用 SQL 合并会绕过登记冲突、授权、锁、审计和缓存同步。隔离迁移演练应逐批核对源行、唯一行、新增、匹配、实际变化和拒绝数。任一关键核对失败时停止后续批次，保留原文件、错误报告和回执。写入结果不明时先查实际状态，不要直接重放。

## 大表迁移

### `mr_scan` 分卷

建议根据机器磁盘、WAL 和维护窗口，从每卷 50 万～100 万行开始压测。不要直接以 3000 万行单文件作为首轮生产导入。

每卷记录：

- 文件名和校验和。
- 起止原始行号或 ID。
- 读取行数。
- 成功、跳过和失败行数。
- 开始与结束时间。
- 错误样本。

### 游标而非深度 OFFSET

读取数据库大表时使用：

```sql
SELECT *
FROM app.mr_scan
WHERE id > :last_id
ORDER BY id
LIMIT :batch_size;
```

每批成功后持久化 `last_id`，失败后从最近成功批次继续。

### 病案关联回填

旧版批量回填入口已停用。先在授权的只读副本核验主档外键索引和扫描编号索引，再运行 `mrr-db/diagnostics/scan-link-census.sql` 与 `mrr-db/diagnostics/archive-link-coverage.sql`。两者分别按扫描 ID、主档 ID 固定上界并独立续跑。部分关联会阻止整档查询和导出，不能直接拼接未确认的影像。依据 `docs/backend/archive-history-reconciliation.md` 核实来源、审批工单、复验和补偿条件，禁止直接调用旧建档回填函数。

执行期间观察：

- 数据库 CPU、磁盘和 WAL。
- 锁等待和长事务。
- HikariCP 使用量。
- 正常查询延迟。
- `archive_id IS NULL` 数量变化。

## 导入后校验

### 总数

```sql
SELECT count(*) FROM app.mr_patient;
SELECT count(*) FROM app.mr_statistics;
SELECT count(*) FROM app.mr_scan;
SELECT count(*) FROM app.mr_archive_box_record;
```

### 空关联

```sql
SELECT count(*) FROM app.mr_statistics WHERE archive_id IS NULL;
SELECT count(*) FROM app.mr_scan WHERE archive_id IS NULL;
SELECT count(*) FROM app.mr_archive_box_record WHERE archive_id IS NULL;
```

### 上架号重复

```sql
SELECT sjh, count(*)
FROM app.mr_archive
WHERE sjh IS NOT NULL
GROUP BY sjh
HAVING count(*) > 1;
```

### 图片路径抽样

抽样选择短编号、带前导零编号、高位病案号和空上架号记录，确认数据库值、图片文件夹和实际访问 URL 一致。

### 类型范围

```sql
SELECT btype, count(*)
FROM app.mr_scan
GROUP BY btype
ORDER BY btype;
```

允许范围为 `0`～`15`，其中 `0` 表示暂未分类。

## 失败处理

- 编码错误：重新以 UTF-8 导出，不在 SQL 中盲目替换乱码。
- `No such file or directory`：确认使用的是客户端 `\copy` 还是服务端 `COPY`，并检查执行机器上的实际路径。
- `\copy` 行尾解析错误：检查 SQL 文件编码、反斜杠命令是否独占一行、CSV 引号和换行。
- 客户端等待：`wait_event_type=Client` 通常表示 PostgreSQL 正等待客户端继续发送或接收数据，应检查 psql 进程、网络、磁盘和 CSV 读取状态。
- 迁移 checksum 不一致：不得修改已执行迁移，应恢复原文件并新增修正迁移。

## 上线检查

- [ ] 原始 CSV 和数据库均已备份
- [ ] 已在数据库副本完成全流程演练
- [ ] 已记录文件校验和和预期行数
- [ ] 已验证短编号和前导零编号不被改写
- [ ] 已验证高位病案号关联规则
- [ ] 已验证 `archive_id` 覆盖率
- [ ] 已验证图片路径可访问
- [ ] 已观察 WAL、磁盘、锁和查询延迟
- [ ] 已准备中止、回滚和继续执行方案

## 中断与恢复前的核对

迁移前记录来源、目标、批次范围、实际备份与任务身份；正式执行只使用已批准的环境与范围。中断后先核对已提交的数据、任务状态、对象是否存在及源文件是否仍可读，不以进度百分比推断事务提交边界。

| 失败类型 | 处理原则 |
| --- | --- |
| 数据库连接中断 | 核对实际提交和迁移记录，避免重复写入 |
| 源文件缺失或变化 | 暂停受影响范围，核对真实来源 |
| 目标对象冲突 | 不盲目覆盖或删除，保留两端证据 |
| 结果未知 | 先读取任务及日志，确定下一步恢复范围 |

恢复验收不仅对比总数，还应核对稳定关联、代表性文件内容与业务查询。大规模扫描表的校验必须有界，真实医院副本和 Windows 恢复演练需另行授权。
