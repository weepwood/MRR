package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.config.ArchiveExportProperties;
import com.weepwood.imgapi.controller.ArchiveExportController;
import com.weepwood.imgapi.dto.req.BatchDownloadRequest;
import com.weepwood.imgapi.dto.resp.ArchiveExportSummary;
import com.weepwood.imgapi.handler.GlobalExceptionHandler;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.service.ImageTypeService;
import com.weepwood.imgapi.storage.ImageStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ArchiveExportSummaryServiceTest {
    final ScanMapper mapper = mock(ScanMapper.class);
    final ImageStorage storage = mock(ImageStorage.class);
    final ScanServiceImpl scans = new ScanServiceImpl(mapper, mock(ImageTypeService.class), org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class), org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class));
    final ArchiveExportServiceImpl exporter = new ArchiveExportServiceImpl(scans, storage);

    @BeforeEach
    void absentArchiveMatchesTheNullableDatabaseResult() {
        when(mapper.resolveArchiveId(anyString(), anyString())).thenReturn(null);
        when(mapper.resolveArchiveIdBySearchCode(anyString(), anyString())).thenReturn(null);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void countOnlyPlanExplainsWholeArchiveProbeWhileIdSelectionStaysIndependent(boolean linked) {
        var config = new ArchiveExportProperties();
        config.setMaxWholeArchiveItems(1);
        exporter.configureExportLimits(config);
        var controller = new ArchiveExportController(exporter);
        Long archive = linked ? 42L : null;
        var first = row(archive, "123", "");
        var second = row(archive, "123", "");
        second.setId(2);
        if (linked) {
            when(mapper.resolveArchiveId("123", "")).thenReturn(archive);
            when(mapper.findExportByArchiveId(archive, 2L)).thenReturn(List.of(first, second));
        } else {
            when(mapper.findExportByCode("123", "123", "", "", 2L)).thenReturn(List.of(first, second));
        }

        assertThatThrownBy(() -> controller.planPdf("123", null, 1))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    var response = new GlobalExceptionHandler().handleBusinessException(error);
                    assertThat(response.getStatusCode().value()).isEqualTo(413);
                    assertThat(response.getBody().getMeta()).containsEntry("reasonCode", "WHOLE_ARCHIVE_ITEM_LIMIT");
                    assertThat(response.getBody().getMessage()).contains("按数量", "整档", "影像 ID");
                });
        verify(mapper, never()).summarizeActiveByArchiveId(anyLong());
        verify(mapper, never()).findExportByArchiveId(anyLong(), eq(0L));
        verify(mapper, never()).findExportByCode(anyString(), anyString(), anyString(), anyString(), eq(0L));

        when(mapper.findActiveByIds(List.of(2))).thenReturn(List.of(second));
        var selected = new BatchDownloadRequest();
        selected.setIds(List.of("2"));
        var plan = controller.planSelectedPdf(selected).getData();
        assertThat(plan.wholeArchive()).isFalse();
        assertThat(plan.executionMode()).isEqualTo("CLIENT_PDF");
        assertThat(plan.selectedCount()).isOne();
        assertThat(plan.estimatedBytes()).isEqualTo(10L);
        verifyNoInteractions(storage);
    }

    @Test
    void linkedPreflightDoesNotLoadOrResolveAnyImageRows() {
        when(mapper.resolveArchiveId("00123", "")).thenReturn(42L);
        when(mapper.summarizeActiveByArchiveId(42L)).thenReturn(new ArchiveExportSummary(5000, 6000));
        assertThat(exporter.summarizeArchive("00123", "")).isEqualTo(new ArchiveExportSummary(5000, 6000));
        verify(mapper, never()).findExportByArchiveId(anyLong(), anyLong());
        verify(mapper, never()).findExportByCode(anyString(), anyString(), anyString(), anyString(), anyLong());
        verify(mapper, never()).findActiveByArchiveId(anyLong());
        verify(mapper, never()).findByCode(anyString(), anyString(), anyString(), anyString());
        verifyNoInteractions(storage);
    }

    @Test
    void compatibleArchiveResolutionUsesTheSameSummaryFastPath() {
        when(mapper.resolveArchiveIdBySearchCode("123", "")).thenReturn(42L);
        when(mapper.summarizeActiveByArchiveId(42L)).thenReturn(new ArchiveExportSummary(2, 20));
        assertThat(exporter.summarizeArchive("00123", "")).isEqualTo(new ArchiveExportSummary(2, 20));
        verify(mapper).resolveArchiveId("00123", "");
        verify(mapper).countArchiveCandidates("123", "");
        verify(mapper, never()).findExportByArchiveId(anyLong(), anyLong());
        verify(mapper, never()).findExportByCode(anyString(), anyString(), anyString(), anyString(), anyLong());
        verify(mapper, never()).findActiveByArchiveId(anyLong());
        verify(mapper, never()).findByCode(anyString(), anyString(), anyString(), anyString());
        verifyNoInteractions(storage);
    }

    @Test
    void unlinkedRowsStillUseTheGuardedExportFallback() {
        when(mapper.findExportByCode("00123", "123", "", "", 0L)).thenReturn(List.of(row(null, "123", "123")));
        assertThat(exporter.summarizeArchive("00123", "")).isEqualTo(new ArchiveExportSummary(1, 10));
        verify(mapper).findExportByCode("00123", "123", "", "", 0L);
        verifyNoInteractions(storage);
    }

    @Test
    void fullArchiveExportRejectsWrongEncounterBeforeStorageAccess() {
        when(mapper.resolveArchiveId("10000001","20000001")).thenReturn(42L);
        when(mapper.findExportByArchiveId(42L, 0L)).thenReturn(List.of(row(42L,"10000002","20000001")));
        assertThatThrownBy(()->exporter.prepareArchive("10000001","20000001"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("不一致");
        verifyNoInteractions(storage);
    }

    @Test
    void ambiguousArchiveCandidatesAreNotHiddenByPreflight() {
        when(mapper.countArchiveCandidates("123", "")).thenReturn(2);
        assertThatThrownBy(() -> exporter.summarizeArchive("00123", ""))
                .isInstanceOf(BusinessException.class).hasMessageContaining("歧义");
        verify(mapper, never()).summarizeActiveByArchiveId(anyLong());
        verify(mapper, never()).findByCode(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void rawExactSummaryDoesNotBypassCandidateAmbiguity() {
        when(mapper.resolveArchiveId("00123","")).thenReturn(42L);
        when(mapper.countArchiveCandidates("123","")).thenReturn(2);
        assertThatThrownBy(()->exporter.summarizeArchive("00123",""))
                .isInstanceOf(BusinessException.class).hasMessageContaining("歧义");
        verify(mapper,never()).summarizeActiveByArchiveId(anyLong());
        verifyNoInteractions(storage);
    }

    @Test
    void anEmptyLinkedSummaryStillChecksTheOriginalCrossArchiveFallback() {
        when(mapper.resolveArchiveId("00123", "")).thenReturn(42L);
        when(mapper.summarizeActiveByArchiveId(42L)).thenReturn(new ArchiveExportSummary(0, 0));
        when(mapper.findExportByCode("00123", "123", "", "", 0L)).thenReturn(List.of(row(43L, "123", "99")));
        assertThatThrownBy(() -> exporter.summarizeArchive("00123", ""))
                .isInstanceOf(BusinessException.class).hasMessageContaining("歧义");
        verify(mapper).findExportByArchiveId(42L, 0L);
        verify(mapper).findExportByCode("00123", "123", "", "", 0L);
    }

    @Test
    void multipleLegacyShelfCodesRemainAmbiguous() {
        when(mapper.findExportByCode("00123", "123", "", "", 0L))
                .thenReturn(List.of(row(null, "123", "99"), row(null, "123", "100")));
        assertThatThrownBy(() -> exporter.summarizeArchive("00123", ""))
                .isInstanceOf(BusinessException.class).hasMessageContaining("歧义");
    }

    @Test
    void invalidSummarySelectorsStopBeforeMasterLookup() {
        for (String[] pair : new String[][]{{"0",""},{"10000001",""},{"123","456"},{"","0"},{"",""},{"invalid",""}}) {
            assertThatThrownBy(()->exporter.summarizeArchive(pair[0],pair[1]))
                    .isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(400));
        }
        verify(mapper,never()).resolveArchiveId(anyString(),anyString());
        verify(mapper,never()).summarizeActiveByArchiveId(anyLong());
        verifyNoInteractions(storage);
    }

    @Test
    void fullExportsMustNotMaterializeGeneralPurposeScans() {
        when(mapper.resolveArchiveId("123","")).thenReturn(42L);
        exporter.prepareArchive("123", "");
        exporter.prepareExternalArchive("456", "");
        verify(mapper, never()).findActiveByArchiveId(anyLong());
        verify(mapper, never()).findByCode(anyString(), anyString(), anyString(), anyString());
        verifyNoInteractions(storage);
    }

    @Test
    void configuredProbeRejectsTheEntireExportBeforeStorageOnBothPaths() {
        var config = new com.weepwood.imgapi.config.ArchiveExportProperties();
        config.setMaxWholeArchiveItems(1);
        exporter.configureExportLimits(config);
        when(mapper.resolveArchiveId("123", "")).thenReturn(42L);
        var linked = row(42L, "123", "");
        when(mapper.findExportByArchiveId(42L, 2L)).thenReturn(List.of(linked), List.of(linked, linked));
        assertThat(exporter.prepareArchive("123", "").itemCount()).isOne();
        assertLimit(() -> exporter.prepareArchive("123", ""));
        var legacy = row(null, "456", "");
        when(mapper.findExportByCode("456", "456", "", "", 2L)).thenReturn(List.of(legacy, legacy));
        assertLimit(() -> exporter.prepareExternalArchive("456", ""));
        assertLimit(() -> exporter.summarizeArchive("456", ""));
        verifyNoInteractions(storage);
    }

    @Test
    void configuredLimitAcceptsExactSummaryButRechecksGrowthBeforeOpeningStorage() {
        var config = new com.weepwood.imgapi.config.ArchiveExportProperties();
        config.setMaxWholeArchiveItems(1);
        exporter.configureExportLimits(config);
        when(mapper.resolveArchiveId("10000001", "20000001")).thenReturn(42L);
        when(mapper.summarizeActiveByArchiveId(42L)).thenReturn(new ArchiveExportSummary(1, 10));
        assertThat(exporter.summarizeArchive("10000001", "20000001")).isEqualTo(new ArchiveExportSummary(1, 10));
        verify(mapper, never()).findExportByArchiveId(anyLong(), anyLong());
        var linked = row(42L, "10000001", "20000001");
        when(mapper.findExportByArchiveId(42L, 2L)).thenReturn(List.of(linked, linked));
        assertLimit(() -> exporter.prepareArchive("10000001", "20000001"));
        verify(mapper, never()).findExportByCode(anyString(), anyString(), anyString(), anyString(), anyLong());
        verifyNoInteractions(storage);
    }

    @Test
    void linkedPreflightRejectsOversizedArchiveWithoutLoadingImageRows() {
        var config = new com.weepwood.imgapi.config.ArchiveExportProperties();
        config.setMaxWholeArchiveItems(1);
        exporter.configureExportLimits(config);
        when(mapper.resolveArchiveId("123", "")).thenReturn(42L);
        when(mapper.summarizeActiveByArchiveId(42L)).thenReturn(new ArchiveExportSummary(2, 100));
        assertLimit(() -> exporter.summarizeArchive("123", ""));
        verify(mapper, never()).findExportByArchiveId(anyLong(), anyLong());
        verifyNoInteractions(storage);
    }

    @Test
    void invalidLimitsAreNotSilentlyDisabledAndLookaheadCannotWrap() {
        var config = new com.weepwood.imgapi.config.ArchiveExportProperties();
        assertThatThrownBy(() -> config.setMaxWholeArchiveItems(-1)).isInstanceOf(IllegalArgumentException.class);
        config.setMaxWholeArchiveItems(Integer.MAX_VALUE);
        exporter.configureExportLimits(config);
        exporter.prepareArchive("123", "");
        verify(mapper).findExportByCode("123", "123", "", "", 2147483648L);
    }

    private void assertLimit(org.assertj.core.api.ThrowableAssert.ThrowingCallable operation) {
        assertThatThrownBy(operation).isInstanceOfSatisfying(BusinessException.class, error -> {
            assertThat(error.getCode()).isEqualTo(413);
            assertThat(error.getMessage()).contains("整档");
            var response = new com.weepwood.imgapi.handler.GlobalExceptionHandler().handleBusinessException(error);
            assertThat(response.getStatusCode().value()).isEqualTo(413);
        });
    }

    private Scan row(Long archiveId, String bah, String sjh) {
        Scan scan = new Scan();
        scan.setId(1); scan.setArchiveId(archiveId); scan.setBah(bah); scan.setSjh(sjh);
        scan.setFolder("synthetic"); scan.setFilename("synthetic.jpg"); scan.setFileSize(10L);
        return scan;
    }
}
