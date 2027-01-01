package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.controller.DataQualityController;
import com.weepwood.imgapi.service.DataQualityService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DataQualityControllerTest {

    @Mock
    private DataQualityService dataQualityService;

    @InjectMocks
    private DataQualityController controller;

    @Test
    void patientBearingPreviewRequiresBothPermissions() throws Exception {
        var authorization = new com.weepwood.imgapi.interceptors.AuthorizationInterceptor();
        var handler = new org.springframework.web.method.HandlerMethod(controller,
                DataQualityController.class.getMethod("repairPreview", long.class));
        String path = "/api/v1/system/data-quality/issues/9/repair-preview";
        var anonymous = new org.springframework.mock.web.MockHttpServletResponse();
        assertThat(authorization.preHandle(new org.springframework.mock.web.MockHttpServletRequest("GET", path),
                anonymous, handler)).isFalse();
        assertThat(anonymous.getStatus()).isEqualTo(401);
        for (var permissions : List.of(List.<String>of(), List.of("system:read"),
                List.of("record:read"), List.of("system:manage"))) {
            var request = new org.springframework.mock.web.MockHttpServletRequest("GET", path);
            var session = new com.weepwood.imgapi.common.AuthSession();
            session.setPermissions(permissions);
            request.setAttribute(com.weepwood.imgapi.interceptors.AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, session);
            var response = new org.springframework.mock.web.MockHttpServletResponse();
            assertThat(authorization.preHandle(request, response, handler)).isFalse();
            assertThat(response.getStatus()).isEqualTo(403);
        }
        var request = new org.springframework.mock.web.MockHttpServletRequest("GET", path);
        var session = new com.weepwood.imgapi.common.AuthSession();
        session.setPermissions(List.of("system:read", "record:read"));
        request.setAttribute(com.weepwood.imgapi.interceptors.AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, session);
        assertThat(authorization.preHandle(request, new org.springframework.mock.web.MockHttpServletResponse(), handler)).isTrue();
        session.setPermissions(List.of("system:manage", "record:manage"));
        assertThat(authorization.preHandle(request, new org.springframework.mock.web.MockHttpServletResponse(), handler)).isTrue();
        org.mockito.Mockito.verifyNoInteractions(dataQualityService);
    }

    @Test
    void rawQualitySamplesAndDetailRequireRecordRead() throws Exception {
        var auth = new com.weepwood.imgapi.interceptors.AuthorizationInterceptor();
        var handlers = List.of(
                new org.springframework.web.method.HandlerMethod(controller, DataQualityController.class.getMethod("issues", int.class, Long.class)),
                new org.springframework.web.method.HandlerMethod(controller, DataQualityController.class.getMethod("issue", long.class)));
        for (var handler : handlers) {
            for (var permissions : List.of(List.of("system:read"), List.of("record:read"), List.of("system:manage"))) {
                var request = new org.springframework.mock.web.MockHttpServletRequest("GET", "/api/v1/system/data-quality/issues");
                var session = new com.weepwood.imgapi.common.AuthSession();
                session.setPermissions(permissions);
                request.setAttribute(com.weepwood.imgapi.interceptors.AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, session);
                var response = new org.springframework.mock.web.MockHttpServletResponse();
                assertThat(auth.preHandle(request, response, handler)).isFalse();
                assertThat(response.getStatus()).isEqualTo(403);
                session.setPermissions(List.of("system:read", "record:read"));
                assertThat(auth.preHandle(request, new org.springframework.mock.web.MockHttpServletResponse(), handler)).isTrue();
            }
        }
        org.mockito.Mockito.verifyNoInteractions(dataQualityService);
    }

    @Test
    void managedRunMutationsRequireManageAndUseAuthenticatedActor() throws Exception {
        var authorization = new com.weepwood.imgapi.interceptors.AuthorizationInterceptor();
        var session = new com.weepwood.imgapi.common.AuthSession();
        session.setId(17L);
        session.setPermissions(List.of("system:read"));
        for (var handler : List.of(
                new org.springframework.web.method.HandlerMethod(controller, DataQualityController.class.getMethod("submit")),
                new org.springframework.web.method.HandlerMethod(controller, DataQualityController.class.getMethod("cancel", long.class)))) {
            var request = new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/v1/system/data-quality/runs");
            request.setAttribute(com.weepwood.imgapi.interceptors.AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, session);
            var response = new org.springframework.mock.web.MockHttpServletResponse();
            session.setPermissions(List.of("system:read"));
            assertThat(authorization.preHandle(request, response, handler)).isFalse();
            assertThat(response.getStatus()).isEqualTo(403);
            session.setPermissions(List.of("system:manage"));
            assertThat(authorization.preHandle(request, new org.springframework.mock.web.MockHttpServletResponse(), handler)).isTrue();
        }
        org.assertj.core.api.Assertions.assertThatThrownBy(controller::submit)
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
        var summary = Map.<String, Object>of("latestRun", Map.of("id", 9L, "status", "PENDING"));
        when(dataQualityService.submitRun("manual", 17L)).thenReturn(summary);
        when(dataQualityService.cancelRun(9L, 17L)).thenReturn(summary);
        when(dataQualityService.getRun(9L)).thenReturn(summary);
        try {
            com.weepwood.imgapi.utils.AuthContext.setCurrentUser(session);
            assertThat(controller.submit().getData()).isEqualTo(summary);
            assertThat(controller.cancel(9L).getData()).isEqualTo(summary);
            assertThat(controller.runStatus(9L).getData()).isEqualTo(summary);
        } finally {
            com.weepwood.imgapi.utils.AuthContext.clear();
        }
        verify(dataQualityService).submitRun("manual", 17L);
        verify(dataQualityService).cancelRun(9L, 17L);
    }

    @Test
    void summaryReturnsServicePayload() {
        Map<String, Object> summary = Map.of("running", false, "enabled", true);
        when(dataQualityService.getSummary()).thenReturn(summary);

        Result<Map<String, Object>> result = controller.summary();

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getMessage()).isEqualTo("获取数据质量摘要成功");
        assertThat(result.getData()).isSameAs(summary);
        verify(dataQualityService).getSummary();
    }

    @Test
    void issuesForwardsRequestedLimit() {
        List<Map<String, Object>> issues = List.of(Map.of("check_code", "SCAN_CODE_BLANK"));
        when(dataQualityService.getIssues(25)).thenReturn(issues);

        Result<List<Map<String, Object>>> result = controller.issues(25, null);

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getMessage()).isEqualTo("获取数据质量异常成功");
        assertThat(result.getData()).isSameAs(issues);
        verify(dataQualityService).getIssues(25);
    }

    @Test
    void issueReturnsSelectedIssue() {
        Map<String, Object> issue = Map.of("id", 9L, "checkCode", "SCAN_ARCHIVE_LINK_MISSING_ESTIMATED");
        when(dataQualityService.getIssue(9L)).thenReturn(issue);

        Result<Map<String, Object>> result = controller.issue(9L);

        assertThat(result.getData()).isSameAs(issue);
        verify(dataQualityService).getIssue(9L);
    }

    @Test
    void repairPreviewIsReadOnly() {
        Map<String, Object> preview = Map.of("readOnly", true, "canApply", false);
        when(dataQualityService.previewRepair(9L)).thenReturn(preview);

        Result<Map<String, Object>> result = controller.repairPreview(9L);

        assertThat(result.getData()).isSameAs(preview);
        verify(dataQualityService).previewRepair(9L);
    }

    @Test
    void runUsesManualTriggerAndReturnsSummary() {
        Map<String, Object> summary = Map.of("latestRun", Map.of("status", "SUCCESS"));
        when(dataQualityService.runChecks("manual")).thenReturn(summary);

        Result<Map<String, Object>> result = controller.run();

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getMessage()).isEqualTo("数据质量检查完成");
        assertThat(result.getData()).isSameAs(summary);
        verify(dataQualityService).runChecks("manual");
    }

    @Test
    void runConvertsConcurrentExecutionFailureToBusinessResult() {
        when(dataQualityService.runChecks("manual"))
                .thenThrow(new IllegalStateException("数据质量检查正在运行，请稍后重试"));

        Result<Map<String, Object>> result = controller.run();

        assertThat(result.getCode()).isEqualTo(400);
        assertThat(result.getMessage()).isEqualTo("数据质量检查正在运行，请稍后重试");
        assertThat(result.getData()).isNull();
    }
}
