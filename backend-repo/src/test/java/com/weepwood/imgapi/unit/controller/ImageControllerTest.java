package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.controller.ImageController;
import com.weepwood.imgapi.dto.req.ImageRequest;
import com.weepwood.imgapi.dto.resp.ArchiveLookupResult;
import com.weepwood.imgapi.dto.resp.BAHDataResponseDTO;
import com.weepwood.imgapi.entity.PathDO;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.service.ArchiveAccessService;
import com.weepwood.imgapi.service.ArchiveExportService;
import com.weepwood.imgapi.service.ImageUrlService;
import com.weepwood.imgapi.service.OssService;
import com.weepwood.imgapi.service.ScanService;
import com.weepwood.imgapi.storage.ImageStorage;
import com.weepwood.imgapi.storage.InvalidImagePathException;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static com.weepwood.imgapi.dto.resp.ArchiveLookupResult.Strategy.ARCHIVE_ID_EXACT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
@DisplayName("ImageController 影像控制器测试")
class ImageControllerTest {

    @Mock
    private ScanService scanService;

    @Mock
    private ArchiveExportService archiveExportService;

    @Mock
    private ImageStorage imageStorage;

    @Mock
    private com.weepwood.imgapi.service.ImageContentService imageContentService;

    @Mock
    private OssService ossService;

    @Mock
    private ImageUrlService imageUrlService;

    @Mock
    private ArchiveAccessService archiveAccessService;

    @Mock
    private HttpServletResponse response;

    @InjectMocks
    private ImageController imageController;

    private Scan mockScan;

    @BeforeEach
    void setUp() {
        mockScan = new Scan();
        mockScan.setId(1);
        mockScan.setBah("00789508");
        mockScan.setBrxh("605746");
        mockScan.setFilename("test.jpg");
        mockScan.setFolder("25.03.15");
    }

    @Test
    void legacyOssEndpointUsesProtectedContentGatewayWithoutCreatingSignedStorageUrls() {
        mockScan.setOssUrl("synthetic/key");
        when(scanService.findActiveByIds(List.of(1))).thenReturn(List.of(mockScan));
        var result = imageController.getOssImage(1);
        assertThat(result.getHeaders().getLocation()).hasToString("../content/1");
        assertThat(result.getHeaders().getCacheControl()).contains("private", "no-store");
        org.mockito.Mockito.verifyNoInteractions(ossService);
    }

