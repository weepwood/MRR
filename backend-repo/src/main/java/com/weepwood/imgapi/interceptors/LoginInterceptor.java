package com.weepwood.imgapi.interceptors;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.weepwood.imgapi.common.ArchiveDelivery;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.common.Permissions;
import com.weepwood.imgapi.entity.AuthUser;
import com.weepwood.imgapi.mapper.AuthUserMapper;
import com.weepwood.imgapi.security.ApiAccessPolicy;
import com.weepwood.imgapi.security.ImageAccessCookieService;
import com.weepwood.imgapi.security.TokenBlacklist;
import com.weepwood.imgapi.service.DeveloperApiAccessService;
import com.weepwood.imgapi.service.DeveloperModeService;
import com.weepwood.imgapi.utils.AuthContext;
import com.weepwood.imgapi.utils.IpUtil;
import com.weepwood.imgapi.utils.JwtUtil;
import com.weepwood.imgapi.utils.PermissionResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.AsyncHandlerInterceptor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

@Component
public class LoginInterceptor implements AsyncHandlerInterceptor {

    public static final String DEVELOPER_MODE_ATTRIBUTE = "MRR_DEVELOPER_MODE";
    public static final String DEVELOPER_MODE_REASON_ATTRIBUTE = "MRR_DEVELOPER_MODE_REASON";
    public static final String ACCESS_MODE_ATTRIBUTE = "MRR_ACCESS_MODE";
    public static final String ARCHIVE_LEGACY_ACCESS_MODE = DeveloperModeService.ARCHIVE_LEGACY_ACCESS_MODE;

    private static final Logger logger = LoggerFactory.getLogger(LoginInterceptor.class);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final List<String> ARCHIVE_LEGACY_PERMISSIONS = List.of(
            Permissions.RECORD_READ,
            Permissions.SEARCH_READ
    );

    private final AuthUserMapper authUserMapper;
    private final DeveloperModeService developerModeService;
    private final DeveloperApiAccessService developerApiAccessService;
    private final ImageAccessCookieService imageAccessCookieService;

    public LoginInterceptor(AuthUserMapper authUserMapper,
                            DeveloperModeService developerModeService,
                            DeveloperApiAccessService developerApiAccessService) {
        this(authUserMapper, developerModeService, developerApiAccessService,
                ImageAccessCookieService.disabled());
    }

