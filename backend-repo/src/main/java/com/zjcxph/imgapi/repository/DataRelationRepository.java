package com.zjcxph.imgapi.repository;

import com.zjcxph.imgapi.utils.EncounterReadIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

@Repository
public class DataRelationRepository {

    public static final int DETAIL_SAMPLE_LIMIT = 50;

    private final JdbcTemplate jdbcTemplate;

    public DataRelationRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Map<String, Object> archiveCoverage(String tableName) {
        if (!List.of("mr_statistics", "mr_archive_box_record").contains(tableName)) {
            throw new IllegalArgumentException("unsupported relation table: " + tableName);
        }
        return jdbcTemplate.queryForMap("""
                SELECT GREATEST(c.reltuples::bigint,0) AS total_count,
                       GREATEST(ROUND(c.reltuples*(1-COALESCE(s.null_frac,0))),0)::bigint AS linked_count,
                       (s.attname IS NOT NULL AND c.reltuples>=0) AS statistics_available,
                       GREATEST(t.last_analyze,t.last_autoanalyze) AS analyzed_at
                FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
                LEFT JOIN pg_stats s ON s.schemaname=n.nspname AND s.tablename=c.relname AND s.attname='archive_id'
                LEFT JOIN pg_stat_all_tables t ON t.relid=c.oid
                WHERE n.nspname='app' AND c.relname=?
                """, tableName);
    }

    public List<Map<String, Object>> estimatedScanCoverage() {
        return jdbcTemplate.queryForList("""
                SELECT GREATEST(c.reltuples::bigint, 0) AS estimated_total,
                       COALESCE(s.null_frac, 0)::double precision AS null_fraction,
                       (s.attname IS NOT NULL AND c.reltuples >= 0) AS statistics_available,
                       GREATEST(t.last_analyze,t.last_autoanalyze) AS analyzed_at,
                       pg_total_relation_size(c.oid) AS total_bytes
                FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                LEFT JOIN pg_stat_all_tables t ON t.relid=c.oid
                LEFT JOIN pg_stats s
                  ON s.schemaname = n.nspname
                 AND s.tablename = c.relname
                 AND s.attname = 'archive_id'
                WHERE n.nspname = 'app'
                  AND c.relname = 'mr_scan'
                LIMIT 1
                """);
    }

    public Long countTable(String tableName) {
        if (!List.of("mr_archive", "mr_patient").contains(tableName)) {
            throw new IllegalArgumentException("unsupported count table: " + tableName);
        }
        return jdbcTemplate.queryForObject("SELECT CASE WHEN c.reltuples<0 THEN NULL ELSE c.reltuples::bigint END FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='app' AND c.relname=?",Long.class,tableName);
    }

    // Older runs may have stored exception messages rather than safe error classes.
    public static final String SAFE_QUALITY_RUN_ERROR = """
            CASE WHEN error_message IS NULL THEN NULL
                 WHEN error_message = 'RUN_DEADLINE_EXPIRED'
                      OR error_message ~ '^[A-Za-z][A-Za-z0-9_]{0,96}(Exception|Error)$'
                 THEN error_message ELSE 'HISTORICAL_ERROR_REDACTED' END
            """;

