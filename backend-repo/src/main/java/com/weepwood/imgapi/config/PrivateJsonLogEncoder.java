package com.weepwood.imgapi.config;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.encoder.EncoderBase;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weepwood.imgapi.utils.RuntimeErrorSanitizer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;

/** 不序列化日志参数或 Throwable 消息，防止医疗字段通过日志副本传播。 */
public class PrivateJsonLogEncoder extends EncoderBase<ILoggingEvent> {
    private static final ObjectMapper JSON = new ObjectMapper();
    public byte[] headerBytes() { return null; }
    public byte[] footerBytes() { return null; }
    public byte[] encode(ILoggingEvent event) {
        try {
            var row = new LinkedHashMap<String, Object>();
            var identity = com.weepwood.imgapi.utils.RuntimeLogIdentity.of(event);
            row.put("event_id", identity.eventId().toString());
            if (identity.errorId() != null) row.put("errorId", identity.errorId());
            row.put("privacy_version", 1);
            row.put("@timestamp", Instant.ofEpochMilli(event.getTimeStamp()).toString());
            row.put("level", event.getLevel().toString());
            row.put("logger_name", event.getLoggerName());
            row.put("thread_name", event.getThreadName());
            row.put("message", safeMessage(event.getLoggerName(), event.getMessage(),
                    event.getArgumentArray() != null && event.getArgumentArray().length > 0));
            // 模板占位符不展开；所有任意字符串参数均留在原业务边界内。
            row.put("argument_count", event.getArgumentArray() == null ? 0 : event.getArgumentArray().length);
            // Explicit security-event schema only; never serialize generic log parameters.
            appendRoleAudit(row, event);
            appendAccountAudit(row, event);
            for (String key : new String[]{"requestId"}) {
                String value = event.getMDCPropertyMap().get(key);
                if (value != null && value.matches("[A-Za-z0-9_-]{1,80}")) row.put(key, value);
            }
            row.put("stack_trace", safeStack(event.getThrowableProxy()));
            return (JSON.writeValueAsString(row) + "\n").getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "{\"level\":\"ERROR\",\"message\":\"LOG_ENCODING_FAILED\"}\n".getBytes(StandardCharsets.UTF_8);
        }
    }

    private static void appendRoleAudit(LinkedHashMap<String, Object> row, ILoggingEvent event) {
        if (!"SECURITY_AUDIT".equals(event.getLoggerName())
                || !"event=ROLE_UPDATED actorUserId={} roleCode={} permissionsEdited={} result=SUCCESS".equals(event.getMessage())) {
            return;
        }
        Object[] args = event.getArgumentArray();
        if (args == null || args.length != 3 || !(args[0] instanceof Long actor) || actor <= 0
                || !(args[1] instanceof String role) || role.isBlank()
                || !(args[2] instanceof Boolean permissionsEdited)) {
            return;
        }
        // Domain separation and lossless encoding preserve exact role identity before HMAC.
        String encodedRole = java.util.Base64.getEncoder().encodeToString(role.getBytes(StandardCharsets.UTF_8));
        String protectedRole = com.weepwood.imgapi.utils.AuditPayloadSanitizer.protectedValue("security-role:v1:" + encodedRole);
        row.put("security_audit", java.util.Map.of("event", "ROLE_UPDATED", "actor_user_id", actor,
                "role_target", protectedRole, "permissions_edited", permissionsEdited, "result", "SUCCESS"));
    }

    /** Only exact, reviewed account audit templates may expose stable internal user IDs. */
    private static void appendAccountAudit(LinkedHashMap<String, Object> row, ILoggingEvent event) {
        if (!"SECURITY_AUDIT".equals(event.getLoggerName()) || event.getMessage() == null) return;
        String template = event.getMessage();
        int count = switch (template) {
            case "event=USER_REGISTRATION_SUBMITTED targetUserId={} username={} sourceIp={} status=PENDING result=SUCCESS" -> 3;
            case "event=USER_REGISTRATION_APPROVED actorUserId={} targetUserId={} username={} roleCode={} sourceIp={} result=SUCCESS",
                 "event=USER_REGISTRATION_REJECTED actorUserId={} targetUserId={} username={} sourceIp={} reason={} result=SUCCESS" -> 5;
            case "event=USER_REGISTRATION_REOPENED actorUserId={} targetUserId={} username={} sourceIp={} result=SUCCESS",
                 "event=USER_ROLE_OR_STATUS_CHANGED actorUserId={} targetUserId={} roleCode={} status={} result=SUCCESS" -> 4;
            case "event=USER_CREATED actorUserId={} targetUserId={} username={} roleCode={} sourceIp={} tempExpiresAt={} result=SUCCESS",
                 "event=USER_PASSWORD_RESET actorUserId={} targetUserId={} username={} sourceIp={} passwordVersion={} tempExpiresAt={} result=SUCCESS" -> 6;
            case "event=USER_FIRST_PASSWORD_CHANGED actorUserId={} targetUserId={} sourceIp={} result=SUCCESS",
                 "event=USER_DISABLED actorUserId={} targetUserId={} previousStatus={} result=SUCCESS" -> 3;
            case "event=USER_PASSWORD_CHANGED actorUserId={} targetUserId={} result=SUCCESS" -> 2;
            case "event=USER_TEMP_PASSWORD_EXPIRED targetUserId={} username={} sourceIp={} result=DENIED",
                 "event=USER_PASSWORD_RESET actorUserId={} targetUserId={} sourceIp={} result=DENIED reason=ADMIN_PASSWORD_MISMATCH" -> 3;
            case "event=USER_LOGIN_STATUS_DENIED targetUserId={} username={} status={} sourceIp={} result=DENIED" -> 4;
            default -> 0;
        };
        Object[] args = event.getArgumentArray();
        if (count == 0 || args == null || args.length != count) return;
        boolean hasActor = template.contains(" actorUserId={} ");
        if (!(args[hasActor ? 1 : 0] instanceof Long target) || target <= 0) return;
        var audit = new LinkedHashMap<String, Object>();
        if (hasActor) {
            if (!(args[0] instanceof Long actor) || actor <= 0) return;
            audit.put("actor_user_id", actor);
        }
        audit.put("event", template.substring("event=".length(), template.indexOf(' ')));
        audit.put("target_user_id", target);
        audit.put("result", template.contains(" result=DENIED") ? "DENIED" : "SUCCESS");
        row.put("security_audit", audit);
    }

