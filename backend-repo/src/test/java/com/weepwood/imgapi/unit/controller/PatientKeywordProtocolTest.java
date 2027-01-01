package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.controller.PatientController;
import com.weepwood.imgapi.entity.Patient;
import com.weepwood.imgapi.interceptors.AuthorizationInterceptor;
import com.weepwood.imgapi.mapper.SearchMapper;
import com.weepwood.imgapi.service.PatientService;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.PatientAnalyticsService;
import com.weepwood.imgapi.service.PatientImportService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayInputStream;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PatientKeywordProtocolTest {
    private final SearchMapper mapper = mock(SearchMapper.class);
    private final org.springframework.test.web.servlet.MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new PatientController(new PatientService(mapper, mock(MedicalAccess.class)), mock(PatientImportService.class), mock(PatientAnalyticsService.class)))
            .addInterceptors(new AuthorizationInterceptor()).build();
    private static final String KEYWORD = "000000000000000000";
    private AuthSession actor(String permission) {
        var actor = new AuthSession(); actor.setRoleCode("OPERATOR"); actor.setPermissions(List.of(permission)); return actor;
    }
    @Test
    void bodyOnlyQueryPreservesPaginationAndPermission() throws Exception {
        var body = "{\"page\":2,\"size\":10,\"keyword\":\" " + KEYWORD + " \"}";
        var request = post("/api/v1/patients/query").contentType(MediaType.APPLICATION_JSON).content(body);
        mvc.perform(request).andExpect(status().isUnauthorized());
        mvc.perform(request.requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,actor("search:read"))).andExpect(status().isForbidden());
        verifyNoInteractions(mapper);
        Patient row = new Patient();
        row.setArchiveId(99L);
        row.setEditVersion("a".repeat(64));
        row.setBah("000321");
        row.setSjh("000654");
        when(mapper.findPatientEditPage(10,10,KEYWORD)).thenReturn(List.of(row));
        mvc.perform(request.requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,actor("record:read")))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","private, no-store"))
                .andExpect(jsonPath("$.data.list[0].editVersion").value("a".repeat(64)))
                .andExpect(jsonPath("$.data.list[0].archiveId").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.list[0].bah").value("000321"))
                .andExpect(jsonPath("$.data.list[0].sjh").value("000654"))
                .andExpect(jsonPath("$.data.page").value(2)).andExpect(jsonPath("$.data.size").value(10))
                .andExpect(jsonPath("$.data.total").value(11)).andExpect(jsonPath("$.data.totalPages").value(2))
                .andExpect(jsonPath("$.data.list.length()").value(1));
        verify(mapper).findPatientEditPage(10,10,KEYWORD);
        verify(mapper, never()).countAll(any());
    }
    @Test
    void bodyOnlyExportPreservesWorkbookAndPermission() throws Exception {
        var request = post("/api/v1/patients/export/excel").contentType(MediaType.APPLICATION_JSON)
                .content("{\"keyword\":\"" + KEYWORD + "\"}");
        mvc.perform(request.requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,actor("search:read"))).andExpect(status().isForbidden());
        verifyNoInteractions(mapper);
        Patient patient = new Patient(); patient.setName("Synthetic"); patient.setIdCard(KEYWORD);
        when(mapper.countAll(KEYWORD)).thenReturn(1);
        when(mapper.findAllPaginated(0,100001,KEYWORD)).thenReturn(List.of(patient));
        var result = mvc.perform(request.requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,actor("record:read")))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","private, no-store"))
                .andReturn().getResponse().getContentAsByteArray();
        try (var workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new ByteArrayInputStream(result))) {
            assertThat(workbook.getSheetAt(0).getRow(1).getCell(3).getStringCellValue()).isEqualTo(KEYWORD);
        }
    }
}
