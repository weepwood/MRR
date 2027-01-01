package com.weepwood.imgapi.common;

import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

import java.util.Arrays;

@Getter
@AllArgsConstructor
public enum ResultCode {
    SUCCESS(200, "操作成功", HttpStatus.OK),
    BAD_REQUEST(400, "请求参数错误", HttpStatus.BAD_REQUEST),
    UNAUTHORIZED(401, "未登录或 Token 已过期", HttpStatus.UNAUTHORIZED),
    FORBIDDEN(403, "权限不足", HttpStatus.FORBIDDEN),
    NOT_FOUND(404, "资源不存在", HttpStatus.NOT_FOUND),
    INTERNAL_ERROR(500, "服务器内部错误", HttpStatus.INTERNAL_SERVER_ERROR),

    // 业务错误码
    USER_NOT_FOUND(1001, "用户不存在", HttpStatus.NOT_FOUND),
    USER_DISABLED(1002, "账号已被禁用", HttpStatus.FORBIDDEN),
    PASSWORD_WRONG(1003, "用户名或密码错误", HttpStatus.UNAUTHORIZED),
    OSS_UPLOAD_FAIL(2001, "OSS 上传失败", HttpStatus.INTERNAL_SERVER_ERROR),
    MIGRATION_FAIL(2002, "迁移失败", HttpStatus.INTERNAL_SERVER_ERROR),
    OSS_NOT_CONFIGURED(2003, "OSS 尚未完成配置", HttpStatus.SERVICE_UNAVAILABLE),
    OSS_UNAVAILABLE(2004, "OSS 服务暂不可用，请稍后重试", HttpStatus.SERVICE_UNAVAILABLE),
    OSS_UNAUTHORIZED(2005, "OSS 访问凭据无效或权限不足", HttpStatus.BAD_GATEWAY),
    OSS_OBJECT_NOT_FOUND(2006, "OSS 对象不存在", HttpStatus.NOT_FOUND),
    OSS_INTEGRITY_MISMATCH(2007, "OSS 对象内容校验不一致", HttpStatus.CONFLICT),
    OSS_OPERATION_FAILED(2008, "OSS 操作失败", HttpStatus.BAD_GATEWAY),

    // 受控只读数据库浏览（ADR-0007）。3001 同时覆盖「未登记」「未启用」「无表级权限」，
    // 使用同一文案与状态码，避免调用方通过响应枚举出系统存在哪些表。
    DB_BROWSE_TABLE_NOT_FOUND(3001, "资源不存在", HttpStatus.NOT_FOUND),
    DB_BROWSE_PARAMETER_INVALID(3002, "请求参数错误", HttpStatus.BAD_REQUEST),
    DB_BROWSE_FILTER_REQUIRED(3003, "该表必须提供过滤条件", HttpStatus.BAD_REQUEST),
    DB_BROWSE_QUERY_TIMEOUT(3004, "查询超时，请缩小过滤范围", HttpStatus.GATEWAY_TIMEOUT),
    DB_BROWSE_BUDGET_EXCEEDED(3005, "查询范围超出限制", HttpStatus.BAD_REQUEST),
    DB_BROWSE_CURSOR_INVALID(3006, "分页游标无效，请重新查询", HttpStatus.BAD_REQUEST),
    DB_BROWSE_DISABLED(3007, "资源不存在", HttpStatus.NOT_FOUND);

    private final int code;
    private final String message;
    private final HttpStatus httpStatus;

    /**
     * 将响应体业务码解析为标准 HTTP 状态码。
     *
     * <p>标准 HTTP 状态码直接透传；已登记的业务码使用枚举中的映射；
     * 未登记的非标准错误码按 500 处理，避免业务失败继续以 HTTP 200 暴露。</p>
     */
    public static HttpStatus resolveHttpStatus(Integer code) {
        if (code == null) {
            return HttpStatus.INTERNAL_SERVER_ERROR;
        }

        HttpStatus standardStatus = HttpStatus.resolve(code);
        if (standardStatus != null) {
            return standardStatus;
        }

        return Arrays.stream(values())
                .filter(resultCode -> resultCode.code == code)
                .map(ResultCode::getHttpStatus)
                .findFirst()
                .orElse(HttpStatus.INTERNAL_SERVER_ERROR);
    }
}
