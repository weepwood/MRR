package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.controller.DocumentationController;
import com.weepwood.imgapi.service.DocumentationAccessService;
import com.weepwood.imgapi.service.DocumentationAccessService.AccessDecision;
import com.weepwood.imgapi.utils.AuthContext;
import jakarta.servlet.http.Cookie;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class DocumentationControllerTest {
    private final DocumentationAccessService access = spy(new DocumentationAccessService());
    private final DocumentationController controller = new DocumentationController(access);
    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/docs/");
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @AfterEach
    void clear() {
        AuthContext.clear();
    }

    private AuthSession login() {
        AuthSession actor = new AuthSession();
        actor.setUsername("synthetic-reader");
        actor.setStatus("active");
        AuthContext.setCurrentUser(actor);
        return actor;
    }

    @ParameterizedTest
    @CsvSource({"false,false,false", "true,false,true", "false,true,true"})
    void sessionIsShortLivedAndOnlyCookieContainsToken(boolean tls, boolean proxy, boolean secure) {
        var user = login();
        request.setSecure(tls);
        if (proxy) request.addHeader("X-Forwarded-Proto", "HTTPS");
        doReturn("fixture-session").when(access).issueToken(user);
        var result = controller.createSession(Map.of("target", "docs/overview?ignore=discard"), request, response);
        assertThat(result.getData()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "target", "/docs/overview", "expiresIn", 1800L));
        String cookie = response.getHeader("Set-Cookie");
        assertThat(cookie).contains("MRR_DOCS_ACCESS=fixture-session", "HttpOnly", "Path=/", "SameSite=Strict", "Max-Age=1800");
        assertThat(cookie.contains("Secure")).isEqualTo(secure);
    }

    @Test
    void refusalsDoNotIssueCookiesOrTokens() {
        assertThat(controller.createSession(null, request, response).getCode()).isEqualTo(401);
        login();
        assertThat(controller.createSession(Map.of("target", "/docs/internal/"), request, response).getCode()).isEqualTo(403);
        assertThat(controller.createSession(Map.of("target", "/docs-private"), request, response).getCode()).isEqualTo(400);
        verify(access, never()).issueToken(any());
        assertThat(response.getHeaders("Set-Cookie")).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"ALLOWED,204", "FORBIDDEN,403", "UNAUTHORIZED,401", "INVALID_TARGET,401"})
    void gatewayReturnsOnlyStatusAndForwardsNormalizedTarget(AccessDecision decision, int status) {
        request.setCookies(new Cookie(DocumentationAccessService.COOKIE_NAME, "fixture-session"));
        doReturn(decision).when(access).authorizeToken("fixture-session", "/docs/internal/");
        var result = controller.checkAccess(request, "/docs/internal/?discard");
        verify(access).authorizeToken("fixture-session", "/docs/internal/");
        assertThat(result.getStatusCode().value()).isEqualTo(status);
        assertThat(result.getBody()).isNull();
        assertThat(controller.checkAccess(new MockHttpServletRequest("GET", "/docs/"), null)
                .getStatusCode().value()).isEqualTo(401);
    }
}
