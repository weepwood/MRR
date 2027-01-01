package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.dto.resp.ArchiveLookupResult;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.service.ScanService;
import com.weepwood.imgapi.service.impl.ScanServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.weepwood.imgapi.dto.resp.ArchiveLookupResult.FallbackReason.ARCHIVE_HAS_NO_LINKED_SCANS;
import static com.weepwood.imgapi.dto.resp.ArchiveLookupResult.FallbackReason.ARCHIVE_NOT_FOUND;
import static com.weepwood.imgapi.dto.resp.ArchiveLookupResult.FallbackReason.NONE;
import static com.weepwood.imgapi.dto.resp.ArchiveLookupResult.Strategy.ARCHIVE_ID_COMPAT;
import static com.weepwood.imgapi.dto.resp.ArchiveLookupResult.Strategy.ARCHIVE_ID_EXACT;
import static com.weepwood.imgapi.dto.resp.ArchiveLookupResult.Strategy.MR_SCAN_FALLBACK;
import static com.weepwood.imgapi.dto.resp.ArchiveLookupResult.Strategy.NOT_FOUND;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("ScanService 病案主档快速查询测试")
class ScanServiceArchiveLookupTest {

    private ScanMapper scanMapper;
    private ScanService scanService;

    @BeforeEach
    void setUp() {
        scanMapper = mock(ScanMapper.class);
        scanService = new ScanServiceImpl(scanMapper,mock(com.weepwood.imgapi.service.ImageTypeService.class), org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class), org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class));
    }

    @Test
    @DisplayName("解析到 archive_id 且存在影像时标记精确快速路径")
    void usesArchiveIdFastPathWhenLinkedScansExist() {
        Scan scan = scan(1, 42L, "fast.jpg");
        when(scanMapper.resolveArchiveId("00789508", "")).thenReturn(42L);
        when(scanMapper.findActiveByArchiveId(42L)).thenReturn(List.of(scan));

        ArchiveLookupResult result = scanService.getImageLookupByCode("00789508", "789508", "", "");

        assertThat(result.scans()).containsExactly(scan);
        assertThat(result.strategy()).isEqualTo(ARCHIVE_ID_EXACT);
        assertThat(result.fallbackReason()).isEqualTo(NONE);
        assertThat(result.archiveId()).isEqualTo(42L);
        verify(scanMapper).resolveArchiveId("00789508", "");
        verify(scanMapper, never()).resolveArchiveIdBySearchCode("789508", "");
        verify(scanMapper).findActiveByArchiveId(42L);
        verify(scanMapper, never()).findByCode("00789508", "789508", "", "");
    }

    @Test
    @DisplayName("旧病案号图片接口同样返回快速路径标记")
    void usesArchiveIdFastPathForBahEndpoint() {
        Scan scan = scan(2, 42L, "bah-endpoint.jpg");
        when(scanMapper.resolveArchiveId("00789508", "")).thenReturn(42L);
        when(scanMapper.findActiveByArchiveId(42L)).thenReturn(List.of(scan));

        ArchiveLookupResult result = scanService.getImageLookupByBAH("00789508", "789508");

        assertThat(result.scans()).containsExactly(scan);
        assertThat(result.strategy()).isEqualTo(ARCHIVE_ID_EXACT);
        assertThat(result.archiveId()).isEqualTo(42L);
        verify(scanMapper).findActiveByArchiveId(42L);
        verify(scanMapper, never()).findBAH("00789508", "789508");
    }

    @Test
    @DisplayName("主档编号补零格式不一致时标记兼容快速路径")
    void usesCompatibilityResolverForMixedCodeFormats() {
        Scan scan = scan(3, 42L, "mixed-format.jpg","123",null);
        when(scanMapper.resolveArchiveId("00000123", "")).thenReturn(null);
        when(scanMapper.resolveArchiveIdBySearchCode("123", "")).thenReturn(42L);
        when(scanMapper.findActiveByArchiveId(42L)).thenReturn(List.of(scan));

        ArchiveLookupResult result = scanService.getImageLookupByCode("00000123", "123", "", "");

        assertThat(result.scans()).containsExactly(scan);
        assertThat(result.strategy()).isEqualTo(ARCHIVE_ID_COMPAT);
        assertThat(result.fallbackReason()).isEqualTo(NONE);
        assertThat(result.archiveId()).isEqualTo(42L);
        verify(scanMapper).resolveArchiveIdBySearchCode("123", "");
        verify(scanMapper).findActiveByArchiveId(42L);
        verify(scanMapper, never()).findByCode("00000123", "123", "", "");
    }

    @Test
    @DisplayName("主档不存在时标记 mr_scan 兼容回退")
    void fallsBackWhenArchiveCannotBeResolved() {
        Scan scan = scan(4, null, "legacy.jpg");
        when(scanMapper.resolveArchiveId("00789508", "")).thenReturn(null);
        when(scanMapper.resolveArchiveIdBySearchCode("789508", "")).thenReturn(null);
        when(scanMapper.findByCode("00789508", "789508", "", ""))
                .thenReturn(List.of(scan));

        ArchiveLookupResult result = scanService.getImageLookupByCode("00789508", "789508", "", "");

        assertThat(result.scans()).containsExactly(scan);
        assertThat(result.strategy()).isEqualTo(MR_SCAN_FALLBACK);
        assertThat(result.fallbackReason()).isEqualTo(ARCHIVE_NOT_FOUND);
        assertThat(result.archiveId()).isNull();
        verify(scanMapper).resolveArchiveIdBySearchCode("789508", "");
        verify(scanMapper, never()).findActiveByArchiveId(anyLong());
        verify(scanMapper).findByCode("00789508", "789508", "", "");
    }

    @Test
    @DisplayName("主档存在但尚未关联影像时记录回退原因")
    void fallsBackWhenArchiveHasNoLinkedScans() {
        Scan scan = scan(5, null, "unlinked.jpg","123","123");
        when(scanMapper.resolveArchiveId("", "00000123")).thenReturn(42L);
        when(scanMapper.findActiveByArchiveId(42L)).thenReturn(List.of());
        when(scanMapper.findByCode("", "", "00000123", "123"))
                .thenReturn(List.of(scan));

        ArchiveLookupResult result = scanService.getImageLookupByCode("", "", "00000123", "123");

        assertThat(result.scans()).containsExactly(scan);
        assertThat(result.strategy()).isEqualTo(MR_SCAN_FALLBACK);
        assertThat(result.fallbackReason()).isEqualTo(ARCHIVE_HAS_NO_LINKED_SCANS);
        assertThat(result.archiveId()).isEqualTo(42L);
        verify(scanMapper).findActiveByArchiveId(42L);
        verify(scanMapper).findByCode("", "", "00000123", "123");
    }

    @Test
    @DisplayName("两条路径均为空时标记未找到并保留回退原因")
    void marksNotFoundWhenBothPathsAreEmpty() {
        when(scanMapper.resolveArchiveId("", "00000123")).thenReturn(42L);
        when(scanMapper.findActiveByArchiveId(42L)).thenReturn(List.of());
        when(scanMapper.findByCode("", "", "00000123", "123"))
                .thenReturn(List.of());

        ArchiveLookupResult result = scanService.getImageLookupByCode("", "", "00000123", "123");

        assertThat(result.scans()).isEmpty();
        assertThat(result.strategy()).isEqualTo(NOT_FOUND);
        assertThat(result.fallbackReason()).isEqualTo(ARCHIVE_HAS_NO_LINKED_SCANS);
        assertThat(result.archiveId()).isEqualTo(42L);
    }

    @Test
    @DisplayName("快速路径数据库异常时不使用旧查询掩盖故障")
    void doesNotFallbackWhenArchiveLookupFails() {
        when(scanMapper.resolveArchiveId("00789508", ""))
                .thenThrow(new IllegalStateException("database unavailable"));

        assertThatThrownBy(() ->
                scanService.getImageLookupByCode("00789508", "789508", "", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("database unavailable");

        verify(scanMapper, never()).resolveArchiveIdBySearchCode("789508", "");
        verify(scanMapper, never()).findByCode("00789508", "789508", "", "");
    }

    private Scan scan(Integer id, Long archiveId, String filename) {
        return scan(id,archiveId,filename,"789508",null);
    }

    private Scan scan(Integer id, Long archiveId, String filename, String bah, String sjh) {
        Scan scan = new Scan();
        scan.setId(id);
        scan.setBah(bah);
        scan.setSjh(sjh);
        scan.setArchiveId(archiveId);
        scan.setFilename(filename);
        scan.setUploadFlag(1);
        return scan;
    }

    @Test
    void shortCodeStillUsesCompatibilityResolverWithoutChangingTheInput() {
        when(scanMapper.resolveArchiveId("123", "")).thenReturn(null);
        when(scanMapper.resolveArchiveIdBySearchCode("123", "")).thenReturn(42L);
        Scan page = scan(1,42L,"page.jpg");
        page.setBah("123");
        when(scanMapper.findActiveByArchiveId(42L)).thenReturn(List.of(page));
        assertThat(scanService.getImageLookupByCode("123", "123", "", "").strategy())
                .isEqualTo(ARCHIVE_ID_COMPAT);
    }

    @Test
    void ambiguousArchivesNeverFallBackToMergedImages() {
        when(scanMapper.resolveArchiveId("123", "")).thenReturn(null);
        when(scanMapper.countArchiveCandidates("123", "")).thenReturn(2);
        assertThatThrownBy(() -> scanService.getImageLookupByCode("123", "123", "", ""))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
        verify(scanMapper, never()).findByCode("123", "123", "", "");
    }

    @Test
    void exactRawMatchCannotBypassNormalizedCandidateAmbiguity() {
        when(scanMapper.resolveArchiveId("00000123","")).thenReturn(42L);
        when(scanMapper.countArchiveCandidates("123","")).thenReturn(2);
        assertThatThrownBy(()->scanService.getImageLookupByBAH("00000123","123"))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("歧义");
        verify(scanMapper,never()).findActiveByArchiveId(anyLong());
        verify(scanMapper,never()).findBAH("00000123","123");
    }

    @Test
    void fastPathCannotReturnRowsWithWrongOrMissingArchiveId() {
        when(scanMapper.resolveArchiveId("123","")).thenReturn(42L);
        when(scanMapper.findActiveByArchiveId(42L)).thenReturn(
                List.of(scan(1,42L,"right.jpg"),scan(2,43L,"wrong.jpg")),
                List.of(scan(1,null,"unlinked.jpg")));
        for (int i=0;i<2;i++) {
            assertThatThrownBy(()->scanService.getImageLookupByBAH("123","123"))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("不一致");
        }
        verify(scanMapper,never()).findBAH("123","123");
    }

    @Test
    void linkedImagesWithWrongSourceCodesCannotEscapeThroughServiceList() {
        Scan wrong = scan(1,42L,"synthetic.jpg");
        wrong.setBah("10000002");
        wrong.setSjh("20000001");
        when(scanMapper.resolveArchiveId("10000001","20000001")).thenReturn(42L);
        when(scanMapper.findActiveByArchiveId(42L)).thenReturn(List.of(wrong));
        assertThatThrownBy(()->scanService.getFreshImageListByCode("10000001","10000001","20000001","20000001"))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("不一致");
        verify(scanMapper,never()).findByCode("10000001","10000001","20000001","20000001");
    }

    @Test
    void shelfOnlyFallbackRejectsMixedEncountersAndMissingExplicitShelf() {
        Scan first = scan(1,null,"synthetic-a.jpg");
        first.setBah("10000001");
        first.setSjh("20000001");
        Scan second = scan(2,null,"synthetic-b.jpg");
        second.setBah("10000002");
        second.setSjh("20000001");
        when(scanMapper.findByCode("","","20000001","20000001")).thenReturn(List.of(first,second));
        assertThatThrownBy(()->scanService.getImageListByCode("","","20000001","20000001"))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
        Scan missing=scan(5,null,"missing.jpg","123",null);
        when(scanMapper.findByCode("","","123","123")).thenReturn(List.of(missing));
        assertThatThrownBy(()->scanService.getFreshImageListByCode("","","123","123"))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("不一致");
    }

    @Test
    void lowBahFallbackAllowsImplicitShelfButRejectsContradictoryExplicitShelf() {
        Scan page=scan(3,null,"synthetic.jpg","123",null);
        when(scanMapper.findBAH("123","123")).thenReturn(List.of(page));
        assertThat(scanService.getImageListByBAH("123","123")).containsExactly(page);
        page.setSjh("456");
        assertThatThrownBy(()->scanService.getImageListByBAH("123","123"))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("不一致");
    }

    @Test
    void nullFallbackRowFailsWithControlledConflict() {
        when(scanMapper.findBAH("123","123")).thenReturn(java.util.Arrays.asList((Scan)null));
        assertThatThrownBy(()->scanService.getImageListByBAH("123","123"))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("不完整");
    }

    @Test
    void exactArchiveNeverFallsBackToAnotherArchiveImages() {
        when(scanMapper.resolveArchiveId("123", "")).thenReturn(42L);
        when(scanMapper.findByCode("123", "123", "", "")).thenReturn(List.of(scan(1, 43L, "other.jpg")));
        assertThatThrownBy(() -> scanService.getImageLookupByCode("123", "123", "", ""))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
    }

    @Test
    void unlinkedDifferentOriginalCodesCannotBeAssumedToBeOneArchive() {
        when(scanMapper.resolveArchiveId("123", "")).thenReturn(null);
        when(scanMapper.resolveArchiveIdBySearchCode("123", "")).thenReturn(null);
        Scan first = scan(1, null, "first.jpg");
        first.setBah("123");
        Scan second = scan(2, null, "second.jpg");
        second.setBah("00000123");
        when(scanMapper.findByCode("123", "123", "", "")).thenReturn(List.of(first, second));
        assertThatThrownBy(() -> scanService.getImageLookupByCode("123", "123", "", ""))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
    }
}
