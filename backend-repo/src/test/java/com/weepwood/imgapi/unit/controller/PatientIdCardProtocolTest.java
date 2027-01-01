package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.controller.PatientController;
import com.weepwood.imgapi.entity.Patient;
import com.weepwood.imgapi.mapper.SearchMapper;
import com.weepwood.imgapi.service.PatientService;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.PatientAnalyticsService;
import com.weepwood.imgapi.service.PatientImportService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PatientIdCardProtocolTest {
    private final SearchMapper mapper = mock(SearchMapper.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new PatientController(new PatientService(mapper, mock(MedicalAccess.class)), mock(PatientImportService.class),
                    mock(PatientAnalyticsService.class))).build();

    @Test
    void legacyPathStillQueriesPatientsAndForbidsCaching() throws Exception {
        String synthetic = "000000000000000000";
        var patient = new Patient();
        patient.setIdCard(synthetic);
        when(mapper.findBAHByIDCard(synthetic)).thenReturn(List.of(patient));
        mvc.perform(get("/api/v1/patients/idcard/" + synthetic))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.data.length()").value(1));
        verify(mapper).findBAHByIDCard(synthetic);
    }

    @Test
    void postKeepsExactLookupAndForbidsCaching() throws Exception {
        String synthetic = "000000000000000000";
        var patient = new Patient();
        patient.setIdCard(synthetic);
        when(mapper.findBAHByIDCard(synthetic)).thenReturn(List.of(patient));
        mvc.perform(post("/api/v1/patients/idcard")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"idCard\":\"" + synthetic + "\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.data.length()").value(1));
        verify(mapper).findBAHByIDCard(synthetic);
    }

    @Test
    void realAuthorizationInterceptorProtectsBothProtocols() throws Exception {
        var guarded = MockMvcBuilders.standaloneSetup(new PatientController(new PatientService(mapper, mock(MedicalAccess.class)),
                mock(PatientImportService.class), mock(PatientAnalyticsService.class)))
                .addInterceptors(new com.weepwood.imgapi.interceptors.AuthorizationInterceptor()).build();
        var denied = new com.weepwood.imgapi.common.AuthSession();
        denied.setRoleCode("OPERATOR");
        denied.setPermissions(List.of("search:read"));
        var allowed = new com.weepwood.imgapi.common.AuthSession();
        allowed.setRoleCode("OPERATOR");
        allowed.setPermissions(List.of("record:read"));
        String synthetic = "000000000000000000";
        String body = "{\"idCard\":\"" + synthetic + "\"}";
        guarded.perform(post("/api/v1/patients/idcard").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        guarded.perform(post("/api/v1/patients/idcard").contentType(MediaType.APPLICATION_JSON).content(body)
                        .requestAttr(com.weepwood.imgapi.interceptors.AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, denied))
                .andExpect(status().isForbidden());
        guarded.perform(get("/api/v1/patients/idcard/" + synthetic)
                        .requestAttr(com.weepwood.imgapi.interceptors.AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, denied))
                .andExpect(status().isForbidden());
        verifyNoInteractions(mapper);
        var patient = new Patient();
        patient.setIdCard(synthetic);
        when(mapper.findBAHByIDCard(synthetic)).thenReturn(List.of(patient));
        guarded.perform(post("/api/v1/patients/idcard").contentType(MediaType.APPLICATION_JSON).content(body)
                        .requestAttr(com.weepwood.imgapi.interceptors.AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, allowed))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1));
        verify(mapper).findBAHByIDCard(synthetic);
    }

    @Test
    void invalidPostNeverQueriesPatients() throws Exception {
        mvc.perform(post("/api/v1/patients/idcard")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"idCard\":\"invalid\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(mapper);
    }

    @Test
    void malformedLegacyPathNeverQueriesOrEchoesInput() throws Exception {
        mvc.perform(get("/api/v1/patients/idcard/not-an-id"))
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("身份证号格式不正确"));
        verifyNoInteractions(mapper);
    }

    @Test
    void queryDiagnosticsExcludeSensitiveKeywords() {
        String id = "0".repeat(15);
        org.assertj.core.api.Assertions.assertThat(new PatientController.PatientQuery(1, 20, id).toString()
                + new PatientController.PatientExportQuery(id)).doesNotContain(id);
    }

    @Test
    void missingExactIdentityIsNotDisclosed() {
        String id = "0".repeat(15);
        when(mapper.findBAHByIDCard(id)).thenReturn(List.of(new Patient()));
        var service = new PatientService(mapper, mock(MedicalAccess.class));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.findByIdCard(id))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
    }
}
