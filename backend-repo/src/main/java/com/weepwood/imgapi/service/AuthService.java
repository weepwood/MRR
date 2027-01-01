package com.weepwood.imgapi.service;

import com.weepwood.imgapi.common.AuthSession;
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

import java.util.List;

public interface AuthService {
    default LoginResponseDTO login(UserRequest req) {
        return login(req, null);
    }

    LoginResponseDTO login(UserRequest req, String clientIp);

    default RegistrationResultDTO register(RegisterRequest req) {
        return register(req, null);
    }

    RegistrationResultDTO register(RegisterRequest req, String clientIp);

    AuthUserProfileDTO approveRegistration(Long userId,
                                            RegistrationApprovalRequest request,
                                            Long administratorId,
                                            String clientIp);

    AuthUserProfileDTO rejectRegistration(Long userId,
                                           RegistrationRejectionRequest request,
                                           Long administratorId,
                                           String clientIp);

    AuthUserProfileDTO reopenRegistration(Long userId, Long administratorId, String clientIp);

    AuthSession currentUser();

    PageResult<AuthUserProfileDTO> listUsersPaginated(int page, int size, String keyword, String roleCode, String status);

    default PageResult<AuthUserProfileDTO> listUsersPaginated(int page, int size) {
        return listUsersPaginated(page, size, null, null, null);
    }

    UserCredentialResultDTO createUser(AdminCreateUserRequest request, Long administratorId, String clientIp);

    UserCredentialResultDTO resetPassword(Long userId,
                                          AdminResetPasswordRequest request,
                                          Long administratorId,
                                          String clientIp);

    void changeRequiredPassword(Long userId, RequiredPasswordChangeRequest request, String clientIp);

    void changePassword(Long userId, String oldPassword, String newPassword);

    List<AuthRole> listRoles();

    AuthRole updateRole(String code, String name, String description, String permissions, Integer sortOrder, String expectedVersion);

    AuthUserProfileDTO updateUser(Long id, AuthUserUpdateRequest request);

    int disableUser(Long id);
}