    @Test
    void hello() {
        Result<Map<String, Object>> result = imageController.hello();
        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).containsEntry("message", "服务正常");
    }

    @Test
    void downloadUsesStreamingArchiveService() {
        ArchiveExportService.BatchZipExport export = new ArchiveExportService.BatchZipExport(
                List.of(new PathDO("25.03.15", "test.jpg", "605746", "00789508"))
        );
        when(archiveExportService.prepareArchive("789508", "")).thenReturn(export);

        ResponseEntity<StreamingResponseBody> responseEntity = imageController.download("789508", null);

        assertThat(responseEntity.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(responseEntity.getHeaders().getFirst("Content-Disposition"))
                .contains("789508.zip");
        assertThat(responseEntity.getBody()).isNotNull();
    }

    @Test
    void getDataByBAH() {
        when(scanService.getImageLookupByBAH("00789508", "789508"))
                .thenReturn(ArchiveLookupResult.fastPath(List.of(mockScan), ARCHIVE_ID_EXACT, 42L));
        BAHDataResponseDTO dto = new BAHDataResponseDTO();
        dto.setBah("00789508");
        doReturn(List.of(dto)).when(imageUrlService).toDtoList(anyList());

        Result<List<BAHDataResponseDTO>> result = imageController.getDataByBAH("00789508", response);

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).hasSize(1);
    }

    @Test
    void getDataByBAH_nullFolder() {
        mockScan.setFolder(null);
        when(scanService.getImageLookupByBAH("00789508", "789508"))
                .thenReturn(ArchiveLookupResult.fastPath(List.of(mockScan), ARCHIVE_ID_EXACT, 42L));
        BAHDataResponseDTO dto = new BAHDataResponseDTO();
        dto.setBah("00789508");
        dto.setImg_url("http://192.2.1.182:8001/ba-img-00/605746-00789508/test.jpg");
        doReturn(List.of(dto)).when(imageUrlService).toDtoList(anyList());

        Result<List<BAHDataResponseDTO>> result = imageController.getDataByBAH("00789508", response);

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData().get(0).getImg_url())
                .isEqualTo("http://192.2.1.182:8001/ba-img-00/605746-00789508/test.jpg");
    }

    @Test
    void legacyPathWithoutActiveRecordMustNotReadStorage() {
        var mapper = org.mockito.Mockito.mock(com.weepwood.imgapi.mapper.ImageContentMapper.class);
        var service = new com.weepwood.imgapi.service.impl.ImageContentServiceImpl(mapper, imageStorage);
        var controller = new ImageController(scanService, archiveExportService, service, imageUrlService, archiveAccessService);
        when(mapper.findActiveLegacyCandidates("123", "456", "25.03.15", "synthetic.jpg")).thenReturn(List.of());
        var result = controller.getImage("123", "456", "25.03.15", "synthetic.jpg");
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verifyNoInteractions(imageStorage);
    }

    @Test
    void getImage_success() throws Exception {
        when(imageContentService.openLegacy("00789508", "605746", "25.03.15", "test.jpg")).thenReturn(
                new com.weepwood.imgapi.service.ImageContentService.ImageContent(
                        new ByteArrayInputStream("image".getBytes(StandardCharsets.UTF_8)), "test.jpg",
                        org.springframework.http.MediaType.IMAGE_JPEG, 5L));
        var result = imageController.getImage("00789508", "605746", "25.03.15", "test.jpg");
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(result.getHeaders().getCacheControl()).contains("private", "no-store");
        assertThat(result.getHeaders().getContentType()).isEqualTo(org.springframework.http.MediaType.IMAGE_JPEG);
        var out = new java.io.ByteArrayOutputStream();
        ((StreamingResponseBody) result.getBody()).writeTo(out);
        assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("image");
        verifyNoInteractions(imageStorage);
    }

    @Test
    void getImage_pathTraversalBlocked() {
        var mapper = org.mockito.Mockito.mock(com.weepwood.imgapi.mapper.ImageContentMapper.class);
        var service = new com.weepwood.imgapi.service.impl.ImageContentServiceImpl(mapper, imageStorage);
        var controller = new ImageController(scanService, archiveExportService, service, imageUrlService, archiveAccessService);
        assertThat(controller.getImage("00789508", "605746", "25.03.15", "../../etc/passwd").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(controller.getImage(null, "605746", "25.03.15", "test.jpg").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(controller.getImage("00789508", "605746", "12.3", "test.jpg").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(controller.getImage("10000000", "605746", "25.03.15", "test.jpg").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verifyNoInteractions(mapper, imageStorage);
    }

    @Test
    void getImage_notFound() {
        when(imageContentService.openLegacy("00789508", "605746", "25.03.15", "notexist.jpg"))
                .thenThrow(new com.weepwood.imgapi.exception.BusinessException(404, "影像不存在或已删除"));
        assertThat(imageController.getImage("00789508", "605746", "25.03.15", "notexist.jpg").getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void getImageUrlUsesConfiguredDelivery() {
        when(scanService.findActiveByIds(List.of(1))).thenReturn(List.of(mockScan));
        when(imageUrlService.buildDeliveryUrl(mockScan)).thenReturn("https://oss/signed-image");

        Result<String> result = imageController.getImageUrl(1);

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).isEqualTo("https://oss/signed-image");
    }

    @Test
    void deletedImageCannotReceiveDeliveryUrlOrLegacyGatewayRedirect() {
        mockScan.setUploadFlag(0);
        when(scanService.findActiveByIds(List.of(1))).thenReturn(List.of());
        assertThat(imageController.getImageUrl(1).getCode()).isNotEqualTo(200);
        assertThat(imageController.getOssImage(1).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verifyNoInteractions(imageUrlService);
    }

    @Test
    void invalidImageIdNeverQueriesOrBuildsUrl() {
        assertThat(imageController.getImageUrl(0).getCode()).isNotEqualTo(200);
        assertThat(imageController.getOssImage(-1).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verifyNoInteractions(scanService, imageUrlService);
    }

    @Test
    void updateImageType_nullBtype() {
        ImageRequest req = new ImageRequest();
        req.setBtype(null);

        Result<Void> result = imageController.updateImageType(1, req);

        assertThat(result.getCode()).isEqualTo(400);
        assertThat(result.getMessage()).contains("不能为空");
    }

    @Test
    void updateImageType_invalidBtype() {
        ImageRequest req = new ImageRequest();
        req.setBtype(99);

        Result<Void> result = imageController.updateImageType(1, req);

        assertThat(result.getCode()).isEqualTo(400);
        assertThat(result.getMessage()).contains("类型错误");
    }
}
