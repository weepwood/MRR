package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.entity.ArchiveExportJob;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.repository.ArchiveExportJobRepository;
import com.weepwood.imgapi.config.ArchiveExportProperties;
import com.weepwood.imgapi.entity.PathDO;
import com.weepwood.imgapi.service.ArchiveExportJobService;
import com.weepwood.imgapi.service.ArchiveExportService;
import com.weepwood.imgapi.service.impl.ArchiveExportTempFileManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.nio.file.Path;
import java.io.OutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.MDC;
import org.slf4j.LoggerFactory;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.weepwood.imgapi.config.PrivateJsonLogEncoder;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ArchiveExportJobStatePostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired com.weepwood.imgapi.mapper.AuthUserMapper users;
    @Autowired com.weepwood.imgapi.mapper.AuthRoleMapper roles;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
    @TempDir Path directory;

    @Test
    void lostCreationReplyReusesOnePendingRowAndOneSubmission() throws Exception {
        var repository = new ArchiveExportJobRepository(jdbc);
        var exporter = mock(ArchiveExportService.class);
        when(exporter.summarizeArchive("732194", "732194"))
                .thenReturn(new com.weepwood.imgapi.dto.resp.ArchiveExportSummary(600, 6000000L));
        var queue = new java.util.ArrayList<Runnable>();
        var service = service(repository, exporter, com.weepwood.imgapi.support.ArchiveExportAccessFixtures.allow(), queue::add);
        var session = new com.weepwood.imgapi.common.AuthSession();
        session.setId(42L);
        session.setUsername("synthetic-export-user");
        session.setPermissions(List.of("record:read", "record:download"));
        var request = new com.weepwood.imgapi.dto.req.ArchiveExportJobRequest();
        request.setFormat("ZIP");
        request.setBah("732194");
        request.setSjh("732194");
        request.setIdempotencyKey("zip:" + UUID.randomUUID());

        var original = service.create(session, request);
        assertThat(original.status()).isEqualTo("PENDING");
        assertThat(service.create(session, request).id()).isEqualTo(original.id());
        request.setSjh("732195");
        assertThatThrownBy(() -> service.create(session, request))
                .isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class,
                        error -> assertThat(error.getCode()).isEqualTo(409));
        verify(exporter, times(1)).summarizeArchive(anyString(), anyString());
        assertThat(repository.findActiveByOwner(42L, session.getUsername(), "ZIP", 20))
                .extracting(ArchiveExportJob::getId).containsExactly(original.id());
        assertThat(queue).hasSize(1);
    }

    @Test
    void legacyOwnerCannotLeakThroughIdempotencyOrListLookup() {
        var repository = new ArchiveExportJobRepository(jdbc);
        String id = insert(repository);
        jdbc.update("UPDATE app.archive_export_job SET owner_user_id=NULL,idempotency_key='synthetic-legacy-key' WHERE id=CAST(? AS UUID)",id);
        assertThat(repository.findByIdempotency(42L,"synthetic-export-user","synthetic-legacy-key")).isEmpty();
        assertThat(repository.findActiveByOwner(42L,"synthetic-export-user","ZIP",20)).isEmpty();
        jdbc.update("UPDATE app.archive_export_job SET owner_user_id=42 WHERE id=CAST(? AS UUID)",id);
        assertThat(repository.findByIdempotency(42L,"renamed-user","synthetic-legacy-key")).get().extracting(ArchiveExportJob::getId).isEqualTo(id);
        assertThat(repository.findActiveByOwner(42L,"renamed-user","ZIP",20)).extracting(ArchiveExportJob::getId).containsExactly(id);
        assertThat(repository.findActiveByOwner(43L,"synthetic-export-user","ZIP",20)).isEmpty();
    }

    @Test
    void missingSelectionFailsWithoutPublishingOrLoadingImages() throws Exception {
        var repository = new ArchiveExportJobRepository(jdbc);
        String id = insert(repository);
        jdbc.update("UPDATE app.archive_export_job SET scan_ids=NULL WHERE id=CAST(? AS UUID)", id);
        var exporter = mock(ArchiveExportService.class);

        ReflectionTestUtils.invokeMethod(service(repository, exporter), "runJob", id);

        var failed = repository.findById(id).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo("FAILED");
        assertThat(failed.getFilePath()).isNull();
        verifyNoInteractions(exporter);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ZIP", "PDF"})
    void shortSourceCannotPublishProgressOrAFileEvenWhenItIsDecodable(String format) throws Exception {
        var repository = new ArchiveExportJobRepository(jdbc);
        String id = insert(repository);
        jdbc.update("UPDATE app.archive_export_job SET format=? WHERE id=CAST(? AS UUID)", format, id);
        var image = new java.io.ByteArrayOutputStream();
        assertThat(javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(
                2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", image)).isTrue();
        var scan = new com.weepwood.imgapi.entity.Scan();
        scan.setId(1);
        scan.setArchiveId(1L);
        scan.setBah("00789508");
        scan.setSjh("");
        scan.setUploadFlag(1);
        scan.setFolder("synthetic");
        scan.setFilename("sample.png");
        scan.setFileSize(image.size() + 1L);
        var scans = mock(com.weepwood.imgapi.service.ScanService.class);
        when(scans.findActiveByIds(List.of(1))).thenReturn(List.of(scan));
        String revision = "a".repeat(64);
        jdbc.update("UPDATE app.archive_export_job SET source_revision=? WHERE id=CAST(? AS UUID)", revision, id);
        when(scans.archiveExportRevision(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq(List.of(1)), org.mockito.ArgumentMatchers.eq(1))).thenReturn(revision);
        var storage = mock(com.weepwood.imgapi.storage.ImageStorage.class);
        when(storage.open(any(PathDO.class))).thenReturn(new java.io.ByteArrayInputStream(image.toByteArray()));
        var exporter = new com.weepwood.imgapi.service.impl.ArchiveExportServiceImpl(scans, storage);
        ReflectionTestUtils.invokeMethod(service(repository, exporter), "runJob", id);

        verify(storage).open(any(PathDO.class));
        var failed = repository.findById(id).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo("FAILED");
        assertThat(failed.getProcessedCount()).isZero();
        assertThat(failed.getFailedCount()).isOne();
        assertThat(failed.getOutputBytes()).isZero();
        assertThat(failed.getSha256()).isNull();
        assertThat(Path.of(failed.getFilePath())).doesNotExist();
    }

    @Test
    void cancellationAtEndOfWritingCannotPublishASuccessfulFile() throws Exception {
        ArchiveExportJobRepository repository = new ArchiveExportJobRepository(jdbc);
        String id = insert(repository);
        ArchiveExportService exporter = exporter();
        doAnswer(invocation -> {
            invocation.<OutputStream>getArgument(1).write(new byte[]{1});
            repository.requestCancel(id);
            return null;
        }).when(exporter).writeBatchZip(any(), any(), any());

        ReflectionTestUtils.invokeMethod(service(repository, exporter), "runJob", id);

        assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo("CANCELLED");
        assertThat(directory.resolve(id + ".zip")).doesNotExist();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"ZIP", "PDF"})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void committedCancellationIsObservedDuringWritingWithoutLocalSignal(String format) throws Exception {
        var repository = spy(new ArchiveExportJobRepository(jdbc));
        String id = insert(repository);
        jdbc.update("UPDATE app.archive_export_job SET format=? WHERE id=CAST(? AS UUID)", format, id);
        var exporter = exporter();
        var observed = new java.util.concurrent.atomic.AtomicBoolean();
        org.mockito.stubbing.Answer<Void> write = invocation -> {
            var progress = invocation.<ArchiveExportService.ExportProgress>getArgument(2);
            invocation.<OutputStream>getArgument(1).write(1);
            // A separate repository writes the durable flag; no in-process worker signal is delivered.
            assertThat(new ArchiveExportJobRepository(jdbc).requestCancel(id)).isEqualTo(1);
            observed.set(progress.isCancelled());
            if (observed.get()) throw new com.weepwood.imgapi.exception.ArchiveExportCancelledException();
            invocation.<OutputStream>getArgument(1).write(2);
            return null;
        };
        doAnswer(write).when(exporter).writeBatchZip(any(),any(),any());
        doAnswer(write).when(exporter).writeBatchPdf(any(),any(),any());
        try {
            ReflectionTestUtils.invokeMethod(service(repository, exporter), "runJob", id);
            assertThat(observed.get()).as("durable cancellation observed before more output").isTrue();
            var job=repository.findById(id).orElseThrow();
            assertThat(job.getStatus()).isEqualTo("CANCELLED");
            assertThat(job.getOutputBytes()).isZero();
            assertThat(Path.of(job.getFilePath())).doesNotExist();
            verify(repository,never()).markSuccess(anyString(),anyLong(),anyString(),any());
        } finally {
            jdbc.update("DELETE FROM app.archive_export_job WHERE id=CAST(? AS UUID)",id);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"stale-cancel", "lost-claim", "pending-cancel"})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void unclaimedCancellationCannotSettleActiveWorker(String scenario) throws Exception {
        var repository = spy(new ArchiveExportJobRepository(jdbc));
        String id = insert(repository);
        var exporter = exporter();
        try {
            var independent = new ArchiveExportJobRepository(jdbc);
            Runnable claim = () -> {
                assertThat(independent.markProcessing(id,"synthetic.zip",null,LocalDateTime.now().plusHours(1))).isEqualTo(1);
                independent.updateProgress(id,1);
            };
            var service = service(repository,exporter);
            var session = new com.weepwood.imgapi.common.AuthSession();
            session.setId(1L); session.setUsername("synthetic-export-user");
            session.setPermissions(List.of("record:read","record:download"));
            if ("lost-claim".equals(scenario)) {
                doAnswer(call -> { claim.run(); assertThat(independent.requestCancel(id)).isEqualTo(1); return 0; })
                        .when(repository).markProcessing(eq(id),any(),any(),any());
                ReflectionTestUtils.invokeMethod(service,"runJob",id);
            } else {
                if ("stale-cancel".equals(scenario)) doAnswer(call -> { claim.run(); return independent.requestCancel(id); })
                        .when(repository).requestCancel(id);
                service.cancel(session,id);
            }
            var current = independent.findById(id).orElseThrow();
            assertThat(current.getCancelRequested()).isTrue();
            if ("pending-cancel".equals(scenario)) {
                assertThat(current.getStatus()).isEqualTo("CANCELLED");
                assertThat(current.getCompletedAt()).isNotNull();
            } else {
                assertThat(current.getStatus()).isEqualTo("PROCESSING");
                assertThat(current.getProcessedCount()).isEqualTo(1);
                assertThat(current.getCompletedAt()).isNull();
                assertThat(independent.markCancelled(id,LocalDateTime.now())).isEqualTo(1);
                assertThat(independent.findById(id).orElseThrow().getStatus()).isEqualTo("CANCELLED");
            }
            verifyNoInteractions(exporter);
        } finally { jdbc.update("DELETE FROM app.archive_export_job WHERE id=CAST(? AS UUID)",id); }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"CANCELLED","FAILED","EXPIRED"})
    void unavailableFileDoesNotRegisterAnAttempt(String status) throws Exception {
        var repository = new ArchiveExportJobRepository(jdbc);
        String id = insert(repository);
        var exporter = exporter();
        doAnswer(call -> {
            call.<OutputStream>getArgument(1).write(new byte[]{1,2,3});
            if ("FAILED".equals(status)) throw new IOException("synthetic missing second page");
            if ("CANCELLED".equals(status)) repository.requestCancel(id);
            return null;
        }).when(exporter).writeBatchZip(any(),any(),any());
        var service = service(repository, exporter);
        ReflectionTestUtils.invokeMethod(service, "runJob", id);
        if ("EXPIRED".equals(status)) {
            jdbc.update("UPDATE app.archive_export_job SET expires_at=now()-interval '1 minute' WHERE id=CAST(? AS UUID)",id);
        }
        var session = new com.weepwood.imgapi.common.AuthSession();
        session.setId(1L); session.setUsername("synthetic-export-user");
        session.setPermissions(List.of("record:read","record:download"));
        var request = new org.springframework.mock.web.MockHttpServletRequest("GET","/download");
        request.setAttribute(com.weepwood.imgapi.interceptors.AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,session);
        var controller = new com.weepwood.imgapi.controller.ArchiveExportJobController(service,
                mock(com.weepwood.imgapi.service.DeploymentReadinessService.class));
        assertThatThrownBy(() -> controller.download(id,null,request))
                .isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo("EXPIRED".equals(status) ? 410 : 409));
        var job = repository.findById(id).orElseThrow();
        assertThat(job.getStatus()).isEqualTo(status);
        assertThat(job.getDownloadCount()).isZero();
        assertThat(job.getLastDownloadedAt()).isNull();
        assertThat(directory.resolve(id + ".zip")).doesNotExist();
    }

    @Test
    void workerFailureDoesNotExposeStorageDetails() throws Exception {
        ArchiveExportJobRepository repository = new ArchiveExportJobRepository(jdbc);
        String id = insert(repository);
        ArchiveExportService exporter = exporter();
        doThrow(new IOException("synthetic-private-path /synthetic/storage token=synthetic"))
                .when(exporter).writeBatchZip(any(), any(), any());

        AtomicReference<String> encoded = new AtomicReference<>();
        Logger logger = (Logger) LoggerFactory.getLogger(ArchiveExportJobService.class);
        var appender = new AppenderBase<ILoggingEvent>() {
            protected void append(ILoggingEvent event) {
                encoded.set(new String(new PrivateJsonLogEncoder().encode(event), StandardCharsets.UTF_8));
            }
        };
        appender.start();
        logger.addAppender(appender);
        String previous = MDC.get("requestId");
        MDC.put("requestId", "synthetic-parent-request");
        try {
            ReflectionTestUtils.invokeMethod(service(repository, exporter), "runJob", id);
            assertThat(encoded.get()).contains("\"requestId\":\"" + id + "\"")
                    .doesNotContain("synthetic-private-path", "/synthetic/storage", "token=synthetic");
            assertThat(MDC.get("requestId")).isEqualTo("synthetic-parent-request");
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            if (previous == null) MDC.remove("requestId"); else MDC.put("requestId", previous);
        }

        ArchiveExportJob job = repository.findById(id).orElseThrow();
        assertThat(job.getStatus()).isEqualTo("FAILED");
        assertThat(job.getErrorMessage()).isEqualTo("病案导出失败，请使用任务编号联系管理员");
    }

    @Test
    void dailyCleanupUsesRegisteredExpiryAndProtectsDownloads() throws Exception {
        var repository = new ArchiveExportJobRepository(jdbc);
        var properties = new ArchiveExportProperties();
        properties.setTempDirectory(directory.toString());
        var files = new ArchiveExportTempFileManager(properties);
        files.initialize();
        var exports = new ArchiveExportJobService(mock(ArchiveExportService.class), repository, files,
                properties, Runnable::run, com.weepwood.imgapi.support.ArchiveExportAccessFixtures.allow());
        var cleaner = new com.weepwood.imgapi.scheduler.TempZipCleaner(exports);
        Path root = directory.toRealPath();
        Path pending = Files.writeString(root.resolve("pending.zip"), "pending");
        Path active = Files.writeString(root.resolve("active.zip"), "active");
        Path expired = Files.writeString(root.resolve("expired.zip"), "expired");
        Path unknown = Files.writeString(root.resolve("unknown.zip"), "unknown");
        Path legacy = Files.writeString(root.resolve("legacy.temp"), "legacy");
        for (Path file : List.of(unknown, legacy, pending)) {
            Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.from(
                    java.time.Instant.now().minus(2, java.time.temporal.ChronoUnit.DAYS)));
        }
        String pendingId = insert(repository);
        String activeId = insert(repository);
        String expiredId = insert(repository);
        String prepare = """
                UPDATE app.archive_export_job SET status='SUCCESS', file_path=?,
                    expires_at=CURRENT_TIMESTAMP + ? * INTERVAL '1 hour' WHERE id=CAST(? AS UUID)
                """;
        jdbc.update(prepare, pending.toString(), 1, pendingId);
        jdbc.update(prepare, active.toString(), -1, activeId);
        jdbc.update(prepare, expired.toString(), -1, expiredId);
        try (var lease = files.openDownload(active.toString(), 1L)) {
            cleaner.cleanUpTempZips();
            assertThat(expired).doesNotExist();
            assertThat(repository.findById(expiredId).orElseThrow().getStatus()).isEqualTo("EXPIRED");
            assertThat(repository.findById(expiredId).orElseThrow().getFilePath()).isNull();
            assertThat(active).exists();
            assertThat(repository.findById(activeId).orElseThrow().getStatus()).isEqualTo("SUCCESS");
            assertThat(lease.read(new byte[6], 0, 6)).isEqualTo(6);
        }
        exports.cleanupExpiredFiles();
        assertThat(active).doesNotExist();
        assertThat(repository.findById(activeId).orElseThrow().getStatus()).isEqualTo("EXPIRED");
        assertThat(repository.findById(pendingId).orElseThrow().getStatus()).isEqualTo("SUCCESS");
        for (Path safe : List.of(pending, unknown, legacy)) assertThat(safe).exists();
    }

    @Test
    void failedCleanupBatchDoesNotStarveLaterExpiredFiles() throws Exception {
        ArchiveExportJobRepository repository = new ArchiveExportJobRepository(jdbc);
        Path blocked = Files.createDirectory(directory.toRealPath().resolve("synthetic-blocked.zip"));
        Files.writeString(blocked.resolve("child"), "synthetic");
        Path removable = Files.writeString(directory.toRealPath().resolve("synthetic-removable.zip"), "synthetic");
        String last = null;
        for (int index = 0; index < 201; index++) {
            String id = insert(repository);
            jdbc.update("UPDATE app.archive_export_job SET status='FAILED',file_path=?,"
                            + "expires_at=CURRENT_TIMESTAMP-INTERVAL '1 hour',"
                            + "updated_at=CURRENT_TIMESTAMP-INTERVAL '2 hours'+? * INTERVAL '1 second' WHERE id=CAST(? AS UUID)",
                    (index < 200 ? blocked : removable).toString(), index, id);
            last = id;
        }
        ArchiveExportJobService service = service(repository, mock(ArchiveExportService.class));
        service.cleanupExpiredFiles();
        assertThat(removable).exists();
        service.cleanupExpiredFiles();
        assertThat(removable).doesNotExist();
        assertThat(repository.findById(last).orElseThrow().getStatus()).isEqualTo("EXPIRED");
        assertThat(blocked.resolve("child")).exists();
    }

    @Test
    void progressWritesAreBatchedForTenThousandImages() throws Exception {
        ArchiveExportJobRepository repository = spy(new ArchiveExportJobRepository(jdbc));
        String id = insert(repository);
        ArchiveExportService exporter = exporter();
        doAnswer(invocation -> {
            var progress = invocation.<ArchiveExportService.ExportProgress>getArgument(2);
            for (int completed = 1; completed <= 10_000; completed++) {
                progress.onItemCompleted(completed, 10_000, null);
            }
            invocation.<OutputStream>getArgument(1).write(new byte[]{1});
            return null;
        }).when(exporter).writeBatchZip(any(), any(), any());

        ReflectionTestUtils.invokeMethod(service(repository, exporter), "runJob", id);

        verify(repository, atMost(110)).updateProgress(eq(id), anyInt());
        verify(repository, atLeastOnce()).updateProgress(eq(id), eq(10_000));
        assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo("SUCCESS");
    }

    @Test
    void ambiguousSuccessAcknowledgementDoesNotDeleteCommittedOutput() throws Exception {
        ArchiveExportJobRepository repository = spy(new ArchiveExportJobRepository(jdbc));
        String id = insert(repository);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new org.springframework.dao.DataAccessResourceFailureException("synthetic acknowledgement lost");
        }).when(repository).markSuccess(eq(id), anyLong(), anyString(), any());
        ArchiveExportService exporter = exporter();
        doAnswer(invocation -> {
            invocation.<OutputStream>getArgument(1).write(new byte[]{1});
            return null;
        }).when(exporter).writeBatchZip(any(), any(), any());

        ReflectionTestUtils.invokeMethod(service(repository, exporter), "runJob", id);

        assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo("SUCCESS");
        assertThat(directory.resolve(id + ".zip")).exists();
    }

    @Test
    void changedOutputLengthIsRejectedWithoutLeakingDownloadQuotaOrRewritingSuccess() throws Exception {
        var repository = new ArchiveExportJobRepository(jdbc);
        String id = insert(repository);
        var exporter = exporter();
        byte[] original = {1, 2, 3, 4};
        doAnswer(invocation -> {
            invocation.<OutputStream>getArgument(1).write(original);
            return null;
        }).when(exporter).writeBatchZip(any(), any(), any());
        var service = service(repository, exporter);
        ReflectionTestUtils.invokeMethod(service, "runJob", id);
        var completed = repository.findById(id).orElseThrow();
        assertThat(completed.getStatus()).isEqualTo("SUCCESS");
        assertThat(completed.getOutputBytes()).isEqualTo(4L);
        var session = new com.weepwood.imgapi.common.AuthSession();
        session.setId(1L);
        session.setUsername("synthetic-export-user");
        session.setPermissions(List.of("record:read", "record:download"));
        Path output = Path.of(completed.getFilePath());
        try (var lease = service.openDownload(session, id)) {
            assertThat(lease.length()).isEqualTo(4L);
        }
        Files.write(output, new byte[]{1, 2});
        for (int attempt = 0; attempt < 3; attempt++) {
            assertThatThrownBy(() -> {
                try (var ignored = service.openDownload(session, id)) { }
            }).isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class)
              .satisfies(error -> assertThat(((com.weepwood.imgapi.exception.BusinessException) error).getCode()).isEqualTo(409));
        }
        assertThat(Files.readAllBytes(output)).containsExactly((byte)1, (byte)2);
        var unchanged = repository.findById(id).orElseThrow();
        assertThat(unchanged.getStatus()).isEqualTo("SUCCESS");
        assertThat(unchanged.getSha256()).isEqualTo(completed.getSha256());
        assertThat(unchanged.getOutputBytes()).isEqualTo(4L);
        Files.write(output, original);
        try (var lease = service.openDownload(session, id)) {
            assertThat(lease.length()).isEqualTo(4L);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"same-length", "missing-digest"})
    void downloadRequiresVerifiedContentAndReleasesRejectedLease(String scenario) throws Exception {
        var repository = new ArchiveExportJobRepository(jdbc);
        String id = insert(repository);
        var exporter = exporter();
        byte[] original = {1, 2, 3, 4};
        doAnswer(call -> { call.<OutputStream>getArgument(1).write(original); return null; })
                .when(exporter).writeBatchZip(any(), any(), any());
        var service = service(repository, exporter);
        ReflectionTestUtils.invokeMethod(service, "runJob", id);
        var job = repository.findById(id).orElseThrow();
        assertThat(job.getStatus()).isEqualTo("SUCCESS");
        var session = new com.weepwood.imgapi.common.AuthSession();
        session.setId(1L); session.setUsername("synthetic-export-user");
        session.setPermissions(List.of("record:read", "record:download"));
        Path output = Path.of(job.getFilePath());
        if ("same-length".equals(scenario)) Files.write(output, new byte[]{4, 3, 2, 1});
        else jdbc.update("UPDATE app.archive_export_job SET sha256=NULL WHERE id=CAST(? AS UUID)", id);
        for (int attempt=0; attempt<3; attempt++) {
            assertThatThrownBy(() -> { try (var ignored = service.openDownload(session,id)) { } })
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class)
                    .satisfies(error -> assertThat(((com.weepwood.imgapi.exception.BusinessException)error).getCode()).isEqualTo(409));
        }
        assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo("SUCCESS");
        assertThat(Files.size(output)).isEqualTo(4L);
        Files.write(output, original);
        jdbc.update("UPDATE app.archive_export_job SET sha256=? WHERE id=CAST(? AS UUID)",job.getSha256(),id);
        try (var lease = service.openDownload(session,id)) {
            byte[] actual = new byte[4];
            assertThat(lease.read(actual,0,4)).isEqualTo(4);
            assertThat(actual).isEqualTo(original);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"ZIP,before", "PDF,before", "ZIP,during", "PDF,during", "ZIP,publish", "PDF,publish", "ZIP,allowed", "PDF,allowed", "ZIP,missing", "ZIP,disabled", "PDF,reset", "ZIP,lock", "PDF,database-error"})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void workerRequiresCurrentOwnerAuthorization(String format, String stage) throws Exception {
        var repository = spy(new ArchiveExportJobRepository(jdbc));
        String id = insert(repository);
        String role = "EX_" + UUID.randomUUID().toString().replace("-", "").substring(0,16);
        String username = "synthetic-" + role;
        jdbc.update("INSERT INTO app.mr_auth_role(code,name,permissions) VALUES (?,?, 'record:manage')",role,role);
        long owner = jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,display_name,password_hash,role_code,status,must_change_password,password_version) VALUES (?,?, 'synthetic',?,'active',false,1) RETURNING id",Long.class,username,username,role);
        var exporter = exporter();
        Runnable revoke = () -> jdbc.update("UPDATE app.mr_auth_role SET permissions='record:read' WHERE code=?",role);
        var continuedAfterCheckpoint = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            jdbc.update("UPDATE app.archive_export_job SET owner_user_id=?, format=? WHERE id=CAST(? AS UUID)", "missing".equals(stage)?null:owner,format,id);
            if ("before".equals(stage)) revoke.run();
            if ("disabled".equals(stage)) jdbc.update("UPDATE app.mr_auth_user SET status='disabled' WHERE id=?",owner);
            if ("reset".equals(stage)) jdbc.update("UPDATE app.mr_auth_user SET must_change_password=true WHERE id=?",owner);
            org.mockito.stubbing.Answer<Void> write = call -> {
                call.<OutputStream>getArgument(1).write(1);
                if ("during".equals(stage)) {
                    revoke.run();
                    // Current worker must stop at the first durable checkpoint.
                    if (call.<ArchiveExportService.ExportProgress>getArgument(2).isCancelled())
                        throw new com.weepwood.imgapi.exception.ArchiveExportCancelledException();
                    continuedAfterCheckpoint.set(true);
                    call.<OutputStream>getArgument(1).write(2);
                }
                if ("publish".equals(stage)) revoke.run();
                return null;
            };
            doAnswer(write).when(exporter).writeBatchZip(any(),any(),any());
            doAnswer(write).when(exporter).writeBatchPdf(any(),any(),any());
            var checkedUsers = users;
            if ("database-error".equals(stage)) {
                checkedUsers = mock(com.weepwood.imgapi.mapper.AuthUserMapper.class);
                when(checkedUsers.findSessionById(owner)).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("synthetic unavailable"));
            }
            if ("lock".equals(stage)) {
                var publicationRoles = mock(com.weepwood.imgapi.mapper.AuthRoleMapper.class);
                var publishing = new CountDownLatch(1);
                var workerPid = new java.util.concurrent.atomic.AtomicInteger();
                when(publicationRoles.lockAdminRole()).thenAnswer(call -> {
                    workerPid.set(jdbc.queryForObject("SELECT pg_backend_pid()",Integer.class));
                    publishing.countDown();
                    return roles.lockAdminRole();
                });
                var workerService = service(repository, exporter, new com.weepwood.imgapi.service.ArchiveExportExecutionAccess(users,publicationRoles,transactionManager));
                try (var worker = Executors.newSingleThreadExecutor()) {
                    var future = new AtomicReference<java.util.concurrent.Future<?>>();
                    new org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                        assertThat(roles.lockAdminRole()).isEqualTo("ADMIN");
                        future.set(worker.submit(() -> ReflectionTestUtils.invokeMethod(workerService,"runJob",id)));
                        try {
                            assertThat(publishing.await(3,TimeUnit.SECONDS)).isTrue();
                            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
                            boolean blocked=false;
                            while (System.nanoTime()<deadline) {
                                blocked=Boolean.TRUE.equals(jdbc.queryForObject("SELECT cardinality(pg_blocking_pids(?)) > 0",Boolean.class,workerPid.get()));
                                if (blocked) break;
                                Thread.sleep(20);
                            }
                            assertThat(blocked).as("publication waits on actual role lock").isTrue();
                            revoke.run();
                        } catch (InterruptedException e) {Thread.currentThread().interrupt();throw new AssertionError(e);}
                    });
                    future.get().get(5,TimeUnit.SECONDS);
                }
            } else {
                ReflectionTestUtils.invokeMethod(service(repository,exporter, new com.weepwood.imgapi.service.ArchiveExportExecutionAccess(checkedUsers,roles,transactionManager)),"runJob",id);
            }
            assertThat(continuedAfterCheckpoint.get()).isFalse();
            var job = repository.findById(id).orElseThrow();
            if ("allowed".equals(stage)) {
                assertThat(job.getStatus()).isEqualTo("SUCCESS");
                assertThat(Path.of(job.getFilePath())).exists();
            } else {
                assertThat(job.getStatus()).isEqualTo("FAILED");
                assertThat(job.getOutputBytes()).isZero();
                if (job.getFilePath()!=null) assertThat(Path.of(job.getFilePath())).doesNotExist();
                verify(repository,never()).markSuccess(anyString(),anyLong(),anyString(),any());
                if (List.of("before","missing","disabled","reset","database-error").contains(stage)) verifyNoInteractions(exporter);
            }
        } finally {
            jdbc.update("DELETE FROM app.archive_export_job WHERE id=CAST(? AS UUID)",id);
            jdbc.update("DELETE FROM app.mr_auth_user WHERE id=?",owner);
            jdbc.update("DELETE FROM app.mr_auth_role WHERE code=?",role);
        }
    }

    private ArchiveExportService exporter() {
        ArchiveExportService exporter = mock(ArchiveExportService.class);
        PathDO item = new PathDO();
        item.setFileSize(1L);
        when(exporter.prepareSelectedArchive(anyList())).thenReturn(new ArchiveExportService.BatchZipExport(List.of(item)));
        return exporter;
    }

    private ArchiveExportJobService service(ArchiveExportJobRepository repository, ArchiveExportService exporter) throws Exception {
        return service(repository,exporter,com.weepwood.imgapi.support.ArchiveExportAccessFixtures.allow());
    }

    private ArchiveExportJobService service(ArchiveExportJobRepository repository, ArchiveExportService exporter,
            com.weepwood.imgapi.service.ArchiveExportExecutionAccess access) throws Exception {
        return service(repository, exporter, access, Runnable::run);
    }

    private ArchiveExportJobService service(ArchiveExportJobRepository repository, ArchiveExportService exporter,
            com.weepwood.imgapi.service.ArchiveExportExecutionAccess access, java.util.concurrent.Executor executor) throws Exception {
        ArchiveExportProperties properties = new ArchiveExportProperties();
        properties.setTempDirectory(directory.toString());
        var files = new ArchiveExportTempFileManager(properties);
        files.initialize();
        return new ArchiveExportJobService(exporter, repository, files, properties, executor, access);
    }

    @Test
    void terminalStatesCannotBeOverwrittenByWorkersOrCancellation() {
        ArchiveExportJobRepository repository = new ArchiveExportJobRepository(jdbc);
        for (String status : List.of("SUCCESS", "FAILED", "CANCELLED", "EXPIRED")) {
            String id = insert(repository);
            jdbc.update("UPDATE app.archive_export_job SET status=? WHERE id=CAST(? AS UUID)", status, id);
            repository.markProcessing(id, "synthetic.zip", "controlled-placeholder", LocalDateTime.now());
            repository.markSuccess(id, 1, "synthetic-checksum", LocalDateTime.now());
            repository.markFailed(id, "synthetic-failure", LocalDateTime.now());
            repository.markCancelled(id, LocalDateTime.now());
            repository.resetToPending(id);
            assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo(status);
        }
    }

    @Test
    void cancellationRecordedBeforeCompletionPreventsSuccess() {
        ArchiveExportJobRepository repository = new ArchiveExportJobRepository(jdbc);
        String id = insert(repository);
        repository.markProcessing(id, "synthetic.zip", "controlled-placeholder", LocalDateTime.now());
        repository.requestCancel(id);
        repository.markSuccess(id, 1, "synthetic-checksum", LocalDateTime.now());
        assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo("PROCESSING");
        repository.markCancelled(id, LocalDateTime.now());
        assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo("CANCELLED");
    }

    @Test
    void pendingCancellationPreventsWorkerClaimAndFailureCannotReplaceIt() {
        ArchiveExportJobRepository repository = new ArchiveExportJobRepository(jdbc);
        String id = insert(repository);
        repository.requestCancel(id);
        repository.markProcessing(id, "synthetic.zip", "controlled-placeholder", LocalDateTime.now());
        assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo("PENDING");
        repository.markCancelled(id, LocalDateTime.now());
        repository.markFailed(id, "synthetic-failure", LocalDateTime.now());
        assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo("CANCELLED");
    }

    @Test
    void expiryDoesNotTerminateAnActiveTask() {
        ArchiveExportJobRepository repository = new ArchiveExportJobRepository(jdbc);
        String id = insert(repository);
        repository.markExpired(id);
        assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo("PENDING");
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void completionWaitingOnConcurrentCancellationRechecksTheCommittedFlag() throws Exception {
        ArchiveExportJobRepository repository = new ArchiveExportJobRepository(jdbc);
        String id = insert(repository);
        var executor = Executors.newSingleThreadExecutor();
        try (var connection = jdbc.getDataSource().getConnection()) {
            repository.markProcessing(id, "synthetic.zip", "controlled-placeholder", LocalDateTime.now());
            connection.setAutoCommit(false);
            try (var statement = connection.prepareStatement(
                    "UPDATE app.archive_export_job SET cancel_requested=TRUE WHERE id=CAST(? AS UUID)")) {
                statement.setString(1, id);
                statement.executeUpdate();
            }
            CountDownLatch started = new CountDownLatch(1);
            var completion = executor.submit(() -> {
                started.countDown();
                repository.markSuccess(id, 1, "synthetic-checksum", LocalDateTime.now());
            });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> completion.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            connection.commit();
            completion.get(5, TimeUnit.SECONDS);
            assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo("PROCESSING");
            repository.markCancelled(id, LocalDateTime.now());
            assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo("CANCELLED");
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            jdbc.update("DELETE FROM app.archive_export_job WHERE id=CAST(? AS UUID)", id);
        }
    }

    private String insert(ArchiveExportJobRepository repository) {
        ArchiveExportJob job = new ArchiveExportJob();
        job.setId(UUID.randomUUID().toString());
        job.setOwnerUserId(1L);
        job.setOwnerUsername("synthetic-export-user");
        job.setFormat("ZIP");
        job.setScope("SELECTED_IMAGES");
        job.setScanIds("1");
        job.setStatus("PENDING");
        job.setPlannedCount(1);
        job.setEstimatedBytes(1L);
        repository.insert(job);
        return job.getId();
    }
}
