package com.weepwood.imgapi.handler;

import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.common.ResultCode;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.utils.ErrorReference;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;
import java.util.stream.Collectors;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger logger = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @Value("${spring.servlet.multipart.max-file-size:50MB}")
    private String maxFileSize = "50MB";

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Result<Void>> handleBusinessException(BusinessException e) {
        logger.warn("业务异常: code={}, msg={}", e.getCode(), e.getMessage());
        Result<Void> result = Result.fail(e.getCode(), e.getMessage());
        if (e.getReasonCode() != null) {
            result.meta(Map.of("reasonCode", e.getReasonCode()));
        }
        return ResponseEntity
                .status(ResultCode.resolveHttpStatus(e.getCode()))
                .body(result);
    }

    /**
     * 参数、凭据等可预期的客户端输入错误统一返回 400，并保留可直接展示的业务消息。
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Result<Void>> handleIllegalArgumentException(IllegalArgumentException e) {
        String message = clientMessage(e);
        logger.warn("客户端输入异常: msg={}", message);
        return ResponseEntity.badRequest()
                .body(Result.fail(HttpStatus.BAD_REQUEST.value(), message));
    }

    /**
     * 只有由本项目代码显式抛出的 IllegalArgumentException 才把消息回给客户端；
     * JDK / 三方库（Path.of、BigDecimal、MediaType 等）的消息可能带内部路径或输入片段，
     * 统一收敛为固定文案。
     */
    private static String clientMessage(IllegalArgumentException e) {
        String raw = e.getMessage();
        if (raw == null || raw.isBlank()) {
            return "请求参数有误";
        }
        StackTraceElement[] frames = e.getStackTrace();
        if (frames == null || frames.length == 0
                || !frames[0].getClassName().startsWith("com.weepwood.imgapi.")) {
            return "请求参数有误";
        }
        return raw;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<Map<String, String>>> handleValidationException(
            MethodArgumentNotValidException e) {
        Map<String, String> errors = e.getBindingResult().getFieldErrors().stream()
                .collect(Collectors.toMap(
                        FieldError::getField,
                        fe -> fe.getDefaultMessage() != null ? fe.getDefaultMessage() : "校验失败",
                        (a, b) -> a));

        return ResponseEntity.badRequest()
                .body(Result.<Map<String, String>>fail("参数校验失败").data(errors));
    }

    /**
     * multipart 请求在进入控制器之前就会按 spring.servlet.multipart 的限制解析，
     * 超限时抛出该异常；必须返回 413 而不是落入通用 500，否则前端只能看到错误编号。
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Result<Void>> handleMaxUploadSizeExceeded(MaxUploadSizeExceededException e) {
        // 不记录异常消息，避免把上传文件名写进日志。
        logger.warn("上传文件超过大小限制");
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(Result.fail(HttpStatus.PAYLOAD_TOO_LARGE.value(),
                        "上传文件超过大小限制（单文件最大 " + maxFileSize + "），请压缩或拆分后重试"));
    }

    /**
     * 缺失的静态资源或未匹配路径由资源处理器抛出该异常，应返回 404 而不是落入通用 500，
     * 也不记录 ERROR 日志，避免扫描器或旧缓存请求不存在的资源污染告警。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Result<Void>> handleNoResourceFoundException(NoResourceFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Result.fail(HttpStatus.NOT_FOUND.value(), "资源不存在"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleException(Exception e, HttpServletRequest request) {
        // JDBC and MyBatis wrap the trigger failure. Never echo SQL, parameters or database details.
        if (org.springframework.core.NestedExceptionUtils.getMostSpecificCause(e) instanceof java.sql.SQLException sql) {
            if ("23M01".equals(sql.getSQLState())) {
                return handleBusinessException(new BusinessException(409,
                        "病案编号或归属存在冲突，本次写入已取消，请核实原始登记", "ARCHIVE_WRITE_CONFLICT"));
            }
            if ("23M02".equals(sql.getSQLState())) {
                return handleBusinessException(new BusinessException(409,
                        "暂时无法复核病案归属，本次写入已取消，请刷新后重新校验", "ARCHIVE_WRITE_BUSY"));
            }
        }

        String errorId = ErrorReference.ensure(request);
        MDC.put("errorId", errorId);
        try {
            // 错误编号通过 MDC 传递，日志消息保持稳定，便于同类异常聚合。
            logger.error("未处理异常", e);
        } finally {
            MDC.remove("errorId");
        }
        String message = "服务器内部错误，请联系管理员（错误编号：" + errorId + "）";
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .header(ErrorReference.RESPONSE_HEADER, errorId)
                .body(Result.fail(HttpStatus.INTERNAL_SERVER_ERROR.value(), message));
    }
}
