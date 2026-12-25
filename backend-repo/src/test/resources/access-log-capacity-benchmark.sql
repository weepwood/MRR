-- 仅在隔离的 PostgreSQL 16 合成测试库中通过独立 psql 会话运行。退出后临时对象自动清除。
-- 保留执行计划及缓冲区计数，不将耗时作为固定 CI 断言。
\set ON_ERROR_STOP on
SET search_path = pg_temp, pg_catalog;
SET max_parallel_workers_per_gather = 0;
CREATE TEMP TABLE capacity_log (
    id bigint, access_time timestamp, audit_action text, username text
) PARTITION BY RANGE (access_time);
CREATE TEMP TABLE capacity_jan PARTITION OF capacity_log FOR VALUES FROM ('2026-01-01') TO ('2026-02-01');
CREATE TEMP TABLE capacity_feb PARTITION OF capacity_log FOR VALUES FROM ('2026-02-01') TO ('2026-03-01');
CREATE TEMP TABLE capacity_default PARTITION OF capacity_log DEFAULT;
CREATE INDEX capacity_by_id ON capacity_log (id);
CREATE INDEX capacity_by_time ON capacity_log (access_time, id);
CREATE INDEX capacity_four ON capacity_log (audit_action, access_time DESC)
    WHERE audit_action IN ('LIST','DOWNLOAD','VIEW_IMAGE','VIEW_OSS_IMAGE');
INSERT INTO capacity_log
SELECT i, timestamp '2026-01-01' + i * interval '10 seconds',
       CASE WHEN i % 5000 = 0 THEN 'TYPE_CHANGE'
            WHEN i % 10 = 0 THEN (ARRAY['LIST','DOWNLOAD','VIEW_IMAGE','VIEW_OSS_IMAGE'])[i/10%4+1]
            ELSE 'OTHER' END,
       'synthetic-' || (i % 13)
FROM generate_series(1, 500000) i;
VACUUM ANALYZE pg_temp.capacity_log;

PREPARE capacity_page AS
SELECT id, access_time, username, audit_action FROM pg_temp.capacity_log
WHERE audit_action IN ('LIST','DOWNLOAD','TYPE_CHANGE','VIEW_IMAGE','VIEW_OSS_IMAGE')
  AND audit_action = 'TYPE_CHANGE'
  AND access_time >= timestamp '2026-02-01' AND access_time < timestamp '2026-03-01'
ORDER BY access_time DESC, id DESC LIMIT 20;
PREPARE capacity_count AS
SELECT count(*) FROM pg_temp.capacity_log
WHERE audit_action IN ('LIST','DOWNLOAD','TYPE_CHANGE','VIEW_IMAGE','VIEW_OSS_IMAGE');
EXPLAIN (ANALYZE, BUFFERS, TIMING OFF) EXECUTE capacity_page;
EXPLAIN (ANALYZE, BUFFERS, TIMING OFF) EXECUTE capacity_count;

CREATE INDEX capacity_five ON pg_temp.capacity_log (audit_action, access_time DESC, id DESC)
    WHERE audit_action IN ('LIST','DOWNLOAD','TYPE_CHANGE','VIEW_IMAGE','VIEW_OSS_IMAGE');
EXPLAIN (ANALYZE, BUFFERS, TIMING OFF) EXECUTE capacity_page;
EXPLAIN (ANALYZE, BUFFERS, TIMING OFF) EXECUTE capacity_count;
SELECT sum(pg_relation_size(relid)) AS candidate_index_bytes
FROM pg_partition_tree('pg_temp.capacity_five') WHERE isleaf;

-- 独立比较请求号检索。只在当前会话的合成数据上模拟已有按月请求号索引。
CREATE TEMP TABLE request_log (id bigint, access_time timestamp, request_id text, body text)
    PARTITION BY RANGE (access_time);
CREATE TEMP TABLE request_jan PARTITION OF request_log FOR VALUES FROM ('2026-01-01') TO ('2026-02-01');
CREATE TEMP TABLE request_feb PARTITION OF request_log FOR VALUES FROM ('2026-02-01') TO ('2026-03-01');
CREATE TEMP TABLE request_default PARTITION OF request_log DEFAULT;
INSERT INTO pg_temp.request_log
SELECT id, access_time, lpad(to_hex(id),16,'0'),
       CASE WHEN id=42 THEN '000000000007a120' ELSE username END
FROM pg_temp.capacity_log;
CREATE INDEX request_by_id ON pg_temp.request_log (request_id) WHERE request_id IS NOT NULL;
VACUUM ANALYZE pg_temp.request_log;
EXPLAIN (ANALYZE, BUFFERS, TIMING OFF)
SELECT id FROM pg_temp.request_log
WHERE (coalesce(request_id,'') || chr(1) || coalesce(body,'')) LIKE '%000000000007a120%';
EXPLAIN (ANALYZE, BUFFERS, TIMING OFF)
SELECT id FROM pg_temp.request_log WHERE request_id='000000000007a120';
