# `mr_archive_box_record` 装箱数据导入

本文对应装箱 CSV：

```csv
bah,sjh,box_no,expected_box_no,status,remark
```

装箱记录通过 `archive_id` 关联 `mr_archive`。应先导入 `mr_statistics`，让病案主档建立完成，再导入本表。

## 状态取值

`status` 只允许以下值：

| 值 | 含义 |
| --- | --- |
| `NORMAL` | 位置正常 |
| `MISSING` | 病案缺失；此状态允许 `box_no` 为空 |
| `MISPLACED` | 实际箱号与预期不一致 |
| `CONFLICT` | 数据或位置冲突 |
| `OTHER` | 其他异常 |

空状态按 `NORMAL` 处理。除 `MISSING` 外，`box_no` 必须非空。

## 通过数据交换中心导入

1. 使用有 `record:edit` 权限的账号上传原文件。页面调用 `POST /api/v1/data-exchange/archive-boxes/import`，使用 multipart 字段 `file`，默认 `dryRun=true`。
2. 检查接口结果和 `canImport`，核对错误行、重复行、预计新增和更新数量。预检不会创建主档或更新装箱记录。失败时先核对源数据，不能仅凭 HTTP 成功判断允许导入。
3. 使用同一文件确认写入（`dryRun=false`）。服务重新校验身份、目标记录与写权限。预检通过后数据仍可能发生变化，正式结果以本次事务为准。
4. 核对结果。相同文件重复导入时已存在的装箱记录按更新统计，不能据此推断又新增了同样数量的记录。

## 关联与冲突

- 优先按非空 `sjh` 定位。新上架号通过校验后可在正式事务中建档。已有记录不能通过导入改写病案编号或转移归属。
- 缺少 `sjh` 时须唯一解析主档。数字病案号达到 10000000 时必须提供上架号。编号按文本保留，不能自行补零或去零。
- 规范化后整行相同的记录只保留首行。同一业务键内容不同、不同输入命中同一主档或一个输入命中多条旧记录时，整批退回。
- 发现未关联或有争议的记录，先在批准的只读副本运行 `mrr-db/diagnostics/archive-link-coverage.sql`，再由授权人员复核工单。旧回填入口已停用。
- 停用旧版手册中的直接更新脚本。旧脚本可能仅凭上架号改写原病案号，且不经过服务端权限和身份复核。若曾执行，保留原始文件与批次证据，核对变更前后的归属，勿用反向 SQL 猜测恢复。

## 可选的 psql 文件检查

仅在授权隔离环境中核对 UTF-8 文件路径和六列顺序。将路径替换为运行 psql 的客户端路径。以下脚本只装载临时表并返回计数，不能替代页面预检，也不向正式表写入。系统导出的文本保护前缀由页面导入处理。

```sql
\set ON_ERROR_STOP on
BEGIN;
CREATE TEMP TABLE import_archive_box_raw (
    bah text, sjh text, box_no text, expected_box_no text, status text, remark text
) ON COMMIT DROP;
\copy import_archive_box_raw FROM 'D:/MRR-Data/mr_archive_box_record.csv' WITH (FORMAT csv, HEADER MATCH, ENCODING 'UTF8')
SELECT count(*) AS csv_rows,
       count(*) FILTER (WHERE length(btrim(box_no)) > 64
                           OR length(btrim(expected_box_no)) > 64
                           OR length(btrim(remark)) > 1000) AS overlong_rows
FROM import_archive_box_raw;
ROLLBACK;
```

## 导入后校验

```sql
SELECT status, count(*)
FROM app.mr_archive_box_record
GROUP BY status
ORDER BY status;

SELECT box_no, count(*)
FROM app.mr_archive_box_record
WHERE status <> 'MISSING'
GROUP BY box_no
ORDER BY box_no;

SELECT id, bah, sjh, box_no, expected_box_no, status, remark
FROM app.mr_archive_box_record
WHERE status <> 'NORMAL'
ORDER BY updated_at DESC
LIMIT 200;

SELECT archive_id, count(*)
FROM app.mr_archive_box_record
WHERE archive_id IS NOT NULL
GROUP BY archive_id
HAVING count(*) > 1;
```

最后一条查询正常应返回零行；若存在重复，保留原记录并交由授权人员复核，不直接合并或删除。
