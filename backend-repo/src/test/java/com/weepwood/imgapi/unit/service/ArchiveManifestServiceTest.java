package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.mapper.ImageContentMapper;
import com.weepwood.imgapi.repository.ArchiveManifestRepository;
import com.weepwood.imgapi.service.ArchiveManifestService;
import com.weepwood.imgapi.service.DeploymentReadinessService;
import com.weepwood.imgapi.service.MaintenanceModeService;
import com.weepwood.imgapi.storage.ResolvedImageStorage;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ArchiveManifestServiceTest {
    final ArchiveManifestRepository repo = mock(ArchiveManifestRepository.class);
    final ImageContentMapper mapper = mock(ImageContentMapper.class);
    final ResolvedImageStorage storage = mock(ResolvedImageStorage.class);
    final DeploymentReadinessService readiness = mock(DeploymentReadinessService.class);
    final MaintenanceModeService maintenance = mock(MaintenanceModeService.class);
    final ArchiveManifestRepository.Lease lease = new ArchiveManifestRepository.Lease(1L, 9L, 50, null, 0, 0, UUID.randomUUID());
    final ArchiveManifestRepository.Candidate candidate = new ArchiveManifestRepository.Candidate(10, 1, "synthetic");

    @Test
    void comparisonAndSegmentedReportKeepTheirPublicJson() {
        var comparison = new ArchiveManifestRepository.Comparison(9, 1, 2, 10, 11, 3, 2, 4, 4, "DIFFERENT");
        var segment = new ArchiveManifestRepository.Segment(1, 1, 11, 11, 10, 8, 2);
        var report = new ArchiveManifestRepository.Report(2, 9, "RUNNING", 11, 10, 8, 2, false,
                "synthetic", java.util.List.of(segment), java.util.Map.of("MISSING", 2));
        when(repo.compare(9, 1, 2)).thenReturn(Optional.of(comparison));
        when(repo.report(9, 2)).thenReturn(Optional.of(report));
        var api = service(true);
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        tools.jackson.databind.JsonNode actualComparison = json.valueToTree(api.compare(9, 1, 2));
        tools.jackson.databind.JsonNode actualReport = json.valueToTree(api.report(9, 2));
        org.assertj.core.api.Assertions.assertThat(actualComparison).isEqualTo(json.valueToTree(comparison));
        org.assertj.core.api.Assertions.assertThat(actualReport).isEqualTo(json.valueToTree(report));
        assertThatThrownBy(() -> api.compare(9, 1, 1)).hasMessageContaining("不同版本");
        assertThatThrownBy(() -> api.report(9, 3)).hasMessageContaining("版本不存在");
    }

    @Test
    void disabledOrReadOnlyNeverClaimsOrCreates() {
        service(false).tick();
        assertThatThrownBy(() -> service(false).start(9L, 7L)).hasMessageContaining("关闭");
        when(readiness.isReadOnly()).thenReturn(true);
        service(true).tick();
        assertThatThrownBy(() -> service(true).start(9L, 7L)).hasMessageContaining("只读");
        verifyNoInteractions(repo, mapper, storage);
    }

    @Test
    void verifiesOnlyOneCandidateAndRetriesWithoutAdvancingOnBusy() {
        when(repo.claim(any())).thenReturn(Optional.of(lease));
        when(repo.next(lease)).thenReturn(Optional.of(candidate));
        Scan scan = new Scan();
        scan.setId(10);
        scan.setArchiveId(9L);
        scan.setUploadFlag(1);
        when(mapper.findActiveById(10)).thenReturn(scan);
        when(storage.verifyContent(any(), any())).thenReturn(new ResolvedImageStorage.ContentVerification("BUSY", 0, ""));
        service(true).tick();
        verify(repo).retry(lease, false);
        verify(repo, never()).advance(any(), any(), any(), anyLong(), any());
        verify(mapper).findActiveById(10);
    }

    @Test
    void missingCandidateIsRecordedNotTreatedAsVerified() {
        when(repo.claim(any())).thenReturn(Optional.of(lease));
        when(repo.next(lease)).thenReturn(Optional.of(candidate));
        service(true).tick();
        verify(repo).advance(lease, candidate, "STALE_SCAN", 0L, "");
        verifyNoInteractions(storage);
    }

    @Test
    void limitNeverPublishesCompleteIfMoreCandidatesExist() {
        var bounded = new ArchiveManifestRepository.Lease(1L, 9L, 50, 1, 9, ArchiveManifestRepository.MAX_FILES, UUID.randomUUID());
        when(repo.claim(any())).thenReturn(Optional.of(bounded));
        when(repo.next(bounded)).thenReturn(Optional.of(candidate));
        service(true).tick();
        verify(repo).finish(bounded, "PARTIAL");
        verify(repo).retry(bounded, true);
        verifyNoInteractions(mapper, storage);
    }

    @Test
    void acknowledgedLegacyTruncationNeverConsumesARetry() {
        var bounded = new ArchiveManifestRepository.Lease(1L, 9L, 50, 1, 9, ArchiveManifestRepository.MAX_FILES, UUID.randomUUID());
        when(repo.claim(any())).thenReturn(Optional.of(bounded));
        when(repo.next(bounded)).thenReturn(Optional.of(candidate));
        when(repo.finish(bounded, "PARTIAL")).thenReturn(true);
        service(true).tick();
        verify(repo).finish(bounded, "PARTIAL");
        verify(repo, never()).retry(any(), anyBoolean());
        verifyNoInteractions(mapper, storage);
    }

    @Test
    void missingFixedOrdinalConsumesFailureBudgetInsteadOfLoopingCompletion() {
        var fixed = new ArchiveManifestRepository.Lease(1L,9L,50,1,9,1,UUID.randomUUID(),2);
        when(repo.claim(any())).thenReturn(Optional.of(fixed));
        when(repo.next(fixed)).thenReturn(Optional.empty());
        service(true).tick();
        verify(repo).retry(fixed,true);
        verify(repo,never()).finish(any(),any());
        verifyNoInteractions(mapper,storage);
    }

    @Test
    void resumeRequiresEnabledWritableSystemAndValidIdentity() {
        assertThatThrownBy(() -> service(false).resume(9,1,7)).hasMessageContaining("关闭");
        when(readiness.isReadOnly()).thenReturn(true);
        assertThatThrownBy(() -> service(true).resume(9,1,7)).hasMessageContaining("只读");
        when(readiness.isReadOnly()).thenReturn(false);
        assertThatThrownBy(() -> service(true).resume(9,1,0)).hasMessageContaining("无效");
        verifyNoInteractions(repo);
    }

    @Test
    void wrongReturnedIdOrInactiveRowIsStaleBeforeStorageVerification() {
        when(repo.claim(any())).thenReturn(Optional.of(lease));
        when(repo.next(lease)).thenReturn(Optional.of(candidate));
        var wrong=new Scan(); wrong.setId(11); wrong.setArchiveId(9L); wrong.setUploadFlag(1);
        var inactive=new Scan(); inactive.setId(10); inactive.setArchiveId(9L); inactive.setUploadFlag(0);
        when(mapper.findActiveById(10)).thenReturn(wrong,inactive);
        service(true).tick();
        service(true).tick();
        verify(repo,times(2)).advance(lease,candidate,"STALE_SCAN",0L,"");
        verifyNoInteractions(storage);
    }

    @Test
    void healthyCheckpointDoesNotUseFailureBudget() {
        when(repo.claim(any())).thenReturn(Optional.of(lease));
        when(repo.next(lease)).thenReturn(Optional.of(candidate), Optional.empty());
        Scan scan = new Scan();
        scan.setId(10);
        scan.setArchiveId(9L);
        scan.setUploadFlag(1);
        when(mapper.findActiveById(10)).thenReturn(scan);
        String digest = "a".repeat(64);
        when(storage.verifyContent(any(), any())).thenReturn(
                new ResolvedImageStorage.ContentVerification("VERIFIED", 5, digest));
        when(repo.advance(lease, candidate, "VERIFIED", 5L, digest)).thenReturn(true);
        when(repo.finish(lease, "COMPLETED")).thenReturn(true);
        var service = service(true);
        service.tick();
        service.tick();
        verify(repo).advance(lease, candidate, "VERIFIED", 5L, digest);
        verify(repo).finish(lease, "COMPLETED");
        verify(repo, never()).retry(any(), anyBoolean());
    }

    @Test
    void noWorkOrMaintenanceNeverSchedulesOrPrunes() {
        var api = service(true);
        assertThat(api.enabled()).isTrue();
        assertThat(api.latest(9L)).isNull();
        assertThatThrownBy(() -> api.get(7L)).hasMessageContaining("不存在");
        assertThatThrownBy(() -> api.history(9L, 0L)).hasMessageContaining("无效");
        assertThatThrownBy(() -> api.start(0L, 8L)).hasMessageContaining("无效");
        assertThatThrownBy(() -> api.start(9L, 8L)).hasMessageContaining("已有");
        assertThatThrownBy(() -> api.cancel(7L, 0L)).hasMessageContaining("无效");
        assertThatThrownBy(() -> api.cancel(7L, 8L)).hasMessageContaining("已结束");
        api.tick();
        service(false).pruneHistory();
        when(readiness.isReadOnly()).thenReturn(true);
        api.pruneHistory();
        when(readiness.isReadOnly()).thenReturn(false);
        when(maintenance.isEnabled()).thenReturn(true);
        api.tick();
        api.pruneHistory();
        assertThatThrownBy(() -> api.start(9L, 8L)).hasMessageContaining("只读");
        assertThatThrownBy(() -> api.resume(9L, 7L, 8L)).hasMessageContaining("只读");
        when(maintenance.isEnabled()).thenReturn(false);
        api.pruneHistory();
        verify(repo).pruneExpired(90);
        verify(repo).claim(any());
        verifyNoInteractions(mapper, storage);
    }

    @Test
    void recoveryConflictDoesNotReadOrMutateAnotherVersion() {
        when(repo.resume(9L, 7L, 8L)).thenReturn(false)
                .thenThrow(new org.springframework.dao.DuplicateKeyException("synthetic"));
        var api = service(true);
        assertThatThrownBy(() -> api.resume(9L, 7L, 8L)).hasMessageContaining("仅能恢复");
        assertThatThrownBy(() -> api.resume(9L, 7L, 8L)).hasMessageContaining("冲突");
        verify(repo, never()).get(anyLong());
    }

    private ArchiveManifestService service(boolean enabled) {
        return new ArchiveManifestService(repo, mapper, storage, readiness, maintenance, enabled);
    }
}
