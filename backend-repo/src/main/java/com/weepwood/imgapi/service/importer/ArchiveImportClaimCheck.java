package com.weepwood.imgapi.service.importer;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.repository.ArchiveClaimGuard;
import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Rejects conflicting file claims and collisions with existing identity records.
 * This is not a database resolver, source authority check, or permission decision.
 */
public final class ArchiveImportClaimCheck {
    private ArchiveImportClaimCheck() {}

    public record Claim(int sourceRow, String bah, String sjh) {}

    public enum Stage {
        SCAN("mrr_scan_import_stage"), BOX("mrr_archive_box_import_stage"), STATISTICS("mrr_statistics_import_stage");
        final String table;
        Stage(String table) { this.table = table; }
    }

    /** Validate only new or changed identifiers, never relink a metadata-only edit. */
    public static void validateManual(ArchiveClaimGuard guard, String bah, String sjh) {
        String rawBah = MedicalRecordCodeUtils.normalize(bah);
        String rawSjh = MedicalRecordCodeUtils.normalize(sjh);
        if (rawSjh == null && MedicalRecordCodeUtils.requiresSjhForBah(rawBah)) {
            throw new BusinessException(400, "病案号达到 10000000 时请同时填写上架号");
        }
        var key = keys(rawBah, rawSjh);
        if (lowShelfConflict(key)) {
            throw new BusinessException(409, "低位病案号与上架号不一致，请核实来源");
        }
        lockManual(guard);
        if (guard.conflictsWithClaim(rawBah, rawSjh)) {
            throw new BusinessException(409, "编号与已有病案归属冲突，请核实原始编号");
        }
    }

    public static void lockManual(ArchiveClaimGuard guard) {
        if (guard.archiveWriteBusy()) {
            throw new BusinessException(409, "暂时无法复核主档，请刷新后重试");
        }
    }

    /** PostgreSQL may resolve a different stay even if both sets of identifiers are valid. */
    public static void requirePreservedOwner(Long original, Long saved) {
        if (original != null && !original.equals(saved)) {
            throw new BusinessException(409, "改号会改变原有归属，已取消保存，请核实后按归属更正流程处理");
        }
    }

    /** All three imports take this transaction lock before resolving or creating masters.
     * Standalone SQL and legacy writers do not participate. Never infer write authority here. */
    public static void validateExisting(JdbcTemplate jdbc, Stage stage, boolean dryRun, DataExchangeImportSupport.ErrorCollector errors) {
        if (!dryRun) {
            // A caller may already own a fixed snapshot. Waiting for the lock cannot
            // refresh it, and starting a separate transaction would break atomicity.
            if (!"read committed".equals(jdbc.queryForObject("SHOW transaction_isolation", String.class))) {
                throw new BusinessException(409, "无法在当前事务中复核主档，请使用 READ COMMITTED 事务重新导入");
            }
            jdbc.execute("select pg_advisory_xact_lock(hashtext('mrr.archive.identity.import'))");
        }
        if (stage != Stage.STATISTICS) resolveExisting(jdbc, stage);
        // Numeric equivalence permits matching an established master, but cannot
        // decide which raw BAH to persist when creating or completing one.
        if (stage == Stage.SCAN) {
            jdbc.query("""
                    WITH ambiguous AS (
                        SELECT sjh FROM pg_temp.mrr_scan_import_stage
                        WHERE sjh IS NOT NULL
                        GROUP BY sjh HAVING count(DISTINCT bah) > 1
                    )
                    SELECT s.source_row FROM pg_temp.mrr_scan_import_stage s
                    JOIN ambiguous c ON c.sjh=s.sjh
                    LEFT JOIN app.mr_archive a ON a.id=s.archive_id
                    WHERE a.bah IS NULL ORDER BY s.source_row
                    """, (RowCallbackHandler) row ->
                    errors.add(row.getInt(1), "bah", "同一上架号有多种原始病案号，无法确定建档编号", ""));
        }
        // The legacy statistics trigger copies the raw BAH into the master even
        // on first registration. Numeric equivalence cannot authorize a rewrite.
        String statistics = stage == Stage.STATISTICS ? """
            OR EXISTS (
                SELECT 1 FROM app.mr_archive a WHERE a.sjh=s.sjh
                  AND a.bah IS NOT NULL AND s.bah IS NOT NULL AND a.bah<>s.bah
            )
            OR EXISTS (
                SELECT 1 FROM app.mr_statistics t WHERE t.sjh=s.sjh LIMIT 1 OFFSET 1
            )
            OR EXISTS (
                SELECT 1 FROM app.mr_statistics t LEFT JOIN app.mr_archive a ON a.id=t.archive_id
                WHERE app.numeric_code_key(t.sjh)=app.numeric_code_key(s.sjh)
                  AND (t.sjh IS DISTINCT FROM s.sjh OR t.bah IS DISTINCT FROM s.bah
                       OR (t.archive_id IS NOT NULL AND (a.id IS NULL OR a.sjh IS DISTINCT FROM s.sjh
                           OR a.bah IS DISTINCT FROM s.bah)))
            )
            """ : "";
        String source = switch (stage) {
            case SCAN -> "app.mr_scan t WHERE t.folder=s.folder AND t.filename=s.filename";
            case BOX -> "app.mr_archive_box_record t WHERE (t.sjh=s.sjh OR t.archive_id=s.archive_id)";
            case STATISTICS -> null;
        };
        // A matching path or box key permits metadata edits, never a change of owner.
        String sourceConflict = source == null ? "" : """
                OR EXISTS (SELECT 1 FROM %s
                    AND (t.bah IS DISTINCT FROM s.bah OR t.sjh IS DISTINCT FROM s.sjh
                         OR (t.archive_id IS NOT NULL AND t.archive_id IS DISTINCT FROM s.archive_id)))
                OR (s.sjh IS NULL AND s.archive_id IS NOT NULL
                    AND app.numeric_code_key(s.bah) ~ '^[1-9][0-9]{0,6}$'
                    AND s.archive_id IS DISTINCT FROM
                        (SELECT archive_id FROM app.resolve_archive_identity_v1(s.bah,NULL)))
                """.formatted(source);
        // An equivalent but differently formatted SJH would be inserted as a new raw key.
        // Do not silently change the original codes, which may also locate image files.
        jdbc.query("""
                SELECT s.source_row FROM pg_temp.%s s
                WHERE s.sjh IS NOT NULL AND (
                    %s
                    %s
                ) %s ORDER BY s.source_row
                """.formatted(stage.table, ArchiveClaimGuard.SHELF_CONFLICT, statistics, sourceConflict), (RowCallbackHandler) row ->
                errors.add(row.getInt(1), "bah/sjh", "与现有病案身份或原始编号冲突，请先核实关联", ""));
    }

