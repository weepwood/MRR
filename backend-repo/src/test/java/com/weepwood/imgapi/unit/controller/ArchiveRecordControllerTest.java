package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.controller.ArchiveRecordController;
import com.weepwood.imgapi.entity.ArchiveRecord;
import com.weepwood.imgapi.service.ArchiveRecordService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ArchiveRecordControllerTest {
    private final ArchiveRecordService service=mock(ArchiveRecordService.class);
    private final ArchiveRecordController controller=new ArchiveRecordController(service);

    @Test
    void legacyDetailsPreserveValuesAndExplicitlyLabelCompatibilitySemantics() {
        var row=new ArchiveRecord(); row.setId(10L); row.setBah("123");
        row.setPatientName("synthetic"); row.setScanPageCount(6L); row.setSourceStatisticsId(7);
        when(service.findById(10L)).thenReturn(row);
        when(service.findByCode("123",null)).thenReturn(row);
        for (var result: List.of(controller.findById(10L),controller.resolve("123",null))) {
            assertThat(result.getData()).isSameAs(row);
            assertThat(result.getMeta()).containsEntry("attributeSource","LEGACY_MASTER_PROJECTION")
                    .containsEntry("sourceStatisticsIdSemantics","LEGACY_BACKFILL_ANCHOR")
                    .containsEntry("scanPageCountSemantics","SUM_OF_STORED_PAGE_VALUES");
        }
    }

    @Test
    void scanListDoesNotLoadDetailAndDistinguishesMissingMaster() {
        when(service.findScans(10L)).thenReturn(null,List.of());
        assertThat(controller.findScans(10L).getCode()).isEqualTo(404);
        assertThat(controller.findScans(10L).getData()).isEmpty();
        verify(service,times(2)).findScans(10L);
        verifyNoMoreInteractions(service);
    }

    @Test
    void responseHookSetsPrivateNoStore() {
        var response=new MockHttpServletResponse();
        controller.privateResponse(response);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("private, no-store");
    }
}
