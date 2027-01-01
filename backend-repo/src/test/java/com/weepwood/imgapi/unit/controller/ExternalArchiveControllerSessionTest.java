package com.weepwood.imgapi.unit.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.weepwood.imgapi.controller.ExternalArchiveController;
import com.weepwood.imgapi.dto.req.ExternalArchiveTicketRequest;
import com.weepwood.imgapi.dto.resp.ExternalArchiveCaseDTO;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.ExternalArchiveGrant;
import com.weepwood.imgapi.service.ArchiveExportService;
import com.weepwood.imgapi.service.ExternalArchiveAccessService;
import com.weepwood.imgapi.service.ImageContentService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ExternalArchiveControllerSessionTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ExternalArchiveAccessService access = mock(ExternalArchiveAccessService.class);
    private final ExternalArchiveController controller = new ExternalArchiveController(
            mapper, access, mock(ArchiveExportService.class), mock(ImageContentService.class));
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final ExternalArchiveGrant grant = new ExternalArchiveGrant(
            "client", "tester", false, System.currentTimeMillis() - 5000,
            List.of(new ExternalArchiveCaseDTO()), List.of(new ExternalArchiveGrant.Binding(1, 2, "internal", "A", "1")));

    @ParameterizedTest
    @ValueSource(strings = {" ", "{broken"})
    void invalidRequestNeverIssuesTicket(String body) {
        assertThatThrownBy(() -> controller.createTicket(null, null, null, null, body, request))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(400));
        verifyNoInteractions(access);
    }

    @Test
    void signedBodyIsPassedUnmodifiedAndLaunchLinkUsesContextPath() {
        String path = "/demo/api/v1/integration/archive/tickets";
        String body = "{ \"externalUserId\": \"tester\" }";
        request.setContextPath("/demo");
        request.setMethod("POST");
        request.setRequestURI(path);
        when(access.createTicket(eq("client"), eq("time"), eq("nonce"), eq("signature"), eq("POST"),
                eq(path), eq(body), eq("127.0.0.1"), any(ExternalArchiveTicketRequest.class)))
                .thenReturn(new ExternalArchiveAccessService.IssuedTicket("single", grant, 30));
        var previous = RequestContextHolder.getRequestAttributes();
        try {
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
            var ticket = controller.createTicket("client", "time", "nonce", "signature", body, request).getData();
            assertThat(ticket.getLaunchUrl()).isEqualTo("http://localhost/demo/archive/external?ticket=single");
            assertThat(ticket.getExpiresIn()).isEqualTo(30);
            assertThat(ticket.getArchiveCount()).isOne();
        } finally {
            RequestContextHolder.setRequestAttributes(previous);
        }
    }

    @Test
    void exchangeLimitsCookieScopeAndDoesNotExposeTokenOrHistoryBindingsInBody() throws Exception {
        request.addHeader("X-Forwarded-Proto", "https");
        when(access.consumeTicket("single", "127.0.0.1"))
                .thenReturn(new ExternalArchiveAccessService.IssuedSession("cookie-only", grant, 60));
        var data = controller.exchangeTicket(Map.of("ticket", "single"), request, response).getData();
        assertThat(response.getHeader("Set-Cookie")).contains(ExternalArchiveAccessService.SESSION_COOKIE_NAME
                + "=cookie-only", "Path=/api/v1/external/archive", "Max-Age=60", "HttpOnly", "SameSite=Lax", "Secure");
        assertThat(response.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(data.isHistory()).isTrue();
        assertThat(data.isAllowDownload()).isFalse();
        assertThat(mapper.writeValueAsString(data)).doesNotContain("cookie-only", "internal");
    }

    @Test
    void missingTicketCannotCreateCookie() {
        when(access.consumeTicket(null, "127.0.0.1")).thenThrow(new BusinessException(403, "拒绝"));
        assertThatThrownBy(() -> controller.exchangeTicket(null, request, response)).isInstanceOf(BusinessException.class);
        assertThat(response.getHeader("Set-Cookie")).isNull();
    }

    @Test
    void contextAuditsBeforeReturningAndClampsExpiredTtl() {
        sessionCookie();
        when(access.requireSession("session")).thenReturn(grant);
        var data = controller.context(request).getData();
        assertThat(data.getExpiresIn()).isZero();
        assertThat(data.isHistory()).isTrue();
        var order = inOrder(access);
        order.verify(access).requireSession("session");
        order.verify(access).requireAuditIntent(grant, null, null, "SESSION_CONTEXT", null, "127.0.0.1");
        order.verify(access).recordContextOutcome(grant, "127.0.0.1", "trace");
    }

    @Test
    void missingSessionStopsBeforeAudit() {
        when(access.requireSession(null)).thenThrow(new BusinessException(401, "已失效"));
        assertThatThrownBy(() -> controller.context(request)).isInstanceOf(BusinessException.class);
        verify(access).requireSession(null);
        verifyNoMoreInteractions(access);
    }

    @Test
    void failedRevocationIsAuditedAndRetainsCookieForRetry() {
        sessionCookie();
        when(access.requireSession("session")).thenReturn(grant);
        doThrow(new IllegalStateException("private")).when(access).revokeSession("session");
        assertThatThrownBy(() -> controller.logout(request, response))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(503))
                .hasMessageNotContaining("private");
        assertThat(response.getHeader("Set-Cookie")).isNull();
        var order = inOrder(access);
        order.verify(access).auditRevocationIntent(grant, "127.0.0.1");
        order.verify(access).revokeSession("session");
        order.verify(access).recordAudit(grant, null, null, "SESSION_LOGOUT", null, "127.0.0.1",
                null, "trace", "FAILED", "REVOCATION_UNCONFIRMED");
    }

    @Test
    void expiredSessionStillClearsScopedCookie() {
        sessionCookie();
        request.setSecure(true);
        when(access.requireSession("session")).thenThrow(new BusinessException(401, "已失效"));
        controller.logout(request, response);
        verify(access).revokeSession("session");
        assertThat(response.getHeader("Set-Cookie")).contains("Max-Age=0", "Secure", "Path=/api/v1/external/archive");
    }

    private void sessionCookie() {
        request.setAttribute("requestId", "trace");
        request.setCookies(new Cookie("other", "ignore"), new Cookie(ExternalArchiveAccessService.SESSION_COOKIE_NAME, "session"));
    }
}
