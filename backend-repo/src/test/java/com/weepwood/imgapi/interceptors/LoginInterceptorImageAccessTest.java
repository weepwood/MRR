package com.weepwood.imgapi.interceptors;

import com.weepwood.imgapi.common.ArchiveDelivery;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.config.ImageDeliveryProperties;
import com.weepwood.imgapi.mapper.AuthUserMapper;
import com.weepwood.imgapi.security.ImageAccessCookieService;
import com.weepwood.imgapi.service.DeveloperApiAccessService;
import com.weepwood.imgapi.service.DeveloperModeService;
import com.weepwood.imgapi.utils.JwtUtil;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("LoginInterceptor 内容网关影像访问 Cookie 认证（ADR-0009）")
class LoginInterceptorImageAccessTest {

    private static final long USER_ID = 31L;

    @Mock private AuthUserMapper authUserMapper;
    @Mock private DeveloperModeService developerModeService;
    @Mock private DeveloperApiAccessService developerApiAccessService;

    private LoginInterceptor loginInterceptor;
    private String bearerToken;

    @BeforeEach
    void setUp() {
        JwtUtil.configure("login-image-access-test-secret-0123456789abcdef");
        ImageDeliveryProperties properties = new ImageDeliveryProperties();
        properties.setMode(ImageDeliveryProperties.Mode.GATEWAY);
        loginInterceptor = new LoginInterceptor(authUserMapper, developerModeService,
                developerApiAccessService, new ImageAccessCookieService(properties));

        AuthSession tokenUser = new AuthSession();
        tokenUser.setId(USER_ID);
        tokenUser.setUsername("synthetic.reader");
        tokenUser.setStatus("active");
        tokenUser.setPasswordVersion(2);
        bearerToken = JwtUtil.getToken(tokenUser);
    }

    @AfterEach
    void tearDown() {
        loginInterceptor.afterCompletion(null, null, null, null);
        org.slf4j.MDC.clear();
    }

