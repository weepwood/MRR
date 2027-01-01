package com.weepwood.imgapi.interceptors;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.controller.ImageContentController;
import com.weepwood.imgapi.service.ImageContentService;
import com.weepwood.imgapi.service.AsyncLogService;
import com.weepwood.imgapi.entity.Log;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import com.weepwood.imgapi.utils.AuthContext;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import com.weepwood.imgapi.config.FilterConfig;
import com.weepwood.imgapi.controller.SearchController;
import com.weepwood.imgapi.security.ApiRateLimiter;
import com.weepwood.imgapi.service.SearchService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.HandlerMapping;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SensitiveRoutePrivacyTest {
    @Test
    void thumbnailGatewayChecksEachReadIncludingRevocationAndMissingImage() throws Exception {
        var images = mock(ImageContentService.class);
        var audit = mock(AsyncLogService.class);
        var log = new LogInterceptor(audit, new io.micrometer.core.instrument.simple.SimpleMeterRegistry(),
                mock(com.weepwood.imgapi.setting.SettingRegistry.class));
        var mvc = MockMvcBuilders.standaloneSetup(new ImageContentController(images))
                .setControllerAdvice(new com.weepwood.imgapi.handler.GlobalExceptionHandler())
                .addFilters(new FilterConfig().externalArchivePrivacyFilter().getFilter())
                .addInterceptors(log, new AuthorizationInterceptor()).build();
        String path = "/api/v1/img/content/432198";
        String attr = AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE;
        var user = new AuthSession();
        user.setPermissions(List.of("record:read"));
        when(images.open(432198)).thenReturn(new ImageContentService.ImageContent(
                new java.io.ByteArrayInputStream(new byte[]{1,2}), "preview.jpg", MediaType.IMAGE_JPEG, 2L, "SYNTHETIC-CASE"))
                .thenThrow(new com.weepwood.imgapi.exception.BusinessException(404, "影像不存在"));
        var denied = mvc.perform(get(path)).andExpect(status().isUnauthorized()).andReturn();
        verifyNoInteractions(images);
        var started = mvc.perform(get(path).requestAttr(attr, user)).andReturn();
        var ok = mvc.perform(asyncDispatch(started)).andExpect(status().isOk()).andReturn();
        assertThat(ok.getResponse().getContentAsByteArray()).containsExactly(1,2);
        user.setPermissions(List.of());
        var revoked = mvc.perform(get(path).requestAttr(attr, user)).andExpect(status().isForbidden()).andReturn();
        verify(images).open(432198);
        user.setPermissions(List.of("record:read"));
        var missing = mvc.perform(get(path).requestAttr(attr, user)).andExpect(status().isNotFound()).andReturn();
        var saved = org.mockito.ArgumentCaptor.forClass(Log.class);
        verify(audit, org.mockito.Mockito.times(4)).saveLogAsync(saved.capture());
        var responses = List.of(denied, ok, revoked, missing);
        for (int i = 0; i < responses.size(); i++) {
            var response = responses.get(i).getResponse();
            assertThat(response.getHeader("Cache-Control")).contains("no-store");
            assertThat(response.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
            assertThat(response.getContentAsString()).doesNotContain("432198", "SYNTHETIC-CASE", path);
            Log entry = saved.getAllValues().get(i);
            assertThat(entry.getRequestUri()).isEqualTo("/api/v1/img/content/{id}");
            assertThat(entry.getAuditAction()).isEqualTo("VIEW_IMAGE");
            assertThat(entry.getAuditTarget()).isNotBlank().doesNotContain("432198", "SYNTHETIC-CASE");
            assertThat(entry.getResponseStatus()).isEqualTo(String.valueOf(response.getStatus()));
            assertThat(entry.getRequestId()).isNotBlank().isEqualTo(response.getHeader("X-Request-Id"));
        }
    }

    @Test
    void archiveLinkCannotBeReplayedAfterSessionChange() throws Exception {
        var service = mock(SearchService.class);
        var controller = new SearchController(service);
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "secretKey", "synthetic-test-key");
        var session = new AuthSession();
        session.setId(42L);
        session.setPermissions(List.of("search:read"));
        var mvc = MockMvcBuilders.standaloneSetup(controller)
                .addFilters(new FilterConfig().externalArchivePrivacyFilter().getFilter())
                .addInterceptors(new AuthorizationInterceptor()).build();
        String path = "/api/v1/search/archive-cases";
        String attr = AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE;
        try {
            AuthContext.setCurrentUser(session, "a".repeat(64));
            String body = "{\"idCard\":\"000000000000000000\"}";
            var issued = mvc.perform(post(path).requestAttr(attr, session)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(header().string("Cache-Control", "private, no-store"))
                    .andExpect(jsonPath("$.data.token").isNotEmpty())
                    .andReturn().getResponse().getContentAsString();
            assertThat(issued).doesNotContain("000000000000000000", "a".repeat(64));
            String token = com.jayway.jsonpath.JsonPath.read(issued, "$.data.token");
            mvc.perform(get(path).param("id", token).requestAttr(attr, session))
                    .andExpect(jsonPath("$.data.token").value(token))
                    .andExpect(header().string("Cache-Control", "private, no-store"));
            org.mockito.Mockito.clearInvocations(service);
            session.setId(43L);
            mvc.perform(get(path).param("id", token).requestAttr(attr, session))
                    .andExpect(jsonPath("$.code").value(400));
            session.setId(42L);
            session.setPasswordVersion(2);
            mvc.perform(get(path).param("id", token).requestAttr(attr, session))
                    .andExpect(jsonPath("$.code").value(400));
            session.setPasswordVersion(1);
            AuthContext.setCurrentUser(session);
            mvc.perform(post(path).requestAttr(attr, session)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(jsonPath("$.code").value(401));
            AuthContext.setCurrentUser(session, "b".repeat(64));
            mvc.perform(get(path).param("id", token).requestAttr(attr, session))
                    .andExpect(jsonPath("$.data").doesNotExist());
            AuthContext.setCurrentUser(session, "a".repeat(64));
            session.setPermissions(List.of());
            mvc.perform(get(path).param("id", token).requestAttr(attr, session))
                    .andExpect(status().isForbidden())
                    .andExpect(header().string("Referrer-Policy", "no-referrer"));
            verifyNoInteractions(service);
        } finally {
            AuthContext.clear();
        }
    }

    @Test
    void disabledLookupNeverLogsExternalIdentity() {
        var logger = (Logger) LoggerFactory.getLogger(SearchController.class);
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try {
            var service = mock(SearchService.class);
            var result = new SearchController(service).getBAHByEncryptIDLegacy("unused", "SYNTHETIC-CALLER", "unused");
            assertThat(result.getCode()).isEqualTo(410);
            verifyNoInteractions(service);
            assertThat(events.list).isNotEmpty().allSatisfy(event ->
                    assertThat(event.getFormattedMessage()).doesNotContain("SYNTHETIC-CALLER"));
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }

    @Test
    void searchRejectsMissingOrWrongPermissionBeforeLookupAndNeverCaches() throws Exception {
        var service = mock(SearchService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new SearchController(service))
                .addFilters(new FilterConfig().externalArchivePrivacyFilter().getFilter())
                .addInterceptors(new AuthorizationInterceptor()).build();
        var session = new AuthSession();
        session.setRoleCode("OPERATOR");
        session.setPermissions(List.of());
        String path = "/api/v1/search/getBAHByID";
        String body = "{\"idCard\":\"000000000000000000\"}";
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", "private, no-store"));
        mvc.perform(get(path + "/000000000000000000")
                        .requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, session))
                .andExpect(status().isForbidden())
                .andExpect(header().string("Referrer-Policy", "no-referrer"));
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)
                        .requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, session))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
        session.setPermissions(List.of("search:read"));
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)
                        .requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, session))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"));
        verify(service).getBAHByID("000000000000000000");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/img/*", "/api/v1/classification/*", "/api/v1/search/*", "/api/v1/archive-search-history/*", "/api/v1/auth/*", "/api/v1/operations/*",
            "/api/v1/logs", "/api/v1/logs/*", "/api/v1/system-errors", "/api/v1/system-errors/*",
            "/api/v1/ocr/*", "/api/v1/system/data-quality/*",
            "/api/v1/system/data-relations/census/scan/*"})
    void privacyHeadersApplyBeforeAuthorization(String pattern) throws Exception {
        var registration = new FilterConfig().externalArchivePrivacyFilter();
        assertThat(registration.getUrlPatterns()).contains(pattern);
        var response = new MockHttpServletResponse();
        registration.getFilter().doFilter(new MockHttpServletRequest(), response, (req, res) -> {
            assertThat(response.getHeader("Cache-Control")).contains("private", "no-store");
            assertThat(response.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
            response.setStatus(403);
        });
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void throttlingUsesClientAddressAndLogsOnlyRouteTemplate() throws Exception {
        var limiter = mock(ApiRateLimiter.class);
        var request = new MockHttpServletRequest("GET", "/api/v1/img/download/SYNTHETIC-FILE");
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Forwarded-For", "192.0.2.33");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/img/download/{file}");
        var response = new MockHttpServletResponse();
        var logger = (Logger) LoggerFactory.getLogger(RateLimitInterceptor.class);
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try {
            assertThat(new RateLimitInterceptor(limiter).preHandle(request, response, this)).isFalse();
            verify(limiter).tryAcquire("192.0.2.33");
            assertThat(response.getStatus()).isEqualTo(429);
            assertThat(events.list).singleElement().satisfies(event ->
                    assertThat(event.getFormattedMessage()).contains("/api/v1/img/download/{file}")
                            .doesNotContain("SYNTHETIC-FILE"));
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }
}
