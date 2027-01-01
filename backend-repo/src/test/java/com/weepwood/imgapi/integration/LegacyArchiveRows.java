package com.weepwood.imgapi.integration;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Seed a pre-migration inconsistency on a disposable database. Only the specified
 * fixture statement uses the old trigger set. DDL and seed share a transaction:
 * neither other sessions nor application code see a committed protection gap.
 * All original resolvers, foreign keys and audit triggers remain active.
 */
public final class LegacyArchiveRows {
    private LegacyArchiveRows() {}

    public static int update(JdbcTemplate jdbc, String sql, Object... args) {
        return seed(jdbc, sql, () -> jdbc.update(sql, args));
    }

    public static <T> T queryForObject(JdbcTemplate jdbc, String sql, Class<T> type, Object... args) {
        return seed(jdbc, sql, () -> jdbc.queryForObject(sql, type, args));
    }

    // Flush pending FK events before DDL. Statistics creates a master in a BEFORE
    // trigger, so the source FK must again be deferred during the fixture statement.
    private static void flushDeferredSourceChecks(JdbcTemplate jdbc) {
        jdbc.execute("SET CONSTRAINTS app.mr_archive_source_statistics_id_fkey IMMEDIATE");
        jdbc.execute("SET CONSTRAINTS app.mr_archive_source_statistics_id_fkey DEFERRED");
    }

    private static <T> T seed(JdbcTemplate jdbc, String sql, Supplier<T> fixture) {
        var tx = new TransactionTemplate(new DataSourceTransactionManager(Objects.requireNonNull(jdbc.getDataSource())));
        return tx.execute(status -> {
            String timeout = jdbc.queryForObject("SHOW lock_timeout", String.class);
            jdbc.execute("SET LOCAL lock_timeout = '3s'");
            flushDeferredSourceChecks(jdbc);
            jdbc.execute("ALTER TABLE app.mr_archive DISABLE TRIGGER trg_mrr_archive_guard_insert, "
                    + "DISABLE TRIGGER trg_mrr_archive_guard_update");
            String text = sql.toLowerCase(java.util.Locale.ROOT);
            String source = text.contains("app.mr_archive_box_record") ? "mr_archive_box_record"
                    : text.contains("app.mr_scan") ? "mr_scan"
                    : text.contains("app.mr_statistics") ? "mr_statistics" : null;
            if (source != null) jdbc.execute("ALTER TABLE app." + source + " DISABLE TRIGGER zz_mrr_archive_link");
            T result = fixture.get();
            flushDeferredSourceChecks(jdbc);
            if (source != null) {
                jdbc.execute("ALTER TABLE app." + source + " ENABLE TRIGGER zz_mrr_archive_link");
                if (!Boolean.TRUE.equals(jdbc.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM pg_trigger WHERE tgrelid=?::regclass
                          AND tgname='zz_mrr_archive_link' AND tgenabled='O')
                        """, Boolean.class, "app." + source))) {
                    throw new IllegalStateException("Missing source guard after fixture");
                }
            }
            jdbc.execute("ALTER TABLE app.mr_archive ENABLE TRIGGER trg_mrr_archive_guard_insert, "
                    + "ENABLE TRIGGER trg_mrr_archive_guard_update");
            if (jdbc.queryForObject("""
                    SELECT count(*) FROM pg_trigger WHERE tgrelid='app.mr_archive'::regclass
                      AND tgname IN ('trg_mrr_archive_guard_insert','trg_mrr_archive_guard_update')
                      AND tgenabled='O'
                    """, Integer.class) != 2) {
                throw new IllegalStateException("Missing archive write guards after fixture");
            }
            jdbc.queryForObject("SELECT set_config('lock_timeout', ?, true)", String.class, timeout);
            return result;
        });
    }
}