    @Autowired
    public LoginInterceptor(AuthUserMapper authUserMapper,
                            DeveloperModeService developerModeService,
                            DeveloperApiAccessService developerApiAccessService,
                            ImageAccessCookieService imageAccessCookieService) {
        this.authUserMapper = authUserMapper;
        this.developerModeService = developerModeService;
        this.developerApiAccessService = developerApiAccessService;
        this.imageAccessCookieService = imageAccessCookieService == null
                ? ImageAccessCookieService.disabled()
                : imageAccessCookieService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        AuthContext.clear();
        if ("OPTIONS".equalsIgnoreCase(request.getMethod()) || isPublicAuthenticationRequest(request)) {
            return true;
        }

        String authorization = request.getHeader("Authorization");
        if (!StringUtils.hasText(authorization)) {
            // <img> 无法携带 Bearer 头：网关模式下内容网关接受影像访问 Cookie（ADR-0009），其他接口一律不接受。
            if (imageAccessCookieService.isContentRequest(request)) {
                String imageAccess = imageAccessCookieService.findCookie(request);
                if (imageAccess != null) {
                    return authenticateImageAccess(request, response, imageAccess);
                }
            }
            return allowArchiveLegacyOrReject(request, response);
        }

        String token = extractToken(authorization);
        if (!StringUtils.hasText(token)) {
            writeUnauthorized(response, "Authorization 格式无效", "INVALID_AUTHORIZATION_HEADER");
            return false;
        }

        AuthSession tokenSession;
        String jti;
        long tokenExpiresAtMillis;
        try {
            // 只验签一次：类型、编号与会话信息来自同一次解码结果。
            JwtUtil.VerifiedToken verified = JwtUtil.verifyToken(token);
            if (!JwtUtil.ACCESS_TOKEN_TYPE.equals(verified.tokenType())) {
                writeUnauthorized(response, "Token 类型无效", "INVALID_TOKEN_TYPE");
                return false;
            }
            jti = verified.jti();
            tokenExpiresAtMillis = verified.expiresAtMillis();
            tokenSession = verified.session();
        } catch (Exception exception) {
            logger.debug("JWT verification failed: {}", exception.getClass().getSimpleName());
            writeUnauthorized(response, "Token 无效或已过期", "INVALID_OR_EXPIRED_TOKEN");
            return false;
        }

        if (!StringUtils.hasText(jti)) {
            writeUnauthorized(response, "Token 已失效，请重新登录", "REVOKED_TOKEN");
            return false;
        }
        String tokenHash = TokenBlacklist.tokenHash(jti);
        AuthUserMapper.SessionState currentUser = observeSession(tokenSession.getId(), tokenHash, response);
        if (currentUser == null) return false;
        if (tokenSession.getId() == null || !StringUtils.hasText(tokenSession.getUsername())) {
            writeUnauthorized(response, "Token 用户信息无效", "INVALID_TOKEN_USER");
            return false;
        }

        if (currentUser.getId() == null || !StringUtils.hasText(currentUser.getUsername())
                || !currentUser.getUsername().equals(tokenSession.getUsername())) {
            writeUnauthorized(response, "账号不存在或 Token 已失效", "MISSING_TOKEN_USER");
            return false;
        }
        if (!"active".equalsIgnoreCase(currentUser.getStatus())) {
            writeUnauthorized(response, "账号已被禁用", "DISABLED_USER");
            return false;
        }
        if (tokenSession.effectivePasswordVersion() != currentUser.effectivePasswordVersion()) {
            writeUnauthorized(response, "账号凭据已发生变化，请重新登录", "AUTH_CREDENTIAL_CHANGED");
            return false;
        }

        AuthSession session = toCurrentSession(currentUser);
        applyDeveloperPermissionBypass(request, response, session);
        installSession(request, session, tokenHash);
        bindDelivery(request, session, tokenHash, tokenExpiresAtMillis);
        imageAccessCookieService.issueIfApplicable(request, response, session, tokenHash, tokenExpiresAtMillis);
        return true;
    }

    /**
     * 内容网关的影像访问 Cookie 认证。签名与过期先在内存中校验，伪造或过期的 Cookie 不访问数据库；
     * 随后复用 Bearer 认证的撤销、账号状态与密码版本检查，权限仍由 AuthorizationInterceptor 判定。
     */
    private boolean authenticateImageAccess(HttpServletRequest request,
                                            HttpServletResponse response,
                                            String cookieValue) throws Exception {
        ImageAccessCookieService.Grant grant = imageAccessCookieService.verify(cookieValue);
        if (grant == null) {
            writeUnauthorized(response, "影像访问凭据无效或已过期，请刷新页面", "INVALID_IMAGE_ACCESS");
            return false;
        }

        AuthUserMapper.SessionState currentUser = observeSession(grant.userId(), grant.tokenHash(), response);
        if (currentUser == null) return false;

        if (currentUser.getId() == null || !StringUtils.hasText(currentUser.getUsername())) {
            writeUnauthorized(response, "账号不存在或 Token 已失效", "MISSING_TOKEN_USER");
            return false;
        }
        if (!"active".equalsIgnoreCase(currentUser.getStatus())) {
            writeUnauthorized(response, "账号已被禁用", "DISABLED_USER");
            return false;
        }
        if (grant.passwordVersion() != currentUser.effectivePasswordVersion()) {
            writeUnauthorized(response, "账号凭据已发生变化，请重新登录", "AUTH_CREDENTIAL_CHANGED");
            return false;
        }

        AuthSession session = toCurrentSession(currentUser);
        installSession(request, session, grant.tokenHash());
        bindDelivery(request, session, grant.tokenHash(), grant.expiresAtEpochSeconds() * 1000L);
        request.setAttribute(ACCESS_MODE_ATTRIBUTE, ImageAccessCookieService.ACCESS_MODE);
        return true;
    }

