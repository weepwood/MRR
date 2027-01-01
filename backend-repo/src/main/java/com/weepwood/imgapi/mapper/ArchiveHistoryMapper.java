package com.weepwood.imgapi.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface ArchiveHistoryMapper {
    /** Internal projection. The document number never leaves this statement, even as a bind parameter. */
    record Stay(long archiveId, long patientId, String revision, String bah, String sjh,
                String name, String department, String admissionTime) {
        @Override public String toString() { return "Stay[redacted]"; }
    }

    // The indexed equality finds candidates. C collation additionally requires the exact stored text.
    // Apply the same ownership checks to every row, including the requested stay (checked first in Java).
    @Select("""
            WITH origin AS MATERIALIZED (
                SELECT p.idcard, a.id
                FROM app.mr_archive a JOIN app.mr_patient p ON p.archive_id = a.id
                WHERE app.numeric_code_key(a.sjh) = #{shelfKey}
                  AND p.idcard ~ '^[0-9]{15}([0-9]{2}[0-9Xx])?$'
                  AND p.idcard !~ '^([0-9])\\1{14}'
                LIMIT 2
            )
            SELECT a.id AS "archiveId", p.id::bigint AS "patientId",
                   p.xmin::text || '/' || a.xmin::text AS revision,
                   a.bah, a.sjh, p.name, p.department,
            """ + SearchMapper.ADMISSION_TIME_COLUMN + """
            FROM origin o
            JOIN app.mr_patient p ON p.idcard = o.idcard AND p.idcard COLLATE "C" = o.idcard COLLATE "C"
            JOIN app.mr_archive a ON a.id = p.archive_id
            CROSS JOIN LATERAL app.archive_identity_key_v1(p.bah,p.sjh) k
            CROSS JOIN LATERAL app.resolve_archive_identity_v1(a.bah,a.sjh) r
            WHERE (SELECT count(*) FROM origin) = 1
              AND r.resolution_state = 'UNIQUE_MATCH' AND r.archive_id = p.archive_id
              AND r.rule_version = 1 AND r.candidate_count_lower_bound = 1
              AND k.identity_state = 'COMPLETE' AND k.bah_key = app.numeric_code_key(a.bah)
              AND k.shelf_key = app.numeric_code_key(a.sjh)
              AND NOT EXISTS (SELECT 1 FROM app.mr_patient other
                              WHERE app.numeric_code_key(other.sjh) = k.shelf_key AND other.id <> p.id)
              -- Low BAH also claims this shelf, including a source with no explicit SJH.
              -- Keep this independent from the explicit lookup so both use their expression indexes.
              AND (length(k.shelf_key) >= 8 OR NOT EXISTS (
                  SELECT 1 FROM app.mr_patient implicit_peer
                  WHERE app.numeric_code_key(implicit_peer.bah) = k.shelf_key AND implicit_peer.id <> p.id
              ))
            ORDER BY (a.id = o.id) DESC,
            """ + SearchMapper.ADMISSION_ORDER + """
            LIMIT #{limit}
            """)
    @Options(timeout = 4, useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<Stay> byShelf(@Param("shelfKey") String shelfKey, @Param("limit") int limit);
}
