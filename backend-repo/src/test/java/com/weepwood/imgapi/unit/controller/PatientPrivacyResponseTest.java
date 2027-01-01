package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.config.FilterConfig;
import com.weepwood.imgapi.controller.DataExchangeController;
import com.weepwood.imgapi.controller.PatientController;
import com.weepwood.imgapi.controller.PatientEditController;
import com.weepwood.imgapi.interceptors.AuthorizationInterceptor;
import com.weepwood.imgapi.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PatientPrivacyResponseTest {
    private final PatientAnalyticsService analytics = mock(PatientAnalyticsService.class);
    private final PatientImportService imports = mock(PatientImportService.class);
    private final PatientService patients = mock(PatientService.class);
    private final DataExchangeExportService exports = mock(DataExchangeExportService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new PatientController(patients, imports, analytics),
            new PatientEditController(patients),
            new DataExchangeController(imports, mock(StatisticsDataExchangeService.class),
                    mock(ArchiveBoxDataExchangeService.class), mock(ScanDataExchangeService.class), exports))
            .addFilters(new FilterConfig().externalArchivePrivacyFilter().getFilter())
            .addInterceptors(new AuthorizationInterceptor()).build();

    private AuthSession actor(String permission) {
        var actor = new AuthSession();
        actor.setRoleCode("OPERATOR");
        actor.setPermissions(List.of(permission));
        return actor;
    }

    @Test
    void patientAndExchangePathsAreRegisteredBeforeMvc() {
        var registration = new FilterConfig().externalArchivePrivacyFilter();
        assertThat(registration.getUrlPatterns()).contains("/api/v1/patients",
                "/api/v1/patients/*", "/api/v1/data-exchange/patients/*");
        assertThat(registration.getOrder()).isLessThan(new FilterConfig().requestCachingFilter().getOrder());
    }

    @Test
    void statisticsAndBoxListsUseSamePrivacyFilterBeforeValidation() {
        var registration = new FilterConfig().externalArchivePrivacyFilter();
        assertThat(registration.getUrlPatterns()).contains("/api/v1/statistics", "/api/v1/statistics/*",
                "/api/v1/archive-box-records", "/api/v1/archive-box-records/*");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/patients", "/api/v1/patients/bah/SYNTHETIC",
            "/api/v1/patients/analytics/summary", "/api/v1/patients/analytics/missing-idcard",
            "/api/v1/patients/analytics/multi-record-groups", "/api/v1/patients/export/excel",
            "/api/v1/data-exchange/patients/export/csv"})
    void missingOrWrongPermissionCannotReadOrExport(String path) throws Exception {
        mvc.perform(get(path)).andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"));
        mvc.perform(get(path).requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, actor("search:read")))
                .andExpect(status().isForbidden())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"));
        verifyNoInteractions(analytics, patients, exports, imports);
    }

    @Test
    void permittedCsvKeepsExistingReadContractAndPrivacyHeaders() throws Exception {
        doAnswer(invocation -> {
            invocation.<Consumer<DataExchangeExportService.Volume>>getArgument(3).accept(new DataExchangeExportService.Volume(1, null));
            java.io.Writer writer = invocation.getArgument(2);
            writer.write("bah,name\nSYNTHETIC,Test\n");
            writer.flush();
            return null;
        }).when(exports).exportPatients(eq("SYNTHETIC"), isNull(), any(), any());
        mvc.perform(get("/api/v1/data-exchange/patients/export/csv").param("keyword", "SYNTHETIC")
                        .requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, actor("record:read")))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string("X-Export-Row-Limit", "100000"))
                .andExpect(content().string("bah,name\nSYNTHETIC,Test\n"));
        verify(exports).exportPatients(eq("SYNTHETIC"), isNull(), any(), any());
    }

    @Test
    void invalidPatientBodyRetainsPrivacyHeadersBeforeValidation() throws Exception {
        mvc.perform(post("/api/v1/patients/idcard").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"idCard\":\"invalid\"}")
                        .requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, actor("record:read")))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"));
        verifyNoInteractions(patients);
    }
    @Test
    void patientCsvPostKeepsPermissionAndBodyOnlyFilter() throws Exception {
        String path = "/api/v1/data-exchange/patients/export/csv";
        var request = post(path).contentType(MediaType.APPLICATION_JSON)
                .content("{\"keyword\":\"SYNTHETIC-POST\",\"afterId\":\"9007199254740993\"}");
        mvc.perform(request).andExpect(status().isUnauthorized());
        mvc.perform(request.requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, actor("search:read")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(exports);
        doAnswer(call -> {
            call.<Consumer<DataExchangeExportService.Volume>>getArgument(3).accept(
                    new DataExchangeExportService.Volume(1, 9007199254740994L));
            call.<java.io.Writer>getArgument(2).write("synthetic");
            call.<java.io.Writer>getArgument(2).flush();
            return null;
        })
                .when(exports).exportPatients(eq("SYNTHETIC-POST"), eq(9007199254740993L), any(), any());
        mvc.perform(request.requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, actor("record:read")))
                .andExpect(status().isOk()).andExpect(content().string("synthetic"))
                .andExpect(header().string("X-Export-Next-After-Id", "9007199254740994"))
                .andExpect(header().string("X-Export-Has-More", "true"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string("X-Export-Row-Limit", "100000"));
        verify(exports).exportPatients(eq("SYNTHETIC-POST"), eq(9007199254740993L), any(), any());
    }

}
