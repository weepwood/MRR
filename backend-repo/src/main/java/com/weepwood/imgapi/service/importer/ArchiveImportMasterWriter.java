package com.weepwood.imgapi.service.importer;

import com.weepwood.imgapi.exception.BusinessException;
import org.springframework.jdbc.core.JdbcTemplate;

/** For validated scan/box stages only, after the caller's write authorization and import lock. */
public final class ArchiveImportMasterWriter {
    private ArchiveImportMasterWriter() {}

    public static void bind(JdbcTemplate jdbc, ArchiveImportClaimCheck.Stage stage) {
        if (stage == ArchiveImportClaimCheck.Stage.STATISTICS) {
            throw new IllegalArgumentException("统计登记不使用扫描和装箱建档流程");
        }
        // Missing page codes cast no vote. Only one distinct non-null raw value
        // can reach an empty master. A known BAH always wins, without a no-op UPDATE.
        jdbc.update("""
                WITH shelves AS (
                    SELECT DISTINCT sjh FROM pg_temp.%1$s WHERE sjh IS NOT NULL
                ), codes AS (
                    SELECT DISTINCT sjh,bah FROM pg_temp.%1$s WHERE sjh IS NOT NULL AND bah IS NOT NULL
                )
                INSERT INTO app.mr_archive AS target (sjh,bah)
                SELECT k.sjh,coalesce(a.bah,c.bah)
                FROM shelves k
                LEFT JOIN app.mr_archive a ON a.sjh=k.sjh
                LEFT JOIN codes c ON c.sjh=k.sjh AND a.bah IS NULL
                ORDER BY k.sjh
                ON CONFLICT (sjh) WHERE sjh IS NOT NULL DO UPDATE
                SET bah=excluded.bah, updated_at=current_timestamp
                WHERE target.bah IS NULL AND excluded.bah IS NOT NULL
                """.formatted(stage.table));

        // Only new shelves need an ID. Never switch an already resolved target.
        jdbc.update("""
                UPDATE pg_temp.%s s SET archive_id=a.id FROM app.mr_archive a
                WHERE s.archive_id IS NULL AND s.sjh=a.sjh
                """.formatted(stage.table));
        Boolean conflict = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM pg_temp.%s s LEFT JOIN app.mr_archive a ON a.id=s.archive_id
                    WHERE a.id IS NULL
                       OR (s.sjh IS NOT NULL AND s.sjh IS DISTINCT FROM a.sjh)
                       OR (s.bah IS NOT NULL AND app.numeric_code_key(s.bah) IS DISTINCT FROM app.numeric_code_key(a.bah))
                       OR (s.sjh IS NULL AND app.resolve_archive_id(s.bah,NULL,false) IS DISTINCT FROM a.id)
                )
                """.formatted(stage.table), Boolean.class);
        if (!Boolean.FALSE.equals(conflict)) {
            throw new BusinessException(409, "导入期间主档编号或归属已变化，请重新校验");
        }
    }
}
