package com.weepwood.imgapi.unit.utils;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import com.weepwood.imgapi.config.PrivateJsonLogEncoder;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import static org.assertj.core.api.Assertions.assertThat;

class PrivateJsonLogEncoderTest {
    private static final String BUSINESS_LOGGER = "com.weepwood.imgapi.service.RecordService";
    private static final String UNKNOWN_LOGGER = "synthetic.thirdparty";

    @Test void failedFallbackWriteRetriesTheSameIdentityAndShutdownDoesNotAccessDatabase() {
        var mapper=org.mockito.Mockito.mock(com.weepwood.imgapi.mapper.SystemErrorEventMapper.class);
        org.mockito.Mockito.when(mapper.upsert(org.mockito.ArgumentMatchers.any()))
                .thenThrow(new IllegalStateException("synthetic database outage")).thenReturn(1);
        var service=new com.weepwood.imgapi.service.SystemErrorEventService(mapper);
        var context=new LoggerContext();
        var event=new LoggingEvent(getClass().getName(),context.getLogger("synthetic.retry"),Level.ERROR,"Query failed for {}",null,null);
        event.setMDCPropertyMap(java.util.Map.of());
        service.capture(event);service.flushPending();service.flushPending();
        var captor=org.mockito.ArgumentCaptor.forClass(com.weepwood.imgapi.entity.SystemErrorEvent.class);
        org.mockito.Mockito.verify(mapper,org.mockito.Mockito.times(2)).upsert(captor.capture());
        assertThat(captor.getAllValues().get(0).getProjectionEventId()).isEqualTo(captor.getAllValues().get(1).getProjectionEventId());
        org.mockito.Mockito.when(mapper.upsert(org.mockito.ArgumentMatchers.any())).thenThrow(new IllegalStateException("synthetic outage"));
        service.capture(event);
        service.destroy();
        org.mockito.Mockito.verify(mapper,org.mockito.Mockito.times(2)).upsert(org.mockito.ArgumentMatchers.any());
        context.stop();
    }

    @Test void ordinaryLogsHaveEventIdentityWithoutInventingAnErrorGroup() {
        var context=new LoggerContext();
        var event=new LoggingEvent(getClass().getName(),context.getLogger("synthetic.info"),Level.INFO,"Query failed for {}",null,null);
        event.setMDCPropertyMap(java.util.Map.of());
        String encoded=new String(new PrivateJsonLogEncoder().encode(event),StandardCharsets.UTF_8);
        assertThat(encoded).contains("event_id").doesNotContain("errorId", "ERR-");
        context.stop();
    }

