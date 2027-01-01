package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.entity.ArchiveRecord;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.exception.BusinessException;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.never;
import com.weepwood.imgapi.mapper.ArchiveRecordMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ArchiveRecordServiceImplTest {

    @Mock
    private ArchiveRecordMapper archiveRecordMapper;

    @Mock
    private com.weepwood.imgapi.mapper.ScanMapper scanMapper;

    @InjectMocks
    private ArchiveRecordServiceImpl archiveRecordService;

    @Test
    void findByCodeNormalizesBusinessCodes() {
        ArchiveRecord expected = new ArchiveRecord();
        expected.setId(10L);
        expected.setBah("10000001");
        expected.setSjh("456");
        when(archiveRecordMapper.findByCode("10000001", "456")).thenReturn(expected);

        ArchiveRecord result = archiveRecordService.findByCode("10000001", "456");

        assertSame(expected, result);
        verify(archiveRecordMapper).findByCode("10000001", "456");
    }

    @Test
    void findByCodeRejectsMissingCodes() {
        ArchiveRecord result = archiveRecordService.findByCode(" ", null);

        assertNull(result);
        verifyNoInteractions(archiveRecordMapper);
    }

    @Test
    void findByCodeRequiresSjhForNonUniqueBahRange() {
        ArchiveRecord result = archiveRecordService.findByCode("10000000", null);

        assertNull(result);
        verifyNoInteractions(archiveRecordMapper);
    }

    @Test
    void wrongMasterIdNeverReturnsCompatibilityAttributes() {
        var wrong=new ArchiveRecord(); wrong.setId(11L);
        when(archiveRecordMapper.findById(10L)).thenReturn(wrong);
        assertThatThrownBy(()->archiveRecordService.findById(10L))
                .isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(409));
    }

    @Test
    void codeResolutionCannotReturnDifferentEncounterWithSameShelf() {
        var wrong=new ArchiveRecord(); wrong.setId(10L); wrong.setBah("10000002"); wrong.setSjh("456");
        when(archiveRecordMapper.findByCode("10000001","456")).thenReturn(wrong);
        assertThatThrownBy(()->archiveRecordService.findByCode("10000001","456"))
                .isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(409));
    }

    @Test
    void contradictoryLowSelectorNeverQueriesLegacyResolver() {
        assertThatThrownBy(()->archiveRecordService.findByCode("123","456"))
                .isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(400));
        verifyNoInteractions(archiveRecordMapper);
    }

    @Test
    void scanListRejectsWrongArchiveIdOrInvalidIdentityEvenForMatchingRequestedId() {
        var row=new Scan(); row.setId(1); row.setArchiveId(11L); row.setBah("123"); row.setUploadFlag(1);
        when(archiveRecordMapper.findIdentityById(10L)).thenReturn(new ArchiveRecordMapper.IdentityRow(10L,"123",null));
        when(archiveRecordMapper.findScans(10L)).thenReturn(List.of(row));
        assertThatThrownBy(()->archiveRecordService.findScans(10L)).isInstanceOf(BusinessException.class);
    }

    @Test
    void missingMasterAndEmptyActiveListAreDistinctWithoutDetailAggregation() {
        when(archiveRecordMapper.findIdentityById(10L)).thenReturn(null,new ArchiveRecordMapper.IdentityRow(10L,"123",null));
        when(archiveRecordMapper.findScans(10L)).thenReturn(List.of());
        assertThat(archiveRecordService.findScans(10L)).isNull();
        assertThat(archiveRecordService.findScans(10L)).isEmpty();
        verify(archiveRecordMapper,never()).findById(10L);
        verify(archiveRecordMapper).findScans(10L);
    }

    @Test
    void scanListRetainsRawCodesAndLowImplicitShelfWithoutLegacyAttributes() {
        var row=new Scan(); row.setId(1); row.setArchiveId(10L); row.setBah("000123"); row.setUploadFlag(1);
        when(archiveRecordMapper.findIdentityById(10L)).thenReturn(new ArchiveRecordMapper.IdentityRow(10L,"123","123"));
        when(archiveRecordMapper.findScans(10L)).thenReturn(List.of(row));
        assertThat(archiveRecordService.findScans(10L)).containsExactly(row);
        assertThat(row.getBah()).isEqualTo("000123");
        verify(archiveRecordMapper,never()).findById(10L);
    }

    @Test
    void scanListRejectsMixedCodesInactiveAndDuplicateRows() {
        var row=new Scan(); row.setId(1); row.setArchiveId(10L); row.setBah("123"); row.setUploadFlag(1);
        var wrong=new Scan(); wrong.setId(2); wrong.setArchiveId(10L); wrong.setBah("456"); wrong.setUploadFlag(1);
        var inactive=new Scan(); inactive.setId(2); inactive.setArchiveId(10L); inactive.setBah("123"); inactive.setUploadFlag(0);
        when(archiveRecordMapper.findIdentityById(10L)).thenReturn(new ArchiveRecordMapper.IdentityRow(10L,"123",null));
        when(archiveRecordMapper.findScans(10L)).thenReturn(List.of(row,wrong),List.of(row,inactive),List.of(row,row));
        for(int i=0;i<3;i++) assertThatThrownBy(()->archiveRecordService.findScans(10L))
                .isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(409));
    }

    @Test
    void invalidMasterCannotSupplyScanList() {
        when(archiveRecordMapper.findIdentityById(10L)).thenReturn(new ArchiveRecordMapper.IdentityRow(10L,"123","456"));
        assertThatThrownBy(()->archiveRecordService.findScans(10L)).isInstanceOf(BusinessException.class);
        verify(archiveRecordMapper,never()).findScans(10L);
    }

    @Test
    void resolveDoesNotCreateArchiveWithoutSjh() {
        archiveRecordService.resolveArchiveId("123", null, true);

        verify(archiveRecordMapper).resolveArchiveId("123", null);
    }
}
