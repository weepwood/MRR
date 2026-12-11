package com.zjcxph.imgapi.service.impl;

import com.zjcxph.imgapi.dto.resp.ArchiveExportSummary;
import com.zjcxph.imgapi.entity.Scan;
import com.zjcxph.imgapi.exception.BusinessException;
import com.zjcxph.imgapi.mapper.ScanMapper;
import com.zjcxph.imgapi.service.ImageTypeService;
import com.zjcxph.imgapi.storage.ImageStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ArchiveExportSummaryServiceTest {
    final ScanMapper mapper = mock(ScanMapper.class);
    final ImageStorage storage = mock(ImageStorage.class);
    final ScanServiceImpl scans = new ScanServiceImpl(mapper, mock(ImageTypeService.class), org.mockito.Mockito.mock(com.zjcxph.imgapi.security.MedicalAccess.class), org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class));
    final ArchiveExportServiceImpl exporter = new ArchiveExportServiceImpl(scans, storage);

    @BeforeEach
    void absentArchiveMatchesTheNullableDatabaseResult() {
        when(mapper.resolveArchiveId(anyString(), anyString())).thenReturn(null);
        when(mapper.resolveArchiveIdBySearchCode(anyString(), anyString())).thenReturn(null);
    }

    @Test
    void linkedPreflightDoesNotLoadOrResolveAnyImageRows() {
        when(mapper.resolveArchiveId("00123", "")).thenReturn(42L);
        when(mapper.summarizeActiveByArchiveId(42L)).thenReturn(new ArchiveExportSummary(5000, 6000));
        assertThat(exporter.summarizeArchive("00123", "")).isEqualTo(new ArchiveExportSummary(5000, 6000));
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
        verify(mapper, never()).findActiveByArchiveId(anyLong());
        verify(mapper, never()).findByCode(anyString(), anyString(), anyString(), anyString());
        verifyNoInteractions(storage);
    }

    @Test
    void unlinkedRowsStillUseTheExistingFullFallback() {
        when(mapper.findByCode("00123", "123", "", "")).thenReturn(List.of(row(null, "123", "123")));
        assertThat(exporter.summarizeArchive("00123", "")).isEqualTo(new ArchiveExportSummary(1, 10));
        verify(mapper).findByCode("00123", "123", "", "");
        verifyNoInteractions(storage);
    }

    @Test
    void fullArchiveExportRejectsWrongEncounterBeforeStorageAccess() {
        when(mapper.resolveArchiveId("10000001","20000001")).thenReturn(42L);
        when(mapper.findActiveByArchiveId(42L)).thenReturn(List.of(row(42L,"10000002","20000001")));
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
        when(mapper.findByCode("00123", "123", "", "")).thenReturn(List.of(row(43L, "123", "99")));
        assertThatThrownBy(() -> exporter.summarizeArchive("00123", ""))
                .isInstanceOf(BusinessException.class).hasMessageContaining("歧义");
        verify(mapper).findActiveByArchiveId(42L);
        verify(mapper).findByCode("00123", "123", "", "");
    }

    @Test
    void multipleLegacyShelfCodesRemainAmbiguous() {
        when(mapper.findByCode("00123", "123", "", ""))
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

    private Scan row(Long archiveId, String bah, String sjh) {
        Scan scan = new Scan();
        scan.setId(1); scan.setArchiveId(archiveId); scan.setBah(bah); scan.setSjh(sjh);
        scan.setFolder("synthetic"); scan.setFilename("synthetic.jpg"); scan.setFileSize(10L);
        return scan;
    }
}
