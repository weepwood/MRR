package com.weepwood.imgapi.service;

import com.weepwood.imgapi.dto.req.UserRequest;
import com.weepwood.imgapi.entity.AuthUser;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.AuthRoleMapper;
import com.weepwood.imgapi.mapper.AuthUserMapper;
import com.weepwood.imgapi.security.LoginRateLimiter;
import com.weepwood.imgapi.service.impl.AuthServiceImpl;
import com.weepwood.imgapi.setting.RuntimeSettingStore;
import com.weepwood.imgapi.utils.PasswordUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mockStatic;

@ExtendWith(MockitoExtension.class)
class AuthServiceLoginSecurityTest {

    @Mock
    private AuthUserMapper authUserMapper;
    @Mock
    private AuthRoleMapper authRoleMapper;
    @Mock
    private LoginRateLimiter loginRateLimiter;
    @Mock
    private RuntimeSettingStore runtimeSettingStore;

    private AuthServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new AuthServiceImpl(authUserMapper, authRoleMapper, loginRateLimiter, runtimeSettingStore);
    }

    @Test
    void shouldNotRevealDisabledAccountForWrongPassword() {
        AuthUser disabled = disabledUser();
        when(authUserMapper.findByUsername("disabled.user")).thenReturn(disabled);

        UserRequest request = request("disabled.user", "WrongPassword123");

        assertThatThrownBy(() -> service.login(request, "10.0.0.8"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("用户名或密码错误");
        verify(loginRateLimiter).recordLoginFailure("disabled.user|10.0.0.8");
    }

    @Test
    void shouldReportDisabledStatusOnlyAfterCorrectCredential() {
        AuthUser disabled = disabledUser();
        when(authUserMapper.findByUsername("disabled.user")).thenReturn(disabled);

        UserRequest request = request("disabled.user", "CorrectPassword123");

        assertThatThrownBy(() -> service.login(request, "10.0.0.8"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("账号已被停用，请联系管理员");
    }

    @Test
    void publishedSeedCredentialCannotAuthenticateEvenWhenPasswordMatches() throws Exception {
        String migration;
        try (var resource = getClass().getResourceAsStream("/db/migration/V20260719174500__force_seed_account_password_change.sql")) {
            if (resource == null) throw new IllegalStateException("Missing existing seed migration");
            migration = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        }
        var match = Pattern.compile("username = 'br_admin' AND password_hash = '([^']+)'").matcher(migration);
        if (!match.find()) throw new IllegalStateException("Missing existing administrator seed");
        AuthUser admin = disabledUser();
        admin.setUsername("br_admin");
        admin.setRoleCode("ADMIN");
        admin.setStatus("active");
        admin.setMustChangePassword(true);
        admin.setPasswordHash(match.group(1));
        when(authUserMapper.findByUsername("br_admin")).thenReturn(admin);
        try (var passwords = mockStatic(PasswordUtil.class)) {
            passwords.when(() -> PasswordUtil.matches("synthetic-input", admin.getPasswordHash())).thenReturn(true);
            assertThatThrownBy(() -> service.login(request("br_admin", "synthetic-input"), "127.0.0.1"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("用户名或密码错误");
        }
    }

    private AuthUser disabledUser() {
        AuthUser user = new AuthUser();
        user.setId(20L);
        user.setUsername("disabled.user");
        user.setDisplayName("停用用户");
        user.setPasswordHash(PasswordUtil.encode("CorrectPassword123"));
        user.setRoleCode("DOCTOR");
        user.setStatus("disabled");
        user.setPasswordVersion(1);
        return user;
    }

    private UserRequest request(String username, String password) {
        UserRequest request = new UserRequest();
        request.setUsername(username);
        request.setPassword(password);
        return request;
    }
}