    @Test
    void asyncHandoffClearsServletThreadWithoutRemovingRequestIdentity() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/img/content/42");
        var response = new MockHttpServletResponse();
        var session = new AuthSession();
        session.setId(USER_ID);
        request.setAttribute(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, session);
        com.weepwood.imgapi.utils.AuthContext.setCurrentUser(session);
        assertThat(loginInterceptor).isInstanceOf(org.springframework.web.servlet.AsyncHandlerInterceptor.class);
        ((org.springframework.web.servlet.AsyncHandlerInterceptor)(Object) loginInterceptor)
                .afterConcurrentHandlingStarted(request, response, new Object());
        assertThat(com.weepwood.imgapi.utils.AuthContext.getCurrentUser()).isNull();
        assertThat(request.getAttribute(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE)).isSameAs(session);
    }

    @Test
    @DisplayName("Bearer 认证的档案袋列表请求签发 Cookie，随后无 Token 的内容网关请求凭 Cookie 通过")
    void issuesCookieOnListRequestAndAcceptsItOnContentGateway() throws Exception {
        String cookie = issueCookie();

        when(authUserMapper.observeSession(eq(USER_ID), anyString())).thenReturn(user("active", 2));
        MockHttpServletRequest content = contentRequest(cookie);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(loginInterceptor.preHandle(content, response, new Object())).isTrue();
        AuthSession session = (AuthSession) content.getAttribute(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE);
        assertThat(session.getId()).isEqualTo(USER_ID);
        assertThat(session.getPermissions()).contains("record:read");
        assertThat(content.getAttribute(LoginInterceptor.ACCESS_MODE_ATTRIBUTE))
                .isEqualTo(ImageAccessCookieService.ACCESS_MODE);
        assertThat(response.getHeader(HttpHeaders.SET_COOKIE)).isNull();
        verify(developerModeService, never()).isArchiveLegacyRequestAllowed(content);
    }

    @Test
    @DisplayName("签发令牌已登出（撤销）后 Cookie 立即失效，撤销优先")
    void rejectsCookieOfRevokedToken() throws Exception {
        String cookie = issueCookie();
        var revoked = new AuthUserMapper.SessionState();
        revoked.setTokenRevoked(true);
        when(authUserMapper.observeSession(eq(USER_ID), anyString())).thenReturn(revoked);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(loginInterceptor.preHandle(contentRequest(cookie), response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("REVOKED_TOKEN");
    }

    @Test
    @DisplayName("密码变更或账号停用后 Cookie 失效")
    void rejectsCookieAfterPasswordChangeOrDisable() throws Exception {
        String cookie = issueCookie();

        when(authUserMapper.observeSession(eq(USER_ID), anyString())).thenReturn(user("active", 3));
        MockHttpServletResponse changed = new MockHttpServletResponse();
        assertThat(loginInterceptor.preHandle(contentRequest(cookie), changed, new Object())).isFalse();
        assertThat(changed.getContentAsString()).contains("AUTH_CREDENTIAL_CHANGED");

        when(authUserMapper.observeSession(eq(USER_ID), anyString())).thenReturn(user("disabled", 2));
        MockHttpServletResponse disabled = new MockHttpServletResponse();
        assertThat(loginInterceptor.preHandle(contentRequest(cookie), disabled, new Object())).isFalse();
        assertThat(disabled.getContentAsString()).contains("DISABLED_USER");
    }

    @Test
    @DisplayName("伪造 Cookie 在内存中被拒绝，不查询撤销表与用户表")
    void rejectsForgedCookieWithoutDatabaseAccess() throws Exception {
        String forged = "v1." + USER_ID + ".2." + "c".repeat(64) + ".9999999999.forged-signature";
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(loginInterceptor.preHandle(contentRequest(forged), response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("INVALID_IMAGE_ACCESS");
        verifyNoInteractions(authUserMapper);
    }

    @Test
    @DisplayName("Cookie 不能用于内容网关以外的接口")
    void ignoresCookieOutsideContentGateway() throws Exception {
        String cookie = issueCookie();
        MockHttpServletRequest other = new MockHttpServletRequest("GET", "/api/v1/statistics/dashboard");
        other.setCookies(new Cookie(ImageAccessCookieService.COOKIE_NAME, cookie));
        when(developerModeService.isArchiveLegacyRequestAllowed(other)).thenReturn(false);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(loginInterceptor.preHandle(other, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        verifyNoInteractions(authUserMapper);
    }

    @Test
    @DisplayName("直连模式下内容网关不接受 Cookie")
    void ignoresCookieWhenGatewayDisabled() throws Exception {
        String cookie = issueCookie();
        LoginInterceptor direct = new LoginInterceptor(authUserMapper, developerModeService,
                developerApiAccessService, ImageAccessCookieService.disabled());
        MockHttpServletRequest content = contentRequest(cookie);
        when(developerModeService.isArchiveLegacyRequestAllowed(content)).thenReturn(false);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(direct.preHandle(content, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        verifyNoInteractions(authUserMapper);
    }

    @Test
    @DisplayName("撤销状态存储故障时 fail-closed 返回 503")
    void failsClosedWhenRevocationStoreUnavailable() throws Exception {
        String cookie = issueCookie();
        when(authUserMapper.observeSession(eq(USER_ID), anyString()))
                .thenThrow(new DataAccessResourceFailureException("SYNTHETIC-PRIVATE-DATA"));
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(loginInterceptor.preHandle(contentRequest(cookie), response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentAsString()).doesNotContain("SYNTHETIC-PRIVATE-DATA");
        verify(authUserMapper).observeSession(eq(USER_ID), anyString());
    }

    private String issueCookie() throws Exception {
        when(authUserMapper.observeSession(eq(USER_ID), anyString())).thenReturn(user("active", 2));
        MockHttpServletRequest list = new MockHttpServletRequest("GET", "/api/v1/img/search");
        list.addHeader("Authorization", "Bearer " + bearerToken);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(loginInterceptor.preHandle(list, response, new Object())).isTrue();
        loginInterceptor.afterCompletion(list, response, new Object(), null);
        String header = response.getHeader(HttpHeaders.SET_COOKIE);
        assertThat(header).startsWith(ImageAccessCookieService.COOKIE_NAME + "=v1." + USER_ID + ".2.");
        org.mockito.Mockito.clearInvocations(authUserMapper);
        String pair = header.substring(0, header.indexOf(';'));
        return pair.substring(pair.indexOf('=') + 1);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"revoked", "password", "disabled", "missing",
            "permission", "reset", "unavailable", "renamed", "different", "unknown"})
    void imageAuthorizationIsRecheckedOffThreadBeforeBytes(String reason) throws Exception {
        var request = contentRequest(issueCookie());
        var user = user("active",2);
        when(authUserMapper.observeSession(eq(USER_ID),anyString())).thenReturn(user);
        var response = new MockHttpServletResponse();
        assertThat(loginInterceptor.preHandle(request,response,new Object())).isTrue();
        var check = ArchiveDelivery.capture(request,"record:read");
        loginInterceptor.afterConcurrentHandlingStarted(request,response,new Object());
        check.run();
        switch (reason) {
            case "revoked" -> user.setTokenRevoked(true);
            case "unknown" -> user.setTokenRevoked(null);
            case "password" -> user.setPasswordVersion(3);
            case "disabled" -> user.setStatus("disabled");
            case "permission" -> user.setPermissionsCsv("");
            case "reset" -> user.setMustChangePassword(true);
            case "renamed" -> user.setUsername("synthetic.other");
            case "different" -> user.setId(99L);
            case "missing" -> when(authUserMapper.observeSession(eq(USER_ID),anyString())).thenReturn(null);
            case "unavailable" -> when(authUserMapper.observeSession(eq(USER_ID),anyString()))
                    .thenThrow(new DataAccessResourceFailureException("synthetic"));
            default -> throw new AssertionError(reason);
        }
        var target = new java.io.ByteArrayOutputStream();
        var stream = ArchiveDelivery.checked(target,check);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> stream.write(42)).isInstanceOf(java.io.IOException.class);
        assertThat(target.size()).isZero();
    }

    @Test
    void bearerDownloadCannotRelyOnReadAloneOrLoseItsBinding() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/archive/export");
        var actor = user("active", 2);
        actor.setPermissionsCsv("record:read,record:download");
        when(authUserMapper.observeSession(eq(USER_ID), anyString())).thenReturn(actor);
        var content = new MockHttpServletRequest("GET", "/api/v1/export/download");
        content.addHeader("Authorization", "Bearer " + bearerToken);
        assertThat(loginInterceptor.preHandle(content, new MockHttpServletResponse(), new Object())).isTrue();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ArchiveDelivery.capture(request, "record:download"))
                .isInstanceOf(IllegalStateException.class);
        var check = ArchiveDelivery.capture(content, "record:download");
        check.run();
        actor.setPermissionsCsv("record:read");
        org.assertj.core.api.Assertions.assertThatThrownBy(check::run).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void oneLargeWriteCannotBypassRevocationOrAppendAZipTrailer() throws Exception {
        var target = new java.io.ByteArrayOutputStream();
        var checks = new java.util.concurrent.atomic.AtomicInteger();
        var stream = ArchiveDelivery.checked(target, () -> {
            if (checks.incrementAndGet() == 2) throw new IllegalStateException("revoked");
        });
        stream.write(1);
        stream.flush();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> stream.write(new byte[2*1024*1024]))
                .isInstanceOf(java.io.IOException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> stream.write(2)).isInstanceOf(java.io.IOException.class);
        stream.flush();
        assertThat(target.size()).isEqualTo(1024*1024);
        assertThat(checks).hasValue(2);
    }

    private static MockHttpServletRequest contentRequest(String cookie) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/img/content/5");
        request.setCookies(new Cookie(ImageAccessCookieService.COOKIE_NAME, cookie));
        return request;
    }

    private static AuthUserMapper.SessionState user(String status, int passwordVersion) {
        AuthUserMapper.SessionState user = new AuthUserMapper.SessionState();
        user.setTokenRevoked(false);
        user.setId(USER_ID);
        user.setUsername("synthetic.reader");
        user.setDisplayName("synthetic.reader");
        user.setRoleCode("READER");
        user.setRoleName("READER");
        user.setPermissionsCsv("record:read");
        user.setStatus(status);
        user.setMustChangePassword(false);
        user.setPasswordVersion(passwordVersion);
        return user;
    }
}
