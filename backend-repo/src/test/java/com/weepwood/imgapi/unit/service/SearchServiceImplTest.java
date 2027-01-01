package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.dto.resp.IdCardArchiveSearchResponse;
import com.weepwood.imgapi.entity.Patient;
import com.weepwood.imgapi.mapper.SearchMapper;
import com.weepwood.imgapi.service.impl.SearchServiceImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("SearchServiceImpl 搜索服务测试")
class SearchServiceImplTest {

    @Mock
    private SearchMapper searchMapper;

    @InjectMocks
    private SearchServiceImpl searchService;

    @Test
    @DisplayName("getBAHByID — 返回匹配的患者列表")
    void getBAHByID_found() {
        Patient patient = new Patient();
        patient.setId(1);
        patient.setIdCard("110101199001011234");
        patient.setBah("00789508");
        patient.setName("张三");
        patient.setDepartment("内科");

        when(searchMapper.findBAHByIDCard("110101199001011234")).thenReturn(List.of(patient));

        List<Patient> result = searchService.getBAHByID("110101199001011234");
        assertThat(result).hasSize(1);
        assertThat(result.getFirst().getBah()).isEqualTo("00789508");
        assertThat(result.getFirst().getName()).isEqualTo("张三");
    }

    @Test
    void invalidCardNeverLoadsArchiveSources() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> searchService.getArchiveCasesByID("invalid"))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class)
                .hasMessage("身份证号格式不正确");
        org.mockito.Mockito.verifyNoInteractions(searchMapper);
    }

    @Test
    void internalCardIsExcludedFromArchiveSerialization() {
        var row = new com.weepwood.imgapi.entity.PatientArchiveSource();
        String id = "0".repeat(15);
        row.setIdCard(id);
        when(searchMapper.findArchiveSourcesByIdCard(id)).thenReturn(List.of(row));
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        assertThat(json.writeValueAsString(row)).doesNotContain(id, "idCard");
        assertThat(json.writeValueAsString(searchService.getArchiveCasesByID(id))).doesNotContain(id, "idCard");
    }

    @Test
    void archiveCasesRejectMixedAndUnconfirmedCardsBeforeMapping() {
        String id = "0".repeat(15);
        var match = new com.weepwood.imgapi.entity.PatientArchiveSource();
        match.setIdCard(id);
        var other = new com.weepwood.imgapi.entity.PatientArchiveSource();
        when(searchMapper.findArchiveSourcesByIdCard(id)).thenReturn(List.of(match, other));
        for (String returned : new String[]{null, "1".repeat(15)}) {
            other.setIdCard(returned);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> searchService.getArchiveCasesByID(id))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class)
                    .hasMessage("患者查询结果不一致，请重新核实");
        }
    }

    @Test
    @DisplayName("身份证档案查询 — 仅精确外键返回可定位的高位住院")
    void getArchiveCasesByID_includesWardFields() {
        var patient = new com.weepwood.imgapi.entity.PatientArchiveSource();
        patient.setId(1);
        patient.setBah("10000001");
        patient.setSjh("20000001");
        patient.setMasterBah("10000001");
        patient.setMasterSjh("20000001");
        patient.setArchiveId(42L);
        patient.setRuyuan(LocalDate.of(2026, 7, 16));
        patient.setBingqu("Synthetic ward");
        patient.setChuangwei("08");
        var unlinked = new com.weepwood.imgapi.entity.PatientArchiveSource();
        unlinked.setId(2);
        unlinked.setBah("10000001");
        unlinked.setSjh("20000002");
        var low = new com.weepwood.imgapi.entity.PatientArchiveSource();
        low.setId(3);
        low.setBah("00000123");
        var conflict = new com.weepwood.imgapi.entity.PatientArchiveSource();
        conflict.setId(4);
        conflict.setBah("10000001");
        conflict.setSjh("20000003");
        conflict.setArchiveId(43L);
        conflict.setMasterBah("10000001");
        conflict.setMasterSjh("20000004");
        List.of(patient,unlinked,low,conflict).forEach(row -> row.setIdCard("110101199001011234"));
        when(searchMapper.findArchiveSourcesByIdCard("110101199001011234"))
                .thenReturn(List.of(patient,unlinked,low,conflict));
        var result=searchService.getArchiveCasesByID("110101199001011234");
        assertThat(result).extracting(IdCardArchiveSearchResponse.ArchiveCase::getRelationState)
                .containsExactly("LINKED","REVIEW_REQUIRED","LEGACY_LOW","REVIEW_REQUIRED");
        assertThat(result.getFirst().getArchiveId()).isEqualTo("42");
        assertThat(result.getFirst().getSjh()).isEqualTo("20000001");
        assertThat(result.getFirst().getRuyuan()).isEqualTo(LocalDate.of(2026, 7, 16));
        assertThat(result.getFirst().getBingqu()).isEqualTo("Synthetic ward");
        assertThat(result.get(1).getArchiveId()).isNull();
        assertThat(result.get(3).getArchiveId()).isNull();
        org.mockito.Mockito.verify(searchMapper).findArchiveSourcesByIdCard("110101199001011234");
        org.mockito.Mockito.verifyNoMoreInteractions(searchMapper);
    }

    @Test
    @DisplayName("getBAHByID — 无匹配返回空列表")
    void getBAHByID_notFound() {
        when(searchMapper.findBAHByIDCard("000000000000000000")).thenReturn(List.of());
        assertThat(searchService.getBAHByID("000000000000000000")).isEmpty();
    }

    @Test
    void rejectsMixedExactResultsWithoutReturningPartialRecords() {
        var id = "0".repeat(15);
        var match = new Patient();
        match.setIdCard(id);
        var other = new Patient();
        other.setIdCard("1".repeat(15));
        when(searchMapper.findBAHByIDCard(id)).thenReturn(List.of(match, other));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> searchService.getBAHByID(id))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class)
                .hasMessageNotContaining(id).hasMessageNotContaining(other.getIdCard());
    }

    @Test
    void queryDiagnosticsOmitInputsTokensAndCaseDetails() {
        var request = new com.weepwood.imgapi.dto.req.IdCardQueryRequest();
        request.setIdCard("0".repeat(15));
        var row = new IdCardArchiveSearchResponse.ArchiveCase(1,"synthetic-code",null,"synthetic-name",
                null,null,null,null,null);
        var response = new IdCardArchiveSearchResponse("synthetic-token","synthetic-mask",List.of(row));
        assertThat(request.toString() + response + row).doesNotContain(request.getIdCard(),"synthetic-");
    }
}