    private AuthUserMapper.SessionState observeSession(Long userId, String tokenHash,
                                                        HttpServletResponse response) throws Exception {
        if (tokenHash == null || !tokenHash.matches("[0-9a-f]{64}")) {
            writeUnauthorized(response, "Token 已失效，请重新登录", "REVOKED_TOKEN");
            return null;
        }
        AuthUserMapper.SessionState state;
        try {
            state = authUserMapper.observeSession(userId, tokenHash);
            if (state == null || state.getTokenRevoked() == null) {
                throw new IllegalStateException("Authentication snapshot missing");
            }
        } catch (Exception exception) {
            logger.error("Authentication state store unavailable", exception);
            writeServiceUnavailable(response, "认证状态服务暂时不可用，请稍后重试");
            return null;
        }
        if (state.getTokenRevoked()) {
            writeUnauthorized(response, "Token 已失效，请重新登录", "REVOKED_TOKEN");
            return null;
        }
        return state;
    }

    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request, HttpServletResponse response, Object handler) {
        AuthContext.clear();
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        AuthContext.clear();
    }

    private String extractToken(String authorization) {
        if (authorization != null && authorization.startsWith("Bearer ")) {
            return authorization.substring(7).trim();
        }
        return null;
    }

    private boolean isPublicAuthenticationRequest(HttpServletRequest request) {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            return false;
        }
        String path = normalizeRequestPath(request);
        return ApiAccessPolicy.isAuthenticationExcluded(path)
                && ("/api/v1/auth/login".equals(path) || ApiAccessPolicy.REGISTRATION_PATH.equals(path));
    }

    private boolean allowArchiveLegacyOrReject(HttpServletRequest request,
                                               HttpServletResponse response) throws Exception {
        if (developerModeService.isArchiveLegacyRequestAllowed(request)) {
            installDeveloperSession(request, response, createArchiveLegacySession(),
                    "missing_token_archive_legacy", ARCHIVE_LEGACY_ACCESS_MODE);
            return true;
        }

        writeUnauthorized(response, "请先登录", "UNAUTHORIZED");
        return false;
    }

    private void applyDeveloperPermissionBypass(HttpServletRequest request,
                                                HttpServletResponse response,
                                                AuthSession session) {
        if (!developerApiAccessService.isPermissionBypassAllowed(request)) {
            return;
        }
        session.setPermissions(new ArrayList<>(PermissionResolver.resolve(Permissions.ALL_PERMISSIONS)));
        request.setAttribute(DEVELOPER_MODE_ATTRIBUTE, Boolean.TRUE);
        request.setAttribute(DEVELOPER_MODE_REASON_ATTRIBUTE, "authenticated_api_permission_bypass");
        request.setAttribute(ACCESS_MODE_ATTRIBUTE, DeveloperApiAccessService.API_PERMISSION_BYPASS_MODE);
        response.setHeader("X-MRR-Developer-Mode", "enabled");
        response.setHeader("X-MRR-Access-Mode", DeveloperApiAccessService.API_PERMISSION_BYPASS_MODE);
        logger.warn("Developer API permission bypass: user={}, userId={}, method={}, path={}, remoteIp={}",
                session.getUsername(), session.getId(), request.getMethod(),
                LogInterceptor.endpointTemplate(request), IpUtil.getRemoteIp(request));
    }

    private void installDeveloperSession(HttpServletRequest request,
                                         HttpServletResponse response,
                                         AuthSession session,
                                         String reason,
                                         String accessMode) {
        installSession(request, session);
        request.setAttribute(DEVELOPER_MODE_ATTRIBUTE, Boolean.TRUE);
        request.setAttribute(DEVELOPER_MODE_REASON_ATTRIBUTE, reason);
        request.setAttribute(ACCESS_MODE_ATTRIBUTE, accessMode);
        response.setHeader("X-MRR-Developer-Mode", "enabled");
        response.setHeader("X-MRR-Access-Mode", accessMode);
        logger.warn("Developer mode access: mode={}, method={}, path={}, remoteIp={}",
                accessMode, request.getMethod(), LogInterceptor.endpointTemplate(request), IpUtil.getRemoteIp(request));
    }

    private void bindDelivery(HttpServletRequest request, AuthSession actor, String hash, long expiresAt) {
        Long id = actor.getId();
        String username = actor.getUsername();
        int version = actor.effectivePasswordVersion();
        ArchiveDelivery.bind(request, permission -> {
            var current = authUserMapper.observeSession(id, hash);
            if (current == null || !Boolean.FALSE.equals(current.getTokenRevoked())
                    || !id.equals(current.getId()) || !username.equals(current.getUsername())
                    || !"active".equalsIgnoreCase(current.getStatus()) || current.isPasswordChangeRequired()
                    || current.effectivePasswordVersion() != version || System.currentTimeMillis() >= expiresAt) {
                throw new IllegalStateException("Archive session is no longer active");
            }
            var session = toCurrentSession(current);
            if (!session.hasPermission("record:read") || !session.hasPermission(permission)) {
                throw new IllegalStateException("Archive permission withdrawn");
            }
        });
    }

    private void installSession(HttpServletRequest request, AuthSession session) {
        installSession(request, session, null);
    }

    private void installSession(HttpServletRequest request, AuthSession session, String tokenHash) {
        AuthContext.setCurrentUser(session, tokenHash);
        request.setAttribute(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, session);
        // 日志身份以服务端解析出的会话为准。客户端可控的 X-User-Id / X-User-Role
        // 请求头不再参与 MDC，避免伪造请求头污染日志身份。
        LogInterceptor.bindAuthenticatedUser(session);
    }

    private AuthSession createArchiveLegacySession() {
        AuthSession session = new AuthSession();
        session.setId(-1L);
        session.setUsername("developer-archive");
        session.setDisplayName("Developer Archive Legacy");
        session.setRoleCode("DEVELOPER_ARCHIVE");
        session.setRoleName("Archive Legacy Reader");
        session.setStatus("active");
        session.setMustChangePassword(false);
        session.setPasswordVersion(1);
        session.setPermissions(new ArrayList<>(PermissionResolver.resolve(ARCHIVE_LEGACY_PERMISSIONS)));
        return session;
    }

    private AuthSession toCurrentSession(AuthUser user) {
        AuthSession session = new AuthSession();
        session.setId(user.getId());
        session.setUsername(user.getUsername());
        session.setDisplayName(StringUtils.hasText(user.getDisplayName()) ? user.getDisplayName() : user.getUsername());
        session.setRoleCode(user.getRoleCode());
        session.setRoleName(StringUtils.hasText(user.getRoleName()) ? user.getRoleName() : user.getRoleCode());
        session.setStatus(user.getStatus());
        session.setMustChangePassword(user.isPasswordChangeRequired());
        session.setPasswordVersion(user.effectivePasswordVersion());
        session.setTemporaryPasswordExpiresAt(user.getTemporaryPasswordExpiresAt());
        session.setLastLoginAt(user.getLastLoginAt());
        session.setPermissions(resolvePermissions(user));
        return session;
    }

    private List<String> resolvePermissions(AuthUser user) {
        if ("ADMIN".equalsIgnoreCase(user.getRoleCode())) {
            return new ArrayList<>(PermissionResolver.resolve(Permissions.ALL_PERMISSIONS));
        }
        if (!StringUtils.hasText(user.getPermissionsCsv())) {
            return List.of();
        }
        List<String> configured = Arrays.stream(user.getPermissionsCsv().split(","))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .distinct()
                .toList();
        return new ArrayList<>(PermissionResolver.resolve(configured));
    }

    private String normalizeRequestPath(HttpServletRequest request) {
        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (StringUtils.hasText(contextPath) && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        while (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return path;
    }

    private void writeUnauthorized(HttpServletResponse response, String message, String code) throws Exception {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json;charset=UTF-8");
        OBJECT_MAPPER.writeValue(response.getWriter(), Map.of("code", code, "message", message));
    }

    private void writeServiceUnavailable(HttpServletResponse response, String message) throws Exception {
        response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json;charset=UTF-8");
        OBJECT_MAPPER.writeValue(response.getWriter(), Map.of(
                "code", "AUTH_SERVICE_UNAVAILABLE", "message", message));
    }
}