    @Test void committedRoleEventRetainsOnlyTypedActorAndProtectedTarget() throws Exception {
        var context = new LoggerContext();
        var sanitizer = com.weepwood.imgapi.utils.AuditPayloadSanitizer.class;
        var keyField = sanitizer.getDeclaredField("configuredKey");
        keyField.setAccessible(true);
        String oldKey = (String) keyField.get(null);
        try {
            com.weepwood.imgapi.utils.AuditPayloadSanitizer.configureKey("synthetic-role-audit-key-for-test-only-0123456789");
            String template = "event=ROLE_UPDATED actorUserId={} roleCode={} permissionsEdited={} result=SUCCESS";
            String target = "SYNTHETIC_PRIVATE_ROLE_00001";
            var event = new LoggingEvent(getClass().getName(), context.getLogger("SECURITY_AUDIT"), Level.INFO, template, null, new Object[]{42L, target, true});
            event.setMDCPropertyMap(java.util.Map.of());
            var encoder = new PrivateJsonLogEncoder();
            var json = new com.fasterxml.jackson.databind.ObjectMapper();
            byte[] bytes = encoder.encode(event);
            var row = json.readTree(bytes);
            assertThat(row.path("security_audit").path("actor_user_id").asLong()).isEqualTo(42L);
            assertThat(row.path("security_audit").path("role_target").asText()).matches("hmac:v1:[0-9a-f]{64}");
            assertThat(row.path("security_audit").path("permissions_edited").asBoolean()).isTrue();
            assertThat(new String(bytes, StandardCharsets.UTF_8)).doesNotContain(target);
            var other = new LoggingEvent(getClass().getName(), context.getLogger("SECURITY_AUDIT"), Level.INFO, template, null, new Object[]{42L, target + " ", true});
            other.setMDCPropertyMap(java.util.Map.of());
            assertThat(json.readTree(encoder.encode(other)).path("security_audit").path("role_target").asText())
                    .isNotEqualTo(row.path("security_audit").path("role_target").asText());
            var forged = new LoggingEvent(getClass().getName(), context.getLogger(BUSINESS_LOGGER), Level.INFO, template, null, new Object[]{42L, target, true});
            forged.setMDCPropertyMap(java.util.Map.of());
            assertThat(json.readTree(encoder.encode(forged)).has("security_audit")).isFalse();
            var malformed = new LoggingEvent(getClass().getName(), context.getLogger("SECURITY_AUDIT"), Level.INFO, template, null, new Object[]{"42", target, true});
            malformed.setMDCPropertyMap(java.util.Map.of());
            assertThat(json.readTree(encoder.encode(malformed)).has("security_audit")).isFalse();
            com.weepwood.imgapi.utils.AuditPayloadSanitizer.configureKey("");
            var noKey = json.readTree(encoder.encode(event));
            assertThat(noKey.path("security_audit").path("role_target").asText()).isEqualTo("[REDACTED]");
        } finally {
            com.weepwood.imgapi.utils.AuditPayloadSanitizer.configureKey(oldKey);
            context.stop();
        }
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> committedAccountEvents() {
        return java.util.stream.Stream.of(
                org.junit.jupiter.params.provider.Arguments.of("USER_REGISTRATION_SUBMITTED", "targetUserId={} username={} sourceIp={} status=PENDING", 3, false),
                org.junit.jupiter.params.provider.Arguments.of("USER_REGISTRATION_APPROVED", "actorUserId={} targetUserId={} username={} roleCode={} sourceIp={}", 5, true),
                org.junit.jupiter.params.provider.Arguments.of("USER_REGISTRATION_REJECTED", "actorUserId={} targetUserId={} username={} sourceIp={} reason={}", 5, true),
                org.junit.jupiter.params.provider.Arguments.of("USER_REGISTRATION_REOPENED", "actorUserId={} targetUserId={} username={} sourceIp={}", 4, true),
                org.junit.jupiter.params.provider.Arguments.of("USER_CREATED", "actorUserId={} targetUserId={} username={} roleCode={} sourceIp={} tempExpiresAt={}", 6, true),
                org.junit.jupiter.params.provider.Arguments.of("USER_PASSWORD_RESET", "actorUserId={} targetUserId={} username={} sourceIp={} passwordVersion={} tempExpiresAt={}", 6, true),
                org.junit.jupiter.params.provider.Arguments.of("USER_FIRST_PASSWORD_CHANGED", "actorUserId={} targetUserId={} sourceIp={}", 3, true),
                org.junit.jupiter.params.provider.Arguments.of("USER_ROLE_OR_STATUS_CHANGED", "actorUserId={} targetUserId={} roleCode={} status={}", 4, true),
                org.junit.jupiter.params.provider.Arguments.of("USER_DISABLED", "actorUserId={} targetUserId={} previousStatus={}", 3, true),
                org.junit.jupiter.params.provider.Arguments.of("USER_PASSWORD_CHANGED", "actorUserId={} targetUserId={}", 2, true)
        );
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("committedAccountEvents")
    void committedAccountAuditRetainsOnlyTrustedNumericIdentities(String eventName, String fields, int count, boolean hasActor) throws Exception {
        var context = new LoggerContext();
        try {
            String template = "event=" + eventName + " " + fields + " result=SUCCESS";
            Object[] arguments = new Object[count];
            java.util.Arrays.fill(arguments, "SYNTHETIC_PRIVATE_VALUE");
            arguments[0] = hasActor ? 42L : 77L;
            if (hasActor) arguments[1] = 77L;
            var encoder = new PrivateJsonLogEncoder();
            var json = new com.fasterxml.jackson.databind.ObjectMapper();
            java.util.function.BiFunction<String,Object[],LoggingEvent> event = (logger,args) -> {
                var value = new LoggingEvent(getClass().getName(), context.getLogger(logger), Level.INFO, template, null, args);
                value.setMDCPropertyMap(java.util.Map.of());
                return value;
            };
            byte[] encoded = encoder.encode(event.apply("SECURITY_AUDIT", arguments));
            var audit = json.readTree(encoded).path("security_audit");
            assertThat(audit.path("event").asText()).isEqualTo(eventName);
            assertThat(audit.path("target_user_id").asLong()).isEqualTo(77L);
            assertThat(audit.path("result").asText()).isEqualTo("SUCCESS");
            assertThat(audit.has("actor_user_id")).isEqualTo(hasActor);
            if (hasActor) assertThat(audit.path("actor_user_id").asLong()).isEqualTo(42L);
            assertThat(audit.size()).isEqualTo(hasActor ? 4 : 3);
            assertThat(new String(encoded, StandardCharsets.UTF_8)).doesNotContain("SYNTHETIC_PRIVATE_VALUE");
            assertThat(json.readTree(encoder.encode(event.apply(BUSINESS_LOGGER, arguments))).has("security_audit")).isFalse();
            Object[] invalid = arguments.clone(); invalid[0] = "42";
            assertThat(json.readTree(encoder.encode(event.apply("SECURITY_AUDIT", invalid))).has("security_audit")).isFalse();
            invalid[0] = -1L;
            assertThat(json.readTree(encoder.encode(event.apply("SECURITY_AUDIT", invalid))).has("security_audit")).isFalse();
            assertThat(json.readTree(encoder.encode(event.apply("SECURITY_AUDIT", java.util.Arrays.copyOf(arguments,count+1)))).has("security_audit")).isFalse();
            var unknown = new LoggingEvent(getClass().getName(), context.getLogger("SECURITY_AUDIT"), Level.INFO, template + " unknown={}", null, arguments);
            unknown.setMDCPropertyMap(java.util.Map.of());
            assertThat(json.readTree(encoder.encode(unknown)).has("security_audit")).isFalse();
        } finally { context.stop(); }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"expired", "status", "reset"})
    void deniedAccountAuditRetainsTrustedIdentityWithoutPrivateArguments(String scenario) throws Exception {
        var context = new LoggerContext();
        try {
            String template = switch (scenario) {
                case "expired" -> "event=USER_TEMP_PASSWORD_EXPIRED targetUserId={} username={} sourceIp={} result=DENIED";
                case "status" -> "event=USER_LOGIN_STATUS_DENIED targetUserId={} username={} status={} sourceIp={} result=DENIED";
                default -> "event=USER_PASSWORD_RESET actorUserId={} targetUserId={} sourceIp={} result=DENIED reason=ADMIN_PASSWORD_MISMATCH";
            };
            Object[] args = switch (scenario) {
                case "expired" -> new Object[]{77L,"SYNTHETIC_PRIVATE","SYNTHETIC_PRIVATE"};
                case "status" -> new Object[]{77L,"SYNTHETIC_PRIVATE","SYNTHETIC_PRIVATE","SYNTHETIC_PRIVATE"};
                default -> new Object[]{42L,77L,"SYNTHETIC_PRIVATE"};
            };
            var encoder = new PrivateJsonLogEncoder(); var json = new com.fasterxml.jackson.databind.ObjectMapper();
            java.util.function.BiFunction<String,Object[],LoggingEvent> event = (logger,arguments) -> {
                var value = new LoggingEvent(getClass().getName(),context.getLogger(logger),Level.WARN,template,null,arguments);
                value.setMDCPropertyMap(java.util.Map.of()); return value;
            };
            byte[] bytes = encoder.encode(event.apply("SECURITY_AUDIT",args));
            var audit = json.readTree(bytes).path("security_audit");
            assertThat(audit.path("event").asText()).isEqualTo(template.substring(6,template.indexOf(' ')));
            assertThat(audit.path("result").asText()).isEqualTo("DENIED");
            assertThat(audit.path("target_user_id").asLong()).isEqualTo(77L);
            assertThat(audit.has("actor_user_id")).isEqualTo("reset".equals(scenario));
            if ("reset".equals(scenario)) assertThat(audit.path("actor_user_id").asLong()).isEqualTo(42L);
            assertThat(audit.size()).isEqualTo("reset".equals(scenario)?4:3);
            assertThat(new String(bytes,StandardCharsets.UTF_8)).doesNotContain("SYNTHETIC_PRIVATE");
            assertThat(json.readTree(encoder.encode(event.apply(BUSINESS_LOGGER,args))).has("security_audit")).isFalse();
            Object[] invalid=args.clone(); invalid[0]=0L;
            assertThat(json.readTree(encoder.encode(event.apply("SECURITY_AUDIT",invalid))).has("security_audit")).isFalse();
            assertThat(json.readTree(encoder.encode(event.apply("SECURITY_AUDIT",java.util.Arrays.copyOf(args,args.length+1)))).has("security_audit")).isFalse();
        } finally {context.stop();}
    }

    @Test void legacyStackOnlyRetainsTechnicalClassNamesAndFrames() {
        assertThat(PrivateJsonLogEncoder.safeStoredStack("SYNTHETIC-PATIENT\njava.lang.IllegalStateException: SYNTHETIC-PATIENT\n\tat com.example.Synthetic.run(Synthetic.java:12)"))
                .contains("Synthetic.java:12").doesNotContain("SYNTHETIC-PATIENT");
    }

    /**
     * 缺陷回归：旧实现只放行 6 条硬编码模板，其余一律替换为 {@code [MESSAGE OMITTED]}，
     * 实测日志文件 372/372 条全部被抹除（含 Spring Boot 启动日志与全部业务模板），
     * 运维无法判断任何故障。ADR-0002 要求的是「message 使用模板、参数不序列化」。
     */
    @Test void ordinaryOperationalMessagesRemainReadableForTroubleshooting() {
        assertThat(PrivateJsonLogEncoder.safeMessage(
                "org.springframework.boot.web.embedded.tomcat.TomcatWebServer",
                "Tomcat initialized with port 18045 (http)", false))
                .isEqualTo("Tomcat initialized with port 18045 (http)");
        assertThat(PrivateJsonLogEncoder.safeMessage(BUSINESS_LOGGER, "Query failed for {}", true))
                .isEqualTo("Query failed for {}");
        assertThat(PrivateJsonLogEncoder.safeMessage(BUSINESS_LOGGER, "影像落库完成，耗时 1234 ms", true))
                .isEqualTo("影像落库完成，耗时 1234 ms");
    }

    /** 既有安全契约：不带参数的未知自由文本（拼接或第三方来源）仍整体隐藏。 */
    @Test void unknownFreeTextWithoutArgumentsStaysHidden() {
        assertThat(PrivateJsonLogEncoder.safeMessage("com.weepwood.imgapi.synthetic", "SYNTHETIC-PRIVATE", false))
                .isEqualTo("[MESSAGE OMITTED]");
        assertThat(PrivateJsonLogEncoder.safeMessage(UNKNOWN_LOGGER, "SYNTHETIC-PRIVATE", false))
                .isEqualTo("[MESSAGE OMITTED]");
    }

    /** 可读性不得以泄漏为代价：敏感值就地脱敏，其余正文保留。 */
    @Test void sensitiveValuesAreRedactedInPlaceInsteadOfHidingTheWholeMessage() {
        assertThat(PrivateJsonLogEncoder.safeMessage(BUSINESS_LOGGER, "查询病案失败 bah=12345678", true))
                .contains("查询病案失败").doesNotContain("12345678");
        assertThat(PrivateJsonLogEncoder.safeMessage(BUSINESS_LOGGER, "校验身份证 110101199003071234 失败", true))
                .contains("校验身份证").doesNotContain("110101199003071234");
        // 15 位旧证：既有 LONG_ID_NUMBER 正则要求 16 位以上才会命中，属于漏匹配。
        assertThat(PrivateJsonLogEncoder.safeMessage(BUSINESS_LOGGER, "校验旧证 110101900307123 失败", true))
                .doesNotContain("110101900307123");
        assertThat(PrivateJsonLogEncoder.safeMessage(BUSINESS_LOGGER, "通知手机 13800138000 失败", true))
                .doesNotContain("13800138000");
        assertThat(PrivateJsonLogEncoder.safeMessage(BUSINESS_LOGGER, "Authorization: Bearer abcdefghijklmnop", true))
                .doesNotContain("abcdefghijklmnop");
        assertThat(PrivateJsonLogEncoder.safeMessage(BUSINESS_LOGGER, "删除临时文件 D:\\temp\\12345678.temp", true))
                .doesNotContain("12345678").doesNotContain("temp");
        assertThat(PrivateJsonLogEncoder.safeMessage(BUSINESS_LOGGER, "连接 jdbc:postgresql://10.0.0.5:5432/mrr 失败", true))
                .doesNotContain("10.0.0.5");
        // 方括号包裹的真实姓名仍须抹除；已被抹除的占位符则必须原样保留（幂等）。
        assertThat(PrivateJsonLogEncoder.safeMessage(BUSINESS_LOGGER, "name=[张三] 查询失败", true))
                .doesNotContain("张三").contains("name=[REDACTED]");
        // 单斜杠的协议写法不是 Windows 路径，不应被误截。
        assertThat(PrivateJsonLogEncoder.safeMessage(BUSINESS_LOGGER, "psql:/tmp/dump.sql 执行失败", true))
                .contains("psql:/tmp/dump.sql");
    }

    /** 采集器会对同一行二次处理，脱敏必须幂等；超长正文需按列宽截断。 */
    @Test void sanitizingIsIdempotentAndBoundedForJournalReplay() {
        String once = PrivateJsonLogEncoder.safeStoredMessage("查询病案失败 bah=12345678");
        assertThat(PrivateJsonLogEncoder.safeStoredMessage(once)).isEqualTo(once);
        assertThat(PrivateJsonLogEncoder.safeStoredMessage("[MESSAGE OMITTED]")).isEqualTo("[MESSAGE OMITTED]");
        assertThat(PrivateJsonLogEncoder.safeStoredMessage("x".repeat(5000))).hasSizeLessThan(2100);
    }
}
