\set ON_ERROR_STOP on

BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL statement_timeout = '30s';

-- 1. 缺失或失败时终止验证，不能将空结果当作通过。
DO $$
DECLARE missing text;
BEGIN
    SELECT string_agg(v, ', ' ORDER BY v) INTO missing
    FROM unnest(ARRAY['20260715232200','20260715232228','20260715232620',
                      '20260715232837','20260715233205','20261210060000',
                      '20261210100000','20261210110000']) AS required(v)
    WHERE NOT EXISTS (
        SELECT 1 FROM app.flyway_schema_history h WHERE h.version = v AND h.success
    );
    IF missing IS NOT NULL THEN
        RAISE EXCEPTION 'Missing successful migrations: %', missing;
    END IF;
END $$;

-- 2. 旧库兼容迁移必须为统计表提供非空且唯一的行标识
SELECT
    COUNT(*) FILTER (WHERE id IS NULL) AS null_id_count,
    COUNT(id) - COUNT(DISTINCT id) AS duplicate_id_count
FROM app.mr_statistics;

-- 3. 非空上架号必须唯一
SELECT COUNT(*) AS duplicate_shelf_groups FROM (
    SELECT sjh FROM app.mr_archive WHERE sjh IS NOT NULL GROUP BY sjh HAVING COUNT(*) > 1
) duplicates;

-- 4. 查看三张业务表的病案主键关联覆盖率
SELECT *
FROM app.v_archive_link_quality
ORDER BY source_table;

-- 5. 检查已经关联的记录是否指向不存在的病案
SELECT 'mr_statistics' AS source_table, COUNT(*) AS broken_links
FROM app.mr_statistics s
LEFT JOIN app.mr_archive a ON a.id = s.archive_id
WHERE s.archive_id IS NOT NULL AND a.id IS NULL
UNION ALL
SELECT 'mr_scan', COUNT(*)
FROM app.mr_scan s
LEFT JOIN app.mr_archive a ON a.id = s.archive_id
WHERE s.archive_id IS NOT NULL AND a.id IS NULL
UNION ALL
SELECT 'mr_archive_box_record', COUNT(*)
FROM app.mr_archive_box_record b
LEFT JOIN app.mr_archive a ON a.id = b.archive_id
WHERE b.archive_id IS NOT NULL AND a.id IS NULL
UNION ALL
SELECT 'mr_patient', COUNT(*)
FROM app.mr_patient p
LEFT JOIN app.mr_archive a ON a.id = p.archive_id
WHERE p.archive_id IS NOT NULL AND a.id IS NULL;

-- 6. 查看仍未验证的外键；完成批量回填并确认无脏数据后再 VALIDATE。
SELECT
    conrelid::regclass AS table_name,
    conname,
    convalidated
FROM pg_constraint
WHERE contype = 'f' AND confrelid = 'app.mr_archive'::regclass
  AND conrelid IN ('app.mr_statistics'::regclass, 'app.mr_scan'::regclass,
                   'app.mr_archive_box_record'::regclass, 'app.mr_patient'::regclass)
ORDER BY conrelid::regclass::text;

-- 7. 只报告覆盖率，不列出患者信息。外键存在不等于身份核实。
SELECT COUNT(*) AS patients, COUNT(archive_id) AS linked_patients FROM app.mr_patient;
-- 8. 统计低位编号的来源差异，不输出原始编号，不推断确认关系。
WITH codes AS (
    SELECT 'mr_archive' AS source_table, bah, sjh FROM app.mr_archive
    UNION ALL SELECT 'mr_statistics', bah, sjh FROM app.mr_statistics
    UNION ALL SELECT 'mr_patient', bah, sjh FROM app.mr_patient
    UNION ALL SELECT 'mr_archive_box_record', bah, sjh FROM app.mr_archive_box_record
    UNION ALL SELECT 'mr_scan', bah, sjh FROM app.mr_scan
), classified AS (
    SELECT source_table,
           CASE WHEN NULLIF(btrim(sjh), '') IS NULL THEN 'MISSING'
                WHEN btrim(sjh) ~ '^0+$' THEN 'ZERO'
                WHEN btrim(sjh) !~ '^[0-9]+$' THEN 'NON_NUMERIC'
                WHEN bah = sjh THEN 'EXACT'
                WHEN app.numeric_code_key(bah) = app.numeric_code_key(sjh) THEN 'FORMAT_ONLY'
                ELSE 'CONFLICT' END AS shelf_state
    FROM codes WHERE app.numeric_code_key(bah) ~ '^[1-9][0-9]{0,6}$'
)
SELECT source_table, shelf_state, COUNT(*) AS row_count
FROM classified GROUP BY source_table, shelf_state ORDER BY source_table, shelf_state;
COMMIT;

-- 先在只读副本运行 scan-link-census.sql 和 archive-link-coverage.sql。
-- 核实归属、孤立引用和恢复清单后，单独审批约束验证窗口。
-- ALTER TABLE app.mr_statistics VALIDATE CONSTRAINT fk_mr_statistics_archive;
-- ALTER TABLE app.mr_scan VALIDATE CONSTRAINT fk_mr_scan_archive;
-- ALTER TABLE app.mr_archive_box_record VALIDATE CONSTRAINT fk_archive_box_record_archive;
