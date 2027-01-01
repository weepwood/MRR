package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.entity.ArchiveExportJob;
import com.weepwood.imgapi.repository.ArchiveExportJobRepository;
import com.weepwood.imgapi.service.ArchiveExportExecutionAccess;
import com.weepwood.imgapi.service.impl.ArchiveExportTempFileManager;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.UUID;

/** Test-only, never registered. Assumes ALL worker mutations use this protocol. */
final class ExportAttemptFence {
    record Attempt(String id, long epoch, UUID token) {}
    private record Sealed(String path, long length, String digest) {}

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ArchiveExportJobRepository jobs;
    private final ArchiveExportExecutionAccess access;
    private final ArchiveExportTempFileManager files;
    private final boolean enabled;

    ExportAttemptFence(JdbcTemplate db, PlatformTransactionManager manager, ArchiveExportExecutionAccess access,
                       ArchiveExportTempFileManager files, boolean enabled) {
        this.db = db;
        this.tx = new TransactionTemplate(manager);
        tx.setTimeout(5);
        this.jobs = new ArchiveExportJobRepository(db);
        this.access = access;
        this.files = files;
        this.enabled = enabled && Boolean.getBoolean("mrr.test.export.ownership.synthetic");
    }

    private void checkEnabled() {
        if (!enabled) throw new IllegalStateException("Synthetic ownership fence disabled");
    }

    // Every transition locks the job first. Publication takes the existing authorization locks before this one.
    private ArchiveExportJob locked(String id) {
        checkEnabled();
        db.queryForObject("SELECT id FROM app.archive_export_job WHERE id=CAST(? AS uuid) FOR UPDATE", UUID.class, id);
        return jobs.findById(id).orElseThrow();
    }

    Attempt observe(String id) {
        checkEnabled();
        return db.query("""
                SELECT epoch,token FROM app.mrr_test_export_attempt WHERE job_id=CAST(? AS uuid) AND state='ACTIVE'
                """, (r, n) -> new Attempt(id, r.getLong(1), r.getObject(2, UUID.class)), id)
                .stream().findFirst().orElse(null);
    }

    private Attempt assign(String id, long epoch) {
        var attempt = new Attempt(id, epoch, UUID.randomUUID());
        requireOne(db.update("""
                INSERT INTO app.mrr_test_export_attempt(job_id,epoch,token) VALUES (CAST(? AS uuid),?,?)
                """, id, epoch, attempt.token()));
        return attempt;
    }

    Attempt claim(String id) {
        return tx.execute(status -> {
            var job = locked(id);
            if (!"PENDING".equals(job.getStatus()) || job.getFilePath() != null || job.getCancelRequested()
                    || observe(id) != null) return null;
            if (jobs.markProcessing(id, job.getFileName(), null, LocalDateTime.now().plusHours(1)) != 1) return null;
            return assign(id, 1);
        });
    }

    private boolean current(ArchiveExportJob job, Attempt a) {
        return "PROCESSING".equals(job.getStatus()) && job.getFilePath() == null && a.equals(observe(job.getId()));
    }

    boolean renew(Attempt a) {
        return tx.execute(status -> {
            var job = locked(a.id());
            if (!current(job, a) || job.getCancelRequested()) return false;
            return db.update("""
                    UPDATE app.mrr_test_export_attempt SET heartbeat=clock_timestamp()
                    WHERE token=? AND state='ACTIVE'
                    """, a.token()) == 1;
        });
    }

    Attempt replace(Attempt observed) {
        return tx.execute(status -> {
            var job = locked(observed.id());
            if (!current(job, observed) || job.getCancelRequested()) return null;
            // Age is only eligibility. Retiring this exact generation and assigning a distinct output
            // capability in one transaction is what prevents the previous writer from publishing.
            if (db.update("""
                    UPDATE app.mrr_test_export_attempt SET state='REPLACED'
                    WHERE job_id=CAST(? AS uuid) AND epoch=? AND token=? AND state='ACTIVE'
                      AND heartbeat <= clock_timestamp() - interval '1 minute'
                    """, observed.id(), observed.epoch(), observed.token()) != 1) return null;
            jobs.updateProgress(observed.id(), 0);
            return assign(observed.id(), Math.incrementExact(observed.epoch()));
        });
    }

    boolean progress(Attempt a, int count) {
        return tx.execute(status -> {
            var job = locked(a.id());
            if (!current(job, a) || job.getCancelRequested() || count < 0 || count > job.getPlannedCount()) return false;
            jobs.updateProgress(a.id(), count);
            return true;
        });
    }

    boolean failOrCancel(Attempt a) {
        return tx.execute(status -> {
            var job = locked(a.id());
            if (!current(job, a)) return false;
            boolean cancel = job.getCancelRequested();
            requireOne(cancel ? jobs.markCancelled(a.id(), LocalDateTime.now())
                    : jobs.markFailed(a.id(), "Synthetic attempt failed", LocalDateTime.now()));
            retire(a, cancel ? "CANCELLED" : "FAILED");
            return true;
        });
    }

