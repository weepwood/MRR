package com.weepwood.imgapi.service;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.config.ArchiveExportProperties;
import com.weepwood.imgapi.entity.ArchiveExportJob;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.repository.ArchiveExportJobRepository;
import com.weepwood.imgapi.service.impl.ArchiveExportTempFileManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Files;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ArchiveExportJobOwnershipTest {

    @TempDir Path directory;

    @Test
    void ownedJobStillRequiresItsFormatPermission() {
        var repository = mock(ArchiveExportJobRepository.class);
        var job = job(7L, "owner");
        when(repository.findById("job-1")).thenReturn(Optional.of(job));
        var service = service(repository);
        var owner = session(7L, "owner");
        job.setFormat("PDF");
        assertThatThrownBy(() -> service.get(owner, "job-1")).isInstanceOf(BusinessException.class);
        job.setFormat("UNKNOWN");
        assertThatThrownBy(() -> service.requireOwned(owner, "job-1")).isInstanceOf(BusinessException.class);
        job.setFormat("ZIP");
        assertThat(service.get(owner, "job-1")).isNotNull();
    }

    @Test
    void missingCancellationMustNotReturnAnActiveJobAsAcknowledged() {
        var repository = mock(ArchiveExportJobRepository.class);
        var job = job(7L, "owner");
        job.setStatus("PROCESSING");
        job.setCancelRequested(false);
        when(repository.findById("job-1")).thenReturn(Optional.of(job));
        when(repository.requestCancel("job-1")).thenReturn(0, 1);
        var service = service(repository);
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> service.cancel(session(7L, "owner"), "job-1"))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("取消");
        }
    }

    @Test
    void refusesAnExistingFileBeyondTheCurrentBudgetWithoutDeletingIt() throws Exception {
        Path file = Files.write(directory.resolve("synthetic.zip"), new byte[11]);
        var properties = new ArchiveExportProperties();
        properties.setMaxFileBytes(10);
        var repository = mock(ArchiveExportJobRepository.class);
        var files = mock(ArchiveExportTempFileManager.class);
        var job = new ArchiveExportJob();
        job.setId("synthetic-job");
        job.setOwnerUserId(1L);
        job.setStatus("SUCCESS");
        job.setFormat("ZIP");
        job.setFilePath(file.toString());
        job.setOutputBytes(10L);
        when(repository.findById(job.getId())).thenReturn(Optional.of(job));
        when(files.requireManagedFile(file.toString())).thenReturn(file);
        var service = new ArchiveExportJobService(mock(ArchiveExportService.class), repository, files, properties, Runnable::run, com.weepwood.imgapi.support.ArchiveExportAccessFixtures.allow());
        assertThatThrownBy(() -> service.requireDownloadFile(session(1L, "synthetic-user"), job.getId()))
                .isInstanceOf(BusinessException.class).hasMessageContaining("分批");
        assertThat(Files.size(file)).isEqualTo(11);
        assertThat(job.getStatus()).isEqualTo("SUCCESS");
    }

    @Test
    void sameUsernameCannotAccessTaskOwnedByDifferentUserId() {
        ArchiveExportJobRepository repository = mock(ArchiveExportJobRepository.class);
        ArchiveExportJob job = job(7L, "same-name");
        when(repository.findById("job-1")).thenReturn(Optional.of(job));
        ArchiveExportJobService service = service(repository);

        AuthSession session = session(8L, "same-name");

        assertThatThrownBy(() -> service.requireOwned(session, "job-1"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("无权访问");
    }

    @Test
    void renamedUserCanStillAccessTaskByStableUserId() {
        ArchiveExportJobRepository repository = mock(ArchiveExportJobRepository.class);
        ArchiveExportJob job = job(7L, "old-name");
        when(repository.findById("job-1")).thenReturn(Optional.of(job));
        ArchiveExportJobService service = service(repository);

        AuthSession session = session(7L, "new-name");

        assertThat(service.requireOwned(session, "job-1")).isSameAs(job);
    }

    @Test
    void legacyTaskWithoutUserIdDoesNotTrustReusedUsername() {
        ArchiveExportJobRepository repository = mock(ArchiveExportJobRepository.class);
        ArchiveExportJob job = job(null, "legacy-user");
        when(repository.findById("job-1")).thenReturn(Optional.of(job));
        ArchiveExportJobService service = service(repository);

        assertThatThrownBy(() -> service.requireOwned(session(9L, "legacy-user"), "job-1"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("无权访问");
        var admin = session(10L, "synthetic-admin");
        admin.setRoleCode("ADMIN");
        assertThat(service.requireOwned(admin, "job-1")).isSameAs(job);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "整档影像数量超过导出上限，请选页分批导出或联系管理员",
            "导出任务授权已失效，请重新发起",
            "任务状态保存中断，请重新导出"
    })
    void knownFailureIsActionableOnlyWhenItMatchesExactly(String message) {
        var repository = mock(ArchiveExportJobRepository.class);
        var failed = job(7L, "owner");
        failed.setStatus("FAILED");
        when(repository.findById("job-1")).thenReturn(Optional.of(failed));
        var service = service(repository);
        var owner = session(7L, "owner");
        failed.setErrorMessage(message);
        assertThat(service.get(owner, "job-1").errorMessage()).isEqualTo(message);
        failed.setErrorMessage(message + " synthetic private detail");
        assertThat(service.get(owner, "job-1").errorMessage()).isEqualTo("病案导出失败，请使用任务编号联系管理员");
    }

    @Test
    void historicalFailureResponseDoesNotExposeOriginalException() {
        var old=job(7L,"synthetic-user");
        old.setErrorMessage("SYNTHETIC private patient and filesystem path");
        assertThat(com.weepwood.imgapi.dto.resp.ArchiveExportJobResponse.from(old).errorMessage())
                .isEqualTo("病案导出失败，请使用任务编号联系管理员");
        assertThat(old.getErrorMessage()).startsWith("SYNTHETIC");
        old.setErrorMessage(com.weepwood.imgapi.utils.ExportSizeLimitOutputStream.LIMIT_MESSAGE);
        assertThat(com.weepwood.imgapi.dto.resp.ArchiveExportJobResponse.from(old).errorMessage())
                .isEqualTo(com.weepwood.imgapi.utils.ExportSizeLimitOutputStream.LIMIT_MESSAGE);
    }

    private ArchiveExportJobService service(ArchiveExportJobRepository repository) {
        return new ArchiveExportJobService(
                mock(ArchiveExportService.class),
                repository,
                mock(ArchiveExportTempFileManager.class),
                new ArchiveExportProperties(),
                (Executor) Runnable::run, com.weepwood.imgapi.support.ArchiveExportAccessFixtures.allow());
    }

    private ArchiveExportJob job(Long ownerId, String username) {
        ArchiveExportJob job = new ArchiveExportJob();
        job.setId("job-1");
        job.setOwnerUserId(ownerId);
        job.setOwnerUsername(username);
        job.setFormat("ZIP");
        job.setStatus("SUCCESS");
        return job;
    }

    private AuthSession session(Long id, String username) {
        AuthSession session = new AuthSession();
        session.setId(id);
        session.setUsername(username);
        session.setRoleCode("USER");
        session.setPermissions(List.of("record:read", "record:download"));
        return session;
    }
}