    public Map<String, Object> latestQualityRun() {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT id, status, triggered_by AS "triggeredBy", check_count AS "checkCount",
                       total_issues AS "totalIssues", critical_count AS "criticalCount",
                       warning_count AS "warningCount", started_at AS "startedAt",
                       completed_at AS "completedAt", %s AS "errorMessage"
                FROM app.mrr_data_quality_run
                ORDER BY id DESC
                LIMIT 1
                """.formatted(SAFE_QUALITY_RUN_ERROR));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public List<Map<String, Object>> relationChecks(long runId) {
        return jdbcTemplate.queryForList("""
                SELECT r.check_code AS "checkCode", r.check_name AS "checkName",
                       r.severity, r.issue_count AS "issueCount",
                       r.sampled_count AS "sampledCount", r.checked_at AS "checkedAt"
                FROM app.mrr_data_quality_check_result r
                WHERE r.run_id = ?
                  AND (
                    r.check_code LIKE '%ARCHIVE%'
                    OR r.check_code LIKE '%ORPHAN%'
                    OR r.check_code LIKE '%HIGH_BAH%'
                    OR r.check_code LIKE '%DUPLICATE_SJH%'
                  )
                ORDER BY CASE r.severity WHEN 'CRITICAL' THEN 1 ELSE 2 END,
                         r.issue_count DESC, r.check_code
                """, runId);
    }

    public List<Map<String, Object>> searchByArchiveId(long archiveId) {
        return jdbcTemplate.queryForList("""
                SELECT id, bah, sjh, patient_id AS "patientId", patient_name AS "patientName",
                       inpatient_department AS "department", archive_date AS "archiveDate",
                       discharge_date AS "dischargeDate", archive_type AS "archiveType",
                       page_count AS "pageCount", scan_count AS "scanCount",
                       'EXACT' AS "matchType"
                FROM app.v_archive_summary
                WHERE id = ?
                """, archiveId);
    }

    public List<Map<String, Object>> searchByCode(String column, String value, int limit) {
        if (!List.of("bah", "sjh").contains(column)) {
            throw new IllegalArgumentException("unsupported code column: " + column);
        }
        // Low-number BAH is also a claimed shelf number, even if explicit SJH is absent
        // or contradictory. Preserve competing candidates instead of guessing.
        String implicitShelf = "sjh".equals(column) ? """
                OR (app.numeric_code_key(i.code) ~ '^[0-9]{1,7}$'
                    AND app.numeric_code_key(a.bah)=app.numeric_code_key(i.code))
                """ : "";
        String implicitMatch = "sjh".equals(column) ? """
                WHEN app.numeric_code_key(a.sjh) IS DISTINCT FROM app.numeric_code_key(i.code)
                    THEN 'IMPLICIT_SHELF'
                """ : "";
        String sql = """
                WITH input AS (
                    SELECT NULLIF(BTRIM(CAST(? AS text)), '') AS code
                ), candidates AS (
                    SELECT a.*,
                           CASE WHEN BTRIM(COALESCE(a.%1$s, '')) = i.code THEN 0 ELSE 1 END AS match_rank,
                           CASE WHEN BTRIM(COALESCE(a.%1$s, '')) = i.code
                                THEN 'EXACT' %3$s ELSE 'FORMAT_ONLY' END AS match_type
                    FROM app.mr_archive a
                    CROSS JOIN input i
                    WHERE BTRIM(COALESCE(a.%1$s, '')) = i.code
                       OR app.numeric_code_key(a.%1$s) = app.numeric_code_key(i.code)
                       %2$s
                    ORDER BY match_rank, a.id DESC
                    LIMIT ?
                )
                SELECT a.id, a.bah, a.sjh, a.patient_id AS "patientId",
                       a.patient_name AS "patientName",
                       a.inpatient_department AS "department", a.archive_date AS "archiveDate",
                       a.discharge_date AS "dischargeDate", a.archive_type AS "archiveType",
                       a.page_count AS "pageCount", scan_totals.scan_count AS "scanCount",
                       a.match_type AS "matchType"
                FROM candidates a
                CROSS JOIN LATERAL (
                    SELECT COUNT(*) AS scan_count
                    FROM app.mr_scan s
                    WHERE s.archive_id = a.id AND s.uploadflag <> 0
                ) scan_totals
                ORDER BY a.match_rank, a.id DESC
                """.formatted(column,implicitShelf,implicitMatch);
        return jdbcTemplate.queryForList(sql, value, limit);
    }

    /**
     * One snapshot, bounded shelf interval. No free-form table names, no scan-table
     * expression scan. The scan state only concerns observed active linked rows.
     */
    public List<Map<String,Object>> reconcileShelves(long from,long to) {
        if(from<=0 || to<from || to-from>=50) throw new IllegalArgumentException("invalid shelf interval");
        return jdbcTemplate.queryForList("""
                WITH numbers AS (
                    SELECT n AS shelf_number,n::text AS shelf_key
                    FROM generate_series(?::bigint,?::bigint) n
                ), master AS MATERIALIZED (
                    SELECT n.*, CASE WHEN c.n=0 THEN 'ABSENT'
                         WHEN c.n>1 OR c.invalid_identity THEN 'CONFLICT' ELSE 'PRESENT' END AS master_state,
                         CASE WHEN c.n=1 AND NOT c.invalid_identity THEN c.id END AS archive_id,
                         CASE WHEN c.n=1 AND NOT c.invalid_identity THEN c.bah_key END AS bah_key
                    FROM numbers n
                    LEFT JOIN LATERAL (
                        SELECT count(*) AS n,min(id) AS id,min(bah_key) AS bah_key,
                            bool_or(bah_key IS NULL OR bah_key !~ '^[0-9]+$'
                                OR (length(bah_key)<8 AND sjh_key IS NOT NULL AND sjh_key<>bah_key)) AS invalid_identity
                        FROM (
                            (SELECT id,app.numeric_code_key(bah) AS bah_key,app.numeric_code_key(sjh) AS sjh_key
                             FROM app.mr_archive WHERE n.shelf_number<10000000
                               AND app.numeric_code_key(bah)=n.shelf_key LIMIT 2)
                            UNION
                            (SELECT id,app.numeric_code_key(bah),app.numeric_code_key(sjh)
                             FROM app.mr_archive WHERE app.numeric_code_key(sjh)=n.shelf_key LIMIT 2)
                        ) candidates
                    ) c ON true
                )
                SELECT m.shelf_key AS shelf_number,m.master_state,
                       CASE WHEN a.n=0 THEN 'UNKNOWN' WHEN a.n>=51 THEN 'LIMIT_REACHED'
                            WHEN a.states>1 THEN 'CONFLICT' ELSE a.state END AS allocation_state,
                       st.relation_state AS statistics_state,bx.relation_state AS box_state,
                       bx.exception_observed AS box_exception_observed,
                       CASE WHEN m.archive_id IS NULL THEN 'NOT_CHECKED'
                            WHEN EXISTS(SELECT 1 FROM app.mr_patient p
                                WHERE app.numeric_code_key(p.bah)=m.bah_key) THEN 'BAH_MATCH_OBSERVED'
                            ELSE 'NO_BAH_MATCH_OBSERVED' END AS patient_state,
                       CASE WHEN m.archive_id IS NULL THEN 'NOT_CHECKED'
                            WHEN EXISTS(SELECT 1 FROM app.mr_scan s
                                WHERE s.archive_id=m.archive_id AND s.uploadflag<>0) THEN 'LINKED_ACTIVE_OBSERVED'
                            ELSE 'NO_LINKED_ACTIVE_OBSERVED' END AS scan_state,
                       statement_timestamp()::text AS observed_at
                FROM master m
                LEFT JOIN LATERAL (
                    SELECT count(*) AS n,count(DISTINCT state) AS states,min(state) AS state
                    FROM (SELECT state FROM app.v_mrr_shelf_registration_current
                          WHERE shelf_number=m.shelf_number LIMIT 51) limited
                ) a ON true
                %s
                %s
                ORDER BY m.shelf_number
                """.formatted(shelfSourceSql(false),shelfSourceSql(true)),from,to);
    }

    // Closed source selection. Each indexed branch is limited; duplicate rows from
    // the same source are collapsed before classification, and saturation is explicit.
    private static String shelfSourceSql(boolean box) {
        String table=box?"app.mr_archive_box_record":"app.mr_statistics";
        String exception=box?"(status IS DISTINCT FROM 'NORMAL')":"false";
        String alias=box?"bx":"st";
        return """
                LEFT JOIN LATERAL (
                    SELECT CASE WHEN count(*)>=51 THEN 'LIMIT_REACHED'
                         WHEN count(*)=0 THEN 'NO_MATCH_OBSERVED'
                         WHEN bool_or(identity_conflict) THEN 'CODE_CONFLICT'
                         WHEN m.archive_id IS NULL THEN 'MASTER_UNRESOLVED'
                         WHEN bool_or(archive_id IS NOT NULL AND archive_id<>m.archive_id) THEN 'LINK_TARGET_CONFLICT'
                         WHEN bool_or(archive_id IS NULL) THEN 'UNLINKED_CANDIDATE'
                         ELSE 'LINKED_MATCH' END AS relation_state,
                         coalesce(bool_or(exception),false) AS exception_observed
                    FROM (
                        SELECT *, (bah_key IS NULL OR bah_key !~ '^[0-9]+$'
                            OR CASE WHEN length(bah_key)<8 THEN bah_key<>m.shelf_key
                                    OR (sjh_key IS NOT NULL AND sjh_key<>bah_key)
                                    ELSE sjh_key IS DISTINCT FROM m.shelf_key END
                            OR (m.bah_key IS NOT NULL AND bah_key IS DISTINCT FROM m.bah_key)) AS identity_conflict
                        FROM (
                            (SELECT id,archive_id,app.numeric_code_key(bah) AS bah_key,
                                 app.numeric_code_key(sjh) AS sjh_key,%2$s AS exception
                             FROM %1$s WHERE m.shelf_number<10000000
                                AND app.numeric_code_key(bah)=m.shelf_key LIMIT 51)
                            UNION
                            (SELECT id,archive_id,app.numeric_code_key(bah),app.numeric_code_key(sjh),%2$s
                             FROM %1$s WHERE app.numeric_code_key(sjh)=m.shelf_key LIMIT 51)
                            UNION
                            (SELECT id,archive_id,app.numeric_code_key(bah),app.numeric_code_key(sjh),%2$s
                             FROM %1$s WHERE archive_id=m.archive_id LIMIT 51)
                            LIMIT 51
                        ) candidates
                    ) observed
                ) %3$s ON true
                """.formatted(table,exception,alias);
    }

    public Map<String, Object> findArchive(long archiveId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT id, bah, sjh, patient_id AS "patientId", patient_name AS "patientName",
                       inpatient_department AS "department", device_id AS "deviceId",
                       operator_no AS "operatorNo", archive_date AS "archiveDate",
                       discharge_date AS "dischargeDate", archive_type AS "archiveType",
                       page_count AS "pageCount", source_statistics_id AS "sourceStatisticsId",
                       created_at AS "createdAt", updated_at AS "updatedAt",
                       (SELECT CASE WHEN r.resolution_state='UNIQUE_MATCH' AND r.archive_id IS DISTINCT FROM a.id
                                    THEN 'CODE_CONFLICT' ELSE r.resolution_state END
                        FROM app.resolve_archive_identity_v1(a.bah,a.sjh) r) AS "resolutionState"
                FROM app.mr_archive a
                WHERE id = ?
                """, archiveId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    // Low BAH may also be stored without a shelf number. A high BAH alone cannot identify a stay.
    private static boolean implicitShelfAllowed(String bah, String sjh) {
        var identity = EncounterReadIdentity.read(bah, sjh);
        return identity != null && !identity.high();
    }

    public List<Map<String, Object>> relatedStatistics(long archiveId, String bah, String sjh) {
        return jdbcTemplate.queryForList("""
                WITH input AS (
                    SELECT NULLIF(BTRIM(CAST(? AS text)), '') AS bah,
                           NULLIF(BTRIM(CAST(? AS text)), '') AS sjh
                )
                SELECT s.id, s.archive_id AS "archiveId", s.bah, s.sjh, s.cid, s.openerno,
                       s.date, s.type, s.pages, s.patientname AS "patientName",
                       s.inpatientdepartment AS "department", s.patientid AS "patientId",
                       s.dischargedate AS "dischargeDate",
                       CASE WHEN s.archive_id = ? THEN 'ARCHIVE_ID' ELSE 'LEGACY_CODE' END AS "relationMode"
                FROM app.mr_statistics s
                CROSS JOIN input i
                WHERE s.archive_id = ?
                   OR (
                        s.archive_id IS NULL
                        AND (
                            (i.sjh IS NOT NULL AND app.numeric_code_key(s.sjh) = app.numeric_code_key(i.sjh))
                            OR ((i.sjh IS NULL OR (? AND NULLIF(BTRIM(s.sjh), '') IS NULL)) AND i.bah IS NOT NULL
                                AND app.numeric_code_key(s.bah) = app.numeric_code_key(i.bah))
                        )
                   )
                ORDER BY CASE WHEN s.archive_id = ? THEN 0 ELSE 1 END, s.id DESC
                LIMIT ?
                """, bah, sjh, archiveId, archiveId, implicitShelfAllowed(bah, sjh), archiveId, DETAIL_SAMPLE_LIMIT + 1);
    }

    /** One statement snapshot; linked rows have their own bound and cannot be displaced by samples. */
    public List<Map<String, Object>> patientRelationRows(long archiveId) {
        return jdbcTemplate.queryForList("""
                WITH target AS (
                    SELECT id, bah, sjh FROM app.mr_archive WHERE id = ?
                ), linked AS (
                    SELECT p.id, p.archive_id::text AS "archiveId", p.bah, p.sjh,
                           p.department, p.name, p.ruyuan,
                           EXISTS (
                               SELECT 1 FROM app.resolve_archive_identity_v1(p.bah,p.sjh) source
                               JOIN app.resolve_archive_identity_v1(t.bah,t.sjh) master USING (archive_id)
                               WHERE source.archive_id=t.id AND source.resolution_state='UNIQUE_MATCH'
                                 AND master.resolution_state='UNIQUE_MATCH'
                           ) AS "identityMatch", 'ARCHIVE_ID' AS "relationMode"
                    FROM app.mr_patient p JOIN target t ON p.archive_id = t.id
                    ORDER BY p.id LIMIT 2
                ), candidates AS (
                    SELECT p.id, p.archive_id::text AS "archiveId", p.bah, p.sjh,
                           NULL AS department, NULL AS name, NULL::date AS ruyuan,
                           NULL::boolean AS "identityMatch",
                           CASE WHEN BTRIM(COALESCE(p.bah, '')) = BTRIM(t.bah)
                                THEN 'LEGACY_BAH_EXACT' ELSE 'LEGACY_BAH_FORMAT' END AS "relationMode"
                    FROM app.mr_patient p CROSS JOIN target t
                    WHERE p.archive_id IS NULL
                      AND app.numeric_code_key(p.bah) = app.numeric_code_key(NULLIF(BTRIM(t.bah), ''))
                    ORDER BY p.id DESC LIMIT ?
                )
                SELECT * FROM linked
                UNION ALL
                SELECT * FROM candidates
                ORDER BY id DESC
                """, archiveId, DETAIL_SAMPLE_LIMIT + 1);
    }

    public List<Map<String, Object>> relatedBoxes(long archiveId, String bah, String sjh) {
        return jdbcTemplate.queryForList("""
                WITH input AS (
                    SELECT NULLIF(BTRIM(CAST(? AS text)), '') AS bah,
                           NULLIF(BTRIM(CAST(? AS text)), '') AS sjh
                )
                SELECT b.id, b.archive_id AS "archiveId", b.bah, b.sjh, b.box_no AS "boxNo",
                       b.expected_box_no AS "expectedBoxNo", b.status, b.remark,
                       b.created_at AS "createdAt", b.updated_at AS "updatedAt",
                       CASE WHEN b.archive_id = ? THEN 'ARCHIVE_ID' ELSE 'LEGACY_CODE' END AS "relationMode"
                FROM app.mr_archive_box_record b
                CROSS JOIN input i
                WHERE b.archive_id = ?
                   OR (
                        b.archive_id IS NULL
                        AND (
                            (i.sjh IS NOT NULL AND app.numeric_code_key(b.sjh) = app.numeric_code_key(i.sjh))
                            OR ((i.sjh IS NULL OR (? AND NULLIF(BTRIM(b.sjh), '') IS NULL)) AND i.bah IS NOT NULL
                                AND app.numeric_code_key(b.bah) = app.numeric_code_key(i.bah))
                        )
                   )
                ORDER BY CASE WHEN b.archive_id = ? THEN 0 ELSE 1 END,
                         b.updated_at DESC, b.id DESC
                LIMIT ?
                """, bah, sjh, archiveId, archiveId, implicitShelfAllowed(bah, sjh), archiveId, DETAIL_SAMPLE_LIMIT + 1);
    }

    public Map<String, Object> scanSummary(long archiveId, String bah, String sjh) {
        Map<String, Object> summary = jdbcTemplate.queryForMap("""
                SELECT COUNT(*) FILTER (WHERE uploadflag <> 0) AS active_count,
                       COUNT(*) FILTER (WHERE uploadflag = 0) AS deleted_count,
                       COUNT(DISTINCT pages) FILTER (WHERE uploadflag <> 0) AS distinct_page_count,
                       MIN(pages) FILTER (WHERE uploadflag <> 0) AS min_page,
                       MAX(pages) FILTER (WHERE uploadflag <> 0) AS max_page,
                       COUNT(*) FILTER (WHERE uploadflag <> 0 AND pages IS NULL) AS missing_page_value_count,
                       COUNT(*) FILTER (
                           WHERE uploadflag <> 0
                             AND NULLIF(BTRIM(COALESCE(oss_url, '')), '') IS NOT NULL
                       ) AS oss_count
                FROM app.mr_scan
                WHERE archive_id = ?
                """, archiveId);

        // Without a lookup key there cannot be a candidate. Avoid reading the recent ID window.
        if (bah == null && sjh == null) {
            summary.put("unlinked_candidate_count", 0L);
            return summary;
        }
        Long unlinkedCandidates = jdbcTemplate.queryForObject("""
                WITH input AS (
                    SELECT NULLIF(BTRIM(CAST(? AS text)), '') AS bah,
                           NULLIF(BTRIM(CAST(? AS text)), '') AS sjh
                )
                SELECT COUNT(*)
                FROM app.mr_scan s
                CROSS JOIN input i
                WHERE s.id > GREATEST((SELECT COALESCE(MAX(id),0) FROM app.mr_scan)-1000000,0)
                  AND s.archive_id IS NULL
                  AND s.uploadflag <> 0
                  AND (
                        (i.sjh IS NOT NULL AND BTRIM(COALESCE(s.sjh, '')) = i.sjh)
                        OR ((i.sjh IS NULL OR (? AND NULLIF(BTRIM(s.sjh), '') IS NULL)) AND i.bah IS NOT NULL
                            AND BTRIM(COALESCE(s.bah, '')) = i.bah)
                  )
                """, Long.class, bah, sjh, implicitShelfAllowed(bah, sjh));
        summary.put("unlinked_candidate_count", unlinkedCandidates == null ? 0L : unlinkedCandidates);
        return summary;
    }

    public record ScanCursor(Integer pages, int id) {}
    public record ScanPage(long archiveId, List<Map<String,Object>> rows, ScanCursor nextCursor) {}

    @org.springframework.transaction.annotation.Transactional(readOnly=true, timeout=5)
    public ScanPage activeScanPage(long archiveId, Integer afterPage, Integer afterId, int limit) {
        String select = """
                SELECT id,archive_id AS "archiveId",pages,btype,uploadflag AS "uploadFlag",
                       migration_status AS "migrationStatus"
                FROM app.mr_scan WHERE archive_id=? AND uploadflag<>0
                """;
        var rows = new java.util.ArrayList<Map<String,Object>>();
        int wanted=limit+1;
        if (afterId==null || afterPage!=null) {
            rows.addAll(afterId==null
                ? jdbcTemplate.queryForList(select+" AND pages IS NOT NULL ORDER BY pages,id LIMIT ?",archiveId,wanted)
                : jdbcTemplate.queryForList(select+" AND pages IS NOT NULL AND (pages,id)>(?,?) ORDER BY pages,id LIMIT ?",archiveId,afterPage,afterId,wanted));
        }
        if (rows.size()<wanted) {
            int remaining=wanted-rows.size();
            int nullAfter=afterId!=null && afterPage==null ? afterId : 0;
            rows.addAll(jdbcTemplate.queryForList(select+" AND pages IS NULL AND id>? ORDER BY id LIMIT ?",archiveId,nullAfter,remaining));
        }
        boolean more=rows.size()>limit;
        if(more) rows.removeLast();
        var last=rows.isEmpty()?null:rows.getLast();
        var cursor=more ? new ScanCursor((Integer)last.get("pages"),((Number)last.get("id")).intValue()) : null;
        return new ScanPage(archiveId,List.copyOf(rows),cursor);
    }

    public List<Map<String, Object>> scanSamples(long archiveId) {
        return jdbcTemplate.queryForList("""
                SELECT id, archive_id AS "archiveId", bah, sjh, filename, btype, pages,
                       uploadflag AS "uploadFlag", migration_status AS "migrationStatus",
                       CASE WHEN NULLIF(BTRIM(COALESCE(oss_url, '')), '') IS NULL
                            THEN false ELSE true END AS "hasOss"
                FROM app.mr_scan
                WHERE archive_id = ?
                ORDER BY pages, id
                LIMIT ?
                """, archiveId, DETAIL_SAMPLE_LIMIT + 1);
    }

    public Map<String, Object> migrationSummary(long archiveId) {
        return jdbcTemplate.queryForMap("""
                SELECT COUNT(l.id) AS log_count,
                       COUNT(l.id) FILTER (
                           WHERE LOWER(COALESCE(l.migration_status, ''))
                               IN ('success', 'migrated', 'completed', 'verified')
                       ) AS success_count,
                       COUNT(l.id) FILTER (
                           WHERE LOWER(COALESCE(l.migration_status, '')) IN ('failed', 'error')
                       ) AS failed_count,
                       MAX(l.updated_at) AS last_updated_at
                FROM app.mr_scan s
                LEFT JOIN app.image_migration_log l ON l.scan_id = s.id
                WHERE s.archive_id = ?
                """, archiveId);
    }
}
