package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.dto.req.RegisterRequest;
import com.weepwood.imgapi.entity.AuthRole;
import com.weepwood.imgapi.entity.AuthUser;
import com.weepwood.imgapi.mapper.AuthRoleMapper;
import com.weepwood.imgapi.mapper.AuthUserMapper;
import com.weepwood.imgapi.security.LoginRateLimiter;
import com.weepwood.imgapi.service.impl.AuthServiceImpl;
import com.weepwood.imgapi.setting.RuntimeSettingStore;
import com.weepwood.imgapi.utils.PasswordUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("密码长度策略测试")
class AuthServicePasswordLengthTest {

    @Mock
    private AuthUserMapper authUserMapper;
    @Mock
    private AuthRoleMapper authRoleMapper;
    @Mock
    private LoginRateLimiter rateLimiter;
    @Mock
    private RuntimeSettingStore runtimeSettingStore;

    private AuthServiceImpl authService;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(authUserMapper.insertSecurityChangeAudit(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.nullable(Long.class),
                org.mockito.ArgumentMatchers.nullable(Long.class),
                org.mockito.ArgumentMatchers.nullable(String.class),
                org.mockito.ArgumentMatchers.nullable(Boolean.class))).thenReturn(1);

        authService = new AuthServiceImpl(authUserMapper, authRoleMapper, rateLimiter, runtimeSettingStore);
    }

    @Test
    @DisplayName("注册允许使用六位密码")
    void register_acceptsSixCharacterPassword() {
        RegisterRequest request = registrationRequest("Ab1234");
        AuthUser created = pendingUser();
        when(authUserMapper.insertUser(org.mockito.ArgumentMatchers.any(AuthUser.class))).thenReturn(1);
        when(authUserMapper.findByUsername("six.user")).thenReturn(null, created);
        when(authRoleMapper.findByCode("READER")).thenReturn(role());

        var result = authService.register(request, "10.0.0.8");

        ArgumentCaptor<AuthUser> captor = ArgumentCaptor.forClass(AuthUser.class);
        verify(authUserMapper).insertUser(captor.capture());
        assertThat(PasswordUtil.matches("Ab1234", captor.getValue().getPasswordHash())).isTrue();
        assertThat(result.getStatus()).isEqualTo("pending");
    }

    @Test
    @DisplayName("注册拒绝少于六位的密码")
    void register_rejectsFiveCharacterPassword() {
        RegisterRequest request = registrationRequest("12345");

        assertThatThrownBy(() -> authService.register(request, "10.0.0.8"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("6 到 64");
    }

    @Test
    @DisplayName("注册触发频率限制时直接拒绝且不写库")
    void register_rejectsWhenIpIsRateLimited() {
        when(rateLimiter.isRegisterBlocked("10.0.0.8")).thenReturn(true);
        RegisterRequest request = registrationRequest("Ab1234");

        assertThatThrownBy(() -> authService.register(request, "10.0.0.8"))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class)
                .hasMessageContaining("过于频繁");
        verify(authUserMapper, org.mockito.Mockito.never()).insertUser(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("每次注册尝试都计入 IP 限流")
    void register_recordsAttemptForIp() {
        RegisterRequest request = registrationRequest("Ab1234");
        AuthUser created = pendingUser();
        when(authUserMapper.insertUser(org.mockito.ArgumentMatchers.any(AuthUser.class))).thenReturn(1);
        when(authUserMapper.findByUsername("six.user")).thenReturn(null, created);
        when(authRoleMapper.findByCode("READER")).thenReturn(role());

        authService.register(request, "10.0.0.8");

        verify(rateLimiter).recordRegisterAttempt("10.0.0.8");
    }

    @Test
    @DisplayName("密码不合规被拒绝时仍计入 IP 限流")
    void register_recordsAttemptWhenPasswordIsRejected() {
        RegisterRequest request = registrationRequest("12345");

        assertThatThrownBy(() -> authService.register(request, "10.0.0.8"))
                .isInstanceOf(IllegalArgumentException.class);
        verify(rateLimiter).recordRegisterAttempt("10.0.0.8");
    }

    @Test
    @DisplayName("用户名已存在时仍计入 IP 限流")
    void register_recordsAttemptWhenUsernameExists() {
        when(authUserMapper.findByUsername("six.user")).thenReturn(pendingUser());
        RegisterRequest request = registrationRequest("Ab1234");

        assertThatThrownBy(() -> authService.register(request, "10.0.0.8"))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class)
                .hasMessageContaining("用户名已存在");
        verify(rateLimiter).recordRegisterAttempt("10.0.0.8");
    }

    private RegisterRequest registrationRequest(String password) {
        RegisterRequest request = new RegisterRequest();
        request.setUsername("six.user");
        request.setPassword(password);
        request.setDisplayName("六位密码用户");
        return request;
    }

    private AuthUser pendingUser() {
        AuthUser user = new AuthUser();
        user.setId(6L);
        user.setUsername("six.user");
        user.setDisplayName("六位密码用户");
        user.setRoleCode("READER");
        user.setRoleName("只读账号");
        user.setStatus("pending");
        user.setAppliedAt(LocalDateTime.now());
        user.setPasswordVersion(1);
        return user;
    }

    private AuthRole role() {
        AuthRole role = new AuthRole();
        role.setCode("READER");
        role.setName("只读账号");
        return role;
    }
}
