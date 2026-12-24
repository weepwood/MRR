-- #167 只生成供 DBA 评估的候选语句，不执行 DDL。禁止直接批量执行结果。
-- 每次只选一个已核实的表，核对等价索引、磁盘、WAL、备份和维护窗口。
-- 分区父表不支持并发建索引。按叶表列出，新月份需要再次检查。
WITH targets AS (
    SELECT c.oid
    FROM pg_class c
    WHERE c.oid IN (to_regclass('app.access_log'), to_regclass('app.access_log_legacy'))
      AND c.relkind = 'r'
    UNION
    SELECT relid FROM pg_partition_tree(app.access_log_partition_parent()) WHERE isleaf
), candidates AS (
    SELECT oid, 'idx_mrr_image_action_v2_' || oid AS candidate FROM targets
)
SELECT t.oid::regclass AS relation,
       pg_total_relation_size(t.oid) AS bytes_before,
       pg_get_indexdef(i.indexrelid) AS existing_definition,
       i.indisvalid AS valid,
       CASE WHEN c.oid IS NULL THEN format(
          'CREATE INDEX CONCURRENTLY %I ON %s (audit_action, access_time DESC, id DESC) WHERE audit_action IN (''LIST'', ''DOWNLOAD'', ''TYPE_CHANGE'', ''VIEW_IMAGE'', ''VIEW_OSS_IMAGE'');',
          t.candidate, t.oid::regclass) END AS candidate_sql
FROM candidates t
LEFT JOIN pg_class c ON c.relnamespace = 'app'::regnamespace AND c.relname = t.candidate
LEFT JOIN pg_index i ON i.indexrelid = c.oid AND i.indrelid = t.oid
ORDER BY bytes_before, relation;