    public static String safeStack(IThrowableProxy proxy) {
        StringBuilder result = new StringBuilder();
        int depth = 0;
        while (proxy != null && depth++ < 8) {
            result.append(proxy.getClassName()).append('\n');
            var frames = proxy.getStackTraceElementProxyArray();
            if (frames != null) for (int i = 0; i < Math.min(frames.length, 80); i++) result.append(frames[i]).append('\n');
            proxy = proxy.getCause();
        }
        return RuntimeErrorSanitizer.sanitizeStackTrace(result.toString());
    }

    public static String safeStoredStack(String stack) {
        if (stack == null) return "";
        return stack.lines().filter(line -> line.matches("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)+")
                || line.matches("\\s*at [A-Za-z0-9_.$/@<>-]+\\((?:[A-Za-z0-9_$.-]+\\.java(?::[0-9]+)?|Unknown Source|Native Method)\\)"))
                .limit(640).collect(java.util.stream.Collectors.joining("\n"));
    }

    /** 历史数据与降级路径使用的占位符；再次脱敏时必须原样保留。 */
    public static final String OMITTED = "[MESSAGE OMITTED]";

    /**
     * 正文可信的框架 logger 前缀。
     *
     * <p>框架日志由 Spring、Tomcat、连接池、驱动等组件产生，不含病案标识，且绝大多数是
     * 无参数的固定描述（例如 {@code Tomcat initialized with port 18045 (http)}）。
     * 这些正是「启动为什么失败」最直接的线索，必须可读。</p>
     */
    private static final java.util.List<String> FRAMEWORK_LOGGER_PREFIXES = java.util.List.of(
            "org.springframework", "org.apache", "org.hibernate", "org.mybatis", "org.flywaydb",
            "com.zaxxer", "com.fasterxml", "ch.qos.logback", "io.lettuce", "io.micrometer",
            "io.netty", "reactor.", "jakarta.", "javax.", "java."
    );

    /**
     * 日志正文准入与清洗。
     *
     * <p>此前实现只放行 6 条硬编码模板，其余一律替换成 {@link #OMITTED}。实测日志文件
     * 372/372 条全部被抹除（含 Spring Boot 启动日志与全部业务模板），运行日志页只能看到占位符，
     * 失去排障价值。ADR-0002 的真实约束是「message 使用模板，参数不直接序列化」——
     * 参数只计入 {@code argument_count} 而不落正文，因此模板本身应当保留。</p>
     *
     * <p>放行条件取两者之一，保持「未知自由文本默认隐藏」这一既有安全契约：</p>
     * <ol>
     *   <li>{@code templated}：调用点传了参数，说明 message 是 SLF4J 模板，业务值在参数里；</li>
     *   <li>框架 logger：正文由框架产生，不含业务字段。</li>
     * </ol>
     * <p>业务包内不带参数的自由文本仍整体隐藏，避免拼接式调用把敏感值带进正文。</p>
     */
    public static String safeMessage(String loggerName, String message, boolean templated) {
        if (message == null || message.isEmpty()) {
            return "";
        }
        // 已脱敏占位符必须原样返回，否则历史补录会把它当成新的自由文本反复处理。
        if (OMITTED.equals(message)) {
            return OMITTED;
        }
        return templated || isFrameworkLogger(loggerName) ? RuntimeErrorSanitizer.sanitizeLogMessage(message) : OMITTED;
    }

    /**
     * 已落盘正文的二次处理：只做幂等脱敏，不再重新判定准入。
     *
     * <p>文件内 {@code privacy_version=1} 的记录在写入时已通过 {@link #safeMessage} 准入，
     * 采集器无需（也无法）重新获知参数与 logger 之外的上下文；重复判定只会把已放行的
     * 业务模板再次误判为自由文本。</p>
     */
    public static String safeStoredMessage(String message) {
        if (message == null || message.isEmpty()) {
            return "";
        }
        return OMITTED.equals(message) ? OMITTED : RuntimeErrorSanitizer.sanitizeLogMessage(message);
    }

    private static boolean isFrameworkLogger(String loggerName) {
        if (loggerName == null || loggerName.isEmpty()) {
            return false;
        }
        for (String prefix : FRAMEWORK_LOGGER_PREFIXES) {
            if (loggerName.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
