package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.audit.UserOperation;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.controller.UserOperationAuditController;
import com.weepwood.imgapi.dto.resp.DataExchangeImportResult;
import com.weepwood.imgapi.dto.resp.UserOperationReport;
import com.weepwood.imgapi.entity.Log;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.handler.ResultHttpStatusAdvice;
import com.weepwood.imgapi.interceptors.AuthorizationInterceptor;
import com.weepwood.imgapi.mapper.LogMapper;
import com.weepwood.imgapi.service.UserOperationAuditService;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class UserOperationAuditTest {
    private final LogMapper mapper = mock(LogMapper.class);
    private final UserOperationAuditService service = new UserOperationAuditService(mapper);

    @Test
    void everyAuditTemplateMatchesAnActualSpringMethodAndPath() throws Exception {
        var existing = new java.util.HashSet<String>();
        var parser = new RequestMappingHandlerMapping() {
            void collect(Class<?> controller) {
                for (var method : controller.getDeclaredMethods()) {
                    var mapping = getMappingForMethod(method, controller);
                    if (mapping == null) continue;
                    for (var verb : mapping.getMethodsCondition().getMethods()) {
                        for (var path : mapping.getPatternValues()) existing.add(verb.name() + " " + path);
                    }
                }
            }
        };
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        for (var bean : scanner.findCandidateComponents("com.weepwood.imgapi.controller")) {
            parser.collect(Class.forName(bean.getBeanClassName(), false, getClass().getClassLoader()));
        }
        var covered = UserOperation.ROUTES.stream().map(r -> r.method() + " " + r.template()).toList();
        assertThat(covered).doesNotHaveDuplicates().isSubsetOf(existing);
        assertThat(covered).contains("GET /api/v1/data-exchange/patients/export/csv",
                "POST /api/v1/data-exchange/patients/export/csv", "POST /api/v1/classification/rule-sets/{version}/publish",
                "POST /api/v1/ocr/batches/{id}/rollback/v2", "POST /api/v1/operations/access-log-partition/maintain",
                "POST /api/v1/operations/permission-matrix/snapshots", "GET /api/v1/logs/{id}")
                .doesNotContain("GET /api/v1/auth/me", "GET /api/v1/logs/search", "POST /api/v1/response-metrics/frontend/batch");
    }

    @Test
    void batchTransitionsNeverCopyUnrecognizedParametersIntoDescriptions() {
        for (String value : List.of("PAUSE", "RESUME", "CANCEL", "private-path")) {
            var request = new MockHttpServletRequest();
            request.setAttribute(org.springframework.web.servlet.HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE,
                    java.util.Map.of("operation", value));
            var log = new Log();
            log.setMethod("POST");
            log.setEndpointTemplate("/api/v1/system/data-relations/census/scan/{id}/transition/{operation}");
            UserOperation.annotate(request, log);
            assertThat(log.getAuditAction()).isEqualTo("CENSUS_TRANSITION");
            assertThat(log.getAuditDescription()).isEqualTo(switch (value) {
                case "PAUSE" -> "请求暂停";
                case "RESUME" -> "请求恢复";
                case "CANCEL" -> "请求取消";
                default -> "调整普查任务状态";
            });
        }
    }

    @Test
    void authorizationAndCacheControlsAndNoRawDetails() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new UserOperationAuditController(service))
                .addInterceptors(new AuthorizationInterceptor()).build();
        var user = new AuthSession();
        user.setRoleCode("DOCTOR");
        user.setPermissions(List.of("record:read"));
        String path = "/api/v1/logs/audit/operations";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).requestAttr("AUTH_SESSION",user)).andExpect(status().isForbidden());
        mvc.perform(get(path+"/watch").requestAttr("AUTH_SESSION",user)).andExpect(status().isForbidden());
        verifyNoInteractions(mapper);
        user.setPermissions(List.of("log:read"));
        mvc.perform(get(path).requestAttr("AUTH_SESSION",user)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store, max-age=0"))
                .andExpect(jsonPath("$.data.labels.LOGIN").value("登录"))
                .andExpect(jsonPath("$.data.rows").isEmpty())
                .andExpect(jsonPath("$.data.analysis.days").isArray())
                .andExpect(jsonPath("$.data.alerts.items").isArray());
        mvc.perform(get(path+"/watch").requestAttr("AUTH_SESSION",user)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store, max-age=0"))
                .andExpect(jsonPath("$.data.count").value(0))
                .andExpect(jsonPath("$.data.items").doesNotExist());
    }

    @Test
    void refusesInvalidRangesUnknownActionsOrPartialCursorsBeforeQuery() {
        var time = LocalDateTime.parse("2026-06-01T00:00:00");
        assertThatThrownBy(() -> service.query(time,null,null,null,null,null,null)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.query(time,time.plusDays(7),null,null,null,null,null)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.query(time,time.minusSeconds(1),null,null,null,null,null)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.query(time,time,null,"INVALID",null,null,null)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.query(time,time,null,null,"SUCCESS",null,null)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.query(time,time,null,null,null,time,null)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.query(time,time,null,null,null,time.plusSeconds(1),3L)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.query(time,time,null,null,null,time,0L)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(mapper);
    }

    @Test
    void onlyStructuredStatisticsCountsCanBeReadBackAlongsideHistoricalSummaries() {
        var time = LocalDateTime.parse("2026-06-01T00:00:00");
        String old = "正式导入 新增 0 更新 1 重复 0";
        String current = "正式导入 新增 0 匹配 1 变化 0 重复 0";
        when(mapper.operationSummary(any())).thenReturn(List.of(
                new UserOperationReport.Aggregate("action", "STATISTICS_IMPORT", 3, 0, 0, 0, 0, 0)));
        when(mapper.operationRows(any(), anyInt())).thenReturn(List.of(old, current, current + " synthetic.csv")
                .stream().map(text -> new UserOperationReport.Source(1L, time, "synthetic", null, null,
                        "STATISTICS_IMPORT", "RETURNED", "200", null, text, false)).toList());
        assertThat(service.query(time, time.plusHours(1), null, "STATISTICS_IMPORT", null, null, null).rows())
                .extracting(UserOperationReport.Row::note).containsExactly(old, current, null);
    }

    @Test
    void distinguishesPrecheckRejectedImportAndCommittedCountsWithoutRawFilename() {
        for (boolean preview : List.of(true,false)) {
            for (boolean allowed : List.of(true,false)) {
                var request = new MockHttpServletRequest("POST", "/api/v1/data-exchange/scan/import");
                var dto = new DataExchangeImportResult("scan", "synthetic-sensitive.csv", "UTF-8", preview,
                        allowed, 4, 3, 2, 1, 1, allowed ? 0 : 1, false, List.of(), null, null);
                new ResultHttpStatusAdvice().beforeBodyWrite(Result.success(dto), null, MediaType.APPLICATION_JSON, null,
                        new ServletServerHttpRequest(request),new ServletServerHttpResponse(new MockHttpServletResponse()));
                var log = new Log();
                log.setEndpointTemplate(request.getRequestURI());
                log.setMethod("POST");
                UserOperation.annotate(request, log);
                assertThat(log.getAuditAction()).isEqualTo("SCAN_IMPORT");
                assertThat(log.getAuditDescription()).isEqualTo(preview ? (allowed ? "预校验通过" : "预校验未通过")
                        : (allowed ? "正式导入 新增 2 更新 1 重复 1" : "正式导入未通过"));
                assertThat(log.toString()).doesNotContain("synthetic-sensitive");
            }
        }
    }
}