    private void retire(Attempt a, String state) {
        requireOne(db.update("UPDATE app.mrr_test_export_attempt SET state=? WHERE token=? AND state='ACTIVE'",
                state, a.token()));
    }

    private static void requireOne(int changed) {
        if (changed != 1) throw new IllegalStateException("Attempt state changed");
    }

    Writer open(Attempt a) throws IOException {
        var job = tx.execute(status -> {
            var active = locked(a.id());
            if (!current(active, a) || active.getCancelRequested()) throw new IllegalStateException("No active attempt");
            requireOne(db.update("""
                    UPDATE app.mrr_test_export_attempt SET opened=true WHERE token=? AND state='ACTIVE' AND NOT opened
                    """, a.token()));
            return active;
        });
        access.require(job);
        // The writer can be paused after this point. It never acquires a path shared with a later attempt.
        var reservation = files.reserve(a.token().toString(), job.getEstimatedBytes(),
                job.getFormat().toLowerCase(Locale.ROOT));
        try {
            Files.createFile(reservation.path());
            return new Writer(a, reservation, files.openOutput(reservation));
        } catch (IOException | RuntimeException failure) {
            reservation.close();
            throw failure;
        }
    }

    final class Writer implements AutoCloseable {
        private final Attempt attempt;
        private final ArchiveExportTempFileManager.Reservation reservation;
        private final OutputStream stream;
        private boolean closed;

        private Writer(Attempt attempt, ArchiveExportTempFileManager.Reservation reservation, OutputStream stream) {
            this.attempt = attempt;
            this.reservation = reservation;
            this.stream = stream;
        }

        Path path() { return reservation.path(); }
        OutputStream stream() { return stream; }
        void finish() throws IOException { closeOutput(true); }
        @Override public void close() throws IOException { closeOutput(false); }

        // Closing a failed stream permits cleanup only, NOT publication. No proof of close means no automatic deletion.
        private void closeOutput(boolean complete) throws IOException {
            if (closed) return;
            closed = true;
            try (reservation) {
                stream.close();
                long length = Files.size(path());
                String digest = null;
                if (complete && length > 0) {
                    try (var input = Files.newInputStream(path())) { digest = DigestUtils.sha256Hex(input); }
                }
                requireOne(db.update("""
                        UPDATE app.mrr_test_export_attempt SET sealed_path=?,size_bytes=?,sha256=?
                        WHERE token=? AND opened AND sealed_path IS NULL
                        """, path().toString(), length, digest, attempt.token()));
            }
        }
    }

    boolean publish(Attempt a) throws IOException {
        checkEnabled();
        var sealed = db.query("""
                SELECT sealed_path,size_bytes,sha256 FROM app.mrr_test_export_attempt
                WHERE job_id=CAST(? AS uuid) AND epoch=? AND token=? AND state='ACTIVE'
                  AND sha256 IS NOT NULL AND size_bytes>0
                """, (r, n) -> new Sealed(r.getString(1), r.getLong(2), r.getString(3)),
                a.id(), a.epoch(), a.token()).stream().findFirst().orElse(null);
        if (sealed == null) return false;
        var job = jobs.findById(a.id()).orElseThrow();
        try (var lease = files.openDownload(sealed.path(), job.getOwnerUserId())) {
            if (lease.length() != sealed.length() || !lease.matchesSha256(sealed.digest())) return false;
            return access.publish(job, () -> {
                var active = locked(a.id());
                if (!current(active, a) || active.getCancelRequested()
                        || !job.getOwnerUserId().equals(active.getOwnerUserId())
                        || !job.getFormat().equals(active.getFormat())) return 0;
                requireOne(jobs.setOutputFile(a.id(), sealed.path()));
                requireOne(jobs.markSuccess(a.id(), sealed.length(), sealed.digest(), LocalDateTime.now()));
                retire(a, "PUBLISHED");
                return 1;
            }) == 1;
        }
    }

    // Retirement is irreversible and tokens are never reused. Do not infer deletion rights from a timeout.
    boolean clean(Attempt a) {
        checkEnabled();
        var paths = db.queryForList("""
                SELECT sealed_path FROM app.mrr_test_export_attempt a JOIN app.archive_export_job j ON j.id=a.job_id
                WHERE a.job_id=CAST(? AS uuid) AND a.epoch=? AND a.token=?
                AND a.state IN ('REPLACED','FAILED','CANCELLED') AND a.sealed_path IS NOT NULL
                AND j.file_path IS DISTINCT FROM a.sealed_path
                """, String.class, a.id(), a.epoch(), a.token());
        return paths.size() == 1 && files.deleteManagedFile(paths.getFirst());
    }
}
