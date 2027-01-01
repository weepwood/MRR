package com.weepwood.imgapi.dto.req;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
@Schema(description = "修改当前用户密码请求")
public class ChangePasswordRequest {

    @NotBlank(message = "原密码不能为空")
    @Size(max = 64, message = "密码长度应为 6 到 64 位")
    @Schema(description = "当前密码")
    private String password;

    @NotBlank(message = "新密码不能为空")
    @Size(min = 6, max = 64, message = "新密码长度应为 6 到 64 位")
    @Schema(description = "新密码")
    private String newPassword;
}
