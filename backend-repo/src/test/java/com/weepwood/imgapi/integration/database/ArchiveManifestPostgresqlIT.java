package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.ImageContentMapper;
import com.weepwood.imgapi.service.ArchiveManifestService;
import com.weepwood.imgapi.service.DeploymentReadinessService;
import com.weepwood.imgapi.service.MaintenanceModeService;
import com.weepwood.imgapi.storage.ResolvedImageStorage;
import com.weepwood.imgapi.repository.ArchiveManifestRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ArchiveManifestPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;

    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"member","snapshot","anomaly","recovery"})
    void silentlySkippedWriteMustRollBackCheckpoint(String phase) {
        long archive=archive();
        scan(archive,1,1);
        scan(archive,2,1);
        var repo=new ArchiveManifestRepository(jdbc);
        var tx=new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_NESTED);
        // DDL and data stay inside the rollback-only test transaction.
        jdbc.execute("CREATE FUNCTION pg_temp.skip_manifest_write() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END $$");
        String event=switch(phase) {
            case "member" -> "BEFORE INSERT ON app.mrr_archive_manifest_member";
            case "snapshot" -> "BEFORE UPDATE OF snapshot_count ON app.mrr_archive_manifest";
            case "recovery" -> "BEFORE INSERT ON app.mrr_archive_manifest_recovery";
            default -> "BEFORE INSERT ON app.mrr_archive_manifest_anomaly";
        };
        jdbc.execute("CREATE TRIGGER test_skip_manifest " + event + " FOR EACH ROW EXECUTE FUNCTION pg_temp.skip_manifest_write()");
        if (phase.equals("member") || phase.equals("snapshot")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> tx.execute(s -> repo.create(archive,7L)))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_archive_manifest WHERE archive_id=?",Integer.class,archive)).isZero();
            return;
        }
        long id=repo.create(archive,7L).orElseThrow();
        if (phase.equals("recovery")) {
            jdbc.update("UPDATE app.mrr_archive_manifest SET status='FAILED' WHERE id=?",id);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> tx.execute(s -> repo.resume(archive,id,7L)))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
            var previous=repo.get(id).orElseThrow();
            assertThat(previous.status()).isEqualTo("FAILED");
            assertThat(previous.recoveryCount()).isZero();
            jdbc.execute("DROP TRIGGER test_skip_manifest ON app.mrr_archive_manifest_recovery");
            assertThat(repo.resume(archive,id,7L)).isTrue();
            assertThat(repo.get(id).orElseThrow().recoveryCount()).isOne();
            return;
        }
        var lease=repo.claim(UUID.randomUUID()).orElseThrow();
        var candidate=repo.next(lease).orElseThrow();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> tx.execute(s ->
                repo.advance(lease,candidate,"MISSING_OR_UNREADABLE",0,"")))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
        assertThat(repo.get(id).orElseThrow().processed()).isZero();
        assertThat(repo.next(lease)).contains(candidate);
        jdbc.execute("DROP TRIGGER test_skip_manifest ON app.mrr_archive_manifest_anomaly");
        assertThat(repo.advance(lease,candidate,"MISSING_OR_UNREADABLE",0,"")).isTrue();
        assertThat(repo.report(archive,id).orElseThrow().anomalies()).isOne();
    }

    @Test
    void mismatchedAnomalyCannotBeReportedAgainstAnotherMember() {
        long archive = archive();
        scan(archive, 1, 1);
        int second = scan(archive, 2, 1);
        var repo = new ArchiveManifestRepository(jdbc);
        long job = repo.create(archive, 7L).orElseThrow();
        var lease = repo.claim(UUID.randomUUID()).orElseThrow();
        var candidate = repo.next(lease).orElseThrow();
        assertThat(candidate.id()).isNotEqualTo(second);
        assertThat(repo.advance(lease, candidate, "MISSING_OR_UNREADABLE", 0, "")).isTrue();
        assertThat(repo.report(archive, job)).isPresent();
        jdbc.update("UPDATE app.mrr_archive_manifest_anomaly SET scan_id=? WHERE manifest_id=?", second, job);
        assertThat(repo.report(archive, job)).isEmpty();
        jdbc.update("UPDATE app.mrr_archive_manifest SET status='FAILED' WHERE id=?", job);
        org.junit.jupiter.api.Assertions.assertAll(
                () -> org.assertj.core.api.Assertions.assertThatThrownBy(() -> repo.anomalies(job, 0))
                        .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class),
                () -> assertThat(repo.resume(archive, job, 7L)).isFalse());
    }

    @Test
    void completedFlagAloneCannotPublishAnUnfinishedDigest() {
        long archive = archive();
        scan(archive, 1, 1);
        scan(archive, 2, 1);
        var repo = new ArchiveManifestRepository(jdbc);
        long job = repo.create(archive, 7L).orElseThrow();
        jdbc.update("UPDATE app.mrr_archive_manifest SET processed=1,verified=1,status='COMPLETED' WHERE id=?", job);
        assertThat(repo.get(job).orElseThrow().digestChain()).isNull();
        assertThat(repo.report(archive, job)).isEmpty();
    }

    private ArchiveManifestService service(ArchiveManifestRepository repo) {
        return new ArchiveManifestService(repo, mock(ImageContentMapper.class), mock(ResolvedImageStorage.class),
                mock(DeploymentReadinessService.class), mock(MaintenanceModeService.class), true);
    }

    private long completed(ArchiveManifestRepository repo, long archive) {
        long version = repo.create(archive, 7L).orElseThrow();
        var lease = repo.claim(UUID.randomUUID()).orElseThrow();
        while (repo.next(lease).isPresent()) {
            assertThat(repo.advance(lease, repo.next(lease).orElseThrow(), "VERIFIED", 42, "a".repeat(64))).isTrue();
            lease = repo.claim(UUID.randomUUID()).orElseThrow();
        }
        assertThat(repo.finish(lease, "COMPLETED")).isTrue();
        return version;
    }

    @ParameterizedTest
    @ValueSource(strings = {"ordinal", "missing", "extra-anomaly", "progress", "recovery"})
    void damagedNewerSnapshotCannotCertifyADigestOrRetireTheLastUsableVersion(String damage) {
        long archive = archive();
        int page = scan(archive, 1, 1);
        scan(archive, 2, 1);
        var repo = new ArchiveManifestRepository(jdbc);
        var service = service(repo);
        long old = completed(repo, archive);
        long newer = completed(repo, archive);
        assertThat(service.compare(archive, old, newer).digestComparison()).isEqualTo("SAME");
        assertThat(service.report(archive, newer).completeDigestAvailable()).isTrue();
        jdbc.update("UPDATE app.mrr_archive_manifest SET updated_at=clock_timestamp()-interval '91 days' WHERE id=?", old);
        switch (damage) {
            case "ordinal" -> jdbc.update("UPDATE app.mrr_archive_manifest_member SET ordinal=4 WHERE manifest_id=? AND ordinal=2", newer);
            case "missing" -> jdbc.update("DELETE FROM app.mrr_archive_manifest_member WHERE manifest_id=? AND ordinal=1", newer);
            case "extra-anomaly" -> jdbc.update("""
                    INSERT INTO app.mrr_archive_manifest_anomaly(manifest_id,ordinal,scan_id,status,bytes_read)
                    VALUES (?,1,?,'READ_FAILED',0)
                    """, newer, page);
            case "progress" -> jdbc.update("UPDATE app.mrr_archive_manifest SET processed=1,verified=1 WHERE id=?", newer);
            case "recovery" -> jdbc.update("UPDATE app.mrr_archive_manifest SET recovery_count=1 WHERE id=?", newer);
        }
        org.junit.jupiter.api.Assertions.assertAll(
                () -> assertThat(service.get(newer).completeDigestAvailable()).isFalse(),
                () -> assertThat(service.latest(archive).completeDigestAvailable()).isFalse(),
                () -> assertThat(service.history(archive, null)).extracting(ArchiveManifestService.Observation::completeDigestAvailable)
                        .containsExactly(false, true),
                () -> assertThat(repo.report(archive, newer)).isEmpty(),
                () -> assertThat(repo.compare(archive, old, newer)).isEmpty(),
                () -> assertThat(repo.compare(archive, newer, old)).isEmpty(),
                () -> assertThat(repo.pruneExpired(90)).isZero(),
                () -> assertThat(repo.get(old)).isPresent());
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "surplus", "skipped-finish", "skipped-advance"})
    void rejectedCheckpointConsumesBoundedRetriesInsteadOfStrandingAnActiveScan(String damage) {
        long archive = archive();
        int page = scan(archive, 1, 1);
        var repo = new ArchiveManifestRepository(jdbc);
        var service = service(repo);
        long id = service.start(archive, 7L).version();
        if ("skipped-advance".equals(damage)) {
            jdbc.update("UPDATE app.mr_scan SET uploadflag=0 WHERE id=?", page);
        } else {
            var lease = repo.claim(UUID.randomUUID()).orElseThrow();
            assertThat(repo.advance(lease, repo.next(lease).orElseThrow(), "VERIFIED", 42, "b".repeat(64))).isTrue();
        }
        switch (damage) {
            case "missing" -> jdbc.update("DELETE FROM app.mrr_archive_manifest_member WHERE manifest_id=?", id);
            case "surplus" -> jdbc.update("UPDATE app.mrr_archive_manifest_member SET ordinal=2 WHERE manifest_id=?", id);
            default -> {
                jdbc.execute("""
                        CREATE FUNCTION pg_temp.skip_manifest_change() RETURNS trigger LANGUAGE plpgsql AS $$
                        BEGIN RETURN NULL; END $$
                        """);
                jdbc.execute("""
                        CREATE TRIGGER skip_manifest_change BEFORE UPDATE ON app.mrr_archive_manifest FOR EACH ROW
                        WHEN (NEW.processed>OLD.processed OR NEW.status='COMPLETED') EXECUTE FUNCTION pg_temp.skip_manifest_change()
                        """);
            }
        }
        for (int n = 1; n <= 3; n++) {
            service.tick();
            var current = repo.get(id).orElseThrow();
            assertThat(current.failures()).isEqualTo(n);
            assertThat(current.status()).isEqualTo(n == 3 ? "FAILED" : "PENDING");
            assertThat(current.processed()).isEqualTo("skipped-advance".equals(damage) ? 0 : 1);
            assertThat(current.digestChain()).isNull();
        }
        assertThat(repo.claim(UUID.randomUUID())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"jump", "ahead", "invalid-anomaly", "unknown-anomaly"})
    void recoveryNeedsContinuousAuditAndRecognizedAnomalies(String damage) {
        long archive = archive();
        scan(archive, 1, 1);
        scan(archive, 2, 1);
        var repo = new ArchiveManifestRepository(jdbc);
        long id = repo.create(archive, 7L).orElseThrow();
        var lease = repo.claim(UUID.randomUUID()).orElseThrow();
        assertThat(repo.advance(lease, repo.next(lease).orElseThrow(), "READ_FAILED", 0, "")).isTrue();
        for (int i = 0; i < 3; i++) repo.retry(repo.claim(UUID.randomUUID()).orElseThrow(), true);
        assertThat(repo.resume(archive, id, 8)).isTrue();
        for (int i = 0; i < 3; i++) repo.retry(repo.claim(UUID.randomUUID()).orElseThrow(), true);
        switch (damage) {
            case "jump" -> jdbc.update("UPDATE app.mrr_archive_manifest_recovery SET attempt=3 WHERE manifest_id=?", id);
            case "ahead" -> jdbc.update("UPDATE app.mrr_archive_manifest_recovery SET processed=2 WHERE manifest_id=?", id);
            case "invalid-anomaly" -> jdbc.update("UPDATE app.mrr_archive_manifest_anomaly SET status='VERIFIED' WHERE manifest_id=?", id);
            case "unknown-anomaly" -> jdbc.update("UPDATE app.mrr_archive_manifest_anomaly SET status='UNDEFINED' WHERE manifest_id=?", id);
        }
        assertThat(repo.resume(archive, id, 9)).isFalse();
        assertThat(repo.get(id).orElseThrow().recoveryCount()).isOne();
        assertThat(repo.report(archive, id)).isEmpty();
        if (damage.endsWith("-anomaly")) {
            assertThatThrownBy(() -> service(repo).issues(id, 0)).isInstanceOf(BusinessException.class);
        }
    }

    @Test
    void maximumFixedMembershipSupportsBothVersionsWithinTheReadBudget() {
        long archive = archive();
        var repo = new ArchiveManifestRepository(jdbc);
        long[] versions = new long[2];
        for (int i = 0; i < versions.length; i++) {
            versions[i] = repo.create(archive, 7L).orElseThrow();
            // 只构造已登记成员及汇总，避免访问源文件或对五万张图片逐张执行验证。
            jdbc.update("""
                    INSERT INTO app.mrr_archive_manifest_member(manifest_id,ordinal,scan_id,pages,fingerprint)
                    SELECT ?,n,n,n,repeat('a',64) FROM generate_series(1,50000) n
                    """, versions[i]);
            jdbc.update("""
                    UPDATE app.mrr_archive_manifest SET snapshot_count=50000,upper_scan_id=50000,
                        processed=50000,verified=50000,digest_chain=repeat('b',64),status='COMPLETED' WHERE id=?
                    """, versions[i]);
        }
        jdbc.execute("SET LOCAL statement_timeout='5s'");
        var service = service(repo);
        var comparison = service.compare(archive, versions[0], versions[1]);
        assertThat(comparison.unchanged()).isEqualTo(50000);
        assertThat(comparison.digestComparison()).isEqualTo("SAME");
        var report = service.report(archive, versions[1]);
        assertThat(report.segments()).hasSize(10);
        assertThat(report.segments().getLast().lastOrdinal()).isEqualTo(50000);
        assertThat(service.history(archive, null)).hasSize(2)
                .allMatch(ArchiveManifestService.Observation::completeDigestAvailable);
        jdbc.update("DELETE FROM app.mrr_archive_manifest_member WHERE manifest_id=? AND ordinal=1", versions[0]);
        assertThatThrownBy(() -> service.compare(archive, versions[0], versions[1]))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(409));
        assertThatThrownBy(() -> service.report(archive, versions[0]))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(409));
    }

    @Test
    void versionedObservationResumesAndOnlyRecordsExceptions() {
        long archive = archive();
        int first = scan(archive, 1, 1);
        int inactive = scan(archive, 2, 0);
        int last = scan(archive, null, 1);
        var repo = new ArchiveManifestRepository(jdbc);
        long job = repo.create(archive, 7L).orElseThrow();
        assertThat(repo.create(archive, 7L)).isEmpty();
        int late = scan(archive, 3, 1);
        var original = repo.claim(UUID.randomUUID()).orElseThrow();
        var row = repo.next(original).orElseThrow();
        assertThat(row.id()).isEqualTo(first);
        assertThat(repo.advance(original, row, "VERIFIED", 12, "a".repeat(64))).isTrue();
        assertThat(repo.advance(original, row, "VERIFIED", 12, "a".repeat(64))).isFalse();
        var resumed = repo.claim(UUID.randomUUID()).orElseThrow();
        var next = repo.next(resumed).orElseThrow();
        assertThat(next.id()).isEqualTo(last).isNotIn(inactive, late);
        assertThat(repo.advance(resumed, next, "MISSING_OR_UNREADABLE", 0, "")).isTrue();
        var ending = repo.claim(UUID.randomUUID()).orElseThrow();
        assertThat(repo.next(ending)).isEmpty();
        assertThat(repo.finish(ending, "COMPLETED")).isTrue();
        var summary = repo.get(job).orElseThrow();
        assertThat(summary.processed()).isEqualTo(2);
        assertThat(summary.verified()).isEqualTo(1);
        assertThat(summary.anomalies()).isEqualTo(1);
        assertThat(summary.status()).isEqualTo("COMPLETED");
        assertThat(repo.anomalies(job, 0)).extracting(ArchiveManifestRepository.Anomaly::scanId)
                .containsExactly(last);
        assertThat(repo.create(archive, 7L).orElseThrow()).isGreaterThan(job);
    }

    @Test
    void expiredLeaseCannotPublishAndChangedScanIsNotVerified() {
        long archive = archive();
        int scan = scan(archive, 1, 1);
        var repo = new ArchiveManifestRepository(jdbc);
        long job = repo.create(archive, 7L).orElseThrow();
        var old = repo.claim(UUID.randomUUID()).orElseThrow();
        var oldRow = repo.next(old).orElseThrow();
        jdbc.update("UPDATE app.mrr_archive_manifest SET lease_until = clock_timestamp() - interval '1 second' WHERE id=?", job);
        var recovered = repo.claim(UUID.randomUUID()).orElseThrow();
        assertThat(repo.advance(old, oldRow, "VERIFIED", 12, "a".repeat(64))).isFalse();
        var row = repo.next(recovered).orElseThrow();
        jdbc.update("UPDATE app.mr_scan SET filename='changed.synthetic' WHERE id=?", scan);
        assertThat(repo.advance(recovered, row, "VERIFIED", 12, "a".repeat(64))).isTrue();
        assertThat(repo.get(job).orElseThrow().verified()).isZero();
        assertThat(repo.anomalies(job, 0)).extracting(ArchiveManifestRepository.Anomaly::status)
                .containsExactly("STALE_SCAN");
        var next = repo.claim(UUID.randomUUID()).orElseThrow();
        assertThat(repo.cancel(job, 8L)).isTrue();
        assertThat(repo.finish(next, "COMPLETED")).isFalse();
        assertThat(repo.get(job).orElseThrow().status()).isEqualTo("CANCELLED");
    }

    @Test
    void membershipDoesNotShiftWhenPagesChangeOrRecordsDisappear() {
        long archive=archive();
        int a=scan(archive,1,1), b=scan(archive,2,1), c=scan(archive,3,1);
        var repo=new ArchiveManifestRepository(jdbc);
        long job=repo.create(archive,7L).orElseThrow();
        assertThat(repo.get(job).orElseThrow().snapshotCount()).isEqualTo(3);
        jdbc.update("UPDATE app.mr_scan SET pages=99 WHERE id=?",a);
        jdbc.update("DELETE FROM app.mr_scan WHERE id=?",b);
        scan(archive,0,1);
        for(int expected: new int[]{a,b,c}) {
            var lease=repo.claim(UUID.randomUUID()).orElseThrow();
            assertThat(repo.finish(lease,"COMPLETED")).isFalse();
            var row=repo.next(lease).orElseThrow();
            assertThat(row.id()).isEqualTo(expected);
            assertThat(repo.advance(lease,row,"VERIFIED",12,"a".repeat(64))).isTrue();
        }
        var end=repo.claim(UUID.randomUUID()).orElseThrow();
        assertThat(repo.next(end)).isEmpty();
        assertThat(repo.finish(end,"COMPLETED")).isTrue();
        assertThat(repo.anomalies(job,0)).extracting(ArchiveManifestRepository.Anomaly::scanId).containsExactly(a,b);
        assertThat(repo.get(job).orElseThrow().verified()).isEqualTo(1);
    }

    @Test
    void snapshotsContinuePastLegacySegmentAndRetentionKeepsLatestComplete() {
        long archive=archive();
        jdbc.update("""
            INSERT INTO app.mr_scan(archive_id,bah,pages,uploadflag,filename)
            SELECT ?,'123456',n,1,'synthetic.png' FROM generate_series(1,5002) n
            """,archive);
        var repo=new ArchiveManifestRepository(jdbc);
        long job=repo.create(archive,7L).orElseThrow();
        assertThat(repo.get(job).orElseThrow().snapshotCount()).isEqualTo(5002);
        // Seed a durable checkpoint to exercise the segment boundary without 5000 redundant reads.
        jdbc.update("UPDATE app.mrr_archive_manifest SET processed=5000,verified=5000 WHERE id=?",job);
        var lease=repo.claim(UUID.randomUUID()).orElseThrow();
        assertThat(lease.limit()).isEqualTo(5002);
        assertThat(repo.next(lease).orElseThrow().page()).isEqualTo(5001);
        assertThat(repo.finish(lease,"COMPLETED")).isFalse();
        assertThat(repo.cancel(job,7L)).isTrue();
        long newer=repo.create(archive,7L).orElseThrow();
        jdbc.update("UPDATE app.mrr_archive_manifest SET status='COMPLETED',processed=snapshot_count,verified=snapshot_count WHERE id=?",newer);
        jdbc.update("UPDATE app.mrr_archive_manifest SET updated_at=clock_timestamp()-interval '91 days' WHERE id IN (?,?)",job,newer);
        assertThat(repo.history(archive,null)).extracting(ArchiveManifestRepository.Summary::id).containsExactly(newer,job);
        assertThat(repo.history(archive,newer)).extracting(ArchiveManifestRepository.Summary::id).containsExactly(job);
        assertThat(repo.pruneExpired(90)).isEqualTo(1);
        assertThat(repo.get(job)).isEmpty();
        assertThat(repo.get(newer)).isPresent();
    }

    @Test
    void compareFixedMembershipWithoutReadingCurrentScanFacts() {
        long archive=archive();
        int changed=scan(archive,1,1), removed=scan(archive,2,1), unchanged=scan(archive,3,1);
        var repo=new ArchiveManifestRepository(jdbc);
        long base=repo.create(archive,7L).orElseThrow();
        assertThat(repo.cancel(base,7L)).isTrue();
        jdbc.update("UPDATE app.mr_scan SET pages=99 WHERE id=?",changed);
        jdbc.update("UPDATE app.mr_scan SET uploadflag=0 WHERE id=?",removed);
        int added=scan(archive,4,1);
        long target=repo.create(archive,7L).orElseThrow();
        var comparison=repo.compare(archive,base,target).orElseThrow();
        assertThat(comparison.baseCount()).isEqualTo(3);
        assertThat(comparison.targetCount()).isEqualTo(3);
        assertThat(comparison.added()).isEqualTo(1);
        assertThat(comparison.removed()).isEqualTo(1);
        assertThat(comparison.changed()).isEqualTo(1);
        assertThat(comparison.unchanged()).isEqualTo(1);
        assertThat(comparison.digestComparison()).isEqualTo("UNAVAILABLE");
        jdbc.update("UPDATE app.mr_scan SET pages=100 WHERE id IN (?,?)",unchanged,added);
        assertThat(repo.compare(archive,base,target)).contains(comparison);
        assertThat(repo.compare(archive+999,base,target)).isEmpty();
        assertThat(repo.compare(archive,base,base)).isEmpty();
        jdbc.update("UPDATE app.mrr_archive_manifest SET snapshot_count=NULL WHERE id=?",base);
        assertThat(repo.compare(archive,base,target)).isEmpty();
    }

    @Test
    void reportUsesDurableSegmentsAndCompleteAnomalyCountsWithoutCurrentScans() {
        long archive=archive();
        jdbc.update("""
                INSERT INTO app.mr_scan(archive_id,bah,pages,uploadflag,filename)
                SELECT ?,'123456',n,1,'synthetic.png' FROM generate_series(1,5002) n
                """,archive);
        var repo=new ArchiveManifestRepository(jdbc);
        long job=repo.create(archive,7L).orElseThrow();
        // Synthetic persisted checkpoint: the report uses all recorded anomalies, not a paginated UI sample.
        jdbc.update("UPDATE app.mrr_archive_manifest SET processed=5001,verified=4999,anomalies=2,digest_chain=NULL WHERE id=?",job);
        jdbc.update("""
                INSERT INTO app.mrr_archive_manifest_anomaly(manifest_id,ordinal,scan_id,status,bytes_read)
                SELECT manifest_id,ordinal,scan_id,'MISSING_OR_UNREADABLE',0
                FROM app.mrr_archive_manifest_member WHERE manifest_id=? AND ordinal IN (2,5001)
                """,job);
        var report=repo.report(archive,job).orElseThrow();
        assertThat(report.snapshotCount()).isEqualTo(5002);
        assertThat(report.segments()).containsExactly(
                new ArchiveManifestRepository.Segment(1,1,5000,5000,5000,4999,1),
                new ArchiveManifestRepository.Segment(2,5001,5002,2,1,0,1));
        assertThat(report.anomalyCounts()).containsExactlyEntriesOf(java.util.Map.of("MISSING_OR_UNREADABLE",2));
        assertThat(report.completeDigestAvailable()).isFalse();
        jdbc.update("DELETE FROM app.mr_scan WHERE archive_id=?",archive);
        assertThat(repo.report(archive,job)).contains(report);
        assertThat(repo.report(archive+999,job)).isEmpty();
        jdbc.update("DELETE FROM app.mrr_archive_manifest_anomaly WHERE manifest_id=? AND ordinal=2",job);
        assertThat(repo.report(archive,job)).isEmpty();
    }

    @Test
    void emptyFixedSnapshotHasNoSegmentsAndLegacyCannotProduceFixedReport() {
        long archive=archive();
        var repo=new ArchiveManifestRepository(jdbc);
        long job=repo.create(archive,7L).orElseThrow();
        var report=repo.report(archive,job).orElseThrow();
        assertThat(report.snapshotCount()).isZero();
        assertThat(report.segments()).isEmpty();
        assertThat(report.anomalyCounts()).isEmpty();
        jdbc.update("UPDATE app.mrr_archive_manifest SET snapshot_count=NULL WHERE id=?",job);
        assertThat(repo.report(archive,job)).isEmpty();
    }

    @Test
    void failedFixedSnapshotResumesAtDurableCursorWithBoundedAuditAndFencing() {
        long archive=archive();
        int first=scan(archive,1,1), next=scan(archive,2,1);
        var repo=new ArchiveManifestRepository(jdbc);
        long version=repo.create(archive,7).orElseThrow();
        var original=repo.claim(UUID.randomUUID()).orElseThrow();
        assertThat(repo.next(original).orElseThrow().id()).isEqualTo(first);
        assertThat(repo.advance(original,repo.next(original).orElseThrow(),"VERIFIED",12,"a".repeat(64))).isTrue();
        for (int attempt=1;attempt<=3;attempt++) {
            for(int i=0;i<3;i++) repo.retry(repo.claim(UUID.randomUUID()).orElseThrow(),true);
            assertThat(repo.get(version).orElseThrow().status()).isEqualTo("FAILED");
            assertThat(repo.resume(archive+1,version,8)).isFalse();
            assertThat(repo.resume(archive,version,8)).isTrue();
            assertThat(repo.get(version).orElseThrow().recoveryCount()).isEqualTo(attempt);
            assertThat(repo.resume(archive,version,8)).isFalse();
            assertThat(repo.advance(original,repo.next(original).orElseThrow(),"VERIFIED",12,"a".repeat(64))).isFalse();
            var lease=repo.claim(UUID.randomUUID()).orElseThrow();
            assertThat(lease.processed()).isEqualTo(1);
            assertThat(repo.next(lease).orElseThrow().id()).isEqualTo(next);
            repo.retry(lease,false);
        }
        for(int i=0;i<3;i++) repo.retry(repo.claim(UUID.randomUUID()).orElseThrow(),true);
        assertThat(repo.resume(archive,version,8)).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_archive_manifest_recovery WHERE manifest_id=? AND actor_id=8 AND processed=1",Long.class,version)).isEqualTo(3L);
        assertThat(repo.get(version).orElseThrow().processed()).isEqualTo(1);
    }

    @Test
    void incompleteOrOlderSnapshotCannotResume() {
        long archive=archive();
        scan(archive,1,1);scan(archive,2,1);
        var repo=new ArchiveManifestRepository(jdbc);
        long version=repo.create(archive,7).orElseThrow();
        for(int i=0;i<3;i++) repo.retry(repo.claim(UUID.randomUUID()).orElseThrow(),true);
        jdbc.update("DELETE FROM app.mrr_archive_manifest_member WHERE manifest_id=? AND ordinal=1",version);
        assertThat(repo.resume(archive,version,8)).isFalse();
        long newer=repo.create(archive,7).orElseThrow();
        assertThat(repo.cancel(newer,7)).isTrue();
        assertThat(repo.resume(archive,version,8)).isFalse();
        assertThat(repo.resume(archive,newer,8)).isFalse();
    }

    @Test
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void reverseScanManifestLockOrderProducesRealDeadlockAndRetryDoesNotDuplicate() throws Exception {
        var manager=new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource());
        var tx=new org.springframework.transaction.support.TransactionTemplate(manager);
        tx.setTimeout(8);
        var repo=new ArchiveManifestRepository(jdbc);
        long archive=archive();
        int scan=scan(archive,1,1);
        long id=tx.execute(status->repo.create(archive,7L).orElseThrow());
        var lease=tx.execute(status->repo.claim(UUID.randomUUID()).orElseThrow());
        assertThat(lease.id()).isEqualTo(id);
        var candidate=repo.next(lease).orElseThrow();
        var gate=new java.util.concurrent.CyclicBarrier(2);
        var executor=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var forward=executor.submit(()->{
                try {
                    return tx.execute(status->{
                        jdbc.queryForObject("SELECT id FROM app.mrr_archive_manifest WHERE id=? FOR UPDATE",Long.class,id);
                        await(gate);
                        assertThat(repo.advance(lease,candidate,"MISSING_OR_UNREADABLE",0,null)).isTrue();
                        return "advanced";
                    });
                } catch(org.springframework.dao.DataAccessException failure) { return deadlock(failure); }
            });
            var reverse=executor.submit(()->{
                try {
                    return tx.execute(status->{
                        jdbc.queryForObject("SELECT id FROM app.mr_scan WHERE id=? FOR UPDATE",Integer.class,scan);
                        await(gate);
                        jdbc.queryForObject("SELECT id FROM app.mrr_archive_manifest WHERE id=? FOR UPDATE",Long.class,id);
                        return "reverse";
                    });
                } catch(org.springframework.dao.DataAccessException failure) { return deadlock(failure); }
            });
            String a=forward.get(10,java.util.concurrent.TimeUnit.SECONDS);
            String b=reverse.get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(a.equals("40P01") ^ b.equals("40P01")).isTrue();
            if(a.equals("40P01")) assertThat(Boolean.TRUE.equals(tx.execute(status->repo.advance(lease,candidate,"MISSING_OR_UNREADABLE",0,null)))).isTrue();
            assertThat(repo.get(id).orElseThrow().processed()).isEqualTo(1);
            assertThat(repo.anomalies(id,0)).hasSize(1);
            assertThat(Boolean.TRUE.equals(tx.execute(status->repo.advance(lease,candidate,"MISSING_OR_UNREADABLE",0,null)))).isFalse();
            System.out.println("MRR_MANIFEST_DEADLOCK forward="+a+" reverse="+b+" processed=1 anomalies=1");
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(10,java.util.concurrent.TimeUnit.SECONDS);
            jdbc.update("DELETE FROM app.mrr_archive_manifest WHERE id=?",id);
            jdbc.update("DELETE FROM app.mr_scan WHERE id=?",scan);
            jdbc.update("DELETE FROM app.mr_archive WHERE id=?",archive);
        }
    }

    private static void await(java.util.concurrent.CyclicBarrier barrier) {
        try { barrier.await(3,java.util.concurrent.TimeUnit.SECONDS); }
        catch(Exception failure) { throw new IllegalStateException("synthetic lock barrier",failure); }
    }

    private static String deadlock(org.springframework.dao.DataAccessException failure) {
        Throwable current=failure;
        while(current!=null) {
            if(current instanceof java.sql.SQLException sql && "40P01".equals(sql.getSQLState())) return "40P01";
            current=current.getCause();
        }
        throw failure;
    }

    private long archive() {
        return jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('123456') RETURNING id", Long.class);
    }

    private int scan(long archive, Integer page, int active) {
        return jdbc.queryForObject("""
                INSERT INTO app.mr_scan(archive_id,bah,pages,uploadflag,filename)
                VALUES (?,'123456',?,?,'synthetic.png') RETURNING id
                """, Integer.class, archive, page, active);
    }
}
