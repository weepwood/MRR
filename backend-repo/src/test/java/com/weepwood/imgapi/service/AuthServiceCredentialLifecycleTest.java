package com.weepwood.imgapi.service;

import com.weepwood.imgapi.dto.req.AdminCreateUserRequest;
import com.weepwood.imgapi.dto.req.AdminResetPasswordRequest;
import com.weepwood.imgapi.dto.req.RequiredPasswordChangeRequest;
import com.weepwood.imgapi.dto.resp.UserCredentialResultDTO;
import com.weepwood.imgapi.entity.AuthRole;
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
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthServiceCredentialLifecycleTest {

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
        org.mockito.Mockito.lenient().when(authUserMapper.insertSecurityChangeAudit(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.nullable(Long.class),
                org.mockito.ArgumentMatchers.nullable(Long.class),
                org.mockito.ArgumentMatchers.nullable(String.class),
                org.mockito.ArgumentMatchers.nullable(Boolean.class))).thenReturn(1);

        service = new AuthServiceImpl(authUserMapper, authRoleMapper, loginRateLimiter, runtimeSettingStore);
    }

    @org.junit.jupiter.api.AfterEach
    void clearActor() { com.weepwood.imgapi.utils.AuthContext.clear(); }

    private void installAdministrator(AuthUser actor) {
        var session = new com.weepwood.imgapi.common.AuthSession();
        session.setId(actor.getId());
        session.setPasswordVersion(actor.effectivePasswordVersion());
        com.weepwood.imgapi.utils.AuthContext.setCurrentUser(session);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"zero", "missing", "duplicate"})
    void failedCreationNeverIssuesCredentialsOrRecordsSuccess(String failure) {
        AdminCreateUserRequest request = createRequest("active");

        AuthUser administrator = createdUser(1L, "admin", "ADMIN", false, 1);
        AuthRole role = new AuthRole();
        role.setCode("DOCTOR");
        installAdministrator(administrator);
        when(authUserMapper.findById(1L)).thenReturn(administrator);
        when(authRoleMapper.findByCode("DOCTOR")).thenReturn(role);
        boolean missing = "missing".equals(failure);
        boolean duplicate = "duplicate".equals(failure);
        AuthUser existing = createdUser(20L, "doctor.test", "DOCTOR", true, 1);
        when(authUserMapper.findByUsername("doctor.test")).thenReturn(null, missing ? null : existing);
        if (duplicate) {
            when(authUserMapper.insertUser(any(AuthUser.class)))
                    .thenThrow(new org.springframework.dao.DuplicateKeyException("synthetic"));
        } else {
            when(authUserMapper.insertUser(any(AuthUser.class))).thenReturn(missing ? 1 : 0);
        }

        assertThatThrownBy(() -> service.createUser(request, 1L, "127.0.0.1"))
                .isInstanceOf(BusinessException.class).hasMessageContaining(duplicate ? "用户名已存在" : "保存失败");
        verify(authUserMapper, org.mockito.Mockito.times(missing ? 2 : 1)).findByUsername("doctor.test");
        verify(authUserMapper, never()).insertSecurityChangeAudit(any(), any(), any(), any(), any());
    }

    @Test
    void shouldCreateUserWithOneTimeTemporaryPassword() {
        AdminCreateUserRequest request = createRequest("active");

        AuthUser administrator = createdUser(1L, "admin", "ADMIN", false, 1);
        AuthRole role = new AuthRole();
        role.setCode("DOCTOR");
        installAdministrator(administrator);
        when(authUserMapper.findById(1L)).thenReturn(administrator);
        when(authRoleMapper.findByCode("DOCTOR")).thenReturn(role);
        when(authUserMapper.findByUsername("doctor.test"))
                .thenReturn(null)
                .thenAnswer(invocation -> createdUser(20L, "doctor.test", "DOCTOR", true, 1));

        when(authUserMapper.insertUser(any(AuthUser.class))).thenReturn(1);
        UserCredentialResultDTO result = service.createUser(request, 1L, "127.0.0.1");

        assertThat(result.getTemporaryPassword()).hasSize(16);
        assertThat(result.getTemporaryPasswordExpiresAt()).isAfter(LocalDateTime.now());
        assertThat(result.getUser().getMustChangePassword()).isTrue();

        ArgumentCaptor<AuthUser> captor = ArgumentCaptor.forClass(AuthUser.class);
        verify(authUserMapper).insertUser(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo("active");
        assertThat(captor.getValue().isPasswordChangeRequired()).isTrue();
        assertThat(PasswordUtil.matches(result.getTemporaryPassword(), captor.getValue().getPasswordHash())).isTrue();
    }

    @Test
    void shouldRejectCreatingDisabledUserBeforeIssuingCredential() {
        AdminCreateUserRequest request = createRequest("disabled");
        AuthUser administrator = createdUser(1L, "admin", "ADMIN", false, 1);
        AuthRole role = new AuthRole();
        role.setCode("DOCTOR");
        installAdministrator(administrator);
        when(authUserMapper.findById(1L)).thenReturn(administrator);
        when(authRoleMapper.findByCode("DOCTOR")).thenReturn(role);
        when(authUserMapper.findByUsername("doctor.test")).thenReturn(null);

        assertThatThrownBy(() -> service.createUser(request, 1L, "127.0.0.1"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("初始状态必须为启用");

        verify(authUserMapper, never()).insertUser(any(AuthUser.class));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"missing", "wrongId", "oldVersion", "notTemporary"})
    void invalidResetReadbackNeverIssuesCredential(String failure) {
        AuthUser administrator = createdUser(1L, "admin", "ADMIN", false, 3);
        administrator.setPasswordHash(PasswordUtil.encode("AdministratorPassword123"));
        AuthUser target = createdUser(2L, "doctor", "DOCTOR", false, 4);
        AuthUser updated = switch (failure) {
            case "missing" -> null;
            case "wrongId" -> createdUser(3L, "other", "DOCTOR", true, 5);
            case "oldVersion" -> createdUser(2L, "doctor", "DOCTOR", true, 4);
            default -> createdUser(2L, "doctor", "DOCTOR", false, 5);
        };

        installAdministrator(administrator);
        when(authUserMapper.findById(1L)).thenReturn(administrator);
        when(authUserMapper.findById(2L)).thenReturn(target, updated);
        when(authUserMapper.resetPassword(eq(2L), any(String.class), any(LocalDateTime.class), eq(1L), eq(4))).thenReturn(1);

        AdminResetPasswordRequest request = new AdminResetPasswordRequest();
        request.setAdministratorPassword("AdministratorPassword123");
        request.setTemporaryPasswordValidHours(24);

        assertThatThrownBy(() -> service.resetPassword(2L, request, 1L, "127.0.0.1"))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(409));
        verify(authUserMapper, never()).insertSecurityChangeAudit(any(), any(), any(), any(), any());
    }

    @Test
    void shouldResetPasswordAndIncrementCredentialVersionInPersistenceLayer() {
        AuthUser administrator = createdUser(1L, "admin", "ADMIN", false, 3);
        administrator.setPasswordHash(PasswordUtil.encode("AdministratorPassword123"));
        AuthUser target = createdUser(2L, "doctor", "DOCTOR", false, 4);
        AuthUser updated = createdUser(2L, "doctor", "DOCTOR", true, 5);

        installAdministrator(administrator);
        when(authUserMapper.findById(1L)).thenReturn(administrator);
        when(authUserMapper.findById(2L)).thenReturn(target, updated);
        when(authUserMapper.resetPassword(eq(2L), any(String.class), any(LocalDateTime.class), eq(1L), eq(4))).thenReturn(1);

        AdminResetPasswordRequest request = new AdminResetPasswordRequest();
        request.setAdministratorPassword("AdministratorPassword123");
        request.setTemporaryPasswordValidHours(24);

        UserCredentialResultDTO result = service.resetPassword(2L, request, 1L, "127.0.0.1");

        assertThat(result.getTemporaryPassword()).hasSize(16);
        assertThat(result.getUser().getPasswordVersion()).isEqualTo(5);
        verify(authUserMapper).resetPassword(eq(2L), any(String.class), any(LocalDateTime.class), eq(1L), eq(4));
    }

    @Test
    void shouldRejectExpiredTemporaryPassword() {
        AuthUser user = createdUser(2L, "doctor", "DOCTOR", true, 1);
        user.setPasswordHash(PasswordUtil.encode("TemporaryPassword123"));
        user.setTemporaryPasswordExpiresAt(LocalDateTime.now().minusMinutes(1));
        when(authUserMapper.findById(2L)).thenReturn(user);

        RequiredPasswordChangeRequest request = new RequiredPasswordChangeRequest();
        request.setCurrentPassword("TemporaryPassword123");
        request.setNewPassword("A brand new password 123");
        request.setConfirmPassword("A brand new password 123");

        assertThatThrownBy(() -> service.changeRequiredPassword(2L, request, "127.0.0.1"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("临时密码已过期");
    }

    @Test
    void refusesCredentialUpdateWhenVerifiedSnapshotIsNoLongerCurrent() {
        AuthUser user = createdUser(2L, "synthetic", "DOCTOR", false, 4);
        user.setPasswordHash(PasswordUtil.encode("SyntheticPrevious123"));
        when(authUserMapper.findById(2L)).thenReturn(user);
        // A zero-row write models a concurrently changed credential or disabled account.
        assertThatThrownBy(() -> service.changePassword(2L, "SyntheticPrevious123", "SyntheticNext123"))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(409));
    }

    @Test
    void refusesFirstCredentialUpdateWhenVerifiedSnapshotIsNoLongerCurrent() {
        AuthUser user = createdUser(2L, "synthetic", "DOCTOR", true, 4);
        user.setPasswordHash(PasswordUtil.encode("SyntheticPrevious123"));
        user.setTemporaryPasswordExpiresAt(LocalDateTime.now().plusHours(1));
        when(authUserMapper.findById(2L)).thenReturn(user);
        var request = new RequiredPasswordChangeRequest();
        request.setCurrentPassword("SyntheticPrevious123");
        request.setNewPassword("SyntheticNext123");
        request.setConfirmPassword("SyntheticNext123");
        assertThatThrownBy(() -> service.changeRequiredPassword(2L, request, "127.0.0.1"))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(409));
    }

    @Test
    void resetConflictDoesNotReturnNewCredential() {
        var admin = createdUser(1L, "synthetic-admin", "ADMIN", false, 3);
        admin.setPasswordHash(PasswordUtil.encode("SyntheticAdmin123"));
        var target = createdUser(2L, "synthetic", "DOCTOR", false, 4);
        installAdministrator(admin);
        when(authUserMapper.findById(1L)).thenReturn(admin);
        when(authUserMapper.findById(2L)).thenReturn(target);
        var request = new AdminResetPasswordRequest();
        request.setAdministratorPassword("SyntheticAdmin123");
        request.setTemporaryPasswordValidHours(24);
        assertThatThrownBy(() -> service.resetPassword(2L, request, 1L, "127.0.0.1"))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(409));
        verify(authUserMapper).findById(2L);
    }

    private AdminCreateUserRequest createRequest(String status) {
        AdminCreateUserRequest request = new AdminCreateUserRequest();
        request.setUsername("doctor.test");
        request.setDisplayName("测试医生");
        request.setRoleCode("DOCTOR");
        request.setStatus(status);
        request.setTemporaryPasswordValidHours(24);
        return request;
    }

    private AuthUser createdUser(Long id,
                                 String username,
                                 String roleCode,
                                 boolean mustChangePassword,
                                 int passwordVersion) {
        AuthUser user = new AuthUser();
        user.setId(id);
        user.setUsername(username);
        user.setDisplayName(username);
        user.setRoleCode(roleCode);
        user.setRoleName(roleCode);
        user.setStatus("active");
        user.setMustChangePassword(mustChangePassword);
        user.setPasswordVersion(passwordVersion);
        return user;
    }
}
