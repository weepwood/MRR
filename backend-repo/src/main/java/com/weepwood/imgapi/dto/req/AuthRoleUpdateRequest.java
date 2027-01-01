package com.weepwood.imgapi.dto.req;

import lombok.Data;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

@Data
public class AuthRoleUpdateRequest {
    private String name;
    private String description;
    private String permissions;
    private Integer sortOrder;
    @NotBlank(message = "缺少角色编辑版本，请刷新后重试")
    @Pattern(regexp = "[0-9a-f]{64}", message = "角色编辑版本无效，请刷新后重试")
    private String expectedVersion;
}
