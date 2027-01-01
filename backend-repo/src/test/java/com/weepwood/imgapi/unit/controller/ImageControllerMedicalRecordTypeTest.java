package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.controller.ImageController;
import com.weepwood.imgapi.dto.req.ImageRequest;
import com.weepwood.imgapi.service.ArchiveAccessService;
import com.weepwood.imgapi.service.ArchiveExportService;
import com.weepwood.imgapi.service.ImageUrlService;
import com.weepwood.imgapi.service.OssService;
import com.weepwood.imgapi.service.ScanService;
import com.weepwood.imgapi.storage.ImageStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ImageControllerMedicalRecordTypeTest {

    @Mock
    private ScanService scanService;

    @Mock
    private ArchiveExportService archiveExportService;

    @Mock
    private ImageStorage imageStorage;

    @Mock
    private OssService ossService;

    @Mock
    private ImageUrlService imageUrlService;

    @Mock
    private ArchiveAccessService archiveAccessService;

    @InjectMocks
    private ImageController imageController;

    @Test
    void acceptsUncategorizedTypeZero() {
        ImageRequest request = requestWithType(0);
        when(scanService.updateImageType(1, 0)).thenReturn(1);

        Result<Void> result = imageController.updateImageType(1, request);

        assertThat(result.getCode()).isEqualTo(200);
        verify(scanService).updateImageType(1, 0);
    }

    @Test
    void acceptsNewType15() {
        ImageRequest request = requestWithType(15);
        when(scanService.updateImageType(1, 15)).thenReturn(1);

        Result<Void> result = imageController.updateImageType(1, request);

        assertThat(result.getCode()).isEqualTo(200);
        verify(scanService).updateImageType(1, 15);
    }

    @Test
    void rejectsTypesOutsideZeroToFifteen() {
        Result<Void> negativeResult = imageController.updateImageType(1, requestWithType(-1));
        Result<Void> sixteenResult = imageController.updateImageType(1, requestWithType(16));

        assertThat(negativeResult.getCode()).isEqualTo(400);
        assertThat(sixteenResult.getCode()).isEqualTo(400);
        assertThat(negativeResult.getMessage()).contains("0-15");
        assertThat(sixteenResult.getMessage()).contains("0-15");
    }

    private ImageRequest requestWithType(int type) {
        ImageRequest request = new ImageRequest();
        request.setBtype(type);
        return request;
    }
}
