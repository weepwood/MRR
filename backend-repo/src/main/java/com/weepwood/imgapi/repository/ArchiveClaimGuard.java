package com.weepwood.imgapi.repository;

import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * Shared by the scan and box mappers. These checks only veto conflicting claims.
 * Neither a numeric alias nor a diagnostic candidate supplies a new archive_id.
 */
public interface ArchiveClaimGuard {
    // Both imports and single writes expose the proposed raw identifiers as s.bah / s.sjh.
    // A low BAH also occupies its implicit shelf, even on a contradictory historical master.
    String SHELF_CONFLICT = """
            EXISTS (
                SELECT 1 FROM app.mr_archive a
                WHERE app.numeric_code_key(a.sjh)=app.numeric_code_key(s.sjh)
                  AND (a.sjh IS DISTINCT FROM s.sjh
                       OR (a.bah IS NOT NULL AND s.bah IS NOT NULL
                           AND app.numeric_code_key(a.bah) IS DISTINCT FROM app.numeric_code_key(s.bah))
                       OR (app.numeric_code_key(a.bah) ~ '^[1-9][0-9]{0,6}$'
                           AND app.numeric_code_key(a.sjh) ~ '^[0-9]+$'
                           AND app.numeric_code_key(a.bah) <> app.numeric_code_key(a.sjh)))
            )
            OR EXISTS (
                SELECT 1 FROM app.mr_archive a
                WHERE app.numeric_code_key(s.sjh) ~ '^[1-9][0-9]{0,6}$'
                  AND app.numeric_code_key(a.bah)=app.numeric_code_key(s.sjh)
                  AND a.sjh IS DISTINCT FROM s.sjh
            )
            """;

    // Manual writers may already hold a row or authorization lock. Never queue behind
    // an importer that may need that same row. Inspect masters in a fresh statement.
    @Select("""
            SELECT current_setting('transaction_isolation') <> 'read committed'
                OR NOT pg_try_advisory_xact_lock(hashtext('mrr.archive.identity.import'))
            """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean archiveWriteBusy();

    @Select("""
            WITH s AS (SELECT CAST(#{bah} AS text) AS bah, CAST(#{sjh} AS text) AS sjh)
            SELECT CASE WHEN s.sjh IS NOT NULL THEN
            """ + SHELF_CONFLICT + """
                WHEN app.numeric_code_key(s.bah) ~ '^[1-9][0-9]{0,6}$' THEN
                    EXISTS (SELECT 1 FROM app.resolve_archive_identity_v1(s.bah,NULL)
                            WHERE resolution_state IN ('AMBIGUOUS','CODE_CONFLICT'))
                ELSE false END
            FROM s
            """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean conflictsWithClaim(@Param("bah") String bah, @Param("sjh") String sjh);
}
