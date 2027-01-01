package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.AuthenticatedOnly;
import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.dto.req.AdminCreateUserRequest;
import com.weepwood.imgapi.dto.req.AdminResetPasswordRequest;
import com.weepwood.imgapi.dto.req.AuthRoleUpdateRequest;
import com.weepwood.imgapi.dto.req.AuthUserUpdateRequest;
import com.weepwood.imgapi.dto.req.ChangePasswordRequest;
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
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.TokenBlacklist;
import com.weepwood.imgapi.service.AuthService;
import com.weepwood.imgapi.utils.AuthContext;
import com.weepwood.imgapi.utils.IpUtil;
import com.weepwood.imgapi.utils.JwtUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "Auth API", description = "Authentication and permission management")
@RestController
@RequestMapping("/api/v1/auth")
public class UserController {
    private static final Logger logger = LoggerFactory.getLogger(UserController.class);

    private final AuthService authService;
    private final TokenBlacklist tokenBlacklist;

    public UserController(AuthService authService, TokenBlacklist tokenBlacklist) {
        this.authService = authService;
        this.tokenBlacklist = tokenBlacklist;
    }

    @Operation(summary = "用户登录")
    @PostMapping("/login")
    public Result<LoginResponseDTO> login(@Valid @RequestBody UserRequest req,
                                          HttpServletRequest httpRequest) {
        LoginResponseDTO response;
        try {
            response = authService.login(req, IpUtil.getClientIp(httpRequest));
        } catch (IllegalArgumentException exception) {
            if ("用户名或密码错误".equals(exception.getMessage())) {
                return Result.<LoginResponseDTO>unauthorized("用户名或密码错误");
            }
            throw exception;
        }
        if (response.getToken() == null || response.getToken().isBlank()) {
            return Result.<LoginResponseDTO>unauthorized("用户名或密码错误");
        }
        if (response.getUser() != null) {
            com.weepwood.imgapi.audit.UserOperation.authenticated(httpRequest, response.getUser().getUsername());
        }
        logger.info("Login succeeded, nextAction={}", response.getNextAction());
        return Result.success("登录成功", response);
    }

    @Operation(summary = "提交用户注册申请")
    @PostMapping("/register")
    public Result<RegistrationResultDTO> register(@Valid @RequestBody RegisterRequest req,
                                                   HttpServletRequest httpRequest) {
        RegistrationResultDTO registration = authService.register(req, IpUtil.getClientIp(httpRequest));
        return Result.success("注册申请已提交，请等待管理员审核", registration);
    }

    @Operation(summary = "当前用户")
    @AuthenticatedOnly
    @GetMapping("/me")
    public Result<AuthSession> currentUser() {
        AuthSession session = authService.currentUser();
        if (session == null) {
            return Result.<AuthSession>unauthorized("未登录或 Token 已过期");
        }
        return Result.<AuthSession>success("success").data(session);
    }

    @Operation(summary = "管理员创建用户")
    @RequirePermissions({"user:manage"})
    @PostMapping("/users")
    public Result<UserCredentialResultDTO> createUser(@Valid @RequestBody AdminCreateUserRequest request,
                                                       HttpServletRequest httpRequest) {
        AuthSession administrator = requireCurrentUser();
        UserCredentialResultDTO created = authService.createUser(
                request, administrator.getId(), IpUtil.getClientIp(httpRequest));
        return Result.success("用户创建成功，临时密码只显示一次", created);
    }

    @Operation(summary = "获取用户列表（支持分页）")
    @RequirePermissions({"user:manage"})
    @GetMapping("/users")
    public Result<PageResult<AuthUserProfileDTO>> listUsers(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String roleCode,
            @RequestParam(required = false) String status) {
        return Result.<PageResult<AuthUserProfileDTO>>success("success")
                .data(authService.listUsersPaginated(page, size, keyword, roleCode, status));
    }

    @Operation(summary = "审核通过注册申请")
    @RequirePermissions({"user:manage"})
    @PostMapping("/users/{id}/registration/approve")
    public Result<AuthUserProfileDTO> approveRegistration(@PathVariable Long id,
                                                           @Valid @RequestBody RegistrationApprovalRequest request,
                                                           HttpServletRequest httpRequest) {
        AuthSession administrator = requireCurrentUser();
        AuthUserProfileDTO approved = authService.approveRegistration(
                id, request, administrator.getId(), IpUtil.getClientIp(httpRequest));
        return Result.success("注册申请已通过，用户现在可以登录", approved);
    }

    @Operation(summary = "拒绝注册申请")
    @RequirePermissions({"user:manage"})
    @PostMapping("/users/{id}/registration/reject")
    public Result<AuthUserProfileDTO> rejectRegistration(@PathVariable Long id,
                                                          @Valid @RequestBody RegistrationRejectionRequest request,
                                                          HttpServletRequest httpRequest) {
        AuthSession administrator = requireCurrentUser();
        AuthUserProfileDTO rejected = authService.rejectRegistration(
                id, request, administrator.getId(), IpUtil.getClientIp(httpRequest));
        return Result.success("注册申请已拒绝", rejected);
    }

