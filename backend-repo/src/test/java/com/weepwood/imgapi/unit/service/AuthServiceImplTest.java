package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.dto.req.AuthUserUpdateRequest;
import com.weepwood.imgapi.dto.req.RegisterRequest;
import com.weepwood.imgapi.dto.req.RegistrationApprovalRequest;
import com.weepwood.imgapi.dto.req.RegistrationRejectionRequest;
import com.weepwood.imgapi.dto.req.UserRequest;
import com.weepwood.imgapi.dto.resp.LoginResponseDTO;
import com.weepwood.imgapi.dto.resp.RegistrationResultDTO;
import com.weepwood.imgapi.entity.AuthRole;
import com.weepwood.imgapi.entity.AuthUser;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.AuthRoleMapper;
import com.weepwood.imgapi.mapper.AuthUserMapper;
import com.weepwood.imgapi.security.LoginRateLimiter;
import com.weepwood.imgapi.service.impl.AuthServiceImpl;
import com.weepwood.imgapi.utils.AuthContext;
import com.weepwood.imgapi.utils.JwtUtil;
import com.weepwood.imgapi.utils.PasswordUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("AuthServiceImpl 单元测试")
class AuthServiceImplTest {
    // Only the immutable fixture is shared. Each test still verifies a fresh user with the real encoder.
    private static final String FIXTURE_PASSWORD_HASH = PasswordUtil.encode("123456");


    @Mock
    private AuthUserMapper authUserMapper;
    @Mock
    private AuthRoleMapper authRoleMapper;
    @Mock
    private LoginRateLimiter rateLimiter;
    @InjectMocks
    private AuthServiceImpl authService;

    private AuthUser mockUser;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(authUserMapper.insertSecurityChangeAudit(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.nullable(Long.class),
                org.mockito.ArgumentMatchers.nullable(Long.class),
                org.mockito.ArgumentMatchers.nullable(String.class),
                org.mockito.ArgumentMatchers.nullable(Boolean.class))).thenReturn(1);

