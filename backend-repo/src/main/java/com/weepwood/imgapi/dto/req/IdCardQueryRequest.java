package com.weepwood.imgapi.dto.req;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

@Data
@lombok.ToString(onlyExplicitlyIncluded = true)
public class IdCardQueryRequest {
    private static final String FORMAT = "^\\d{15}(\\d{2}[0-9Xx])?$";
    private static final java.util.regex.Pattern EXACT = java.util.regex.Pattern.compile(FORMAT);

    public static boolean validFormat(String value) {
        return value != null && EXACT.matcher(value).matches();
    }

    @NotBlank(message = "身份证号不能为空")
    @Pattern(regexp = FORMAT, message = "身份证号格式不正确")
    private String idCard;
}
