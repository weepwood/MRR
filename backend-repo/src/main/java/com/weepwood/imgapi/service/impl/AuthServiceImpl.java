package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.audit.OperationChanges;
import com.weepwood.imgapi.utils.PaginationUtils;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.common.Permissions;
import com.weepwood.imgapi.dto.req.AdminCreateUserRequest;
import com.weepwood.imgapi.dto.req.AdminResetPasswordRequest;
import com.weepwood.imgapi.dto.req.AuthUserUpdateRequest;
import com.weepwood.imgapi.dto.req.RegisterRequest;
import com.weepwood.imgapi.dto.req.RegistrationApprovalRequest;
import com.weepwood.imgapi.dto.req.RegistrationRejectionRequest;
import com.weepwood.imgapi.dto.req.RequiredPasswordChangeRequest;
import com.weepwood.imgapi.dto.req.UserRequest;
import com.weepwood.imgapi.dto.resp.AuthUserProfileDTO;
import com.weepwood.imgapi.dto.resp.LoginResponseDTO;
import com.weepwood.imgapi.dto.resp.PageResult;
import com.weepwood.imgapi.dto.resp.RegistrationResultDTO;
import com.weepwood.imgapi.dto.resp.UserCredentialResultDTO;
import com.weepwood.imgapi.entity.AuthRole;
import com.weepwood.imgapi.entity.AuthUser;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.AuthRoleMapper;
import com.weepwood.imgapi.mapper.AuthUserMapper;
import com.weepwood.imgapi.security.LoginRateLimiter;
import com.weepwood.imgapi.security.PublishedSeedCredentials;
import com.weepwood.imgapi.service.AuthService;
import com.weepwood.imgapi.setting.RuntimeSettingStore;
import com.weepwood.imgapi.setting.SettingRegistry;
import com.weepwood.imgapi.utils.AuthContext;
import com.weepwood.imgapi.utils.JwtUtil;
import com.weepwood.imgapi.utils.PasswordUtil;
import com.weepwood.imgapi.utils.PermissionResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class AuthServiceImpl implements AuthService {

    private static final Logger logger = LoggerFactory.getLogger(AuthServiceImpl.class);
    private static final Logger securityAudit = LoggerFactory.getLogger("SECURITY_AUDIT");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final char[] TEMPORARY_PASSWORD_ALPHABET =
            "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#$%".toCharArray();
    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{3,40}$");
    private static final int TEMPORARY_PASSWORD_LENGTH = 16;
    private static final int MIN_PASSWORD_LENGTH = 6;
    private static final int MAX_PASSWORD_LENGTH = 64;
    /**
     * 自助注册账号的默认角色，由 {@code V20261016120000__self_registration_readonly_role.sql} 种入。
     *
     * <p>必须是最小权限角色（仅 {@code record:read}）。审核通过需要管理员显式指定角色，
     * 但仅把 {@code pending} 改成 {@code active} 的操作会沿用既有 {@code role_code}，
     * 因此这里若给高权限角色，等于绕过审核授予病历编辑与下载能力。</p>
     */
    private static final String DEFAULT_REGISTER_ROLE = "READER";

    /**
     * 用户不存在时用于对齐耗时的 bcrypt 哈希。
     *
     * <p>不存在的用户若直接返回，响应比 bcrypt(12) 校验快约两个数量级，
     * 调用方可据此枚举有效账号。该哈希对应一个随机值，不可能匹配任何输入。</p>
     */
    private static final String TIMING_EQUALIZER_HASH = PasswordUtil.encode(UUID.randomUUID().toString());

    private final AuthUserMapper authUserMapper;
    private final AuthRoleMapper authRoleMapper;
    private final LoginRateLimiter rateLimiter;
    private final RuntimeSettingStore settingStore;

    public AuthServiceImpl(AuthUserMapper authUserMapper, AuthRoleMapper authRoleMapper,
                           LoginRateLimiter rateLimiter, RuntimeSettingStore settingStore) {
        this.authUserMapper = authUserMapper;
        this.authRoleMapper = authRoleMapper;
        this.rateLimiter = rateLimiter;
        this.settingStore = settingStore;
    }

    /**
     * 登录令牌有效期（毫秒）。
     * <p>
     * 取自系统设置 {@code sessionExpireMinutes}，管理员可在后台调整；
     * 设置不可用或取值非法时回落到 {@link JwtUtil#DEFAULT_ACCESS_TOKEN_EXPIRE_MILLIS}。
     * 仅影响新签发的令牌，已签发令牌仍按原有效期有效。
     * </p>
     */
    long accessTokenExpireMillis() {
        if (settingStore == null) {
            return JwtUtil.DEFAULT_ACCESS_TOKEN_EXPIRE_MILLIS;
        }
        int minutes = settingStore.intValue(SettingRegistry.SESSION_EXPIRE_MINUTES);
        if (minutes <= 0) {
            return JwtUtil.DEFAULT_ACCESS_TOKEN_EXPIRE_MILLIS;
        }
        return minutes * 60_000L;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LoginResponseDTO login(UserRequest req, String clientIp) {
        String username = Optional.ofNullable(req.getUsername()).map(String::trim).orElse("");
        String password = Optional.ofNullable(req.getPassword()).orElse("");

        if (!StringUtils.hasText(username) || !StringUtils.hasText(password)) {
            throw new IllegalArgumentException("用户名和密码不能为空");
        }

        String attemptKey = loginAttemptKey(username, clientIp);
        // 全局计数使用与数据库精确查找相同的用户名。
        if (rateLimiter.isLoginBlocked(attemptKey) || rateLimiter.isAccountBlocked(username)) {
            throw new BusinessException(429,
                    "登录尝试过于频繁，请 " + rateLimiter.loginLockWindowMinutes() + " 分钟后重试");
        }

        AuthUser user = authUserMapper.findByUsername(username);
        // 无论用户是否存在都执行一次 bcrypt，避免以响应耗时区分有效账号。
        String passwordHash = user != null ? user.getPasswordHash() : TIMING_EQUALIZER_HASH;
        boolean disabledSeed = PublishedSeedCredentials.DISABLED_MARKER.equals(passwordHash);
        boolean passwordMatches = PasswordUtil.matches(password, disabledSeed ? TIMING_EQUALIZER_HASH : passwordHash);
        if (user == null || disabledSeed || !passwordMatches || PublishedSeedCredentials.isPublishedSeed(passwordHash)) {
            rateLimiter.recordLoginFailure(attemptKey);
            rateLimiter.recordAccountFailure(username);
            throw new IllegalArgumentException("用户名或密码错误");
        }

        requireLoginAllowed(user, clientIp);
        if (user.isPasswordChangeRequired()
                && user.getTemporaryPasswordExpiresAt() != null
                && user.getTemporaryPasswordExpiresAt().isBefore(LocalDateTime.now())) {
            securityAudit.warn("event=USER_TEMP_PASSWORD_EXPIRED targetUserId={} username={} sourceIp={} result=DENIED",
                    user.getId(), user.getUsername(), clientIp);
            throw new BusinessException("临时密码已过期，请联系管理员重新生成");
        }

        rateLimiter.resetLoginFailures(attemptKey);
        rateLimiter.resetAccountFailures(username);
        LocalDateTime now = LocalDateTime.now();
        authUserMapper.updateLastLoginAt(user.getId(), now);
        user.setLastLoginAt(now);

        AuthSession session = toSession(user);
        return new LoginResponseDTO(
                JwtUtil.getToken(session, accessTokenExpireMillis(), JwtUtil.ACCESS_TOKEN_TYPE), session);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public RegistrationResultDTO register(RegisterRequest req, String clientIp) {
        if (rateLimiter.isRegisterBlocked(clientIp)) {
            throw new BusinessException(429, "注册请求过于频繁，请稍后重试");
        }
        // 成功与失败都计数，防止通过注册接口批量扫描用户名或灌入待审核队列。
        rateLimiter.recordRegisterAttempt(clientIp);
        String username = Optional.ofNullable(req.getUsername()).map(String::trim).orElse("");
        String password = Optional.ofNullable(req.getPassword()).orElse("");
        String displayName = Optional.ofNullable(req.getDisplayName()).map(String::trim).orElse("");
        validateRegistration(username, password, displayName);

        if (authUserMapper.findByUsername(username) != null) {
            throw new BusinessException("用户名已存在");
        }

        requireRole(DEFAULT_REGISTER_ROLE);
        LocalDateTime appliedAt = LocalDateTime.now();
        AuthUser user = new AuthUser();
        user.setUsername(username);
        user.setDisplayName(displayName);
        user.setPasswordHash(PasswordUtil.encode(password));
        user.setRoleCode(DEFAULT_REGISTER_ROLE);
        user.setStatus("pending");
        user.setContactInfo(trimToNull(req.getContactInfo()));
        user.setApplyRemark(trimToNull(req.getApplyRemark()));
        user.setAppliedAt(appliedAt);
        user.setMustChangePassword(false);
        user.setPasswordVersion(1);

        AuthUser created = insertAndReadUser(user, "注册申请保存失败，请稍后重试");
        persistSecurityChange("USER_REGISTRATION_SUBMITTED", null, created.getId(), null, null);
        auditSuccessAfterCommit(false, "event=USER_REGISTRATION_SUBMITTED targetUserId={} username={} sourceIp={} status=PENDING result=SUCCESS",
                created.getId(), username, clientIp);
        return new RegistrationResultDTO(
                created.getId(), created.getUsername(), created.getDisplayName(), created.getStatus(), created.getAppliedAt());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AuthUserProfileDTO approveRegistration(Long userId,
                                                   RegistrationApprovalRequest request,
                                                   Long administratorId,
                                                   String clientIp) {
        authRoleMapper.lockAdminRole();
        requireActiveAdministrator(administratorId);
        AuthUser target = requirePendingRegistration(userId);
        String roleCode = normalizeRoleCode(request.getRoleCode(), null);
        requireRole(roleCode);

        int updated = authUserMapper.approveRegistration(userId, roleCode, administratorId);
        if (updated == 0) {
            throw new BusinessException(409, "注册申请状态已发生变化，请刷新后重试");
        }

        AuthUser approved = authUserMapper.findById(userId);
        persistSecurityChange("USER_REGISTRATION_APPROVED", administratorId, userId, null, null);
        auditSuccessAfterCommit(false, "event=USER_REGISTRATION_APPROVED actorUserId={} targetUserId={} username={} roleCode={} sourceIp={} result=SUCCESS",
                administratorId, userId, target.getUsername(), roleCode, clientIp);
        if (approved != null) OperationChanges.account("REGISTRATION_APPROVE", target, approved.getRoleCode(), approved.getStatus(), approved.getDisplayName());
        return toProfile(approved);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AuthUserProfileDTO rejectRegistration(Long userId,
                                                  RegistrationRejectionRequest request,
                                                  Long administratorId,
                                                  String clientIp) {
        authRoleMapper.lockAdminRole();
        requireActiveAdministrator(administratorId);
        AuthUser target = requirePendingRegistration(userId);
        String rejectReason = trimToNull(request.getRejectReason());
        if (!StringUtils.hasText(rejectReason)) {
            throw new BusinessException("拒绝原因不能为空");
        }

        int updated = authUserMapper.rejectRegistration(userId, rejectReason, administratorId);
        if (updated == 0) {
            throw new BusinessException(409, "注册申请状态已发生变化，请刷新后重试");
        }

        AuthUser rejected = authUserMapper.findById(userId);
        persistSecurityChange("USER_REGISTRATION_REJECTED", administratorId, userId, null, null);
        auditSuccessAfterCommit(true, "event=USER_REGISTRATION_REJECTED actorUserId={} targetUserId={} username={} sourceIp={} reason={} result=SUCCESS",
                administratorId, userId, target.getUsername(), clientIp, sanitizeAuditText(rejectReason));
        if (rejected != null) OperationChanges.account("REGISTRATION_REJECT", target, rejected.getRoleCode(), rejected.getStatus(), rejected.getDisplayName());
        return toProfile(rejected);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AuthUserProfileDTO reopenRegistration(Long userId, Long administratorId, String clientIp) {
        // Serialize with role/status administration before validating the actor.
        authRoleMapper.lockAdminRole();
        requireActiveAdministrator(administratorId);
        AuthUser target = authUserMapper.findById(userId);
        if (target == null) {
            throw new BusinessException(404, "用户不存在");
        }
        if (!"rejected".equalsIgnoreCase(target.getStatus())) {
            throw new BusinessException(409, "只有已拒绝的注册申请可以恢复待审核");
        }
        if (authUserMapper.reopenRegistration(userId) != 1) {
            throw new BusinessException(409, "注册申请状态已发生变化，请刷新后重试");
        }
        OperationChanges.account("REGISTRATION_REOPEN", target, target.getRoleCode(), "pending", target.getDisplayName());
        persistSecurityChange("USER_REGISTRATION_REOPENED", administratorId, userId, null, null);
        auditSuccessAfterCommit(true, "event=USER_REGISTRATION_REOPENED actorUserId={} targetUserId={} username={} sourceIp={} result=SUCCESS",
                administratorId, userId, target.getUsername(), clientIp);
        return toProfile(authUserMapper.findById(userId));
    }

    @Override
    public AuthSession currentUser() {
        AuthSession session = AuthContext.getCurrentUser();
        if (session != null && session.isAdmin()) {
            session.setPermissions(adminPermissions());
        }
        return session;
    }

    @Override
    public PageResult<AuthUserProfileDTO> listUsersPaginated(int page, int size, String keyword, String roleCode, String status) {
        int normalizedPage = Math.max(page, 1);
        int normalizedSize = Math.min(Math.max(size, 1), 200);
        int offset = PaginationUtils.calculateOffset(normalizedPage, normalizedSize);
        String normalizedKeyword = trimToNull(keyword);
        String normalizedRoleCode = trimToNull(roleCode);
        String normalizedStatus = normalizeFilterStatus(status);
        List<AuthUser> users = authUserMapper.findAllWithPagination(
                offset, normalizedSize, normalizedKeyword, normalizedRoleCode, normalizedStatus);
        int total = authUserMapper.countAll(normalizedKeyword, normalizedRoleCode, normalizedStatus);
        return PageResult.of(users.stream().map(this::toProfile).toList(), total, normalizedPage, normalizedSize);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserCredentialResultDTO createUser(AdminCreateUserRequest request,
                                               Long administratorId,
                                               String clientIp) {
        authRoleMapper.lockAdminRole();
        requireActiveAdministrator(administratorId);
        String username = Optional.ofNullable(request.getUsername()).map(String::trim).orElse("");
        if (authUserMapper.findByUsername(username) != null) {
            throw new BusinessException("用户名已存在");
        }
        String roleCode = normalizeRoleCode(request.getRoleCode(), null);
        requireRole(roleCode);
        String requestedStatus = normalizeEditableStatus(request.getStatus());
        if (!"active".equals(requestedStatus)) {
            throw new BusinessException("创建用户时初始状态必须为启用；如暂不使用，请创建后再禁用账号");
        }
        int validHours = normalizeValidHours(request.getTemporaryPasswordValidHours());
        String temporaryPassword = generateTemporaryPassword();
        LocalDateTime expiresAt = LocalDateTime.now().plusHours(validHours);

        AuthUser user = new AuthUser();
        user.setUsername(username);
        user.setDisplayName(firstText(request.getDisplayName(), username));
        user.setPasswordHash(PasswordUtil.encode(temporaryPassword));
        user.setRoleCode(roleCode);
        user.setStatus("active");
        user.setMustChangePassword(true);
        user.setPasswordVersion(1);
        user.setTemporaryPasswordExpiresAt(expiresAt);
        user.setCreatedBy(administratorId);
        AuthUser created = insertAndReadUser(user, "用户保存失败，请稍后重试");
        persistSecurityChange("USER_CREATED", administratorId, created.getId(), null, null);
        auditSuccessAfterCommit(false, "event=USER_CREATED actorUserId={} targetUserId={} username={} roleCode={} sourceIp={} tempExpiresAt={} result=SUCCESS",
                administratorId, created.getId(), username, roleCode, clientIp, expiresAt);
        return new UserCredentialResultDTO(toProfile(created), temporaryPassword, expiresAt);
    }

    private AuthUser insertAndReadUser(AuthUser user, String failureMessage) {
        try {
            if (authUserMapper.insertUser(user) != 1) {
                throw new BusinessException(failureMessage);
            }
        } catch (DuplicateKeyException exception) {
            throw new BusinessException("用户名已存在");
        }
        AuthUser created = authUserMapper.findByUsername(user.getUsername());
        if (created == null || created.getId() == null || !user.getUsername().equals(created.getUsername())) {
            throw new BusinessException(failureMessage);
        }
        return created;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserCredentialResultDTO resetPassword(Long userId,
                                                  AdminResetPasswordRequest request,
                                                  Long administratorId,
                                                  String clientIp) {
        if (userId == null || administratorId == null) {
            throw new BusinessException("用户信息无效");
        }
        if (userId.equals(administratorId)) {
            throw new BusinessException("不能通过管理员重置接口修改自己的密码，请使用个人修改密码功能");
        }

        authRoleMapper.lockAdminRole();
        AuthUser administrator = requireActiveAdministrator(administratorId);
        if (!PasswordUtil.matches(request.getAdministratorPassword(), administrator.getPasswordHash())) {
            securityAudit.warn("event=USER_PASSWORD_RESET actorUserId={} targetUserId={} sourceIp={} result=DENIED reason=ADMIN_PASSWORD_MISMATCH",
                    administratorId, userId, clientIp);
            throw new BusinessException("当前管理员密码验证失败");
        }

        AuthUser target = authUserMapper.findById(userId);
        if (target == null) {
            throw new BusinessException("用户不存在");
        }
        if (!"active".equalsIgnoreCase(target.getStatus())) {
            throw new BusinessException("仅已启用账号可以重置密码");
        }

        int validHours = normalizeValidHours(request.getTemporaryPasswordValidHours());
        String temporaryPassword = generateTemporaryPassword();
        LocalDateTime expiresAt = LocalDateTime.now().plusHours(validHours);
        if (authUserMapper.resetPassword(userId, PasswordUtil.encode(temporaryPassword), expiresAt,
                administratorId, target.effectivePasswordVersion()) != 1) {
            throw credentialChanged();
        }

        AuthUser updated = authUserMapper.findById(userId);
        if (updated == null || !userId.equals(updated.getId()) || !updated.isPasswordChangeRequired()
                || updated.effectivePasswordVersion() != target.effectivePasswordVersion() + 1) {
            throw credentialChanged();
        }
        persistSecurityChange("USER_PASSWORD_RESET", administratorId, userId, null, null);
        auditSuccessAfterCommit(true, "event=USER_PASSWORD_RESET actorUserId={} targetUserId={} username={} sourceIp={} passwordVersion={} tempExpiresAt={} result=SUCCESS",
                administratorId, userId, target.getUsername(), clientIp,
                updated.effectivePasswordVersion(), expiresAt);
        return new UserCredentialResultDTO(toProfile(updated), temporaryPassword, expiresAt);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void changeRequiredPassword(Long userId,
                                       RequiredPasswordChangeRequest request,
                                       String clientIp) {
        AuthUser user = authUserMapper.findById(userId);
        if (user == null) {
            throw new BusinessException("用户不存在");
        }
        if (!user.isPasswordChangeRequired()) {
            throw new BusinessException("当前账号不需要执行首次改密");
        }
        if (user.getTemporaryPasswordExpiresAt() != null
                && user.getTemporaryPasswordExpiresAt().isBefore(LocalDateTime.now())) {
            throw new BusinessException("临时密码已过期，请联系管理员重新生成");
        }
        if (!PasswordUtil.matches(request.getCurrentPassword(), user.getPasswordHash())) {
            throw new BusinessException("当前密码错误");
        }
        if (!request.getNewPassword().equals(request.getConfirmPassword())) {
            throw new BusinessException("两次输入的新密码不一致");
        }
        validatePassword(request.getNewPassword());
        if (request.getCurrentPassword().equals(request.getNewPassword())) {
            throw new BusinessException("新密码不能与当前密码相同");
        }

        String passwordHash = PasswordUtil.encode(request.getNewPassword());
        requireCurrentCredentialSession(userId);
        if (authUserMapper.changePassword(userId, passwordHash,
                user.effectivePasswordVersion(), true) != 1) {
            throw credentialChanged();
        }
        persistSecurityChange("USER_FIRST_PASSWORD_CHANGED", userId, userId, null, null);
        auditSuccessAfterCommit(false, "event=USER_FIRST_PASSWORD_CHANGED actorUserId={} targetUserId={} sourceIp={} result=SUCCESS",
                userId, userId, clientIp);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AuthUserProfileDTO updateUser(Long id, AuthUserUpdateRequest request) {
        // 必须先获得同一把数据库锁，再复核操作者、读取目标和活动管理员数量。
        authRoleMapper.lockAdminRole();
        requireCurrentPermission(Permissions.USER_MANAGE);
        AuthUser user = authUserMapper.findById(id);
        if (user == null) {
            return null;
        }
        if ("pending".equalsIgnoreCase(user.getStatus()) || "rejected".equalsIgnoreCase(user.getStatus())) {
            throw new BusinessException(409, "注册申请账号必须通过专用审核操作处理，不能通过编辑直接启用");
        }

        String nextRoleCode = normalizeRoleCode(request.getRoleCode(), null);
        requireRole(nextRoleCode);
        String nextStatus = normalizeEditableStatus(request.getStatus());
        if (isLastActiveAdmin(user)
                && (!"ADMIN".equalsIgnoreCase(nextRoleCode) || !"active".equalsIgnoreCase(nextStatus))) {
            throw lastActiveAdminRequired();
        }

        AuthUser previous = new AuthUser();
        previous.setDisplayName(user.getDisplayName());
        previous.setRoleCode(user.getRoleCode());
        previous.setStatus(user.getStatus());
        user.setDisplayName(StringUtils.hasText(request.getDisplayName()) ? request.getDisplayName().trim() : null);
        user.setRoleCode(nextRoleCode);
        user.setStatus(nextStatus);
        int updated = authUserMapper.updateUser(user);
        if (updated == 0) {
            return null;
        }
        persistSecurityChange("USER_ROLE_OR_STATUS_CHANGED", AuthContext.getCurrentUser().getId(), id, null, null);
        auditSuccessAfterCommit(false, "event=USER_ROLE_OR_STATUS_CHANGED actorUserId={} targetUserId={} roleCode={} status={} result=SUCCESS",
                AuthContext.getCurrentUser() == null ? null : AuthContext.getCurrentUser().getId(),
                id, nextRoleCode, nextStatus);
        AuthUser saved = authUserMapper.findById(id);
        if (saved != null) OperationChanges.account("USER_UPDATED", previous, saved.getRoleCode(), saved.getStatus(), saved.getDisplayName());
        return toProfile(saved);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int disableUser(Long id) {
        authRoleMapper.lockAdminRole();
        requireCurrentPermission(Permissions.USER_MANAGE);
        AuthUser user = authUserMapper.findById(id);
        if (user == null) {
            return 0;
        }
        if ("pending".equalsIgnoreCase(user.getStatus()) || "rejected".equalsIgnoreCase(user.getStatus())) {
            throw new BusinessException(409, "注册申请账号必须通过专用审核操作处理，不能通过禁用绕过审核");
        }
        if (isLastActiveAdmin(user)) {
            throw lastActiveAdminRequired();
        }
        int updated = authUserMapper.updateStatus(id, "disabled");
        if (updated > 0) {
            OperationChanges.account("USER_DISABLED", user, user.getRoleCode(), "disabled", user.getDisplayName());
            persistSecurityChange("USER_DISABLED", AuthContext.getCurrentUser().getId(), id, null, null);
            auditSuccessAfterCommit(true, "event=USER_DISABLED actorUserId={} targetUserId={} previousStatus={} result=SUCCESS",
                    AuthContext.getCurrentUser() == null ? null : AuthContext.getCurrentUser().getId(),
                    id, user.getStatus());
        }
        return updated;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void changePassword(Long userId, String oldPassword, String newPassword) {
        validatePassword(newPassword);
        AuthUser user = authUserMapper.findById(userId);
        if (user == null) {
            throw new BusinessException("用户不存在");
        }
        if (!PasswordUtil.matches(oldPassword, user.getPasswordHash())) {
            throw new IllegalArgumentException("原密码错误");
        }
        if (oldPassword.equals(newPassword)) {
            throw new BusinessException("新密码不能与原密码相同");
        }
        String passwordHash = PasswordUtil.encode(newPassword);
        requireCurrentCredentialSession(userId);
        if (authUserMapper.changePassword(userId, passwordHash,
                user.effectivePasswordVersion(), false) != 1) {
            throw credentialChanged();
        }
        persistSecurityChange("USER_PASSWORD_CHANGED", userId, userId, null, null);
        auditSuccessAfterCommit(false, "event=USER_PASSWORD_CHANGED actorUserId={} targetUserId={} result=SUCCESS", userId, userId);
    }

    @Override
    public List<AuthRole> listRoles() {
        return authRoleMapper.findAll();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AuthRole updateRole(String code, String name, String description, String permissions, Integer sortOrder, String expectedVersion) {
        authRoleMapper.lockAdminRole();
        requireCurrentPermission(Permissions.ROLE_MANAGE);
        AuthRole role = authRoleMapper.findByCode(code);
        if (role == null) {
            throw new IllegalArgumentException("角色不存在: " + code);
        }
        if (expectedVersion == null || !expectedVersion.equals(role.getEditVersion())) {
            throw new BusinessException(409, "角色已被其他操作修改，请刷新后重新编辑");
        }
        if (isAdminRole(role.getCode())) {
            throw new BusinessException(403, "管理员角色不可修改");
        }
        if (name != null && !StringUtils.hasText(name)) {
            throw new BusinessException("角色名称不能为空");
        }
        // Compare stored grants before expanding inheritance. A repeated field is not a permission change.
        boolean permissionsEdited = permissions != null && !java.util.Set.copyOf(splitPermissions(permissions))
                .equals(java.util.Set.copyOf(splitPermissions(role.getPermissions())));
        OperationChanges.role(role, name, description, sortOrder, splitPermissions(role.getPermissions()),
                splitPermissions(permissionsEdited ? permissions : role.getPermissions()));
        if (name != null) role.setName(name);
        if (description != null) role.setDescription(description);
        if (permissionsEdited) role.setPermissions(permissions);
        if (sortOrder != null) role.setSortOrder(sortOrder);
        if (authRoleMapper.update(role) != 1) {
            throw new BusinessException(409, "角色状态已发生变化，请刷新后重试");
        }
        Long actorId = AuthContext.getCurrentUser().getId();
        String roleCode = role.getCode();
        // A successful security event must refer to the committed role change, not a rolled-back write.
        persistSecurityChange("ROLE_UPDATED", actorId, null, roleCode, permissionsEdited);
        auditSuccessAfterCommit(false, "event=ROLE_UPDATED actorUserId={} roleCode={} permissionsEdited={} result=SUCCESS",
                actorId, roleCode, permissionsEdited);
        return role;
    }

    /** Business success facts belong to the same transaction as the mutation. */
    private void persistSecurityChange(String event, Long actor, Long target, String role, Boolean permissionsEdited) {
        try {
            if (authUserMapper.insertSecurityChangeAudit(event, actor, target, role, permissionsEdited) != 1) {
                throw new BusinessException(503, "安全审计暂不可用，请稍后重试");
            }
        } catch (org.springframework.dao.DataAccessException failure) {
            // Do not expose SQL, parameter values, or database details to callers.
            throw new BusinessException(503, "安全审计暂不可用，请稍后重试");
        }
    }

    /** Capture immutable event arguments now; publish success only after the enclosing transaction commits. */
    private void auditSuccessAfterCommit(boolean warning, String template, Object... arguments) {
        Runnable publish = () -> {
            if (warning) securityAudit.warn(template, arguments);
            else securityAudit.info(template, arguments);
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCommit() { publish.run(); }
                    });
        } else {
            // Non-transactional callers (including direct unit tests) have no pending commit.
            publish.run();
        }
    }

    private void requireLoginAllowed(AuthUser user, String clientIp) {
        String status = Optional.ofNullable(user.getStatus()).orElse("").toLowerCase(Locale.ROOT);
        if ("active".equals(status)) {
            return;
        }
        securityAudit.warn("event=USER_LOGIN_STATUS_DENIED targetUserId={} username={} status={} sourceIp={} result=DENIED",
                user.getId(), user.getUsername(), status, clientIp);
        if ("pending".equals(status)) {
            throw new BusinessException(403, "账号正在等待管理员审核");
        }
        if ("rejected".equals(status)) {
            throw new BusinessException(403, "账号注册申请已被拒绝，请联系管理员");
        }
        if ("disabled".equals(status)) {
            throw new BusinessException(403, "账号已被停用，请联系管理员");
        }
        throw new BusinessException(403, "账号状态异常，请联系管理员");
    }

    private AuthUser requirePendingRegistration(Long userId) {
        if (userId == null) {
            throw new BusinessException("用户信息无效");
        }
        AuthUser target = authUserMapper.findById(userId);
        if (target == null) {
            throw new BusinessException(404, "用户不存在");
        }
        if (!"pending".equalsIgnoreCase(target.getStatus())) {
            throw new BusinessException(409, "只有待审核的注册申请可以执行该操作");
        }
        return target;
    }

    private AuthSession toSession(AuthUser user) {
        AuthSession session = new AuthSession();
        session.setId(user.getId());
        session.setUsername(user.getUsername());
        session.setDisplayName(firstText(user.getDisplayName(), user.getUsername()));
        session.setRoleCode(user.getRoleCode());
        session.setRoleName(firstText(user.getRoleName(), user.getRoleCode()));
        session.setPermissions(isAdminRole(user.getRoleCode())
                ? adminPermissions()
                : new ArrayList<>(PermissionResolver.resolve(splitPermissions(user.getPermissionsCsv()))));
        session.setStatus(user.getStatus());
        session.setMustChangePassword(user.isPasswordChangeRequired());
        session.setPasswordVersion(user.effectivePasswordVersion());
        session.setTemporaryPasswordExpiresAt(user.getTemporaryPasswordExpiresAt());
        session.setLastLoginAt(user.getLastLoginAt());
        return session;
    }

    private AuthUserProfileDTO toProfile(AuthUser user) {
        if (user == null) {
            return null;
        }
        AuthUserProfileDTO profile = new AuthUserProfileDTO();
        profile.setId(user.getId());
        profile.setUsername(user.getUsername());
        profile.setDisplayName(firstText(user.getDisplayName(), user.getUsername()));
        profile.setRoleCode(user.getRoleCode());
        profile.setRoleName(firstText(user.getRoleName(), user.getRoleCode()));
        profile.setPermissions(isAdminRole(user.getRoleCode())
                ? adminPermissions()
                : new ArrayList<>(PermissionResolver.resolve(splitPermissions(user.getPermissionsCsv()))));
        profile.setStatus(user.getStatus());
        profile.setContactInfo(user.getContactInfo());
        profile.setApplyRemark(user.getApplyRemark());
        profile.setAppliedAt(user.getAppliedAt());
        profile.setReviewedAt(user.getReviewedAt());
        profile.setReviewedBy(user.getReviewedBy());
        profile.setRejectReason(user.getRejectReason());
        profile.setMustChangePassword(user.isPasswordChangeRequired());
        profile.setPasswordVersion(user.effectivePasswordVersion());
        profile.setPasswordChangedAt(user.getPasswordChangedAt());
        profile.setTemporaryPasswordExpiresAt(user.getTemporaryPasswordExpiresAt());
        profile.setPasswordResetAt(user.getPasswordResetAt());
        profile.setPasswordResetBy(user.getPasswordResetBy());
        profile.setLastLoginAt(user.getLastLoginAt());
        profile.setCreatedAt(user.getCreatedAt());
        profile.setUpdatedAt(user.getUpdatedAt());
        return profile;
    }

    /** 在共同事务锁后读取实际角色权限，不信任请求进入时的权限快照。 */
    private void requireCurrentPermission(String permission) {
        AuthSession session = AuthContext.getCurrentUser();
        if (session != null && session.getId() != null) {
            authUserMapper.lockAuthorizationActor(session.getId());
        }
        AuthUser current = currentAuthorizationActor(session);
        if (current == null || !"active".equalsIgnoreCase(current.getStatus())
                || current.isPasswordChangeRequired()
                || current.effectivePasswordVersion() != session.effectivePasswordVersion()
                || !toSession(current).hasPermission(permission)) {
            throw new BusinessException(403, "当前账号没有操作权限");
        }
    }

    /** HTTP calls re-observe the verified session after taking the existing authorization locks. */
    private AuthUser currentAuthorizationActor(AuthSession session) {
        if (session == null || session.getId() == null) return null;
        String hash = AuthContext.getCurrentTokenHash();
        if (hash == null) return authUserMapper.findSessionById(session.getId());
        var current = authUserMapper.observeSession(session.getId(), hash);
        return current != null && Boolean.FALSE.equals(current.getTokenRevoked()) ? current : null;
    }

    private void requireCurrentCredentialSession(Long userId) {
        // Internal callers retain the existing credential CAS contract; HTTP auth supplies the hash.
        if (AuthContext.getCurrentTokenHash() == null) return;
        AuthSession session = AuthContext.getCurrentUser();
        if (session == null || !java.util.Objects.equals(userId, session.getId())) {
            throw new BusinessException(403, "当前账号没有操作权限");
        }
        authUserMapper.lockAuthorizationActor(userId);
        AuthUser current = currentAuthorizationActor(session);
        if (current == null || !"active".equalsIgnoreCase(current.getStatus())
                || current.effectivePasswordVersion() != session.effectivePasswordVersion()) {
            throw new BusinessException(403, "当前账号没有操作权限");
        }
    }

    private AuthUser requireActiveAdministrator(Long administratorId) {
        if (administratorId == null) {
            throw new BusinessException("管理员信息无效");
        }
        AuthSession session = AuthContext.getCurrentUser();
        if (session == null || !administratorId.equals(session.getId())) {
            throw new BusinessException(403, "当前账号不是有效管理员");
        }
        authUserMapper.lockAuthorizationActor(administratorId);
        if (AuthContext.getCurrentTokenHash() != null && currentAuthorizationActor(session) == null) {
            throw new BusinessException(403, "当前账号没有操作权限");
        }
        AuthUser administrator = authUserMapper.findById(administratorId);
        if (administrator == null
                || !"ADMIN".equalsIgnoreCase(administrator.getRoleCode())
                || !"active".equalsIgnoreCase(administrator.getStatus())
                || administrator.isPasswordChangeRequired()
                || administrator.effectivePasswordVersion() != session.effectivePasswordVersion()) {
            throw new BusinessException("当前账号不是有效管理员");
        }
        return administrator;
    }

    private boolean isLastActiveAdmin(AuthUser user) {
        return user != null
                && "ADMIN".equalsIgnoreCase(user.getRoleCode())
                && "active".equalsIgnoreCase(user.getStatus())
                && authUserMapper.countActiveAdmins() <= 1;
    }

    private BusinessException credentialChanged() {
        return new BusinessException(409, "账号状态或凭据已变化，请刷新后重试");
    }

    private BusinessException lastActiveAdminRequired() {
        return new BusinessException(409, "不能停用或降级最后一个有效管理员", "LAST_ACTIVE_ADMIN_REQUIRED");
    }

    private AuthRole requireRole(String roleCode) {
        AuthRole role = authRoleMapper.findByCode(roleCode);
        if (role == null) {
            throw new BusinessException("角色不存在: " + roleCode);
        }
        return role;
    }

    private String generateTemporaryPassword() {
        StringBuilder password = new StringBuilder(TEMPORARY_PASSWORD_LENGTH);
        for (int i = 0; i < TEMPORARY_PASSWORD_LENGTH; i++) {
            password.append(TEMPORARY_PASSWORD_ALPHABET[
                    SECURE_RANDOM.nextInt(TEMPORARY_PASSWORD_ALPHABET.length)]);
        }
        return password.toString();
    }

    private void validateRegistration(String username, String password, String displayName) {
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            throw new IllegalArgumentException("用户名长度应为3到40位，且只能包含字母、数字、点、下划线和短横线");
        }
        if (!StringUtils.hasText(displayName) || displayName.length() > 80) {
            throw new IllegalArgumentException("显示名称不能为空且不能超过80个字符");
        }
        validatePassword(password);
    }

    private void validatePassword(String password) {
        if (password == null || password.length() < MIN_PASSWORD_LENGTH || password.length() > MAX_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("密码长度应为 6 到 64 位");
        }
    }

    private int normalizeValidHours(Integer hours) {
        int normalized = hours == null ? 24 : hours;
        if (normalized < 1 || normalized > 168) {
            throw new IllegalArgumentException("临时密码有效期应为 1 到 168 小时");
        }
        return normalized;
    }

    private String normalizeEditableStatus(String status) {
        String normalized = Optional.ofNullable(status).map(String::trim).orElse("active").toLowerCase(Locale.ROOT);
        if (!"active".equals(normalized) && !"disabled".equals(normalized)) {
            throw new BusinessException("编辑用户时状态只能是 active 或 disabled");
        }
        return normalized;
    }

    private String normalizeFilterStatus(String status) {
        String normalized = Optional.ofNullable(trimToNull(status))
                .map(value -> value.toLowerCase(Locale.ROOT))
                .orElse(null);
        if (normalized == null) {
            return null;
        }
        if (!List.of("pending", "active", "rejected", "disabled").contains(normalized)) {
            throw new BusinessException("用户状态筛选值无效");
        }
        return normalized;
    }

    private String normalizeRoleCode(String roleCode, String fallback) {
        String normalized = Optional.ofNullable(roleCode).map(String::trim).filter(StringUtils::hasText)
                .orElse(fallback);
        if (!StringUtils.hasText(normalized)) {
            throw new BusinessException("角色不能为空");
        }
        return normalized.toUpperCase(Locale.ROOT);
    }

    private String loginAttemptKey(String username, String clientIp) {
        String normalizedUser = Optional.ofNullable(username).map(String::trim)
                .orElse("").toLowerCase(Locale.ROOT);
        String normalizedIp = Optional.ofNullable(clientIp).map(String::trim)
                .filter(StringUtils::hasText).orElse("unknown");
        return normalizedUser + "|" + normalizedIp;
    }

    private boolean isAdminRole(String roleCode) {
        return "ADMIN".equalsIgnoreCase(roleCode);
    }

    private ArrayList<String> adminPermissions() {
        return new ArrayList<>(PermissionResolver.resolve(Permissions.ALL_PERMISSIONS));
    }

    private List<String> splitPermissions(String rawPermissions) {
        if (!StringUtils.hasText(rawPermissions)) {
            return Collections.emptyList();
        }
        return java.util.Arrays.stream(rawPermissions.split(","))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .distinct()
                .toList();
    }

    private String firstText(String primary, String fallback) {
        return StringUtils.hasText(primary) ? primary.trim() : fallback;
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }

    private String sanitizeAuditText(String value) {
        if (value == null) {
            return null;
        }
        return value.replace('\n', ' ').replace('\r', ' ');
    }
}
