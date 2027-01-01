package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.controller.UserController;
import com.weepwood.imgapi.dto.req.ChangePasswordRequest;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.TokenBlacklist;
import com.weepwood.imgapi.service.AuthService;
import com.weepwood.imgapi.utils.AuthContext;
import com.weepwood.imgapi.utils.JwtUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 覆盖修改当前用户密码与登出撤销令牌两条认证路径：
 * 请求 DTO 校验约束、未登录 401 不能被撤销失败分支吞成 503、以及验签后的 jti/过期时间来源。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("UserController 密码修改与登出撤销测试")
class UserControllerPasswordChangeTest {

    private static final String TEST_SECRET = "unit-test-jwt-secret-key-with-at-least-32-characters";

    @Mock
    private AuthService authService;
    @Mock
    private TokenBlacklist tokenBlacklist;

    private UserController controller;
    private AuthSession session;

    @BeforeAll
    static void configureSecret() {
        JwtUtil.configure(TEST_SECRET);
    }

    @BeforeEach
    void setUp() {
        controller = new UserController(authService, tokenBlacklist);
        session = new AuthSession();
        session.setId(42L);
        session.setUsername("doctor");
        AuthContext.setCurrentUser(session);
    }

    @AfterEach
    void tearDown() {
        AuthContext.clear();
    }

    @Test
    @DisplayName("修改密码成功后委托认证服务并清空当前登录上下文")
    void changePasswordDelegatesAndClearsContext() {
        ChangePasswordRequest request = changeRequest("SyntheticOld123", "SyntheticNew456");

        Result<Void> result = controller.changePassword(request, new MockHttpServletRequest());

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getMessage()).isEqualTo("密码修改成功，请重新登录");
        verify(authService).changePassword(42L, "SyntheticOld123", "SyntheticNew456");
        assertThat(AuthContext.getCurrentUser()).isNull();
    }

    @Test
    @DisplayName("未登录修改密码返回 401，不调用认证服务")
    void changePasswordRequiresAuthenticatedSession() {
        AuthContext.clear();
        ChangePasswordRequest request = changeRequest("SyntheticOld123", "SyntheticNew456");

        assertThatThrownBy(() -> controller.changePassword(request, new MockHttpServletRequest()))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(401))
                .hasMessageContaining("未登录");
        verifyNoInteractions(authService);
    }

    @Test
    @DisplayName("修改密码请求体必须标注 @Valid 才会触发 Bean Validation")
    void changePasswordParameterIsAnnotatedWithValid() throws Exception {
        Method method = UserController.class.getMethod(
                "changePassword", ChangePasswordRequest.class, HttpServletRequest.class);
        Parameter[] parameters = method.getParameters();

        assertThat(parameters[0].isAnnotationPresent(Valid.class)).isTrue();
    }

    @Test
    @DisplayName("修改密码请求体校验原密码与新密码的必填及长度约束")
    void changePasswordRequestValidationConstraints() {
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

        assertThat(violationMessages(validator, changeRequest("SyntheticOld123", "SyntheticNew456"))).isEmpty();

        assertThat(violationMessages(validator, changeRequest("", "SyntheticNew456")))
                .contains("password:原密码不能为空");
        assertThat(violationMessages(validator, changeRequest("   ", "SyntheticNew456")))
                .contains("password:原密码不能为空");
        assertThat(violationMessages(validator, changeRequest("SyntheticOld123", "")))
                .contains("newPassword:新密码不能为空");
        assertThat(violationMessages(validator, changeRequest("SyntheticOld123", "12345")))
                .contains("newPassword:新密码长度应为 6 到 64 位");
        assertThat(violationMessages(validator, changeRequest("SyntheticOld123", "a".repeat(65))))
                .contains("newPassword:新密码长度应为 6 到 64 位");
        assertThat(violationMessages(validator, changeRequest("a".repeat(65), "SyntheticNew456")))
                .contains("password:密码长度应为 6 到 64 位");
    }

    @Test
    @DisplayName("登出按验签结果撤销当前会话令牌并清空上下文")
    void logoutRevokesVerifiedTokenForCurrentSession() {
        String token = JwtUtil.getToken(session);
        JwtUtil.VerifiedToken verified = JwtUtil.verifyToken(token);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);

        Result<String> result = controller.logout(request);

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getMessage()).isEqualTo("已登出");
        verify(tokenBlacklist).revokeForUser(42L, verified.jti(), verified.expiresAtMillis());
        assertThat(AuthContext.getCurrentUser()).isNull();
    }

    @Test
    @DisplayName("令牌中的用户编号与当前会话不一致时仍按当前会话撤销")
    void logoutUsesAuthenticatedSessionInsteadOfTokenClaim() {
        AuthSession tokenOwner = new AuthSession();
        tokenOwner.setId(7L);
        tokenOwner.setUsername("other");
        String token = JwtUtil.getToken(tokenOwner);
        JwtUtil.VerifiedToken verified = JwtUtil.verifyToken(token);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);

        controller.logout(request);

        verify(tokenBlacklist).revokeForUser(42L, verified.jti(), verified.expiresAtMillis());
    }

    @Test
    @DisplayName("没有 Bearer 头时登出成功但不调用令牌黑名单")
    void logoutWithoutBearerHeaderSkipsRevocation() {
        Result<String> result = controller.logout(new MockHttpServletRequest());

        assertThat(result.getCode()).isEqualTo(200);
        verifyNoInteractions(tokenBlacklist);
        assertThat(AuthContext.getCurrentUser()).isNull();
    }

    @Test
    @DisplayName("未登录登出返回 401，即使携带无法解析的 Bearer 令牌")
    void logoutRequiresAuthenticationBeforeRevocation() {
        AuthContext.clear();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer not-a-jwt");

        assertThatThrownBy(() -> controller.logout(request))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(401))
                .hasMessageContaining("未登录");
        verifyNoInteractions(tokenBlacklist);
    }

    @Test
    @DisplayName("Bearer 令牌验签失败时返回 503，不误报为未登录")
    void logoutWithUnverifiableTokenReturnsServiceUnavailable() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer not-a-jwt");

        assertThatThrownBy(() -> controller.logout(request))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(503))
                .hasMessageContaining("会话撤销暂时不可用");
        verify(tokenBlacklist, never()).revokeForUser(anyLong(), anyString(), anyLong());
    }

    @Test
    @DisplayName("令牌黑名单写入失败时返回 503")
    void logoutReturnsServiceUnavailableWhenBlacklistFails() {
        String token = JwtUtil.getToken(session);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        doThrow(new RuntimeException("synthetic blacklist outage"))
                .when(tokenBlacklist).revokeForUser(anyLong(), anyString(), anyLong());

        assertThatThrownBy(() -> controller.logout(request))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(503));
    }

    private static ChangePasswordRequest changeRequest(String password, String newPassword) {
        ChangePasswordRequest request = new ChangePasswordRequest();
        request.setPassword(password);
        request.setNewPassword(newPassword);
        return request;
    }

    private static Set<String> violationMessages(Validator validator, ChangePasswordRequest request) {
        return validator.validate(request).stream()
                .map(violation -> violation.getPropertyPath() + ":" + violation.getMessage())
                .collect(Collectors.toSet());
    }
}
