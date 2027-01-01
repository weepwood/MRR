package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.config.ArchiveExportProperties;
import com.weepwood.imgapi.entity.ArchiveExportJob;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.AuthRoleMapper;
import com.weepwood.imgapi.mapper.AuthUserMapper;
import com.weepwood.imgapi.repository.ArchiveExportJobRepository;
import com.weepwood.imgapi.service.ArchiveExportExecutionAccess;
import com.weepwood.imgapi.service.impl.ArchiveExportTempFileManager;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.*;

/** Opt-in disposable PG16 only. Independent transactions, not a production worker or a liveness detector. */
@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ArchiveExportOwnershipExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager manager;
    @Autowired AuthUserMapper users;
    @Autowired AuthRoleMapper roles;
    @TempDir Path root;
    private ArchiveExportJobRepository jobs;
    private ArchiveExportTempFileManager files;
    private ArchiveExportExecutionAccess access;
    private ExportAttemptFence worker;
    private final String id = UUID.randomUUID().toString();
    private final String role = "EX_" + id.replace("-", "").substring(0, 16);
    private Long owner;
    private boolean created;

    @BeforeEach
    void setup() throws Exception {
        assertThat(Boolean.getBoolean("mrr.test.export.ownership.synthetic")).isTrue();
        assertThat(db.queryForObject("SHOW data_directory", String.class)).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(db.queryForObject("SHOW server_version_num", Integer.class)).isBetween(160000, 169999);
        db.execute("""
                CREATE TABLE app.mrr_test_export_attempt (
                    job_id uuid NOT NULL REFERENCES app.archive_export_job(id),
                    epoch bigint NOT NULL CHECK (epoch > 0),
                    token uuid NOT NULL UNIQUE,
                    heartbeat timestamptz NOT NULL DEFAULT clock_timestamp(),
                    state text NOT NULL DEFAULT 'ACTIVE'
                        CHECK (state IN ('ACTIVE','REPLACED','CANCELLED','FAILED','PUBLISHED')),
                    opened boolean NOT NULL DEFAULT false,
                    sealed_path text UNIQUE, size_bytes bigint, sha256 text,
                    PRIMARY KEY(job_id, epoch)
                )
                """);
        created = true;
        db.execute("CREATE UNIQUE INDEX mrr_test_export_active ON app.mrr_test_export_attempt(job_id) WHERE state='ACTIVE'");
        db.update("INSERT INTO app.mr_auth_role(code,name,permissions) VALUES (?,?, 'record:manage')", role, role);
        owner = db.queryForObject("""
                INSERT INTO app.mr_auth_user(username,display_name,password_hash,role_code,status,must_change_password,password_version)
                VALUES (?,?,'synthetic',?,'active',false,1) RETURNING id
                """, Long.class, "synthetic-" + role, role, role);
        jobs = new ArchiveExportJobRepository(db);
        access = new ArchiveExportExecutionAccess(users, roles, manager);
        var props = new ArchiveExportProperties();
        props.setTempDirectory(root.toString());
        props.setMaxFileBytes(64);
        props.setMaxTotalBytes(256);
        files = new ArchiveExportTempFileManager(props);
        files.initialize();
        var job = new ArchiveExportJob();
        job.setId(id);
        job.setOwnerUserId(owner);
        job.setOwnerUsername("synthetic-" + role);
        job.setFormat("ZIP");
        job.setScope("WHOLE_ARCHIVE");
        job.setStatus("PENDING");
        job.setPlannedCount(1);
        job.setEstimatedBytes(1L);
        job.setFileName("synthetic.zip");
        jobs.insert(job);
        worker = adapter(true);
    }

    private ExportAttemptFence adapter(boolean enabled) {
        return new ExportAttemptFence(db, manager, access, files, enabled);
    }

    @AfterEach
    void cleanup() {
        if (!created) return;
        db.execute("DROP TABLE app.mrr_test_export_attempt");
        db.update("DELETE FROM app.archive_export_job WHERE id=CAST(? AS uuid)", id);
        if (owner != null) db.update("DELETE FROM app.mr_auth_user WHERE id=?", owner);
        db.update("DELETE FROM app.mr_auth_role WHERE code=?", role);
    }

    private void age() {
        assertThat(db.update("""
                UPDATE app.mrr_test_export_attempt SET heartbeat=clock_timestamp()-interval '5 minutes'
                WHERE job_id=CAST(? AS uuid) AND state='ACTIVE'
                """, id)).isOne();
    }

    private ArchiveExportJob job() {
        return jobs.findById(id).orElseThrow();
    }

    @Test
    void disabledAndLegacyProcessingWithoutAnAttemptAreUntouchable() {
        assertThatThrownBy(() -> adapter(false).claim(id)).isInstanceOf(IllegalStateException.class);
        assertThat(job().getStatus()).isEqualTo("PENDING");
        assertThat(jobs.markProcessing(id, "legacy.zip", null, LocalDateTime.now())).isOne();
        db.update("UPDATE app.archive_export_job SET updated_at=LOCALTIMESTAMP-interval '1 day' WHERE id=CAST(? AS uuid)", id);
        assertThat(worker.claim(id)).isNull();
        assertThat(worker.observe(id)).isNull();
        assertThat(worker.replace(new ExportAttemptFence.Attempt(id, 1, UUID.randomUUID()))).isNull();
        assertThat(job().getStatus()).isEqualTo("PROCESSING");
        assertThat(db.queryForObject("SELECT count(*) FROM app.mrr_test_export_attempt", Integer.class)).isZero();
    }

    @Test
    void freshHeartbeatAndRenewalDefeatOldObservations() {
        var first = worker.claim(id);
        assertThat(first).isNotNull();
        assertThat(worker.claim(id)).isNull();
        var restarted = adapter(true);
        assertThat(restarted.observe(id)).isEqualTo(first);
        assertThat(restarted.replace(first)).isNull();
        age();
        assertThat(worker.renew(first)).isTrue();
        assertThat(restarted.replace(first)).isNull();
        assertThat(restarted.observe(id)).isEqualTo(first);
    }

    @Test
    void concurrentTakeoversHaveOneWinnerAndRolledBackSwapDoesNotSteal() throws Exception {
        var old = worker.claim(id);
        assertThat(worker.progress(old, 1)).isTrue();
        age();
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            assertThat(worker.replace(old)).isNotNull();
            tx.setRollbackOnly();
        });
        assertThat(worker.observe(id)).isEqualTo(old);
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var calls = List.of(adapter(true), adapter(true)).stream().map(other -> pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return other.replace(old);
            })).toList();
            var winners = new java.util.ArrayList<ExportAttemptFence.Attempt>();
            for (var call : calls) {
                var result = call.get(10, TimeUnit.SECONDS);
                if (result != null) winners.add(result);
            }
            assertThat(winners).containsExactly(worker.observe(id));
            assertThat(winners.getFirst().epoch()).isEqualTo(2L);
            assertThat(winners.getFirst().token()).isNotEqualTo(old.token());
        }
        age();
        assertThat(worker.replace(old)).isNull();
        assertThat(worker.renew(old)).isFalse();
        assertThat(worker.progress(old, 1)).isFalse();
        assertThat(job().getProcessedCount()).isZero();
        assertThat(worker.failOrCancel(old)).isFalse();
        assertThat(job().getStatus()).isEqualTo("PROCESSING");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ZIP", "PDF"})
    void lateWriterCannotPublishOrDeleteTheNewOutput(String format) throws Exception {
        db.update("UPDATE app.archive_export_job SET format=? WHERE id=CAST(? AS uuid)", format, id);
        var old = worker.claim(id);
        var independent = new ArchiveExportProperties();
        independent.setTempDirectory(root.toString());
        independent.setMaxFileBytes(64);
        independent.setMaxTotalBytes(256);
        var separateFiles = new ArchiveExportTempFileManager(independent);
        separateFiles.initialize();
        var next = new ExportAttemptFence(db, manager, access, separateFiles, true);
        try (var writer = worker.open(old)) {
            writer.stream().write(1);
            assertThatThrownBy(() -> next.open(old)).isInstanceOf(IllegalStateException.class);
            age();
            var current = next.replace(next.observe(id));
            assertThat(current).isNotNull();
            assertThat(next.clean(old)).isFalse();
            assertThatThrownBy(() -> worker.open(old)).isInstanceOf(IllegalStateException.class);
            try (var output = next.open(current)) {
                output.stream().write(new byte[]{2, 3});
                assertThat(output.path()).isNotEqualTo(writer.path());
                assertThat(next.publish(current)).isFalse();
                output.finish();
            }
            assertThat(job().getFilePath()).isNull();
            assertThat(next.publish(current)).isTrue();
            assertThat(next.clean(current)).isFalse();
            assertThat(next.publish(current)).isFalse();
            assertThat(next.failOrCancel(current)).isFalse();
            writer.stream().write(4); // the old writer can still finish only its own private file
            writer.finish();
        }
        assertThat(worker.publish(old)).isFalse();
        assertThat(worker.clean(old)).isTrue();
        assertThat(worker.failOrCancel(old)).isFalse();
        var winner = job();
        assertThat(winner.getStatus()).isEqualTo("SUCCESS");
        assertThat(winner.getOutputBytes()).isEqualTo(2L);
        try (var lease = files.openDownload(winner.getFilePath(), owner)) {
            assertThat(lease.matchesSha256(winner.getSha256())).isTrue();
        }
        assertThat(Files.readAllBytes(Path.of(winner.getFilePath()))).containsExactly(2, 3);
        try (var entries = Files.list(root.toRealPath())) {
            assertThat(entries.toList()).containsExactly(Path.of(winner.getFilePath()));
        }
    }

    @Test
    void cancellationBeforeHandoverRemainsWithTheCurrentAttempt() throws Exception {
        var current = worker.claim(id);
        try (var writer = worker.open(current)) { writer.stream().write(1); writer.finish(); }
        age();
        assertThat(jobs.requestCancel(id)).isOne();
        assertThat(worker.replace(current)).isNull();
        assertThat(worker.renew(current)).isFalse();
        assertThat(worker.publish(current)).isFalse();
        assertThat(worker.failOrCancel(current)).isTrue();
        assertThat(job().getStatus()).isEqualTo("CANCELLED");
        assertThat(job().getFilePath()).isNull();
        assertThat(worker.clean(current)).isTrue();
    }

    @Test
    void revokedAuthorizationCannotPublishAnAlreadyClosedAttempt() throws Exception {
        var current = worker.claim(id);
        try (var writer = worker.open(current)) { writer.stream().write(1); writer.finish(); }
        db.update("UPDATE app.mr_auth_role SET permissions='record:read' WHERE code=?", role);
        assertThatThrownBy(() -> worker.publish(current)).isInstanceOfSatisfying(BusinessException.class,
                ex -> assertThat(ex.getCode()).isEqualTo(403));
        assertThat(job().getFilePath()).isNull();
        assertThat(worker.failOrCancel(current)).isTrue();
        assertThat(worker.clean(current)).isTrue();
        assertThat(job().getStatus()).isEqualTo("FAILED");
    }

    @Test
    void replacementBetweenFileVerificationAndPublicationDefeatsTheOldCas() throws Exception {
        var old = worker.claim(id);
        try (var writer = worker.open(old)) { writer.stream().write(1); writer.finish(); }
        age();
        var switchOwner = new ArchiveExportExecutionAccess(users, roles, manager) {
            @Override public int publish(ArchiveExportJob job, java.util.function.IntSupplier action) {
                assertThat(worker.replace(old)).isNotNull();
                assertThat(worker.clean(old)).isFalse(); // file is still leased
                return super.publish(job, action);
            }
        };
        assertThat(new ExportAttemptFence(db, manager, switchOwner, files, true).publish(old)).isFalse();
        assertThat(job().getStatus()).isEqualTo("PROCESSING");
        assertThat(job().getFilePath()).isNull();
        assertThat(worker.clean(old)).isTrue();
    }

    @Test
    void rollbackAfterSuccessUpdateLeavesNoPublicPointerAndKeepsTheSealedFile() throws Exception {
        var current = worker.claim(id);
        try (var writer = worker.open(current)) { writer.stream().write(1); writer.finish(); }
        var interrupted = new ArchiveExportExecutionAccess(users, roles, manager) {
            @Override public int publish(ArchiveExportJob job, java.util.function.IntSupplier action) {
                return super.publish(job, () -> {
                    assertThat(action.getAsInt()).isOne();
                    throw new IllegalStateException("synthetic rollback");
                });
            }
        };
        var faulty = new ExportAttemptFence(db, manager, interrupted, files, true);
        assertThatThrownBy(() -> faulty.publish(current)).isInstanceOf(IllegalStateException.class)
                .hasMessage("synthetic rollback");
        assertThat(job().getFilePath()).isNull();
        assertThat(job().getStatus()).isEqualTo("PROCESSING");
        assertThat(worker.observe(id)).isEqualTo(current);
        assertThat(worker.clean(current)).isFalse();
        assertThat(worker.publish(current)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void partialAndChangedFilesAreNotPublishable(boolean partial) throws Exception {
        var current = worker.claim(id);
        Path path;
        try (var writer = worker.open(current)) {
            path = writer.path();
            writer.stream().write(1);
            if (!partial) writer.finish();
        }
        if (!partial) Files.write(path, new byte[]{2});
        assertThat(worker.publish(current)).isFalse();
        assertThat(job().getFilePath()).isNull();
        assertThat(worker.failOrCancel(current)).isTrue();
        assertThat(worker.clean(current)).isTrue();
        assertThat(path).doesNotExist();
    }

    @Test
    void existingUnownedFileIsNotTruncatedOrClaimedForCleanup() throws Exception {
        var current = worker.claim(id);
        var path = Files.write(root.resolve(current.token() + ".zip"), new byte[]{7});
        assertThatThrownBy(() -> worker.open(current)).isInstanceOf(java.nio.file.FileAlreadyExistsException.class);
        assertThat(worker.failOrCancel(current)).isTrue();
        assertThat(worker.clean(current)).isFalse();
        assertThat(Files.readAllBytes(path)).containsExactly(7);
    }
}
