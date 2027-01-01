package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.controller.ArchiveExportJobController;
import com.weepwood.imgapi.controller.ArchiveExportJobListController;
import com.weepwood.imgapi.exception.BusinessException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.weepwood.imgapi.entity.ArchiveExportJob;
import com.weepwood.imgapi.interceptors.AuthorizationInterceptor;
import com.weepwood.imgapi.repository.ArchiveExportJobRepository;
import com.weepwood.imgapi.service.ArchiveExportJobService;
import com.weepwood.imgapi.service.DeploymentReadinessService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.ByteArrayOutputStream;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ArchiveExportJobDownloadTest {
    @TempDir Path directory;

    @Test
    void listUsesTheSessionOwnerAndFormatPermissionBeforeReading() {
        var repository = mock(ArchiveExportJobRepository.class);
        var service = new ArchiveExportJobService(mock(com.weepwood.imgapi.service.ArchiveExportService.class),
                repository, null, new com.weepwood.imgapi.config.ArchiveExportProperties(), Runnable::run,
                com.weepwood.imgapi.support.ArchiveExportAccessFixtures.allow());
        var controller = new ArchiveExportJobListController(service);
        var request = new MockHttpServletRequest();
        assertThatThrownBy(() -> controller.listActive("ZIP", 5, request))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(401));
        var session = new AuthSession();
        session.setId(71L);
        session.setUsername("synthetic");
        session.setPermissions(List.of("record:read", "record:download"));
        request.setAttribute(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, session);
        assertThatThrownBy(() -> controller.listActive(" pdf ", 5, request))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(403));
        assertThatThrownBy(() -> controller.listActive("other", 5, request))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(400));
        verifyNoInteractions(repository);
        var job = new ArchiveExportJob();
        job.setId("synthetic-job");
        job.setFormat("ZIP");
        when(repository.findActiveByOwner(71L, "synthetic", "ZIP", 20)).thenReturn(List.of(job));
        assertThat(controller.listActive(" zip ", 500, request).getData()).extracting("id")
                .containsExactly("synthetic-job");
        session.setPermissions(List.of("record:read", "record:pdf:export"));
        controller.listActive("PDF", 0, request);
        verify(repository).findActiveByOwner(71L, "synthetic", "PDF", 1);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"status", "file", "source", "format", "expired", "missing-expiry"})
    void rechecksTheOpenedRepresentationBeforeEachDeliveryWindow(String change) {
        var repository = mock(ArchiveExportJobRepository.class);
        var exports = mock(com.weepwood.imgapi.service.ArchiveExportService.class);
        var service = new ArchiveExportJobService(exports, repository,
                mock(com.weepwood.imgapi.service.impl.ArchiveExportTempFileManager.class),
                new com.weepwood.imgapi.config.ArchiveExportProperties(), Runnable::run,
                com.weepwood.imgapi.support.ArchiveExportAccessFixtures.allow());
        var session = new AuthSession();
        session.setId(1L);
        session.setUsername("synthetic");
        session.setPermissions(List.of("record:read", "record:download", "record:pdf:export"));
        var opened = new ArchiveExportJob();
        var current = new ArchiveExportJob();
        for (var job : List.of(opened, current)) {
            job.setId("job");
            job.setOwnerUserId(1L);
            job.setFormat("ZIP");
            job.setStatus("SUCCESS");
            job.setSourceRevision("a".repeat(64));
            job.setSha256("b".repeat(64));
            job.setExpiresAt(java.time.LocalDateTime.now().plusHours(1));
        }
        when(repository.findById("job")).thenReturn(java.util.Optional.of(current));
        service.recheckDownload(session, opened);
        switch (change) {
            case "status" -> current.setStatus("EXPIRED");
            case "file" -> current.setSha256("c".repeat(64));
            case "source" -> current.setSourceRevision("d".repeat(64));
            case "format" -> current.setFormat("PDF");
            case "expired" -> current.setExpiresAt(java.time.LocalDateTime.now().minusSeconds(1));
            case "missing-expiry" -> current.setExpiresAt(null);
            default -> throw new AssertionError(change);
        }
        assertThatThrownBy(() -> service.recheckDownload(session, opened))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(409));
        verify(exports).requireCurrentSource(current);
    }

    @Test
    void pendingDownloadsPinFileAndLimitConcurrentRequests() throws Exception {
        var props = new com.weepwood.imgapi.config.ArchiveExportProperties();
        props.setTempDirectory(directory.toString());
        var files = new com.weepwood.imgapi.service.impl.ArchiveExportTempFileManager(props);
        files.initialize();
        var metrics = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        files.registerCleanupMetrics(metrics);
        var repository = mock(ArchiveExportJobRepository.class);
        var service = new ArchiveExportJobService(mock(com.weepwood.imgapi.service.ArchiveExportService.class),
                repository, files, props, Runnable::run, com.weepwood.imgapi.support.ArchiveExportAccessFixtures.allow());
        var controller = new ArchiveExportJobController(service, mock(DeploymentReadinessService.class));
        var session = new AuthSession();
        session.setId(1L); session.setUsername("synthetic-user");
        session.setPermissions(List.of("record:download"));
        var job = new ArchiveExportJob();
        job.setId("synthetic-job"); job.setOwnerUserId(1L); job.setStatus("SUCCESS");
        job.setExpiresAt(java.time.LocalDateTime.now().plusHours(1));
        job.setFormat("ZIP"); job.setFileName("synthetic.zip");
        var file = Files.write(directory.resolve("synthetic.zip"), new byte[]{1,2,3,4}).toRealPath();
        job.setFilePath(file.toString());
        job.setOutputBytes(4L);
        job.setSha256(org.apache.commons.codec.digest.DigestUtils.sha256Hex(new byte[]{1,2,3,4}));
        when(repository.findById(job.getId())).thenReturn(java.util.Optional.of(job));
        java.util.function.Supplier<MockHttpServletRequest> requests = () -> {
            var request = new MockHttpServletRequest("GET", "/download");
            request.setAttribute(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, session);
            return request;
        };
        // Unsatisfiable requests and rejected async tasks must release the pending file lease.
        assertThat(controller.download(job.getId(), "bytes=99-100", requests.get()).getStatusCode().value())
                .isEqualTo(416);
        verify(repository, never()).recordDownload(anyString());
        var rejectedRequest = requests.get();
        rejectedRequest.setAsyncSupported(true);
        var rejected = controller.download(job.getId(), null, rejectedRequest);
        var manager = org.springframework.web.context.request.async.WebAsyncUtils.getAsyncManager(rejectedRequest);
        manager.setAsyncWebRequest(org.springframework.web.context.request.async.WebAsyncUtils.createAsyncWebRequest(
                rejectedRequest, new org.springframework.mock.web.MockHttpServletResponse()));
        manager.setTaskExecutor(new org.springframework.core.task.AsyncTaskExecutor() {
            @Override public void execute(Runnable task) {
                throw new org.springframework.core.task.TaskRejectedException("synthetic rejection");
            }
        });
        manager.startCallableProcessing(() -> {
            rejected.getBody().writeTo(new ByteArrayOutputStream());
            return null;
        });
        assertThat(manager.getConcurrentResult()).isInstanceOf(org.springframework.core.task.TaskRejectedException.class);
        rejectedRequest.getAsyncContext().complete();
        verify(repository).recordDownload(job.getId());
        assertThat(transferSummary(rejectedRequest)).startsWith("NOT_STARTED ").contains("written=0","count=UNCONFIRMED");
        doThrow(new IllegalStateException("synthetic")).doReturn(1).when(repository).recordDownload(job.getId());
        var firstRequest = requests.get();
        var first = controller.download(job.getId(), null, firstRequest);
        var second = controller.download(job.getId(), "bytes=1-2", requests.get());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> controller.download(job.getId(), null, requests.get()))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class)
                .satisfies(failure -> assertThat(((com.weepwood.imgapi.exception.BusinessException)failure).getCode()).isEqualTo(429));
        assertThat(files.deleteManagedFile(file.toString())).isFalse();
        verify(repository, times(3)).recordDownload(job.getId());
        var bytes = new ByteArrayOutputStream();
        first.getBody().writeTo(bytes);
        assertThat(bytes.toByteArray()).containsExactly((byte)1,(byte)2,(byte)3,(byte)4);
        assertThat(files.deleteManagedFile(file.toString())).isFalse();
        assertThat(transferSummary(firstRequest)).isEqualTo("WRITTEN offset=0 length=4 written=4 count=UNCONFIRMED");
        // A failed client write releases its handle and quota as well.
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> second.getBody().writeTo(new java.io.OutputStream() {
            @Override public void write(int value) throws java.io.IOException { throw new java.io.IOException("synthetic disconnect"); }
        })).isInstanceOf(java.io.IOException.class);
        assertThat(files.deleteManagedFile(file.toString())).isTrue();
        // Unsatisfiable range and rejected async execution both validated a lease,
        // but neither started a transfer. Only the complete response wrote bytes.
        assertThat(metrics.get("mrr.archive.export.download.verify").timer().count()).isEqualTo(4);
        assertThat(metrics.get("mrr.archive.export.download.first.write").timer().count()).isOne();
        assertThat(metrics.get("mrr.archive.export.download.transfer").timer().count()).isEqualTo(2);
        metrics.close();
    }

    @Test
    void staleIfRangeReturnsFullRepresentationAndMatchingTagReturnsPartial() throws Exception {
        var repository = mock(ArchiveExportJobRepository.class);
        var readiness = mock(DeploymentReadinessService.class);
        var session = new AuthSession();
        session.setPermissions(List.of("record:download"));
        var job = new ArchiveExportJob();
        job.setFormat("ZIP");
        job.setFileName("synthetic.zip");
        job.setSha256("a".repeat(64));
        job.setId("job");
        job.setStatus("SUCCESS");
        job.setOwnerUserId(1L);
        job.setExpiresAt(java.time.LocalDateTime.now().plusHours(1));
        var file = directory.resolve("synthetic.zip");
        Files.write(file, new byte[]{1,2,3,4});
        var props = new com.weepwood.imgapi.config.ArchiveExportProperties();
        props.setTempDirectory(directory.toString());
        var files = new com.weepwood.imgapi.service.impl.ArchiveExportTempFileManager(props);
        files.initialize();
        var service = spy(new ArchiveExportJobService(mock(com.weepwood.imgapi.service.ArchiveExportService.class),
                repository, files, props, Runnable::run, com.weepwood.imgapi.support.ArchiveExportAccessFixtures.allow()));
        doReturn(job).when(service).requireOwned(session, "job");
        doAnswer(call -> files.openDownload(file.toRealPath().toString(), 1L)).when(service).openDownload(session, "job");
        var controller = new ArchiveExportJobController(service, readiness);
        var request = new MockHttpServletRequest("GET", "/download");
        request.setAttribute(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, session);
        request.addHeader("If-Range", "\"" + "b".repeat(64) + "\"");
        var full = controller.download("job", "bytes=1-2", request);
        assertThat(full.getStatusCode().value()).isEqualTo(200);
        var bytes = new ByteArrayOutputStream();
        full.getBody().writeTo(bytes);
        assertThat(bytes.toByteArray()).containsExactly((byte)1,(byte)2,(byte)3,(byte)4);
        request.removeHeader("If-Range");
        request.addHeader("If-Range", "\"" + job.getSha256() + "\"");
        var part = controller.download("job", "bytes=1-2", request);
        assertThat(part.getStatusCode().value()).isEqualTo(206);
        bytes.reset();
        part.getBody().writeTo(bytes);
        assertThat(bytes.toByteArray()).containsExactly((byte)2,(byte)3);
        when(readiness.isReadOnly()).thenReturn(true);
        var readOnly = controller.download("job", null, request);
        readOnly.getBody().writeTo(new ByteArrayOutputStream());
        verify(repository, times(2)).recordDownload("job");
        assertThat(transferSummary(request)).endsWith("count=READ_ONLY");
        var stopped = controller.download("job","bytes=1-2",request);
        job.setStatus("EXPIRED");
        bytes.reset();
        assertThatThrownBy(() -> stopped.getBody().writeTo(bytes)).isInstanceOf(java.io.IOException.class);
        assertThat(bytes.size()).isZero();
        job.setStatus("SUCCESS");
        var flushFailure = controller.download("job","bytes=1-2",request);
        assertThatThrownBy(() -> flushFailure.getBody().writeTo(new ByteArrayOutputStream() {
            @Override public void flush() throws java.io.IOException { throw new java.io.IOException("synthetic"); }
        })).isInstanceOf(java.io.IOException.class);
        assertThat(transferSummary(request)).isEqualTo("INTERRUPTED offset=1 length=2 written=2 count=READ_ONLY");
    }

    private String transferSummary(MockHttpServletRequest request) {
        var log = new com.weepwood.imgapi.entity.Log();
        com.weepwood.imgapi.audit.ExportTransferAudit.from(request).annotate(log, false);
        return log.getAuditDescription();
    }

    @Test
    void headReturnsRangeMetadataWithoutSchedulingTransferOrCountingDownload() throws Exception {
        var service = mock(ArchiveExportJobService.class);
        var session = new AuthSession();
        session.setId(1L);
        session.setPermissions(List.of("record:download"));
        var job = new ArchiveExportJob();
        job.setFormat("ZIP");
        job.setFileName("synthetic.zip");
        var lease = mock(com.weepwood.imgapi.service.impl.ArchiveExportTempFileManager.DownloadLease.class);
        when(lease.length()).thenReturn(4L);
        when(service.requireOwned(session, "job")).thenReturn(job);
        when(service.openDownload(session, "job")).thenReturn(lease);
        var request = new MockHttpServletRequest("HEAD", "/download");
        request.setAttribute(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, session);
        var response = new ArchiveExportJobController(service, mock(DeploymentReadinessService.class))
                .download("job", "bytes=1-2", request);
        assertThat(response.getStatusCode().value()).isEqualTo(206);
        assertThat(response.getHeaders().getContentLength()).isEqualTo(2L);
        assertThat(response.getBody()).isNull();
        verify(service, never()).recordDownloadAttempt(anyString());
        verify(lease).close();
    }
}