    @Operation(summary = "恢复已拒绝注册申请为待审核")
    @RequirePermissions({"user:manage"})
    @PostMapping("/users/{id}/registration/reopen")
    public Result<AuthUserProfileDTO> reopenRegistration(@PathVariable Long id, HttpServletRequest httpRequest) {
        AuthSession administrator = requireCurrentUser();
        return Result.success("注册申请已恢复待审核", authService.reopenRegistration(
                id, administrator.getId(), IpUtil.getClientIp(httpRequest)));
    }

    @Operation(summary = "管理员重置用户密码")
    @RequirePermissions({"user:manage"})
    @PostMapping("/users/{id}/password/reset")
    public Result<UserCredentialResultDTO> resetPassword(@PathVariable Long id,
                                                          @Valid @RequestBody AdminResetPasswordRequest request,
                                                          HttpServletRequest httpRequest) {
        AuthSession administrator = requireCurrentUser();
        UserCredentialResultDTO result = authService.resetPassword(
                id, request, administrator.getId(), IpUtil.getClientIp(httpRequest));
        return Result.success("密码已重置，临时密码只显示一次", result);
    }

    @Operation(summary = "首次登录或重置后强制修改密码")
    @AuthenticatedOnly
    @PostMapping("/password/required-change")
    public Result<Void> changeRequiredPassword(@Valid @RequestBody RequiredPasswordChangeRequest request,
                                                HttpServletRequest httpRequest) {
        AuthSession session = requireCurrentUser();
        authService.changeRequiredPassword(session.getId(), request, IpUtil.getClientIp(httpRequest));
        // passwordVersion 已使所有旧会话失效，不把后置撤销失败伪报为密码修改失败。
        AuthContext.clear();
        return Result.success("密码修改成功，请使用新密码重新登录");
    }

    @Operation(summary = "获取角色列表")
    @RequirePermissions({"role:read"})
    @GetMapping("/roles")
    public Result<List<AuthRole>> listRoles() {
        return Result.<List<AuthRole>>success("success").data(authService.listRoles());
    }

    @Operation(summary = "更新角色信息")
    @RequirePermissions({"role:manage"})
    @PutMapping("/roles/{code}")
    public Result<AuthRole> updateRole(@PathVariable String code,
                                       @Valid @RequestBody AuthRoleUpdateRequest request) {
        AuthRole role = authService.updateRole(
                code, request.getName(), request.getDescription(), request.getPermissions(), request.getSortOrder(), request.getExpectedVersion());
        return Result.<AuthRole>success("角色更新成功").data(role);
    }

    @Operation(summary = "更新用户信息")
    @RequirePermissions({"user:manage"})
    @PutMapping("/users/{id}")
    public Result<AuthUserProfileDTO> updateUser(@PathVariable Long id,
                                                  @Valid @RequestBody AuthUserUpdateRequest request) {
        AuthSession session = requireCurrentUser();
        if (session.getId().equals(id) && "disabled".equalsIgnoreCase(request.getStatus())) {
            return Result.<AuthUserProfileDTO>fail(409, "不能禁用当前登录账号");
        }
        AuthUserProfileDTO updated = authService.updateUser(id, request);
        if (updated == null) {
            return Result.<AuthUserProfileDTO>notFound("用户不存在");
        }
        return Result.<AuthUserProfileDTO>success("更新成功").data(updated);
    }

    @Operation(summary = "禁用用户账号")
    @RequirePermissions({"user:manage"})
    @DeleteMapping("/users/{id}")
    public Result<Void> disableUser(@PathVariable Long id) {
        AuthSession session = requireCurrentUser();
        if (session.getId().equals(id)) {
            return Result.<Void>fail(409, "不能禁用当前登录账号");
        }
        int updated = authService.disableUser(id);
        if (updated == 0) {
            return Result.<Void>notFound("用户不存在");
        }
        return Result.<Void>success("禁用成功");
    }

    @Operation(summary = "用户登出")
    @AuthenticatedOnly
    @PostMapping("/logout")
    public Result<String> logout(HttpServletRequest request) {
        revokeCurrentToken(request);
        AuthContext.clear();
        return Result.success("已登出");
    }

    @Operation(summary = "修改当前用户密码")
    @AuthenticatedOnly
    @PostMapping("/password/edit")
    public Result<Void> changePassword(@Valid @RequestBody ChangePasswordRequest request,
                                       HttpServletRequest httpRequest) {
        AuthSession session = requireCurrentUser();
        authService.changePassword(session.getId(), request.getPassword(), request.getNewPassword());
        // passwordVersion 已使所有旧会话失效。
        AuthContext.clear();
        return Result.success("密码修改成功，请重新登录");
    }

    private AuthSession requireCurrentUser() {
        AuthSession session = AuthContext.getCurrentUser();
        if (session == null || session.getId() == null) {
            throw new BusinessException(401, "未登录或 Token 已过期");
        }
        return session;
    }

    private void revokeCurrentToken(HttpServletRequest request) {
        // 未登录属于 401，不能被下面的撤销失败分支吞成 503。
        AuthSession session = requireCurrentUser();
        String authorization = request.getHeader("Authorization");
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return;
        }
        String token = authorization.substring(7).trim();
        try {
            JwtUtil.VerifiedToken verified = JwtUtil.verifyToken(token);
            tokenBlacklist.revokeForUser(session.getId(), verified.jti(), verified.expiresAtMillis());
        } catch (Exception e) {
            logger.warn("Unable to revoke current token");
            throw new BusinessException(503, "会话撤销暂时不可用，请稍后重试");
        }
    }
}
