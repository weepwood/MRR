package com.weepwood.imgapi.unit.interceptors;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.config.LogRetentionProperties;
import com.weepwood.imgapi.entity.Log;
import com.weepwood.imgapi.interceptors.LogInterceptor;
import com.weepwood.imgapi.service.AsyncLogService;
import com.weepwood.imgapi.setting.SettingRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.util.ContentCachingRequestWrapper;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class LogInterceptorTest {

    private final AsyncLogService asyncLogService = mock(AsyncLogService.class);
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final SettingRegistry settingRegistry = new SettingRegistry(new LogRetentionProperties());
    private final LogInterceptor interceptor = new LogInterceptor(asyncLogService, meterRegistry, settingRegistry);

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void ossCredentialEndpointNeverPersistsAnyRequestBody() throws Exception {
        var log = captureSavedLog(jsonRequest("POST", "/api/v1/system/oss-credentials",
                "{\"unknown\":\"synthetic-unexpected-secret\",\"accessKeyId\":\"synthetic-id\",\"accessKeySecret\":\"synthetic-secret\"}"));
        assertThat(log.getRequestBody()).isEqualTo("[CREDENTIAL BODY OMITTED]");
        assertThat(log.toString()).doesNotContain("synthetic-unexpected-secret", "synthetic-id", "synthetic-secret");
    }

    @Test
    void interruptedExportCompletesAccessLogWithoutMvcRedispatch() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/archive-exports/jobs/synthetic/download");
        var response = new MockHttpServletResponse();
        request.setAsyncSupported(true);
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/archive-exports/jobs/{id}/download");
        Object handler = new Object();
        interceptor.preHandle(request, response, handler);
        var transfer = new com.weepwood.imgapi.audit.ExportTransferAudit(request, "synthetic", 0, 8,
                com.weepwood.imgapi.audit.ExportTransferAudit.Count.RECORDED);
        var async = request.startAsync(request, response);
        interceptor.afterConcurrentHandlingStarted(request, response, handler);
        transfer.start();
        transfer.wrote(3);
        async.complete();

        var captured = org.mockito.ArgumentCaptor.forClass(Log.class);
        verify(asyncLogService).saveLogAsync(captured.capture());
        assertThat(captured.getValue().getRequestId()).isEqualTo(response.getHeader("X-Request-Id"));
        assertThat(captured.getValue().getAuditDescription()).isEqualTo("INTERRUPTED offset=0 length=8 written=3 count=RECORDED");
        interceptor.afterCompletion(request, response, handler, null);
        org.mockito.Mockito.verifyNoMoreInteractions(asyncLogService);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"error", "timeout", "success"})
    void asyncExportUsesContainerSignalAndPreservesCompletionThreadContext(String signal) throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/archive-exports/jobs/synthetic/download");
        var response = new MockHttpServletResponse();
        request.setAsyncSupported(true);
        Object handler = new Object();
        interceptor.preHandle(request, response, handler);
        var transfer = new com.weepwood.imgapi.audit.ExportTransferAudit(request, "synthetic", 0, 8,
                com.weepwood.imgapi.audit.ExportTransferAudit.Count.RECORDED);
        var async = (org.springframework.mock.web.MockAsyncContext) request.startAsync(request, response);
        interceptor.afterConcurrentHandlingStarted(request, response, handler);
        transfer.start();
        transfer.wrote(8);
        transfer.finish();
        var event = new jakarta.servlet.AsyncEvent(async);
        for (var listener : async.getListeners()) {
            if ("error".equals(signal)) listener.onError(event);
            if ("timeout".equals(signal)) listener.onTimeout(event);
        }
        MDC.put("requestId", "other-request");
        async.complete();
        assertThat(MDC.get("requestId")).isEqualTo("other-request");
        var captured = org.mockito.ArgumentCaptor.forClass(Log.class);
        verify(asyncLogService).saveLogAsync(captured.capture());
        assertThat(captured.getValue().getAuditDescription()).startsWith("success".equals(signal) ? "WRITTEN " : "INTERRUPTED ");
    }

    @Test
    void asyncHandoffPreservesOriginalTraceAndClearsThreadContext() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/img/content/42");
        var response = new MockHttpServletResponse();
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/img/content/{id}");
        interceptor.preHandle(request, response, new Object());
        String original = response.getHeader("X-Request-Id");
        request.setAttribute("startTime", 123L);
        assertThat(interceptor).isInstanceOf(org.springframework.web.servlet.AsyncHandlerInterceptor.class);
        ((org.springframework.web.servlet.AsyncHandlerInterceptor)(Object) interceptor)
                .afterConcurrentHandlingStarted(request, response, new Object());
        assertThat(MDC.get("requestId")).isNull();
        request.setDispatcherType(jakarta.servlet.DispatcherType.ASYNC);
        interceptor.preHandle(request, response, new Object());
        assertThat(response.getHeader("X-Request-Id")).isEqualTo(original);
        assertThat(request.getAttribute("startTime")).isEqualTo(123L);
        interceptor.afterCompletion(request, response, new Object(), null);
        verify(asyncLogService).saveLogAsync(any(Log.class));
        assertThat(MDC.get("requestId")).isNull();
    }

    @Test
    void rejectedAuditSubmissionIsCountedWithoutLosingHttpMetricsOrThreadCleanup() {
        var request = new MockHttpServletRequest("GET", "/api/v1/scans/42");
        var response = new MockHttpServletResponse();
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/scans/{id}");
        org.mockito.Mockito.doThrow(new org.springframework.core.task.TaskRejectedException("synthetic closed executor"))
                .when(asyncLogService).saveLogAsync(any(Log.class));
        interceptor.preHandle(request, response, new Object());

        interceptor.afterCompletion(request, response, new Object(), null);

        assertThat(meterRegistry.get("mrr.audit.submission.rejected").counter().count()).isEqualTo(1);
        assertThat(meterRegistry.get("http.requests.total").tag("method", "GET").tag("status", "200").counter().count()).isEqualTo(1);
        assertThat(meterRegistry.get("http.requests.duration").tag("uri", "/api/v1/scans/{id}").timer().count()).isEqualTo(1);
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(MDC.get("requestId")).isNull();
    }

    @Test
    void auditSubmissionRejectionCounterIsPresentAndZeroForNormalRequest() {
        var request = new MockHttpServletRequest("GET", "/api/v1/scans/42");
        var response = new MockHttpServletResponse();
        interceptor.preHandle(request, response, new Object());
        interceptor.afterCompletion(request, response, new Object(), null);

        assertThat(meterRegistry.get("mrr.audit.submission.rejected").counter().count()).isZero();
        verify(asyncLogService).saveLogAsync(any(Log.class));
    }

    @Test
    void auditDoesNotAttributeAnonymousRequestToStaleThreadSession() {
        var request = new MockHttpServletRequest("GET", "/api/v1/img/content/42");
        var response = new MockHttpServletResponse();
        var stale = new AuthSession();
        stale.setUsername("synthetic-stale");
        try {
            com.weepwood.imgapi.utils.AuthContext.setCurrentUser(stale);
            interceptor.preHandle(request, response, new Object());
            interceptor.afterCompletion(request, response, new Object(), null);
            var captor = org.mockito.ArgumentCaptor.forClass(Log.class);
            verify(asyncLogService).saveLogAsync(captor.capture());
            assertThat(captor.getValue().getUsername()).isNull();
        } finally {
            com.weepwood.imgapi.utils.AuthContext.clear();
        }
    }

    @Test
    void exposesRequestIdEndpointTemplateAndServerTiming() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/scans/42");
        MockHttpServletResponse response = new MockHttpServletResponse();
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/scans/{id}");

        interceptor.preHandle(request, response, new Object());

        assertThat(response.getHeader("X-Request-Id")).isNotBlank();
        assertThat(response.getHeader("X-Endpoint-Template")).isEqualTo("/api/v1/scans/{id}");
        assertThat(response.getHeader("Server-Timing")).isNull();

        request.setAttribute("startTime", System.currentTimeMillis() - 25);
        interceptor.postHandle(request, response, new Object(), null);

        assertThat(response.getHeader("Server-Timing")).matches("app;dur=\\d+");
    }

    @Test
    void recordsTimerWithEndpointTemplateInsteadOfRawUri() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/scans/42");
        MockHttpServletResponse response = new MockHttpServletResponse();

        interceptor.preHandle(request, response, new Object());
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/scans/{id}");
        interceptor.afterCompletion(request, response, new Object(), null);

        assertThat(meterRegistry.find("http.requests.duration")
                .tag("uri", "/api/v1/scans/{id}")
                .timer()).isNotNull();
        assertThat(meterRegistry.find("http.requests.duration")
                .tag("uri", "/api/v1/scans/42")
                .timer()).isNull();
        verify(asyncLogService).saveLogAsync(any(Log.class));
    }

    @Test
    void distinguishesTypeChangeRequestsFromListReads() throws Exception {
        var request = new MockHttpServletRequest("PUT", "/api/v1/img/updateImageType/432198");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/img/updateImageType/{id}");
        request.addHeader("X-Request-Id", "untrusted");
        Log saved = captureSavedLog(request);
        assertThat(saved.getAuditAction()).isEqualTo("TYPE_CHANGE");
        assertThat(saved.getAuditTarget()).isNotBlank().doesNotContain("432198");
        assertThat(saved.getRequestUri()).isEqualTo("/api/v1/img/updateImageType/{id}");
        assertThat(saved.getRequestId()).isNotBlank().isNotEqualTo("untrusted");
    }

    @Test
    void auditsContentGatewayReadsAsImageViewsWithArchiveTarget() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/img/content/42");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/img/content/{id}");
        MockHttpServletResponse response = new MockHttpServletResponse();

        interceptor.preHandle(request, response, new Object());
        request.setAttribute(com.weepwood.imgapi.common.ArchiveAccessAttributes.AUDIT_TARGET, "00789508");
        interceptor.afterCompletion(request, response, new Object(), null);

        var logCaptor = org.mockito.ArgumentCaptor.forClass(Log.class);
        verify(asyncLogService).saveLogAsync(logCaptor.capture());
        Log savedLog = logCaptor.getValue();
        assertThat(savedLog.getAuditAction()).isEqualTo("VIEW_IMAGE");
        assertThat(savedLog.getAuditDescription()).isEqualTo("经内容网关查看病案图片");
        assertThat(savedLog.getAuditTarget()).isNotNull().doesNotContain("00789508");
    }

    @Test
    void retainsAuditStructureWithoutPatientOrCredentialValues() throws Exception {
        MockHttpServletRequest rawRequest = new MockHttpServletRequest(
                "POST", "/api/v1/img/image/00789508/605746/24.04.30/0072.jpg");
        rawRequest.setQueryString("bah=00123456&page=2&token=secret-token");
        rawRequest.addHeader("Referer", "http://localhost/records?bah=00123456&ticket=secret-ticket");
        rawRequest.setContentType("application/json");
        rawRequest.setContent("{\"password\":\"secret-password\",\"idCard\":\"330123456789012345\"}"
                .getBytes(StandardCharsets.UTF_8));
        ContentCachingRequestWrapper request = new ContentCachingRequestWrapper(rawRequest, 16384);
        request.getInputStream().readAllBytes();
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,
                "/api/v1/img/image/{bah}/{brxh}/{folder}/{filename}");
        MockHttpServletResponse response = new MockHttpServletResponse();

        interceptor.preHandle(request, response, new Object());
        interceptor.afterCompletion(request, response, new Object(), null);

        var logCaptor = org.mockito.ArgumentCaptor.forClass(Log.class);
        verify(asyncLogService).saveLogAsync(logCaptor.capture());
        Log savedLog = logCaptor.getValue();

        assertThat(savedLog.getRequestId()).isNotBlank();
        assertThat(savedLog.getRequestUri())
                .isEqualTo("/api/v1/img/image/{bah}/{brxh}/{folder}/{filename}");
        assertThat(savedLog.getEndpointTemplate())
                .isEqualTo("/api/v1/img/image/{bah}/{brxh}/{folder}/{filename}");
        assertThat(savedLog.getQueryString())
                .contains("page=2").doesNotContain("00123456", "secret-token");
        assertThat(savedLog.getReferer())
                .isEqualTo("[REFERER OMITTED]");
        assertThat(savedLog.getRequestBody())
                .contains("[REDACTED]")
                .doesNotContain("330123456789012345", "secret-password");
        assertThat(savedLog.getAuditAction()).isEqualTo("VIEW_IMAGE");
        assertThat(savedLog.getAuditTarget()).isEqualTo("[REDACTED]");
        assertThat(savedLog.toString())
                .doesNotContain("secret-password", "secret-token", "secret-ticket");
    }

    @Test
    void directoryRoutingAuditRecordsOnlyRegisteredKeyNotRules() throws Exception {
        String body = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of(
                "value", "[{\"type\":\"exact\",\"value\":\"2026.06.05\",\"node\":\"ba03\"}]"));
        Log savedLog = captureSavedLog(jsonRequest("PUT", "/api/v1/settings/imageDirectoryRoutingRules", body));
        assertThat(savedLog.getAuditAction()).isEqualTo("SETTING_UPDATE");
        assertThat(savedLog.getAuditTarget()).isEqualTo("imageDirectoryRoutingRules");
        assertThat(savedLog.getAuditDescription()).contains("1 项敏感参数");
        assertThat(savedLog.getRequestBody()).doesNotContain("2026.06.05", "ba03");
    }

    @Test
    void auditsSensitiveRuntimeSettingChangesFromBatchPut() throws Exception {
        Log savedLog = captureSavedLog(jsonRequest(
                "PUT",
                "/api/v1/settings",
                "{\"loginMaxAttempts\":\"20\",\"accessLogRetentionDays\":\"30\"}"));

        assertThat(savedLog.getAuditAction()).isEqualTo("SETTING_UPDATE");
        assertThat(savedLog.getAuditTarget()).isEqualTo("accessLogRetentionDays,loginMaxAttempts");
        assertThat(savedLog.getAuditDescription())
                .contains("2 项敏感参数")
                .contains("loginMaxAttempts");
    }

    @Test
    void auditsSingleSettingUpdateWithPathKey() throws Exception {
        Log savedLog = captureSavedLog(jsonRequest(
                "PUT", "/api/v1/settings/sessionExpireMinutes", "{\"value\":\"120\"}"));

        assertThat(savedLog.getAuditAction()).isEqualTo("SETTING_UPDATE");
        assertThat(savedLog.getAuditTarget()).isEqualTo("sessionExpireMinutes");
    }

    @Test
    void auditsSingleSettingDelete() throws Exception {
        Log savedLog = captureSavedLog(
                new MockHttpServletRequest("DELETE", "/api/v1/settings/sessionExpireMinutes"));

        assertThat(savedLog.getAuditAction()).isEqualTo("SETTING_DELETE");
        assertThat(savedLog.getAuditTarget()).isEqualTo("sessionExpireMinutes");
    }

    @Test
    void auditsNonSensitiveRegisteredSettingWithoutSensitiveCount() throws Exception {
        Log savedLog = captureSavedLog(jsonRequest(
                "PUT", "/api/v1/settings", "{\"accessLogCleanupBatchSize\":\"1000\"}"));

        assertThat(savedLog.getAuditAction()).isEqualTo("SETTING_UPDATE");
        assertThat(savedLog.getAuditTarget()).isEqualTo("accessLogCleanupBatchSize");
        assertThat(savedLog.getAuditDescription())
                .startsWith("修改运行参数: ")
                .doesNotContain("敏感");
    }

    @Test
    void doesNotAuditUnregisteredSettingKeys() throws Exception {
        // adminAppSettings 是前端同步的界面外观键，未在注册表中登记，不应写满审计表。
        Log savedLog = captureSavedLog(jsonRequest(
                "PUT", "/api/v1/settings", "{\"adminAppSettings\":\"{\\\"app\\\":{}}\"}"));

        assertThat(savedLog.getAuditAction()).isNull();
        assertThat(savedLog.getAuditTarget()).isNull();
    }

    @Test
    void doesNotAuditSettingReads() throws Exception {
        Log savedLog = captureSavedLog(new MockHttpServletRequest("GET", "/api/v1/settings"));

        assertThat(savedLog.getAuditAction()).isNull();
    }

    @Test
    void doesNotAuditNestedSettingsSubPathAsSettingKey() throws Exception {
        Log savedLog = captureSavedLog(
                new MockHttpServletRequest("PUT", "/api/v1/settings/unknown/nested"));

        assertThat(savedLog.getAuditAction()).isNull();
    }

    @Test
    void doesNotAuditMalformedSettingsBody() throws Exception {
        Log savedLog = captureSavedLog(jsonRequest("PUT", "/api/v1/settings", "not-json"));

        assertThat(savedLog.getAuditAction()).isNull();
    }

    @Test
    void hashesIdCardQueryParameter() throws Exception {
        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/api/v1/search/archive-cases");
        request.setQueryString("idCard=330961199001011234&page=1&id=synthetic-link");

        Log savedLog = captureSavedLog(request);

        assertThat(savedLog.getQueryString())
                .startsWith("idCard=%5BREDACTED%5D")
                .contains("page=1")
                .doesNotContain("330961199001011234", "synthetic-link");
    }

    @Test
    void masksIdCardPathVariableUsingHandlerMappingMetadata() throws Exception {
        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/api/v1/search/getBAHByID/330961199001011234");
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE,
                Map.of("idCard", "330961199001011234"));

        Log savedLog = captureSavedLog(request);

        assertThat(savedLog.getRequestUri())
                .isEqualTo("UNKNOWN")
                .doesNotContain("330961199001011234");
    }

    @Test
    void masksIdCardShapedPathSegmentWhenHandlerMappingIsUnavailable() throws Exception {
        // 路径未匹配到处理器时没有路径变量属性，此时靠身份证形态兜底。
        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/api/v1/search/getBAHByID/33096119900101123X");

        Log savedLog = captureSavedLog(request);

        assertThat(savedLog.getRequestUri()).doesNotContain("33096119900101123X");
    }

    @Test
    void omitsUnmappedPathsRatherThanGuessingWhichNumericSegmentsAreSensitive() throws Exception {
        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/api/v1/img/image/00789508/605746/24.04.30/0072.jpg");

        Log savedLog = captureSavedLog(request);

        assertThat(savedLog.getRequestUri())
                .isEqualTo("UNKNOWN");
    }

    @Test
    void ignoresClientSuppliedIdentityHeadersForMdc() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/scans/42");
        request.addHeader("X-User-Id", "forged-admin");
        request.addHeader("X-User-Role", "ADMIN");
        MockHttpServletResponse response = new MockHttpServletResponse();

        interceptor.preHandle(request, response, new Object());

        assertThat(MDC.get(LogInterceptor.MDC_USER_ID)).isNull();
        assertThat(MDC.get(LogInterceptor.MDC_USER_ROLE)).isNull();
    }

    @Test
    void bindsAuthenticatedSessionToMdc() {
        AuthSession session = new AuthSession();
        session.setUsername("doctor.test");
        session.setRoleCode("DOCTOR");

        LogInterceptor.bindAuthenticatedUser(session);

        assertThat(MDC.get(LogInterceptor.MDC_USER_ID)).isEqualTo("doctor.test");
        assertThat(MDC.get(LogInterceptor.MDC_USER_ROLE)).isEqualTo("DOCTOR");
    }

    @Test
    void ignoresNullSessionWhenBindingMdc() {
        LogInterceptor.bindAuthenticatedUser(null);

        assertThat(MDC.get(LogInterceptor.MDC_USER_ID)).isNull();
        assertThat(MDC.get(LogInterceptor.MDC_USER_ROLE)).isNull();
    }

    @Test
    void patientEditUsesTrustedTemplateAndOnlyProtectedRecordReference() throws Exception {
        var request = new MockHttpServletRequest("PUT", "/api/v1/patients/987654");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/patients/{id}");
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("id","987654"));
        var session = new AuthSession();
        session.setUsername("operator-a");
        request.setAttribute("AUTH_SESSION", session);
        request.addHeader("X-User-Id", "forged");
        var log = captureSavedLog(request);
        assertThat(log.getAuditAction()).isEqualTo("PATIENT_EDIT");
        assertThat(log.getUsername()).isEqualTo("operator-a");
        assertThat(log.getAuditTarget()).isNotBlank().doesNotContain("987654");
        assertThat(log.toString()).doesNotContain("forged", "987654");
    }

    @Test
    void unknownTemplateAndMetricsAreNotUserActions() throws Exception {
        var request = new MockHttpServletRequest("PUT", "/api/v1/patients/9999");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/response-metrics/frontend/batch");
        assertThat(captureSavedLog(request).getAuditAction()).isNull();
    }

    @Test
    void rejectedLoginNeverAttributesAFormValueToAnAccount() throws Exception {
        var request = jsonRequest("POST", "/api/v1/auth/login", "{\"username\":\"unverified\",\"password\":\"fictional\"}");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/auth/login");
        var log = captureSavedLog(request);
        assertThat(log.getAuditAction()).isEqualTo("LOGIN");
        assertThat(log.getUsername()).isNull();
        assertThat(log.toString()).doesNotContain("unverified", "fictional");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "POST, auth/users, USER_CREATED, new-user",
            "POST, auth/users/fixture-user/password/reset, USER_PASSWORD_RESET, fixture-user",
            "DELETE, auth/users/fixture-user, USER_DISABLED, fixture-user",
            "PUT, auth/users/fixture-user, USER_UPDATED, fixture-user",
            "GET, auth/users, LIST_USERS, all",
            "PUT, auth/roles/fixture-role, UPDATE_ROLE, fixture-role",
            "GET, auth/roles, LIST_ROLES, all",
            "POST, auth/password/required-change, USER_FIRST_PASSWORD_CHANGED, fixture-reader",
            "PUT, auth/password/edit, USER_PASSWORD_CHANGED, fixture-reader",
            "DELETE, oss/object/fixture-object, DELETE_OSS_OBJECT, fixture-object",
            "POST, oss/upload, OSS_UPLOAD, /api/v1/oss/upload",
            "GET, img/oss-image/fixture-image, VIEW_OSS_IMAGE, fixture-image",
            "GET, img/image/fixture-image/1, VIEW_IMAGE, fixture-image",
            "GET, img/download/fixture-entry, DOWNLOAD, fixture-entry",
            "GET, img/fixture-entry, LIST, fixture-entry"
    })
    void auditClassifiesOperationsWithoutPersistingUntrustedValues(
            String method, String path, String action, String target) throws Exception {
        var request = jsonRequest(method, "/api/v1/" + path, "{\"password\":\"fixture-untrusted\"}");
        var actor = new AuthSession();
        actor.setId(27L);
        actor.setUsername("fixture-reader");
        request.setAttribute("AUTH_SESSION", actor);
        var saved = captureSavedLog(request);
        assertThat(saved.getAuditAction()).isEqualTo(action);
        assertThat(saved.getAuditDescription()).isNotBlank();
        assertThat(saved.getAuditTarget()).isEqualTo(
                com.weepwood.imgapi.utils.AuditPayloadSanitizer.protectedTarget(target)).isNotEqualTo(target);
        assertThat(saved.toString()).doesNotContain("fixture-untrusted");
    }

    private Log captureSavedLog(HttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        interceptor.preHandle(request, response, new Object());
        interceptor.afterCompletion(request, response, new Object(), null);

        var logCaptor = org.mockito.ArgumentCaptor.forClass(Log.class);
        verify(asyncLogService).saveLogAsync(logCaptor.capture());
        return logCaptor.getValue();
    }

    private ContentCachingRequestWrapper jsonRequest(String method, String uri, String body)
            throws Exception {
        MockHttpServletRequest rawRequest = new MockHttpServletRequest(method, uri);
        rawRequest.setContentType("application/json");
        rawRequest.setContent(body.getBytes(StandardCharsets.UTF_8));
        ContentCachingRequestWrapper request = new ContentCachingRequestWrapper(rawRequest, 16384);
        request.getInputStream().readAllBytes();
        return request;
    }
}
