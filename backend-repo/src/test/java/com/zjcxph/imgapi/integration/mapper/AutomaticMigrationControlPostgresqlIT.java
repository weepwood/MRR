package com.zjcxph.imgapi.integration.mapper;

import com.zjcxph.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.zjcxph.imgapi.mapper.ImageMigrationLogMapper;
import com.zjcxph.imgapi.mapper.MigrationJobMapper;
import com.zjcxph.imgapi.mapper.ScanMapper;
import com.zjcxph.imgapi.service.OssService;
import com.zjcxph.imgapi.service.impl.MigrationExecutionFence;
import com.zjcxph.imgapi.service.impl.MigrationServiceImpl;
import com.zjcxph.imgapi.service.impl.MigrationSourceResolver;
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
        var fence = mock(MigrationExecutionFence.class);
        var lease = mock(MigrationExecutionFence.Lease.class);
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

    private int insertPage(String number) {
        return jdbc.queryForObject("""
                WITH book AS (INSERT INTO app.mr_archive(sjh,bah) VALUES (?,?) RETURNING id,sjh,bah)
                INSERT INTO app.mr_scan(archive_id,sjh,bah,brxh,filename,folder,uploadflag,source_type,source_ref)
                SELECT id,sjh,bah,bah,'page.jpg','synthetic',1,'LOCAL','page.jpg' FROM book RETURNING id
                """, Integer.class, number, number);
    }
}
