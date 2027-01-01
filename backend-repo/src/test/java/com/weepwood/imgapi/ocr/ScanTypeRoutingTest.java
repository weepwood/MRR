package com.weepwood.imgapi.ocr;

import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.service.ImageTypeService;
import com.weepwood.imgapi.service.impl.ScanServiceImpl;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;

class ScanTypeRoutingTest {
    @Test void bothLegacyTypeEndpointAndGenericUpdateUseAuditedMutation() {
        ScanMapper mapper=mock(ScanMapper.class);ImageTypeService types=mock(ImageTypeService.class);
        ScanServiceImpl service=new ScanServiceImpl(mapper,types, org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class), org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class));
        service.updateImageType(1,15);verify(types).manual(1,15);verify(mapper,never()).updateImageType(anyInt(),anyInt());
        Scan scan=new Scan();scan.setId(2);scan.setBtype(11);
        when(mapper.update(scan)).thenReturn(1);
        when(mapper.findById(2)).thenReturn(scan);
        service.update(scan);verify(types).manual(2,11);
    }
}
