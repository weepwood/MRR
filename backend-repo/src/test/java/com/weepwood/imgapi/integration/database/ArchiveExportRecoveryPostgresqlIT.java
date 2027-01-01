package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.config.ArchiveExportProperties;
import com.weepwood.imgapi.dto.req.ArchiveExportJobRequest;
import com.weepwood.imgapi.dto.resp.ArchiveExportSummary;
import com.weepwood.imgapi.entity.ArchiveExportJob;
import com.weepwood.imgapi.entity.PathDO;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.repository.ArchiveExportJobRepository;
import com.weepwood.imgapi.repository.ArchiveExportJobRepository.RecoveryCursor;
import com.weepwood.imgapi.service.ArchiveExportJobService;
import com.weepwood.imgapi.service.ArchiveExportService;
import com.weepwood.imgapi.service.impl.ArchiveExportTempFileManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ArchiveExportRecoveryPostgresqlIT extends PostgresqlIntegrationTestSupport {
    private static final LocalDateTime SAME_TIME = LocalDateTime.of(2026, 1, 1, 0, 0);
    @Autowired JdbcTemplate jdbc;
    @TempDir Path directory;
    private ArchiveExportJobRepository repository;

    @BeforeEach
    void clearDisposableJobs() {
        jdbc.update("DELETE FROM app.archive_export_job");
        repository = new ArchiveExportJobRepository(jdbc);
    }

    @Test
    void emptyRecoveryHasNoBoundaryOrPage() {
        assertThat(repository.findRecoveryUpperBound()).isEmpty();
        assertThat(repository.findRecoveryPage(null, null, 20)).isEmpty();
    }

    @Test
    void equalTimestampsUseUuidAsAStableTieBreakerAcrossPages() {
        insert(3); insert(1); insert(2);
        var upper = repository.findRecoveryUpperBound().orElseThrow();
        assertThat(upper.id()).isEqualTo(id(3));
        var first = repository.findRecoveryPage(null, upper, 1);
        assertThat(first).extracting(ArchiveExportJob::getId).containsExactly(id(1));
        var second = repository.findRecoveryPage(cursor(first.getFirst()), upper, 1);
        assertThat(second).extracting(ArchiveExportJob::getId).containsExactly(id(2));
        var third = repository.findRecoveryPage(cursor(second.getFirst()), upper, 1);
        assertThat(third).extracting(ArchiveExportJob::getId).containsExactly(id(3));
        assertThat(repository.findRecoveryPage(cursor(third.getFirst()), upper, 1)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUCCESS", "FAILED", "CANCELLED", "EXPIRED"})
    void aCapturedBoundaryExcludesNewerJobsAndIgnoresTerminalStates(String terminal) {
        insert(1); insert(2);
        jdbc.update("UPDATE app.archive_export_job SET status=? WHERE id=CAST(? AS UUID)", terminal, id(2));
        var upper = repository.findRecoveryUpperBound().orElseThrow();
        insert(3);
        jdbc.update("UPDATE app.archive_export_job SET created_at=? WHERE id=CAST(? AS UUID)", SAME_TIME.plusSeconds(1), id(3));
        assertThat(repository.findRecoveryPage(null, upper, 20))
                .extracting(ArchiveExportJob::getId).containsExactly(id(1));
    }

    @Test
    void terminalRowsDisappearingBetweenPagesDoNotCauseOffsetSkips() {
        insert(1); insert(2); insert(3);
        var upper = repository.findRecoveryUpperBound().orElseThrow();
        var first = repository.findRecoveryPage(null, upper, 1).getFirst();
        jdbc.update("UPDATE app.archive_export_job SET status='CANCELLED' WHERE id=CAST(? AS UUID)", id(2));
        assertThat(repository.findRecoveryPage(cursor(first), upper, 1))
                .extracting(ArchiveExportJob::getId).containsExactly(id(3));
    }

    @Test
    void repositoryCapsEvenAnOversizedPageRequestAtTwoHundredRows() {
        for (int index = 1; index <= 205; index++) insert(index);
        var upper = repository.findRecoveryUpperBound().orElseThrow();
        assertThat(repository.findRecoveryPage(null, upper, Integer.MAX_VALUE)).hasSize(200);
        assertThat(repository.findRecoveryPage(null, upper, 0)).hasSize(1);
    }

    @Test
    void aOneSlotExecutorEventuallyCompletesAllRecoveredJobsWithoutFailingOverflow() throws Exception {
        insert(1); insert(2); insert(3);
        Path partial = Files.write(directory.toRealPath().resolve(id(1) + ".zip"), new byte[]{2, 3});
        jdbc.update("UPDATE app.archive_export_job SET status='PROCESSING', file_path=? WHERE id=CAST(? AS UUID)",
                partial.toString(), id(1));
        jdbc.update("UPDATE app.archive_export_job SET expires_at=? WHERE id=CAST(? AS UUID)", SAME_TIME.minusDays(1), id(2));
        var executor = new OneSlotExecutor();
        ArchiveExportService exporter = exporter();
        var service = service(repository, exporter, executor);
        service.recoverJobsAfterRestart();
        service.continueStartupRecovery();
        assertThat(repository.findById(id(2)).orElseThrow().getStatus()).isEqualTo("PENDING");
        for (int index = 1; index <= 3; index++) {
            executor.tasks.removeFirst().run();
            service.continueStartupRecovery();
        }
        service.recoverJobsAfterRestart();
        assertThat(executor.tasks).isEmpty();
        for (int index = 1; index <= 3; index++) {
            var job = repository.findById(id(index)).orElseThrow();
            assertThat(job.getStatus()).isEqualTo("SUCCESS");
            assertThat(job.getOutputBytes()).isEqualTo(1);
            assertThat(Path.of(job.getFilePath())).exists().hasSize(1);
            assertThat(job.getExpiresAt()).isAfter(LocalDateTime.now());
        }
        verify(exporter, times(3)).prepareArchive(anyString(), anyString());
    }

    @Test
    void cancellationAfterThePageReadPreventsSubmissionAndCleansOnlyTheCancelledFile() throws Exception {
        insert(1);
        Path partial = Files.write(directory.toRealPath().resolve("synthetic-partial.zip"), new byte[]{1});
        jdbc.update("UPDATE app.archive_export_job SET file_path=? WHERE id=CAST(? AS UUID)", partial.toString(), id(1));
        var racing = new ArchiveExportJobRepository(jdbc) {
            @Override public int resetToPending(String id) {
                requestCancel(id);
                return super.resetToPending(id);
            }
        };
        var executor = new OneSlotExecutor();
        service(racing, exporter(), executor).recoverJobsAfterRestart();
        assertThat(repository.findById(id(1)).orElseThrow().getStatus()).isEqualTo("CANCELLED");
        assertThat(partial).doesNotExist(); assertThat(executor.tasks).isEmpty();
    }

    @Test
    void aSuccessWinningTheCancellationUpdateKeepsItsFile() throws Exception {
        insert(1); repository.requestCancel(id(1));
        Path success = Files.write(directory.toRealPath().resolve("synthetic-success.zip"), new byte[]{1});
        jdbc.update("UPDATE app.archive_export_job SET file_path=? WHERE id=CAST(? AS UUID)", success.toString(), id(1));
        var racing = new ArchiveExportJobRepository(jdbc) {
            @Override public int markCancelled(String id, LocalDateTime time) {
                jdbc.update("UPDATE app.archive_export_job SET status='SUCCESS' WHERE id=CAST(? AS UUID)", id);
                return super.markCancelled(id, time);
            }
        };
        var executor = new OneSlotExecutor();
        service(racing, exporter(), executor).recoverJobsAfterRestart();
        assertThat(success).exists(); assertThat(executor.tasks).isEmpty();
        assertThat(repository.findById(id(1)).orElseThrow().getStatus()).isEqualTo("SUCCESS");
    }

    @ParameterizedTest
    @ValueSource(strings = {"read", "claim"})
    void runtimeWorkerOutageAfterEmptyStartupRecoversOnceWithoutRestart(String phase) throws Exception {
        var flaky = new ArchiveExportJobRepository(jdbc) {
            boolean fail = true;
            @Override public java.util.Optional<ArchiveExportJob> findById(String id) {
                if (fail && phase.equals("read")) {
                    fail = false;
                    throw new DataAccessResourceFailureException("synthetic");
                }
                return super.findById(id);
            }
            @Override public int markProcessing(String id, String name, String path, LocalDateTime expiry) {
                if (fail && phase.equals("claim")) {
                    fail = false;
                    throw new DataAccessResourceFailureException("synthetic");
                }
                return super.markProcessing(id, name, path, expiry);
            }
        };
        var executor = new OneSlotExecutor();
        var exporter = exporter();
        var service = service(flaky, exporter, executor);
        service.recoverJobsAfterRestart();
        insert(1);
        agePending();
        service.reconcilePendingJobs();
        assertThat(executor.tasks).hasSize(1);
        assertThatThrownBy(() -> executor.tasks.removeFirst().run())
                .isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(repository.findById(id(1)).orElseThrow().getStatus()).isEqualTo("PENDING");
        service.reconcilePendingJobs();
        assertThat(executor.tasks).isEmpty();
        agePending();
        service.reconcilePendingJobs();
        executor.tasks.removeFirst().run();
        service.reconcilePendingJobs();
        assertThat(executor.tasks).isEmpty();
        var job = repository.findById(id(1)).orElseThrow();
        assertThat(job.getStatus()).isEqualTo("SUCCESS");
        assertThat(Path.of(job.getFilePath())).hasSize(1);
        verify(exporter, times(1)).prepareArchive(anyString(), anyString());
    }

    @Test
    void pendingSweepHonorsFreshRowsProcessingAndTerminalWinners() throws Exception {
        var executor = new OneSlotExecutor();
        var service = service(repository, exporter(), executor);
        service.recoverJobsAfterRestart();
        insert(1); insert(2); insert(3); insert(4);
        agePending();
        insert(5);
        var selected = repository.findStalePending(null, 20);
        assertThat(selected).extracting(row -> row.id()).containsExactly(id(1), id(2), id(3), id(4));
        assertThat(repository.markProcessing(id(1), "synthetic.zip", null, SAME_TIME)).isOne();
        assertThat(repository.markProcessing(id(2), "synthetic.zip", null, SAME_TIME)).isOne();
        assertThat(repository.markSuccess(id(2), 1L, "synthetic", SAME_TIME)).isOne();
        assertThat(repository.requestCancel(id(3))).isOne();
        // Same timestamp, different state: the guard must check both fields.
        jdbc.update("UPDATE app.archive_export_job SET updated_at=? WHERE id IN (CAST(? AS uuid), CAST(? AS uuid))",
                selected.getFirst().updatedAt(), id(1), id(2));
        assertThat(repository.refreshPendingForRetry(selected.get(3))).isTrue();
        jdbc.update("UPDATE app.archive_export_job SET updated_at=LOCALTIMESTAMP - INTERVAL '4 minutes' WHERE id=CAST(? AS uuid)", id(4));
        for (var candidate : selected) assertThat(repository.refreshPendingForRetry(candidate)).isFalse();
        jdbc.update("UPDATE app.archive_export_job SET updated_at=LOCALTIMESTAMP - INTERVAL '5 minutes' WHERE id=CAST(? AS uuid)", id(3));
        service.reconcilePendingJobs();
        assertThat(executor.tasks).isEmpty();
        assertThat(repository.findById(id(1)).orElseThrow().getStatus()).isEqualTo("PROCESSING");
        assertThat(repository.findById(id(2)).orElseThrow().getStatus()).isEqualTo("SUCCESS");
        var cancelled = repository.findById(id(3)).orElseThrow();
        assertThat(cancelled.getStatus()).isEqualTo("CANCELLED");
        assertThat(cancelled.getCompletedAt()).isNotNull();
        assertThat(repository.findById(id(5)).orElseThrow().getStatus()).isEqualTo("PENDING");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void fullQueueDefersOneRowThenWrapsAndHonorsCancellation(boolean cancel) throws Exception {
        var executor = new OneSlotExecutor();
        var exporter = exporter();
        var service = service(repository, exporter, executor);
        service.recoverJobsAfterRestart();
        insert(1); insert(2); insert(3);
        agePending();
        service.reconcilePendingJobs(); // 1 owns the only slot
        service.reconcilePendingJobs(); // 2 was refreshed but rejected by the executor
        assertThat(executor.tasks).hasSize(1);
        assertThat(repository.findById(id(2)).orElseThrow().getStatus()).isEqualTo("PENDING");
        assertThat(repository.findStalePending(null, 20)).extracting(row -> row.id()).containsExactly(id(3));
        executor.tasks.removeFirst().run();
        assertThat(repository.findById(id(1)).orElseThrow().getStatus()).isEqualTo("SUCCESS");

        service.reconcilePendingJobs(); // 3 can advance while 2 cools down
        executor.tasks.removeFirst().run();
        assertThat(repository.findById(id(3)).orElseThrow().getStatus()).isEqualTo("SUCCESS");
        service.reconcilePendingJobs(); // exhausted page must wrap the cursor
        assertThat(executor.tasks).isEmpty();
        if (cancel) assertThat(repository.requestCancel(id(2))).isOne();
        agePending(); // no sleep: same database timestamp as 3, lower UUID
        service.reconcilePendingJobs();
        assertThat(executor.tasks).hasSize(cancel ? 0 : 1);
        if (!cancel) executor.tasks.removeFirst().run();
        var second = repository.findById(id(2)).orElseThrow();
        assertThat(second.getStatus()).isEqualTo(cancel ? "CANCELLED" : "SUCCESS");
        assertThat(second.getCompletedAt()).isNotNull();
        if (cancel) assertThat(second.getFilePath()).isNull();
        service.reconcilePendingJobs();
        assertThat(executor.tasks).isEmpty();
        verify(exporter, times(cancel ? 2 : 3)).prepareArchive(anyString(), anyString());
    }

    @Test
    void pendingCursorUsesUuidTieBreakerAndKeepsItsUpperBound() {
        insert(3); insert(1); insert(2);
        agePending();
        var page = repository.findStalePending(null, 1);
        assertThat(page).extracting(row -> row.id()).containsExactly(id(1));
        var after = page.getFirst();
        var next = repository.findStalePending(after, 1);
        assertThat(next).extracting(row -> row.id()).containsExactly(id(2));
        assertThat(next.getFirst().cutoff()).isEqualTo(after.cutoff());
        assertThat(repository.findStalePending(next.getFirst(), 20))
                .extracting(row -> row.id()).containsExactly(id(3));
    }

    @ParameterizedTest
    @ValueSource(strings = {"uncommitted", "committed", "cancelled", "replaced", "lost-claim-ack"})
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void exitedWorkerReconcilesOnlyItsOwnClaimWithoutReplayingOutput(String phase) throws Exception {
        var flaky = new ArchiveExportJobRepository(jdbc) {
            @Override public int markProcessing(String id, String name, String path, LocalDateTime expiry) {
                int changed = super.markProcessing(id, name, path, expiry);
                if ("lost-claim-ack".equals(phase)) throw new DataAccessResourceFailureException("synthetic");
                return changed;
            }
            @Override public int markSuccess(String id, long bytes, String sha, LocalDateTime time) {
                if ("committed".equals(phase)) super.markSuccess(id, bytes, sha, time);
                throw new DataAccessResourceFailureException("synthetic lost acknowledgement");
            }
            @Override public int markFailed(String id, String message, LocalDateTime time) {
                throw new DataAccessResourceFailureException("synthetic outage");
            }
        };
        var executor = new OneSlotExecutor();
        var exporter = exporter();
        var service = service(flaky, exporter, executor);
        service.recoverJobsAfterRestart();
        insert(1);
        agePending();
        service.reconcilePendingJobs();
        assertThatThrownBy(() -> executor.tasks.removeFirst().run())
                .isInstanceOf(DataAccessResourceFailureException.class);
        if ("lost-claim-ack".equals(phase)) {
            service.reconcilePendingJobs();
            assertThat(repository.findById(id(1)).orElseThrow().getStatus()).isEqualTo("FAILED");
            verifyNoInteractions(exporter);
            clearDisposableJobs();
            return;
        }
        var output = Path.of(repository.findById(id(1)).orElseThrow().getFilePath());
        if ("replaced".equals(phase)) {
            jdbc.update("UPDATE app.archive_export_job SET expires_at = expires_at + interval '1 hour' WHERE id = ?::uuid", id(1));
        }
        if ("cancelled".equals(phase)) repository.requestCancel(id(1));
        insert(2);
        repository.markProcessing(id(2), "another.zip", null, LocalDateTime.now().plusHours(1));
        for (int i = 0; i < 3; i++) service.reconcilePendingJobs();
        assertThat(executor.tasks).isEmpty();
        verify(exporter, times(1)).writeBatchZip(any(), any(), any());
        assertThat(repository.findById(id(2)).orElseThrow().getStatus()).isEqualTo("PROCESSING");
        if ("replaced".equals(phase)) {
            assertThat(repository.findById(id(1)).orElseThrow().getStatus()).isEqualTo("PROCESSING");
            assertThat(output).exists();
        } else if ("committed".equals(phase)) {
            assertThat(repository.findById(id(1)).orElseThrow().getStatus()).isEqualTo("SUCCESS");
            assertThat(java.nio.file.Files.readAllBytes(output)).containsExactly(1);
        } else {
            assertThat(repository.findById(id(1)).orElseThrow().getStatus())
                    .isEqualTo("cancelled".equals(phase) ? "CANCELLED" : "FAILED");
            assertThat(output).doesNotExist();
        }
        clearDisposableJobs();
    }

    @Test
    void skippedRegistrationCannotAcknowledgeOrSubmitANonexistentJob() throws Exception {
        var executor = new OneSlotExecutor();
        var exporter = exporter();
        when(exporter.summarizeArchive("1234", "")).thenReturn(new ArchiveExportSummary(1, 1));
        var service = service(repository, exporter, executor);
        var actor = new AuthSession();
        actor.setId(1L);
        actor.setUsername("synthetic-export-owner");
        actor.setPermissions(List.of("record:read", "record:download"));
        var request = new ArchiveExportJobRequest();
        request.setFormat("ZIP");
        request.setBah("1234");
        request.setIdempotencyKey("retry-registration");

        skipExportWrite("INSERT", "true");
        assertThatThrownBy(() -> service.create(actor, request))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(executor.tasks).isEmpty();
        assertThat(repository.findRecoveryUpperBound()).isEmpty();

        jdbc.execute("DROP TRIGGER skip_export ON app.archive_export_job");
        var accepted = service.create(actor, request);
        assertThat(service.create(actor, request).id()).isEqualTo(accepted.id());
        assertThat(executor.tasks).hasSize(1);
        executor.tasks.removeFirst().run();
        assertThat(service.get(actor, accepted.id()).status()).isEqualTo("SUCCESS");
        verify(exporter, times(1)).writeBatchZip(any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"plan", "file", "publish"})
    void missedWriteWithoutCancellationMustFailTheExport(String phase) throws Exception {
        var executor = new OneSlotExecutor();
        var exporter = exporter();
        var service = service(repository, exporter, executor);
        service.recoverJobsAfterRestart();
        insert(1);
        agePending();
        String condition = switch (phase) {
            case "plan" -> "OLD.status='PROCESSING' AND NEW.source_summary IS DISTINCT FROM OLD.source_summary";
            case "file" -> "OLD.file_path IS NULL AND NEW.file_path IS NOT NULL";
            case "publish" -> "NEW.status='SUCCESS'";
            default -> throw new AssertionError(phase);
        };
        skipExportWrite("UPDATE", condition);

        service.reconcilePendingJobs();
        executor.tasks.removeFirst().run();
        ArchiveExportJob row = repository.findById(id(1)).orElseThrow();
        assertThat(row.getStatus()).isEqualTo("FAILED");
        assertThat(row.getCancelRequested()).isFalse();
        assertThat(row.getCompletedAt()).isNotNull();
        assertThat(row.getOutputBytes()).isZero();
        assertThat(directory).isEmptyDirectory();
        verify(exporter, times("publish".equals(phase) ? 1 : 0)).writeBatchZip(any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"failure", "cancel", "failure-after-cancel"})
    void missedTerminalWriteKeepsExitEvidenceUntilSettlementIsConfirmed(String phase) throws Exception {
        boolean cancel = !"failure".equals(phase);
        var executor = new OneSlotExecutor();
        var exporter = exporter();
        var observed = spy(repository);
        var service = service(observed, exporter, executor);
        service.recoverJobsAfterRestart();
        insert(1);
        agePending();
        doAnswer(invocation -> {
            invocation.<OutputStream>getArgument(1).write(1);
            if (cancel) repository.requestCancel(id(1));
            if ("cancel".equals(phase)) throw new com.weepwood.imgapi.exception.ArchiveExportCancelledException();
            throw new java.io.IOException("synthetic failure");
        }).when(exporter).writeBatchZip(any(), any(), any());
        skipExportWrite("UPDATE", "NEW.status IN ('FAILED','CANCELLED')");
        service.reconcilePendingJobs();
        executor.tasks.removeFirst().run();
        Path partial = Path.of(repository.findById(id(1)).orElseThrow().getFilePath());

        // 第一次补偿也未命中。每轮只尝试一次，未确认前不清文件，也不能重新输出。
        service.reconcilePendingJobs();
        verify(observed, times(1)).settleExitedClaim(eq(id(1)), any());
        assertThat(repository.findById(id(1)).orElseThrow().getStatus()).isEqualTo("PROCESSING");
        assertThat(partial).exists();
        jdbc.execute("DROP TRIGGER skip_export ON app.archive_export_job");
        service.reconcilePendingJobs();
        var settled = repository.findById(id(1)).orElseThrow();
        assertThat(settled.getStatus()).isEqualTo(cancel ? "CANCELLED" : "FAILED");
        assertThat(settled.getCompletedAt()).isNotNull();
        service.reconcilePendingJobs();
        verify(observed, times(2)).settleExitedClaim(eq(id(1)), any());
        assertThat(partial).doesNotExist();
        assertThat(executor.tasks).isEmpty();
        verify(exporter, times(1)).writeBatchZip(any(), any(), any());
    }

    private void skipExportWrite(String operation, String condition) {
        jdbc.execute("CREATE FUNCTION pg_temp.skip_export() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END $$");
        jdbc.execute("CREATE TRIGGER skip_export BEFORE " + operation + " ON app.archive_export_job"
                + " FOR EACH ROW WHEN (" + condition + ") EXECUTE FUNCTION pg_temp.skip_export()");
    }

    private void agePending() {
        jdbc.update("UPDATE app.archive_export_job SET updated_at=LOCALTIMESTAMP - INTERVAL '5 minutes' WHERE status='PENDING'");
    }

    private void insert(int number) {
        ArchiveExportJob job = new ArchiveExportJob();
        job.setId(id(number)); job.setOwnerUserId(1L); job.setOwnerUsername("synthetic-export-user");
        job.setFormat("ZIP"); job.setScope("WHOLE_ARCHIVE"); job.setStatus("PENDING");
        job.setBah("00001234"); job.setSjh("00009999"); job.setPlannedCount(1); job.setEstimatedBytes(1L);
        job.setFileName("synthetic-" + number + ".zip"); job.setExpiresAt(SAME_TIME.plusYears(2));
        repository.insert(job);
        jdbc.update("UPDATE app.archive_export_job SET created_at=? WHERE id=CAST(? AS UUID)", SAME_TIME, job.getId());
    }

    private ArchiveExportService exporter() throws Exception {
        var exporter = mock(ArchiveExportService.class);
        PathDO image = new PathDO(); image.setFileSize(1L);
        when(exporter.prepareArchive(anyString(), anyString()))
                .thenReturn(new ArchiveExportService.BatchZipExport(List.of(image)));
        doAnswer(invocation -> { invocation.<OutputStream>getArgument(1).write(1); return null; })
                .when(exporter).writeBatchZip(any(), any(), any());
        return exporter;
    }

    private ArchiveExportJobService service(ArchiveExportJobRepository repository,
            ArchiveExportService exporter, Executor executor) throws Exception {
        var properties = new ArchiveExportProperties(); properties.setWorkerQueueCapacity(1);
        properties.setTempDirectory(directory.toString()); properties.setMaxFileBytes(10); properties.setMaxTotalBytes(100);
        var files = new ArchiveExportTempFileManager(properties); files.initialize();
        return new ArchiveExportJobService(exporter, repository, files, properties, executor, com.weepwood.imgapi.support.ArchiveExportAccessFixtures.allow());
    }
    private String id(int value) { return new UUID(0, value).toString(); }
    private RecoveryCursor cursor(ArchiveExportJob row) { return new RecoveryCursor(row.getCreatedAt(), row.getId()); }
    private static final class OneSlotExecutor implements Executor {
        private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        @Override public void execute(Runnable task) {
            if (!tasks.isEmpty()) throw new RejectedExecutionException("synthetic-full");
            tasks.add(task);
        }
    }
}
