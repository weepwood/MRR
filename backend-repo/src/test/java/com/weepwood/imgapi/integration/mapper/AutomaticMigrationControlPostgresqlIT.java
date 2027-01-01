package com.weepwood.imgapi.integration.mapper;

import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.ImageMigrationLogMapper;
import com.weepwood.imgapi.mapper.MigrationJobMapper;
import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.service.OssService;
import com.weepwood.imgapi.service.impl.MigrationExecutionFence;
import com.weepwood.imgapi.service.impl.MigrationServiceImpl;
import com.weepwood.imgapi.service.impl.MigrationSourceResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.*;

@MybatisTest(properties = "mybatis.configuration.map-underscore-to-camel-case=true")
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class AutomaticMigrationControlPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired MigrationJobMapper jobs;
    @Autowired ScanMapper scans;
    @Autowired ImageMigrationLogMapper logs;

    private final MigrationSourceResolver source = mock(MigrationSourceResolver.class);
    private final OssService oss = mock(OssService.class);

    private long pendingJob(int maxScanId, int processed, int failed) {
        return jdbc.queryForObject("""
                INSERT INTO app.migration_job(status,mode,migration_unit,max_scan_id,total_count,processed_count,failed_count)
                VALUES ('pending','auto','archive',?,0,?,?) RETURNING id
                """, Long.class, maxScanId, processed, failed);
    }

    private void execute(long id, MigrationJobMapper workerJobs) {
        execute(id, workerJobs, scans);
    }

    private void execute(long id, MigrationJobMapper workerJobs, ScanMapper workerScans) {
        execute(id, workerJobs, workerScans, mock(MigrationExecutionFence.Lease.class));
    }

    private void execute(long id, MigrationJobMapper workerJobs, ScanMapper workerScans,
                         MigrationExecutionFence.Lease lease) {
        var fence = mock(MigrationExecutionFence.class);
        when(fence.acquire("job")).thenReturn(lease);
        var service = new MigrationServiceImpl(oss, workerScans, logs, workerJobs, source, Runnable::run,
                mock(CacheManager.class), fence, transactionManager);
        ReflectionTestUtils.invokeMethod(service, "runMigrationJob", id);
        verify(lease).close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"completed", "completed_with_errors", "cancelled"})
    void acceptedPauseBetweenLastReadAndCompletionWinsUnlessStopped(String outcome) {
        int failures = "completed_with_errors".equals(outcome) ? 1 : 0;
        long id = pendingJob(0, 2, failures);
        var workerJobs = mock(MigrationJobMapper.class, delegatesTo(jobs));
        doAnswer(call -> {
            assertThat(jobs.requestPause(id)).isOne();
            if ("cancelled".equals(outcome)) jobs.requestAutoStop(id);
            return delegatesTo(jobs).answer(call);
        }).when(workerJobs).complete(eq(id), anyString(), anyLong(), anyLong(), anyLong(), any(), any(), any());
        execute(id, workerJobs);
        var current = jobs.findById(id);
        assertThat(current.getProcessedCount()).isEqualTo(2L);
        assertThat(current.getFailedCount()).isEqualTo((long) failures);
        assertThat(current.getPauseRequested()).isFalse();
        if ("cancelled".equals(outcome)) {
            assertThat(current.getStatus()).isEqualTo("cancelled");
            assertThat(current.getCompletedAt()).isNotNull();
            assertThat(current.getPauseReason()).isNull();
        } else {
            assertThat(current.getStatus()).isEqualTo("paused");
            assertThat(current.getCompletedAt()).isNull();
            assertThat(current.getPauseReason()).isEqualTo("USER");
            assertThat(current.getTotalCount()).isZero();
            assertThat(jobs.resumeAuto(id)).isOne();
            execute(id, jobs);
            assertThat(jobs.findById(id).getStatus()).isEqualTo(outcome);
            assertThat(jobs.findById(id).getTotalCount()).isEqualTo(2L);
        }
        verifyNoInteractions(source, oss);
    }

    @Test
    void skippedFirstHistoryInsertCannotAdvanceToTheSecondArchive() {
        doThrow(new AssertionError("不得越过未登记的病案读取影像")).when(source).describe(any());
        int high = insertPage("880002");
        int low = insertPage("880001");
        long id = pendingJob(Math.max(high, low), 0, 0);
        jdbc.execute("""
                CREATE FUNCTION pg_temp.skip_first_book() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN IF NEW.sjh='880002' THEN RETURN NULL; END IF; RETURN NEW; END $$
                """);
        jdbc.execute("""
                CREATE TRIGGER skip_first_book BEFORE INSERT ON app.migration_archive_record
                FOR EACH ROW EXECUTE FUNCTION pg_temp.skip_first_book()
                """);
        assertThat(scans.findAutomaticArchivePlan(id, Math.max(high, low), 0, null, 0L, 100)).hasSize(2);
        execute(id, jobs);
        var current = jobs.findById(id);
        assertThat(current.getStatus()).isEqualTo("paused");
        assertThat(current.getPauseReason()).isEqualTo("UNCERTAIN_WRITE");
        assertThat(current.getProcessedCount()).isZero();
        assertThat(jobs.latestBook(id)).isNull();
        verifyNoInteractions(source, oss);
        assertThat(scans.findAutomaticArchivePlan(id, Math.max(high, low), 0, null, 0L, 100)).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"workers", "resume", "checkpoint", "wait", "round"})
    void unconfirmedControlWriteCannotSpinOrLeaveAnActiveJob(String step) {
        long id = pendingJob(0, 1, 1);
        var workerJobs = mock(MigrationJobMapper.class, delegatesTo(jobs));
        var workerScans = mock(ScanMapper.class, delegatesTo(scans));
        if ("wait".equals(step) || "round".equals(step)) {
            doReturn(new java.util.Date(0)).when(workerScans).findNextAutomaticRetry(0);
        }
        var rejectOnce = doReturn(0).doThrow(new AssertionError("不得循环重试未确认的写入"));
        switch (step) {
            case "workers" -> rejectOnce.when(workerJobs).setImageConcurrency(eq(id), anyInt());
            case "resume", "checkpoint" -> {
                long record = jdbc.queryForObject("""
                        INSERT INTO app.migration_archive_record(job_id,archive_id,sjh,status)
                        VALUES (?,10,'880003','paused') RETURNING id
                        """, Long.class, id);
                if ("resume".equals(step)) {
                    rejectOnce.when(workerJobs).resumeBook(record);
                } else {
                    rejectOnce.when(workerJobs).updateAutoBook(argThat(checkpoint -> checkpoint.jobId() == id
                            && checkpoint.recordId() == record && "running".equals(checkpoint.bookStatus())));
                }
            }
            case "wait", "round" -> {
                if ("wait".equals(step)) rejectOnce.when(workerJobs).waitForRetry(eq(id), any());
                else rejectOnce.when(workerJobs).advanceRetryRound(id, 0);
            }
            default -> throw new AssertionError(step);
        }

        execute(id, workerJobs, workerScans);
        var current = jobs.findById(id);
        assertThat(current.getStatus()).isEqualTo("paused");
        assertThat(current.getPauseReason()).isEqualTo("UNCERTAIN_WRITE");
        assertThat(current.getProcessedCount()).isOne();
        assertThat(current.getFailedCount()).isOne();
        assertThat(current.getRetryRound()).isZero();
        assertThat(current.getNextRetryAt()).isNull();
        if ("resume".equals(step) || "checkpoint".equals(step)) {
            assertThat(jobs.latestBook(id).getStatus()).isEqualTo("paused");
        } else {
            assertThat(jobs.latestBook(id)).isNull();
        }
        verifyNoInteractions(source, oss);
    }

    @Test
    void rejectedJobCounterDoesNotLeaveAFinishedBookAheadOfItsCursor() {
        long id = pendingJob(0, 0, 0);
        long record = jdbc.queryForObject("""
                INSERT INTO app.migration_archive_record(job_id,archive_id,sjh,status)
                VALUES (?,10,'880003','paused') RETURNING id
                """, Long.class, id);
        jdbc.execute("""
                CREATE FUNCTION pg_temp.skip_counter() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RETURN NULL; END $$
                """);
        jdbc.execute("""
                CREATE TRIGGER skip_counter BEFORE UPDATE ON app.migration_job FOR EACH ROW
                WHEN (NEW.status = 'running' AND NEW.processed_count > OLD.processed_count)
                EXECUTE FUNCTION pg_temp.skip_counter()
                """);

        execute(id, jobs);
        var paused = jobs.findById(id);
        assertThat(paused.getStatus()).isEqualTo("paused");
        assertThat(paused.getPauseReason()).isEqualTo("UNCERTAIN_WRITE");
        assertThat(paused.getProcessedCount()).isZero();
        assertThat(paused.getFailedCount()).isZero();
        var book = jobs.latestBook(id);
        assertThat(book.getId()).isEqualTo(record);
        assertThat(book.getStatus()).isEqualTo("paused");
        assertThat(book.getEndedAt()).isNull();

        jdbc.execute("DROP TRIGGER skip_counter ON app.migration_job");
        assertThat(jobs.resumeAuto(id)).isOne();
        execute(id, jobs);
        var done = jobs.findById(id);
        assertThat(done.getStatus()).isEqualTo("completed_with_errors");
        assertThat(done.getProcessedCount()).isOne();
        assertThat(done.getFailedCount()).isOne();
        assertThat(jobs.latestBook(id).getId()).isEqualTo(record);
        assertThat(jobs.latestBook(id).getStatus()).isEqualTo("failed");
        verifyNoInteractions(source, oss);
    }

    @ParameterizedTest
    @ValueSource(strings = {"before", "after", "pause", "cancel", "interrupted"})
    void uncertainCompletionIsNotReplayedAndOnlyActiveWorkIsPaused(String outcome) {
        long id = pendingJob(0, 1, 0);
        var workerJobs = mock(MigrationJobMapper.class, delegatesTo(jobs));
        doAnswer(call -> {
            switch (outcome) {
                case "after" -> delegatesTo(jobs).answer(call);
                case "pause" -> assertThat(jobs.requestPause(id)).isOne();
                case "cancel" -> jobs.requestAutoStop(id);
                case "interrupted" -> {
                    jdbc.update("UPDATE app.migration_job SET status='interrupted', completed_at=now() WHERE id=?", id);
                    return 0;
                }
                case "before" -> { }
                default -> throw new AssertionError(outcome);
            }
            throw new org.springframework.dao.DataAccessResourceFailureException("synthetic receipt loss");
        }).when(workerJobs).complete(eq(id), anyString(), anyLong(), anyLong(), anyLong(), any(), any(), any());
        execute(id, workerJobs);
        var current = jobs.findById(id);
        assertThat(current.getProcessedCount()).isOne();
        assertThat(current.getFailedCount()).isZero();
        switch (outcome) {
            case "after" -> assertThat(current.getStatus()).isEqualTo("completed");
            case "cancel" -> assertThat(current.getStatus()).isEqualTo("cancelled");
            case "interrupted" -> assertThat(current.getStatus()).isEqualTo("interrupted");
            default -> {
                assertThat(current.getStatus()).isEqualTo("paused");
                assertThat(current.getPauseReason()).isEqualTo(outcome.equals("pause") ? "USER" : "UNCERTAIN_WRITE");
                assertThat(current.getCompletedAt()).isNull();
            }
        }
        verify(workerJobs).complete(eq(id), anyString(), anyLong(), anyLong(), anyLong(), any(), any(), any());
        if (outcome.equals("after") || outcome.equals("interrupted")) {
            verify(workerJobs, never()).pauseAuto(anyLong(), anyString());
        }
        verifyNoInteractions(source, oss);
    }

    private long pendingManualScan(int maxScanId) {
        long id = pendingJob(maxScanId, 0, 0);
        jdbc.update("UPDATE app.migration_job SET mode='pilot',migration_unit='scan',total_count=1 WHERE id=?", id);
        return id;
    }

    @Test
    void cancellationDuringFailedManualQueryIsPersistedAsCancellation() {
        long id = pendingManualScan(0);
        var workerJobs = mock(MigrationJobMapper.class, delegatesTo(jobs));
        var reads = mock(ScanMapper.class, delegatesTo(scans));
        doAnswer(call -> {
            assertThat(jobs.requestCancel(id)).isOne();
            throw new IllegalStateException("synthetic read failure");
        }).when(reads).findPendingMigrationAfterId(0, 0, null, 1);

        execute(id, workerJobs, reads);
        verify(workerJobs).complete(eq(id), eq("cancelled"), eq(1L), eq(0L), eq(0L), any(), any(), any());
        var current = jobs.findById(id);
        assertThat(current.getStatus()).isEqualTo("cancelled");
        assertThat(current.getCompletedAt()).isNotNull();
        assertThat(current.getProcessedCount()).isZero();
        verifyNoInteractions(source, oss);
    }

    @ParameterizedTest
    @ValueSource(strings = {"before", "rejected", "cancel", "interrupted", "lost", "after", "unknown", "late-interrupt", "late-cancel", "late-loss"})
    void uncertainManualCompletionKeepsTheDurableOutcomeAndNeverReplays(String scenario) {
        long id = pendingManualScan(0);
        var workerJobs = mock(MigrationJobMapper.class, delegatesTo(jobs));
        var lease = mock(MigrationExecutionFence.Lease.class);
        doAnswer(call -> {
            switch (scenario) {
                case "before" -> { }
                case "unknown" -> doThrow(new IllegalStateException("synthetic unavailable"))
                        .when(workerJobs).findExecutionState(id);
                case "late-interrupt", "late-cancel", "late-loss" -> doAnswer(read -> {
                    var last = delegatesTo(jobs).answer(read);
                    if ("late-interrupt".equals(scenario)) {
                        jdbc.update("UPDATE app.migration_job SET status='interrupted',completed_at=now() WHERE id=?", id);
                    } else if ("late-cancel".equals(scenario)) {
                        assertThat(jobs.requestCancel(id)).isOne();
                    } else {
                        doThrow(MigrationExecutionFence.Unavailable.class).when(lease).check();
                    }
                    return last;
                }).when(workerJobs).findExecutionState(id);
                case "rejected" -> { return 0; }
                case "cancel" -> assertThat(jobs.requestCancel(id)).isOne();
                case "interrupted" -> jdbc.update("""
                        UPDATE app.migration_job SET status='interrupted', completed_at=now(), error_message='offline'
                        WHERE id=?
                        """, id);
                case "lost" -> doThrow(MigrationExecutionFence.Unavailable.class).when(lease).check();
                case "after" -> delegatesTo(jobs).answer(call);
                default -> throw new AssertionError(scenario);
            }
            throw new org.springframework.dao.DataAccessResourceFailureException("synthetic receipt loss");
        }).when(workerJobs).complete(eq(id), anyString(), anyLong(), anyLong(), anyLong(), any(), any(), any());

        execute(id, workerJobs, scans, lease);
        verify(workerJobs).complete(eq(id), anyString(), anyLong(), anyLong(), anyLong(), any(), any(), any());
        verify(workerJobs, never()).pauseAuto(anyLong(), anyString());
        var current = jobs.findById(id);
        assertThat(current.getStatus()).isEqualTo(switch (scenario) {
            case "cancel", "late-cancel" -> "cancelled";
            case "lost", "late-loss", "unknown" -> "running";
            case "interrupted", "late-interrupt" -> "interrupted";
            default -> "failed";
        });
        assertThat(current.getProcessedCount()).isZero();
        assertThat(current.getFailedCount()).isZero();
        if ("running".equals(current.getStatus())) assertThat(current.getCompletedAt()).isNull();
        else assertThat(current.getCompletedAt()).isNotNull();
        if ("interrupted".equals(scenario)) assertThat(current.getErrorMessage()).isEqualTo("offline");
        if ("after".equals(scenario)) assertThat(current.getErrorMessage()).startsWith("未领取到");
        verifyNoInteractions(source, oss);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void unconfirmedStopLeavesImageClaimsForOfflineReconciliation(boolean committed) {
        int page = insertPage("880014");
        assertThat(scans.markMigrationStarted(scans.findById(page), "synthetic-claim")).isOne();
        long id = pendingManualScan(page);
        var workerJobs = mock(MigrationJobMapper.class, delegatesTo(jobs));
        doReturn(0).when(workerJobs).complete(eq(id), anyString(), anyLong(), anyLong(), anyLong(), any(), any(), any());
        doAnswer(call -> {
            if (!committed) return 0;
            delegatesTo(jobs).answer(call);
            throw new org.springframework.dao.DataAccessResourceFailureException("synthetic receipt loss");
        }).when(workerJobs).failManualJob(id);
        execute(id, workerJobs);
        verify(workerJobs).failManualJob(id);
        assertThat(jobs.findById(id).getStatus()).isEqualTo(committed ? "failed" : "running");
        assertThat(jobs.hasUnsettledImageClaims()).isTrue();
        assertThat(scans.findById(page).getMigrationStatus()).isEqualTo("migrating");
        verifyNoInteractions(source, oss);
    }

    @Test
    void manualStopIsLimitedToAClaimedActiveManualJob() {
        long id = pendingJob(0, 1, 0);
        assertThat(jobs.failManualJob(id)).isZero();
        assertThat(jobs.markRunning(id, new java.util.Date())).isOne();
        assertThat(jobs.failManualJob(id)).isZero();
        jdbc.update("UPDATE app.migration_job SET mode='pilot',started_at=NULL WHERE id=?", id);
        assertThat(jobs.failManualJob(id)).isZero();
        jdbc.update("UPDATE app.migration_job SET started_at=now() WHERE id=?", id);
        assertThat(jobs.failManualJob(id)).isOne();
        assertThat(jobs.failManualJob(id)).isZero();
        assertThat(jobs.findById(id).getProcessedCount()).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"scan", "archive-start", "archive-image", "archive-end"})
    void rejectedManualProgressStopsOnlyTheClaimedJobAtItsLastCheckpoint(String step) {
        int page = insertPage("880011");
        long id = pendingManualScan(page);
        long archive = scans.findById(page).getArchiveId();
        if (!"scan".equals(step)) {
            jdbc.update("UPDATE app.migration_job SET migration_unit='archive',archive_plan=? WHERE id=?",
                    archive + ":880011", id);
        }
        var reads = mock(ScanMapper.class, delegatesTo(scans));
        // 模拟查询后其他流程恰好登记了该页。执行器只能记录跳过，不能重传。
        doAnswer(call -> {
            jdbc.update("UPDATE app.mr_scan SET oss_url='synthetic-existing' WHERE id=?", page);
            return 0;
        }).when(reads).markMigrationStarted(any(Scan.class), anyString());
        jdbc.execute("""
                CREATE FUNCTION pg_temp.skip_manual_progress() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RETURN NULL; END $$
                """);
        String condition = switch (step) {
            case "archive-start" -> "NEW.current_archive_sjh IS NOT NULL";
            case "archive-image" -> "NEW.processed_images > OLD.processed_images";
            default -> "NEW.processed_count > OLD.processed_count";
        };
        jdbc.execute("""
                CREATE TRIGGER skip_manual_progress BEFORE UPDATE ON app.migration_job FOR EACH ROW
                WHEN (NEW.status='running' AND (%s)) EXECUTE FUNCTION pg_temp.skip_manual_progress()
                """.formatted(condition));
        execute(id, jobs, reads);
        var current = jobs.findById(id);
        assertThat(current.getStatus()).isEqualTo("failed");
        assertThat(current.getCompletedAt()).isNotNull();
        assertThat(current.getProcessedCount()).isZero();
        switch (step) {
            case "archive-end" -> assertThat(current.getProcessedImages()).isOne();
            case "archive-image" -> assertThat(current.getProcessedImages()).isZero();
            default -> assertThat(current.getProcessedImages()).isNull(); // 尚无已确认的逐本计数
        }
        assertThat(jobs.findLatestActive()).isNull();
        if ("archive-start".equals(step)) verifyNoInteractions(source);
        else assertThat(scans.findById(page).getOssUrl()).isEqualTo("synthetic-existing");
        verifyNoInteractions(oss);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void uncertainManualProgressDoesNotReplayTheAttemptedCount(boolean committed) {
        int page = insertPage("880013");
        long id = pendingManualScan(page);
        var workerJobs = mock(MigrationJobMapper.class, delegatesTo(jobs));
        var reads = mock(ScanMapper.class, delegatesTo(scans));
        doAnswer(call -> {
            jdbc.update("UPDATE app.mr_scan SET oss_url='synthetic-existing' WHERE id=?", page);
            return 0;
        }).when(reads).markMigrationStarted(any(Scan.class), anyString());
        doAnswer(call -> {
            if (committed) delegatesTo(jobs).answer(call);
            throw new org.springframework.dao.DataAccessResourceFailureException("synthetic receipt loss");
        }).when(workerJobs).updateProgress(eq(id), anyLong(), anyLong(), any());

        execute(id, workerJobs, reads);
        var current = jobs.findById(id);
        assertThat(current.getStatus()).isEqualTo("failed");
        assertThat(current.getProcessedCount()).isEqualTo(committed ? 1L : 0L);
        assertThat(current.getFailedCount()).isZero();
        assertThat(current.getCompletedAt()).isNotNull();
        verify(workerJobs, never()).complete(eq(id), anyString(), anyLong(), anyLong(), anyLong(), any(), any(), any());
        verifyNoInteractions(oss);
    }

    @Test
    void interruptedRateWaitStopsBeforeSecondImageAndRestoresInterruptAfterCleanup() {
        int first = insertPage("880012");
        int second = jdbc.queryForObject("""
                INSERT INTO app.mr_scan(archive_id,sjh,bah,brxh,filename,folder,uploadflag,source_type,source_ref)
                SELECT archive_id,sjh,bah,brxh,'second.jpg',folder,1,source_type,'second.jpg'
                FROM app.mr_scan WHERE id=? RETURNING id
                """, Integer.class, first);
        long id = pendingJob(second, 0, 0);
        jdbc.update("UPDATE app.migration_job SET max_images_per_second=1 WHERE id=?", id);
        var workerJobs = mock(MigrationJobMapper.class, delegatesTo(jobs));
        var reads = mock(ScanMapper.class, delegatesTo(scans));
        var waiting = new java.util.concurrent.atomic.AtomicBoolean();
        doAnswer(call -> {
            Scan image = call.getArgument(0);
            assertThat(image.getId()).isEqualTo(first);
            jdbc.update("UPDATE app.mr_scan SET oss_url='synthetic-existing' WHERE id=?", first);
            waiting.set(true);
            return 0;
        }).when(reads).markMigrationStarted(any(Scan.class), anyString());
        doAnswer(call -> {
            var state = delegatesTo(jobs).answer(call);
            if (waiting.getAndSet(false)) Thread.currentThread().interrupt();
            return state;
        }).when(workerJobs).findExecutionState(id);
        var lease = mock(MigrationExecutionFence.Lease.class);
        doAnswer(call -> {
            assertThat(Thread.currentThread().isInterrupted()).isFalse();
            return null;
        }).when(lease).close();
        try {
            execute(id, workerJobs, reads, lease);
            assertThat(Thread.interrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        var current = jobs.findById(id);
        assertThat(current.getStatus()).isEqualTo("paused");
        assertThat(current.getPauseReason()).isEqualTo("UNCERTAIN_WRITE");
        assertThat(current.getProcessedImages()).isOne();
        assertThat(current.getFailedImages()).isZero();
        assertThat(jobs.latestBook(id).getStatus()).isEqualTo("paused");
        assertThat(scans.findById(second).getOssUrl()).isNull();
        verify(reads).markMigrationStarted(any(Scan.class), anyString());
        verifyNoInteractions(oss);
    }

    @Test
    void manualArchiveQueryFailureCannotSettleAnUnvisitedBook() {
        long id = pendingJob(0, 0, 0);
        jdbc.update("UPDATE app.migration_job SET mode='pilot', total_count=1, archive_plan='8:880003' WHERE id=?", id);
        var reads = mock(ScanMapper.class, delegatesTo(scans));
        doThrow(new IllegalStateException("synthetic query failure")).when(reads).countArchiveMigrationImages(8L, 0);
        execute(id, jobs, reads);
        var current = jobs.findById(id);
        assertThat(current.getStatus()).isEqualTo("failed");
        assertThat(current.getCompletedAt()).isNotNull();
        assertThat(current.getProcessedCount()).isZero();
        assertThat(current.getErrorMessage()).isEqualTo("逐本迁移执行失败，请核对任务状态");
        verifyNoInteractions(source, oss);
    }

    @Test
    void cancellationDuringBatchReadWinsEvenWhenClosingProgressIsRejected() {
        int page = insertPage("880010");
        long id = pendingJob(page, 0, 0);
        var workerJobs = mock(MigrationJobMapper.class, delegatesTo(jobs));
        var reads = mock(ScanMapper.class, delegatesTo(scans));
        doAnswer(call -> {
            var pending = delegatesTo(scans).answer(call);
            jobs.requestAutoStop(id);
            return pending;
        }).when(reads).findPendingMigrationInArchive(anyLong(), eq("880010"), eq(0), eq(page), anyInt());
        doAnswer(call -> Boolean.TRUE.equals(jobs.isCancelRequested(id)) ? 0 : delegatesTo(jobs).answer(call))
                .when(workerJobs).updateAutoBook(any());
        execute(id, workerJobs, reads);
        verify(workerJobs, times(2)).updateAutoBook(any());
        assertThat(jobs.findById(id).getStatus()).isEqualTo("cancelled");
        assertThat(jobs.findById(id).getProcessedImages()).isZero();
        assertThat(jobs.latestBook(id).getStatus()).isEqualTo("cancelled");
        verifyNoInteractions(source, oss);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void retryBeyondWaitBudgetNeedsAConfirmedCheckpoint(boolean accepted) {
        long id = pendingJob(0, 0, 0);
        var retry = new java.util.Date(System.currentTimeMillis() + 3_600_000L);
        var workerJobs = mock(MigrationJobMapper.class, delegatesTo(jobs));
        var reads = mock(ScanMapper.class, delegatesTo(scans));
        doReturn(retry).when(reads).findNextAutomaticRetry(0);
        if (!accepted) doReturn(0).when(workerJobs).waitForRetry(id, retry);
        execute(id, workerJobs, reads);
        var result = jobs.findById(id);
        assertThat(result.getRetryRound()).isZero();
        assertThat(result.getProcessedCount()).isZero();
        assertThat(result.getFailedCount()).isZero();
        if (accepted) {
            assertThat(result.getStatus()).isEqualTo("completed_with_errors");
            assertThat(result.getNextRetryAt()).isEqualTo(retry);
        } else {
            assertThat(result.getStatus()).isEqualTo("paused");
            assertThat(result.getPauseReason()).isEqualTo("UNCERTAIN_WRITE");
            assertThat(result.getNextRetryAt()).isNull();
        }
        verify(workerJobs).waitForRetry(id, retry);
        verifyNoInteractions(source, oss);
    }

    @Test
    void losingExecutionOwnershipAfterRejectedCompletionRequiresOfflineReconciliation() {
        long id = pendingJob(0, 0, 0);
        var workerJobs = mock(MigrationJobMapper.class, delegatesTo(jobs));
        var lease = mock(MigrationExecutionFence.Lease.class);
        doAnswer(call -> {
            doThrow(MigrationExecutionFence.Unavailable.class).when(lease).check();
            return 0;
        }).when(workerJobs).complete(eq(id), anyString(), anyLong(), anyLong(), anyLong(), any(), any(), any());
        execute(id, workerJobs, scans, lease);
        verify(workerJobs).complete(eq(id), anyString(), anyLong(), anyLong(), anyLong(), any(), any(), any());
        verify(workerJobs, never()).pauseAuto(anyLong(), anyString());
        verify(workerJobs, never()).failAutomaticJob(anyLong());
        var current = jobs.findById(id);
        assertThat(current.getStatus()).isEqualTo("running");
        assertThat(current.getCompletedAt()).isNull();
        verifyNoInteractions(source, oss);
    }

    private int insertPage(String number) {
        return jdbc.queryForObject("""
                WITH book AS (INSERT INTO app.mr_archive(sjh,bah) VALUES (?,?) RETURNING id,sjh,bah)
                INSERT INTO app.mr_scan(archive_id,sjh,bah,brxh,filename,folder,uploadflag,source_type,source_ref)
                SELECT id,sjh,bah,bah,'page.jpg','synthetic',1,'LOCAL','page.jpg' FROM book RETURNING id
                """, Integer.class, number, number);
    }
}