    private static void resolveExisting(JdbcTemplate jdbc, Stage stage) {
        if (stage == Stage.STATISTICS) throw new IllegalArgumentException("统计登记不使用扫描和装箱暂存关联");
        jdbc.update("""
                UPDATE pg_temp.%s s SET archive_id = CASE WHEN s.sjh IS NOT NULL THEN
                    (SELECT a.id FROM app.mr_archive a WHERE a.sjh=s.sjh)
                    ELSE app.resolve_archive_id(s.bah,NULL,false) END
                """.formatted(stage.table));
    }

    public static void requireExpectedWrites(int expected, int actual) {
        if (actual != expected) throw new BusinessException(409, "导入期间记录或主档归属已变化，请重新校验");
    }

    private static final class Group {
        private String bahKey;
        private String rawSelector;
        private String effectiveShelf;
        private boolean seen;
        private boolean conflict;
        private boolean aliases;

        void observe(String bah, String raw, String effective) {
            if (!bah.isEmpty()) {
                if (bahKey != null && !bahKey.equals(bah)) conflict = true;
                if (bahKey == null) bahKey = bah;
            }
            if (seen) {
                if (!Objects.equals(rawSelector, raw)) aliases = true;
                if (!Objects.equals(effectiveShelf, effective)) conflict = true;
            } else {
                rawSelector = raw;
                effectiveShelf = effective;
                seen = true;
            }
        }
    }

    private record Keys(String bah, String shelf, boolean low) {}

    private static Keys keys(String rawBah, String rawSjh) {
        String bah = MedicalRecordCodeUtils.toSearchTerm(rawBah);
        boolean low = bah.matches("[1-9][0-9]{0,6}");
        String shelf = MedicalRecordCodeUtils.toSearchTerm(rawSjh);
        if (shelf.isEmpty() && low) shelf = bah;
        return new Keys(bah, shelf, low);
    }

    private static boolean lowShelfConflict(Keys key) {
        return key.low() && key.shelf().matches("[0-9]+") && !key.bah().equals(key.shelf());
    }

    public static void validate(List<Claim> claims, DataExchangeImportSupport.ErrorCollector errors) {
        Map<String, Group> shelves = new HashMap<>();
        Map<String, Group> lowBahs = new HashMap<>();
        for (Claim claim : claims) {
            Keys key = keys(claim.bah(), claim.sjh());
            String selector = claim.sjh() == null ? "BAH:" + claim.bah() : "SJH:" + claim.sjh();
            if (!key.shelf().isEmpty()) {
                shelves.computeIfAbsent(key.shelf(), ignored -> new Group())
                        .observe(key.bah(), selector, key.shelf());
            }
            if (key.low()) {
                lowBahs.computeIfAbsent(key.bah(), ignored -> new Group())
                        .observe(key.bah(), selector, key.shelf());
            }
        }
        // Report every affected row, including exact duplicate file rows.
        // Do not log or echo raw medical identifiers.
        for (Claim claim : claims) {
            Keys key = keys(claim.bah(), claim.sjh());
            Group shelf = shelves.get(key.shelf());
            Group low = key.low() ? lowBahs.get(key.bah()) : null;
            if (shelf != null && shelf.conflict) {
                errors.add(claim.sourceRow(), "bah/sjh", "文件内同一上架号对应多个不同病案号，请核实来源", "");
            } else if (low != null && low.conflict) {
                errors.add(claim.sourceRow(), "bah/sjh", "文件内同一低位病案号对应多个上架号，请核实来源", "");
            } else if (lowShelfConflict(key)) {
                errors.add(claim.sourceRow(), "bah/sjh", "低位病案号与上架号不一致，请核实来源后再导入", "");
            } else if (shelf != null && shelf.aliases) {
                errors.add(claim.sourceRow(), "sjh", "文件内同一身份存在不同原始查询编号，请核实后统一提交", "");
            }
        }
    }
}
