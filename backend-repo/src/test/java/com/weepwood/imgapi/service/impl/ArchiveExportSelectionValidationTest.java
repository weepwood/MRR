package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.service.ScanService;
import com.weepwood.imgapi.storage.ImageStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ArchiveExportSelectionValidationTest {

    @Mock
    private ScanService scanService;

    @Mock
    private ImageStorage imageStorage;

    @Test
    void rejectsDuplicateScanIdsBeforeQueryingDatabase() {
        ArchiveExportServiceImpl service = new ArchiveExportServiceImpl(scanService, imageStorage);

        assertThatThrownBy(() -> service.prepareSelectedArchive(List.of("1", "1")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("重复影像 ID");
        verifyNoInteractions(scanService);
    }

    @Test
    void separatesHighBahArchivesBySjh() {
        when(scanService.findActiveByIds(List.of(1, 2))).thenReturn(List.of(
                scan(1, 11L, "10000000", "00000001"),
                scan(2, 12L, "10000000", "00000002")
        ));
        ArchiveExportServiceImpl service = new ArchiveExportServiceImpl(scanService, imageStorage);

        assertThatThrownBy(() -> service.prepareSelectedArchive(List.of("1", "2")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("同一份病案");
    }

    @Test
    void rejectsConflictingLinkedTargetsEvenWhenFirstIsUnlinked() {
        when(scanService.findActiveByIds(List.of(1, 2, 3))).thenReturn(List.of(
                scan(1, null, "123", ""), scan(2, 11L, "123", ""), scan(3, 12L, "123", "")));
        assertThatThrownBy(() -> new ArchiveExportServiceImpl(scanService, imageStorage)
                .prepareSelectedArchive(List.of("1", "2", "3")))
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(imageStorage);
    }

    @Test
    void rejectsDifferentHighBahWithSameShelfAndTarget() {
        when(scanService.findActiveByIds(List.of(1, 2))).thenReturn(List.of(
                scan(1, 11L, "10000001", "20000001"), scan(2, 11L, "10000002", "20000001")));
        assertThatThrownBy(() -> new ArchiveExportServiceImpl(scanService, imageStorage)
                .prepareSelectedArchive(List.of("1", "2")))
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(imageStorage);
    }

    @Test
    void rejectsContradictoryLowShelfEvenForSingleSelection() {
        when(scanService.findActiveByIds(List.of(1))).thenReturn(List.of(scan(1, 11L, "123", "456")));
        assertThatThrownBy(() -> new ArchiveExportServiceImpl(scanService, imageStorage)
                .prepareSelectedArchive(List.of("1")))
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(imageStorage);
    }

    @Test
    void rejectsShelfOnlySourceWithoutCompleteIdentity() {
        when(scanService.findActiveByIds(List.of(1))).thenReturn(List.of(scan(1, 11L, "", "20000001")));
        assertThatThrownBy(() -> new ArchiveExportServiceImpl(scanService, imageStorage)
                .prepareSelectedArchive(List.of("1")))
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(imageStorage);
    }

    @Test
    void refusesMixedLinkedAndUnlinkedRowsRegardlessOfOrder() {
        var linked = scan(1, 11L, "123", "");
        var unlinked = scan(2, null, "123", "");
        when(scanService.findActiveByIds(List.of(1, 2))).thenReturn(List.of(linked, unlinked), List.of(unlinked, linked));
        var service = new ArchiveExportServiceImpl(scanService, imageStorage);
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> service.prepareSelectedArchive(List.of("1", "2")))
                    .isInstanceOf(BusinessException.class);
        }
        verifyNoInteractions(imageStorage);
    }

    @Test
    void rejectsDuplicateOrMalformedQueryRowsEvenWhenRequestedIdSetMatches() {
        var first = scan(1, 11L, "123", "");
        var second = scan(2, 11L, "123", "");
        when(scanService.findActiveByIds(List.of(1, 2))).thenReturn(
                List.of(first, second, first), java.util.Arrays.asList(first, second, null),
                List.of(first, second, scan(3, 11L, "123", "")),
                List.of(first, second, scan(0, 11L, "123", "")));
        var service = new ArchiveExportServiceImpl(scanService, imageStorage);
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> service.prepareSelectedArchive(List.of("1", "2")))
                    .isInstanceOf(BusinessException.class);
        }
        verifyNoInteractions(imageStorage);
    }

    @Test
    void consistentLegacySelectionRetainsPageOrderAndRawCodes() {
        when(scanService.findActiveByIds(List.of(2, 1))).thenReturn(List.of(
                scan(2, null, "00000123", "123"), scan(1, null, "00000123", "")));
        var result = new ArchiveExportServiceImpl(scanService, imageStorage)
                .prepareSelectedArchive(List.of("2", "1"));
        assertThat(result.items()).extracting(com.weepwood.imgapi.entity.PathDO::getScanId).containsExactly(1, 2);
        assertThat(result.items()).extracting(com.weepwood.imgapi.entity.PathDO::getBah).containsOnly("00000123");
        verifyNoInteractions(imageStorage);
    }

    private Scan scan(int id, Long archiveId, String bah, String sjh) {
        Scan scan = new Scan();
        scan.setId(id);
        scan.setArchiveId(archiveId);
        scan.setBah(bah);
        scan.setSjh(sjh);
        scan.setBrxh("605746");
        scan.setFolder("25.03.15");
        scan.setFilename("page-" + id + ".jpg");
        scan.setPages(id);
        scan.setUploadFlag(1);
        return scan;
    }
}