        JwtUtil.configure("test-jwt-secret-key-for-auth-service-tests-123456");
        mockUser = new AuthUser();
        mockUser.setId(1L);
        mockUser.setUsername("admin");
        mockUser.setDisplayName("管理员");
        mockUser.setPasswordHash(FIXTURE_PASSWORD_HASH);
        mockUser.setRoleCode("ADMIN");
        mockUser.setRoleName("管理员");
        mockUser.setPermissionsCsv("user:manage,role:manage,role:read");
        mockUser.setStatus("active");
        mockUser.setPasswordVersion(1);
        mockUser.setLastLoginAt(LocalDateTime.now());
    }

    @AfterEach
    void tearDown() {
        AuthContext.clear();
    }

    private void installAdministrator(AuthUser actor) {
        var session = new com.weepwood.imgapi.common.AuthSession();
        session.setId(actor.getId());
        session.setPasswordVersion(actor.effectivePasswordVersion());
        AuthContext.setCurrentUser(session);
    }

    private void installManager(AuthUser actor) {
        var session = new com.weepwood.imgapi.common.AuthSession();
        session.setId(actor.getId());
        session.setPasswordVersion(actor.effectivePasswordVersion());
        AuthContext.setCurrentUser(session);
        when(authUserMapper.findSessionById(actor.getId())).thenReturn(actor);
    }

    @Nested
    @DisplayName("login 方法")
    class LoginTests {

        @Test
        @DisplayName("正常登录 — 返回 Token 和用户信息")
        void login_success() {
            UserRequest req = request("admin", "123456");
            when(authUserMapper.findByUsername("admin")).thenReturn(mockUser);
            when(authUserMapper.updateLastLoginAt(eq(1L), any(LocalDateTime.class))).thenReturn(1);

            LoginResponseDTO result = authService.login(req, "10.0.0.8");

            assertThat(result).isNotNull();
            assertThat(result.getToken()).isNotBlank();
            assertThat(result.getUser()).isNotNull();
            assertThat(result.getUser().getUsername()).isEqualTo("admin");
            assertThat(result.getUser().getRoleCode()).isEqualTo("ADMIN");
            verify(rateLimiter).resetLoginFailures("admin|10.0.0.8");
            verify(rateLimiter).resetAccountFailures("admin");
            verify(authUserMapper).updateLastLoginAt(eq(1L), any(LocalDateTime.class));
        }

        @Test
        @DisplayName("账号维度被限制时 — 不查询用户并返回 429")
        void login_accountBlocked() {
            when(rateLimiter.isAccountBlocked("admin")).thenReturn(true);

            assertThatThrownBy(() -> authService.login(request("admin", "123456"), "10.0.0.9"))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("过于频繁")
                    .extracting("code").isEqualTo(429);
            verify(authUserMapper, never()).findByUsername(any());
        }

        @Test
        void login_accountLimitFollowsCaseSensitiveLookup() {
            when(rateLimiter.isAccountBlocked(any(String.class)))
                    .thenAnswer(call -> "admin".equals(call.getArgument(0)));

            assertThatThrownBy(() -> authService.login(request("Admin", "123456"), "10.0.0.9"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("用户名或密码错误");
            verify(authUserMapper).findByUsername("Admin");
            verify(rateLimiter).recordAccountFailure("Admin");
        }

        @Test
        @DisplayName("用户名为空 — 抛出异常")
        void login_emptyUsername() {
            assertThatThrownBy(() -> authService.login(request("", "123456"), "10.0.0.8"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("不能为空");
        }

        @Test
        @DisplayName("用户不存在 — 返回通用凭据错误并按用户和 IP 计数")
        void login_userNotFound() {
            when(authUserMapper.findByUsername("ghost")).thenReturn(null);

            assertThatThrownBy(() -> authService.login(request("ghost", "123456"), "10.0.0.8"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("用户名或密码错误");
            verify(rateLimiter).recordLoginFailure("ghost|10.0.0.8");
            verify(rateLimiter).recordAccountFailure("ghost");
        }

        @Test
        @DisplayName("密码错误 — 抛出通用异常")
        void login_wrongPassword() {
            when(authUserMapper.findByUsername("admin")).thenReturn(mockUser);

            assertThatThrownBy(() -> authService.login(request("admin", "wrong_password"), "10.0.0.8"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("用户名或密码错误");
            verify(rateLimiter).recordLoginFailure("admin|10.0.0.8");
            verify(rateLimiter).recordAccountFailure("admin");
        }

        @Test
        @DisplayName("待审核账号 — 正确密码也不能登录")
        void login_pendingUser() {
            mockUser.setStatus("pending");
            when(authUserMapper.findByUsername("admin")).thenReturn(mockUser);

            assertThatThrownBy(() -> authService.login(request("admin", "123456"), "10.0.0.8"))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("等待管理员审核");
        }

        @Test
        @DisplayName("审核拒绝账号 — 正确密码也不能登录")
        void login_rejectedUser() {
            mockUser.setStatus("rejected");
            when(authUserMapper.findByUsername("admin")).thenReturn(mockUser);

            assertThatThrownBy(() -> authService.login(request("admin", "123456"), "10.0.0.8"))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("已被拒绝");
        }

        @Test
        @DisplayName("账号禁用 — 正确密码后返回停用状态")
        void login_disabledUser() {
            mockUser.setStatus("disabled");
            when(authUserMapper.findByUsername("admin")).thenReturn(mockUser);

            assertThatThrownBy(() -> authService.login(request("admin", "123456"), "10.0.0.8"))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("停用");
        }

        @Test
        @DisplayName("同一账号不同 IP 使用独立失败计数键")
        void login_usesIndependentIpKeys() {
            when(authUserMapper.findByUsername("admin")).thenReturn(mockUser);

            assertThatThrownBy(() -> authService.login(request("admin", "wrong"), "10.0.0.8"))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> authService.login(request("admin", "wrong"), "10.0.0.9"))
                    .isInstanceOf(IllegalArgumentException.class);

            verify(rateLimiter).recordLoginFailure("admin|10.0.0.8");
            verify(rateLimiter).recordLoginFailure("admin|10.0.0.9");
        }

        private UserRequest request(String username, String password) {
            UserRequest request = new UserRequest();
            request.setUsername(username);
            request.setPassword(password);
            return request;
        }
    }

    @Nested
    @DisplayName("注册与审核")
    class RegistrationReviewTests {

        @Test
        void registrationRequiresOneInsertedRow() {
            when(authUserMapper.findByUsername("new.doctor")).thenReturn(null, pendingUser());
            when(authRoleMapper.findByCode("READER")).thenReturn(role("READER"));
            when(authUserMapper.insertUser(org.mockito.ArgumentMatchers.any(AuthUser.class))).thenReturn(0);

            org.assertj.core.api.Assertions.assertThatThrownBy(() -> authService.register(registrationRequest(), "127.0.0.1"))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("保存失败");
            verify(authUserMapper).findByUsername("new.doctor");
        }

        @Test
        @DisplayName("自主注册只能创建 pending 账号且不签发 JWT")
        void register_createsPendingUserWithoutToken() {
            RegisterRequest request = registrationRequest();
            AuthUser created = pendingUser();
            when(authUserMapper.insertUser(org.mockito.ArgumentMatchers.any(AuthUser.class))).thenReturn(1);
            when(authUserMapper.findByUsername("new.doctor")).thenReturn(null, created);
            when(authRoleMapper.findByCode("READER")).thenReturn(role("READER"));

            RegistrationResultDTO result = authService.register(request, "10.0.0.8");

            ArgumentCaptor<AuthUser> insertedUser = ArgumentCaptor.forClass(AuthUser.class);
            verify(authUserMapper).insertUser(insertedUser.capture());
            assertThat(insertedUser.getValue().getStatus()).isEqualTo("pending");
            assertThat(insertedUser.getValue().getRoleCode()).isEqualTo("READER");
            assertThat(insertedUser.getValue().getContactInfo()).isEqualTo("内线 6123");
            assertThat(result.getStatus()).isEqualTo("pending");
            assertThat(result.getUsername()).isEqualTo("new.doctor");
        }

        @Test
        @DisplayName("自助注册不接受 DOCTOR 这类具备编辑能力的默认角色")
        void register_doesNotGrantEditingRoleByDefault() {
            RegisterRequest request = registrationRequest();
            AuthUser created = pendingUser();
            when(authUserMapper.insertUser(org.mockito.ArgumentMatchers.any(AuthUser.class))).thenReturn(1);
            when(authUserMapper.findByUsername("new.doctor")).thenReturn(null, created);
            when(authRoleMapper.findByCode("READER")).thenReturn(role("READER"));

            authService.register(request, "10.0.0.8");

            ArgumentCaptor<AuthUser> insertedUser = ArgumentCaptor.forClass(AuthUser.class);
            verify(authUserMapper).insertUser(insertedUser.capture());
            assertThat(insertedUser.getValue().getRoleCode())
                    .isNotEqualTo("DOCTOR")
                    .isNotEqualTo("ADMIN");
            verify(authRoleMapper, org.mockito.Mockito.never()).findByCode("DOCTOR");
        }

        @Test
        @DisplayName("管理员审核通过执行 pending 到 active 单向转换")
        void approveRegistration_activatesPendingUser() {
            AuthUser pending = pendingUser();
            AuthUser approved = pendingUser();
            approved.setStatus("active");
            approved.setRoleCode("DOCTOR");
            installAdministrator(mockUser);
            when(authUserMapper.findById(1L)).thenReturn(mockUser);
            when(authUserMapper.findById(2L)).thenReturn(pending, approved);
            when(authRoleMapper.findByCode("DOCTOR")).thenReturn(role("DOCTOR"));
            when(authUserMapper.approveRegistration(2L, "DOCTOR", 1L)).thenReturn(1);
            RegistrationApprovalRequest request = new RegistrationApprovalRequest();
            request.setRoleCode("DOCTOR");

            var result = authService.approveRegistration(2L, request, 1L, "10.0.0.8");

            assertThat(result.getStatus()).isEqualTo("active");
            verify(authUserMapper).approveRegistration(2L, "DOCTOR", 1L);
        }

        @Test
        @DisplayName("管理员拒绝申请并保存原因")
        void rejectRegistration_recordsReason() {
            AuthUser pending = pendingUser();
            AuthUser rejected = pendingUser();
            rejected.setStatus("rejected");
            rejected.setRejectReason("身份信息无法核验");
            installAdministrator(mockUser);
            when(authUserMapper.findById(1L)).thenReturn(mockUser);
            when(authUserMapper.findById(2L)).thenReturn(pending, rejected);
            when(authUserMapper.rejectRegistration(2L, "身份信息无法核验", 1L)).thenReturn(1);
            RegistrationRejectionRequest request = new RegistrationRejectionRequest();
            request.setRejectReason("身份信息无法核验");

            var result = authService.rejectRegistration(2L, request, 1L, "10.0.0.8");

            assertThat(result.getStatus()).isEqualTo("rejected");
            assertThat(result.getRejectReason()).contains("无法核验");
            verify(authUserMapper).rejectRegistration(2L, "身份信息无法核验", 1L);
        }

        @Test
        @DisplayName("通用用户编辑不能绕过审核直接启用 pending 账号")
        void updateUser_cannotActivatePendingRegistration() {
            installManager(mockUser);
            AuthUser pending = pendingUser();
            when(authUserMapper.findById(2L)).thenReturn(pending);
            AuthUserUpdateRequest request = new AuthUserUpdateRequest();
            request.setDisplayName("新医生");
            request.setRoleCode("DOCTOR");
            request.setStatus("active");

            assertThatThrownBy(() -> authService.updateUser(2L, request))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("专用审核");
        }

        @Test
        void reopenRegistration_preservesPriorDecisionAndCredentials() {
            AuthUser rejected = pendingUser();
            rejected.setStatus("rejected");
            rejected.setRejectReason("资料不完整");
            AuthUser reopened = pendingUser();
            reopened.setRejectReason("资料不完整");
            installAdministrator(mockUser);
            when(authUserMapper.findById(1L)).thenReturn(mockUser);
            when(authUserMapper.findById(2L)).thenReturn(rejected, reopened);
            when(authUserMapper.reopenRegistration(2L)).thenReturn(1);

            var result = authService.reopenRegistration(2L, 1L, "127.0.0.1");

            assertThat(result.getStatus()).isEqualTo("pending");
            assertThat(result.getRejectReason()).isEqualTo("资料不完整");
            assertThat(result.getPasswordVersion()).isEqualTo(1);
            verify(authUserMapper).reopenRegistration(2L);
            verify(authUserMapper, org.mockito.Mockito.never()).updateUser(any(AuthUser.class));
        }

        @Test
        void reopenRegistration_rejectsNonRejectedAndConcurrentChange() {
            AuthUser pending = pendingUser();
            installAdministrator(mockUser);
            when(authUserMapper.findById(1L)).thenReturn(mockUser);
            when(authUserMapper.findById(2L)).thenReturn(pending);
            assertThatThrownBy(() -> authService.reopenRegistration(2L, 1L, null))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("只有已拒绝");
            verify(authUserMapper, org.mockito.Mockito.never()).reopenRegistration(2L);
            pending.setStatus("rejected");
            when(authUserMapper.reopenRegistration(2L)).thenReturn(0);
            assertThatThrownBy(() -> authService.reopenRegistration(2L, 1L, null))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("状态已发生变化");
        }

        @Test
        void reopenRegistration_requiresActiveAdministrator() {
            mockUser.setStatus("disabled");
            installAdministrator(mockUser);
            when(authUserMapper.findById(1L)).thenReturn(mockUser);
            assertThatThrownBy(() -> authService.reopenRegistration(2L, 1L, null))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("有效管理员");
            verify(authUserMapper, org.mockito.Mockito.never()).reopenRegistration(2L);
        }

        @Test
        void disableUser_cannotBypassRegistrationReview() {
            installManager(mockUser);
            AuthUser pending = pendingUser();
            when(authUserMapper.findById(2L)).thenReturn(pending);
            for (String status : java.util.List.of("pending", "rejected")) {
                pending.setStatus(status);
                assertThatThrownBy(() -> authService.disableUser(2L))
                        .isInstanceOf(BusinessException.class).hasMessageContaining("不能通过禁用绕过审核");
            }
            verify(authUserMapper, org.mockito.Mockito.never()).updateStatus(2L, "disabled");
        }

        private RegisterRequest registrationRequest() {
            RegisterRequest request = new RegisterRequest();
            request.setUsername("new.doctor");
            request.setPassword("Registration123!");
            request.setDisplayName("新医生");
            request.setContactInfo("内线 6123");
            request.setApplyRemark("肿瘤科病案查阅");
            return request;
        }

        private AuthUser pendingUser() {
            AuthUser user = new AuthUser();
            user.setId(2L);
            user.setUsername("new.doctor");
            user.setDisplayName("新医生");
            user.setPasswordHash(PasswordUtil.encode("Registration123!"));
            user.setRoleCode("READER");
            user.setRoleName("只读账号");
            user.setPermissionsCsv("record:read");
            user.setStatus("pending");
            user.setContactInfo("内线 6123");
            user.setApplyRemark("肿瘤科病案查阅");
            user.setAppliedAt(LocalDateTime.now());
            user.setPasswordVersion(1);
            return user;
        }

        private AuthRole role(String code) {
            AuthRole role = new AuthRole();
            role.setCode(code);
            role.setName("医生");
            return role;
        }
    }

    @Nested
    @DisplayName("listUsers 方法")
    class ListUsersTests {
        @Test
        @DisplayName("分页返回用户 Profile 列表")
        void listUsers_returnsProfiles() {
            when(authUserMapper.findAllWithPagination(0, 20, null, null, null)).thenReturn(List.of(mockUser));
            when(authUserMapper.countAll(null, null, null)).thenReturn(1);
            var page = authService.listUsersPaginated(1, 20, null, null, null);
            assertThat(page.getTotal()).isEqualTo(1L);
            var profiles = page.getList();
            assertThat(profiles).hasSize(1);
            assertThat(profiles.getFirst().getUsername()).isEqualTo("admin");
            assertThat(profiles.getFirst().getPermissions()).contains("user:manage");
        }
    }

    @Nested
    @DisplayName("disableUser 方法")
    class DisableUserTests {
        @Test
        @DisplayName("禁用普通用户返回影响行数")
        void disableUser_success() {
            installManager(mockUser);
            mockUser.setRoleCode("DOCTOR");
            installAdministrator(mockUser);
            when(authUserMapper.findById(1L)).thenReturn(mockUser);
            when(authUserMapper.updateStatus(1L, "disabled")).thenReturn(1);

            int result = authService.disableUser(1L);

            assertThat(result).isEqualTo(1);
            verify(authUserMapper).updateStatus(1L, "disabled");
        }
    }

    @Nested
    @DisplayName("currentUser 方法")
    class CurrentUserTests {
        @Test
        @DisplayName("未登录时返回 null")
        void currentUser_notLoggedIn() {
            assertThat(authService.currentUser()).isNull();
        }
    }

    @Nested
    @DisplayName("listRoles 方法")
    class ListRolesTests {
        @Test
        @DisplayName("返回所有角色列表")
        void listRoles_returnsRoles() {
            AuthRole role = new AuthRole();
            role.setCode("ADMIN");
            role.setName("管理员");
            when(authRoleMapper.findAll()).thenReturn(List.of(role));

            var roles = authService.listRoles();

            assertThat(roles).hasSize(1);
            assertThat(roles.getFirst().getCode()).isEqualTo("ADMIN");
        }
    }
}
