package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.controller.ImageController;
import com.weepwood.imgapi.dto.resp.ArchiveLookupResult;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.service.ArchiveAccessService;
import com.weepwood.imgapi.service.ArchiveExportService;
import com.weepwood.imgapi.service.ImageUrlService;
import com.weepwood.imgapi.service.OssService;
import com.weepwood.imgapi.service.ScanService;
import com.weepwood.imgapi.storage.ImageStorage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static com.weepwood.imgapi.dto.resp.ArchiveLookupResult.FallbackReason.ARCHIVE_NOT_FOUND;
import static com.weepwood.imgapi.dto.resp.ArchiveLookupResult.Strategy.ARCHIVE_ID_EXACT;
import static com.weepwood.imgapi.dto.resp.ArchiveLookupResult.Strategy.MR_SCAN_FALLBACK;
import static org.mockito.ArgumentMatchers.anyList;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ImageControllerLookupTest {

    @Mock
    private ScanService scanService;
    @Mock
    private ArchiveExportService archiveExportService;
    @Mock
    private com.weepwood.imgapi.service.ImageContentService imageContentService;
    @Mock
    private OssService ossService;
    @Mock
    private ImageUrlService imageUrlService;
    @Mock
    private ArchiveAccessService archiveAccessService;
    @Mock
    private HttpServletRequest request;
    @Mock
    private HttpServletResponse response;

    private ImageController controller;

    @BeforeEach
    void setUp() {
        controller = new ImageController(
                scanService,
                archiveExportService,
                imageContentService,
                imageUrlService,
                archiveAccessService
        );
    }

    @Test
    void usesBahBelowUniqueLimitEvenWhenSjhIsProvided() {
        ArchiveLookupResult lookupResult = ArchiveLookupResult.notFound(
                ARCHIVE_NOT_FOUND,
                null
        );
        when(scanService.getImageLookupByCode("9999999", "9999999", "", ""))
                .thenReturn(lookupResult);
        when(imageUrlService.toDtoList(anyList())).thenReturn(List.of());

        controller.searchByCode("9999999", "456", null, request, response);

        verify(archiveAccessService).verifyAndRecord(null, "9999999", "456", request);
        verify(scanService).getImageLookupByCode("9999999", "9999999", "", "");
        verify(response).setHeader("X-MRR-Lookup-Strategy", "NOT_FOUND");
        verify(response).setHeader("X-MRR-Fallback-Reason", "ARCHIVE_NOT_FOUND");
        verify(response).setHeader("X-MRR-Image-Count", "0");
    }

    @Test
    void usesSjhAtAndAboveUniqueLimit() {
        Scan scan = new Scan();
        scan.setArchiveId(42L);
        scan.setBah("10000000");
        scan.setSjh("00000456");
        ArchiveLookupResult lookupResult = ArchiveLookupResult.fastPath(
                List.of(scan),
                ARCHIVE_ID_EXACT,
                42L
        );
        when(scanService.getImageLookupByCode("", "", "456", "456"))
                .thenReturn(lookupResult);
        when(imageUrlService.toDtoList(anyList())).thenReturn(List.of());

        var result=controller.searchByCode("10000000", "456", null, request, response);
        org.assertj.core.api.Assertions.assertThat(result.getMeta()).containsEntry("linkedArchiveId","42");

        verify(archiveAccessService).verifyAndRecord(null, "10000000", "456", request);
        verify(scanService).getImageLookupByCode("", "", "456", "456");
        verify(response).setHeader("X-MRR-Lookup-Strategy", "ARCHIVE_ID_EXACT");
        verify(response).setHeader("X-MRR-Fallback-Reason", "NONE");
        verify(response).setHeader("X-MRR-Archive-Id", "42");
        verify(response).setHeader("X-MRR-Image-Count", "1");
    }

    @Test
    void exposesFallbackMetadataForLegacyBahEndpoint() {
        Scan scan = new Scan();
        scan.setBah("00789508");
        ArchiveLookupResult lookupResult = ArchiveLookupResult.fallback(
                List.of(scan),
                ARCHIVE_NOT_FOUND,
                null
        );
        when(scanService.getImageLookupByBAH("789508", "789508"))
                .thenReturn(lookupResult);
        when(imageUrlService.toDtoList(anyList())).thenReturn(List.of());

        var result=controller.getDataByBAH("789508", response);
        org.assertj.core.api.Assertions.assertThat(result.getMeta()).doesNotContainKey("linkedArchiveId");

        verify(response).setHeader("X-MRR-Lookup-Strategy", MR_SCAN_FALLBACK.name());
        verify(response).setHeader("X-MRR-Fallback-Reason", "ARCHIVE_NOT_FOUND");
        verify(response).setHeader("X-MRR-Image-Count", "1");
    }

    private static Scan source(String bah,String sjh) {
        var scan=new Scan();
        scan.setBah(bah); scan.setSjh(sjh); scan.setArchiveId(42L);
        return scan;
    }

    @Test
    void highBahMismatchBlocksBothMetadataAndImageUrls() {
        when(scanService.getImageLookupByCode("","","456","456")).thenReturn(
                ArchiveLookupResult.fastPath(List.of(source("10000001","456")),ARCHIVE_ID_EXACT,42L));
        assertThatThrownBy(()->controller.searchByCode("10000000","456",null,request,response))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("不一致");
        verify(archiveAccessService).verifyAndRecord(null,"10000000","456",request);
        verifyNoInteractions(imageUrlService,response);
    }

    @Test
    void mixedHighEncounterNeverReturnsAFilteredSubset() {
        when(scanService.getImageLookupByCode("","","456","456")).thenReturn(
                ArchiveLookupResult.fallback(List.of(source("10000000","456"),source("10000001","456")),ARCHIVE_NOT_FOUND,null));
        assertThatThrownBy(()->controller.searchByCode("10000000","456",null,request,response))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
        verifyNoInteractions(imageUrlService,response);
    }

    @Test
    void lowBahRejectsConflictingSourceShelfEvenWithMatchingBah() {
        when(scanService.getImageLookupByBAH("123","123")).thenReturn(
                ArchiveLookupResult.fallback(List.of(source("123","456")),ARCHIVE_NOT_FOUND,null));
        assertThatThrownBy(()->controller.getDataByBAH("123",response))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
        verifyNoInteractions(imageUrlService,response);
    }

    @Test
    void shelfOnlyRejectsMixedBahAndImplicitShelf() {
        when(scanService.getImageLookupByCode("","","123","123")).thenReturn(
                ArchiveLookupResult.fallback(List.of(source("123","123"),source("10000000","123")),ARCHIVE_NOT_FOUND,null),
                ArchiveLookupResult.fallback(List.of(source("123",null)),ARCHIVE_NOT_FOUND,null));
        for (int i=0;i<2;i++) {
            assertThatThrownBy(()->controller.searchByCode(null,"123",null,request,response))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
        }
        verifyNoInteractions(imageUrlService,response);
    }

    @Test
    void lowBahAllowsPaddedSameIdentityWithImplicitShelf() {
        when(scanService.getImageLookupByCode("123","123","","")).thenReturn(
                ArchiveLookupResult.fastPath(List.of(source("00000123",null),source("123","00000123")),ARCHIVE_ID_EXACT,42L));
        when(imageUrlService.toDtoList(anyList())).thenReturn(List.of());
        var result=controller.searchByCode("123","456",null,request,response);
        org.assertj.core.api.Assertions.assertThat(result.getMeta()).containsEntry("linkedArchiveId","42");
        verify(imageUrlService).toDtoList(anyList());
    }

    @Test
    void zeroSelectorsStopBeforeLookup() {
        controller.searchByCode("00000000",null,null,request,response);
        controller.searchByCode(null,"0",null,request,response);
        controller.searchByCode("10000000","0",null,request,response);
        controller.getDataByBAH("0",response);
        verifyNoInteractions(scanService,archiveAccessService,imageUrlService,response);
    }

    @Test
    void rejectsNonUniqueBahWithoutSjhBeforeQueryingImages() {
        controller.searchByCode("10000001", null, null, request, response);

        verify(scanService, never()).getImageLookupByCode(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString()
        );
        verify(archiveAccessService, never()).verifyAndRecord(
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any()
        );
    }
}
