package com.weepwood.imgapi.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weepwood.imgapi.annotation.AuthenticatedOnly;
import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.entity.AuthRole;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.AuthRoleMapper;
import com.weepwood.imgapi.security.ApiAccessPolicy;
import com.weepwood.imgapi.utils.AuthContext;
import com.weepwood.imgapi.utils.PermissionResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.AntPathMatcher;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 运维诊断中心的导出、权限与就绪状态聚合服务。
 */
@Service
public class OperationsDiagnosticsService {

    private static final Logger logger = LoggerFactory.getLogger(OperationsDiagnosticsService.class);
    private static final int MAX_SNAPSHOT_VERSION_LENGTH = 128;
    private static final Map<String, Object> NO_SNAPSHOT = Map.of("version", "", "createdAt", "");
    private static final Map<String, Object> NO_COMPARISON = Map.of("available", false, "changes", List.of());
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };
    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();
    private static final List<ConditionalPermissionRule> CONDITIONAL_PERMISSION_RULES = List.of(
            conditional("GET", "/api/v1/archive-exports/jobs", "record:download", "record:pdf:export"),
            conditional("POST", "/api/v1/archive-exports/jobs", "record:download", "record:pdf:export"),
            conditional("GET", "/api/v1/archive-exports/jobs/*", "record:download", "record:pdf:export"),
            conditional("POST", "/api/v1/archive-exports/jobs/*/cancel", "record:download", "record:pdf:export"),
            conditional("GET", "/api/v1/archive-exports/jobs/*/download", "record:download", "record:pdf:export")
    );

    private final JdbcTemplate jdbcTemplate;
    private final AuthRoleMapper authRoleMapper;
    private final RequestMappingHandlerMapping handlerMapping;
    private final ObjectMapper objectMapper;
    private final DeploymentReadinessService readinessService;

    public OperationsDiagnosticsService(
            JdbcTemplate jdbcTemplate,
            AuthRoleMapper authRoleMapper,
            RequestMappingHandlerMapping handlerMapping,
            ObjectMapper objectMapper,
            DeploymentReadinessService readinessService
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.authRoleMapper = authRoleMapper;
        this.handlerMapping = handlerMapping;
        this.objectMapper = objectMapper;
        this.readinessService = readinessService;
    }

    public List<Map<String, Object>> exportCenter(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        return jdbcTemplate.queryForList("""
                SELECT id::text, owner_username, format, scope, status, bah, sjh, scan_ids,
                       planned_count, processed_count, failed_count, estimated_bytes, output_bytes,
                       source_summary, file_name, sha256, expires_at, created_at, started_at,
                       completed_at, updated_at, download_count, last_downloaded_at, error_message
                FROM app.archive_export_job
                ORDER BY created_at DESC
                LIMIT ?
                """, safeLimit);
    }

    public Map<String, Object> permissionMatrix(boolean comparePrevious) {
        Map<String, Object> current = currentPermissionMatrix();
        Map<String, Object> result = new LinkedHashMap<>(current);
        Map<String, Object> previous = latestPermissionSnapshot();
        result.put("previousVersion", previous.get("version"));
        result.put("previousCreatedAt", previous.get("createdAt"));
        if (comparePrevious && previous.get("matrix") instanceof Map<?, ?> previousMatrix) {
            result.put("diff", diffPermissionMatrix(castMap(previousMatrix), current));
        } else {
            result.put("diff", NO_COMPARISON);
        }
        return result;
    }

    public Map<String, Object> savePermissionSnapshot(String version) {
        String normalizedVersion = normalizeSnapshotVersion(version);
        Map<String, Object> matrix = currentPermissionMatrix();
        // 同方法、同路径的映射可能由请求参数区分。现有快照键无法表达该差异，
        // 保留实时清单，但不能让无法比较的版本取代上一份有效基线。
        if (!indexEndpoints(matrix.get("endpoints"), new LinkedHashMap<>())) {
            throw new BusinessException(409, "当前权限矩阵存在重复或无效的记录，未保存快照");
        }
        String actor = AuthContext.getCurrentUser() == null
                ? "unknown"
                : AuthContext.getCurrentUser().getUsername();
        int inserted;
        try {
            inserted = jdbcTemplate.update("""
                    INSERT INTO app.permission_matrix_snapshot(version, matrix_json, created_by)
                    VALUES (?, CAST(? AS jsonb), ?)
                    """, normalizedVersion, objectMapper.writeValueAsString(matrix), actor);
        } catch (DuplicateKeyException exception) {
            throw new BusinessException(409, "权限矩阵版本名称已存在");
        } catch (Exception exception) {
            throw new IllegalStateException("保存权限矩阵快照失败", exception);
        }
        if (inserted != 1) {
            throw new IllegalStateException("保存权限矩阵快照失败，未确认写入");
        }
        return Map.of("version", normalizedVersion, "createdBy", actor, "saved", true);
    }

    public Map<String, Object> readiness() {
        return readinessService.getSnapshot();
    }

    private Map<String, Object> currentPermissionMatrix() {
        List<AuthRole> roles = authRoleMapper.findAll();
        List<Map<String, Object>> endpoints = new ArrayList<>();

        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : handlerMapping.getHandlerMethods().entrySet()) {
            HandlerMethod handler = entry.getValue();
            Set<String> patterns = entry.getKey().getPatternValues();
            if (patterns.stream().noneMatch(path -> path.startsWith("/api/"))) {
                continue;
            }
            Set<RequestMethod> mappedMethods = entry.getKey().getMethodsCondition().getMethods();
            List<String> methods = mappedMethods.isEmpty()
                    ? List.of("ANY")
                    : mappedMethods.stream().map(Enum::name).sorted().toList();
            DeclaredAccess declaredAccess = resolveDeclaredAccess(handler);

            for (String path : patterns) {
                for (String method : methods) {
                    ResolvedAccess access = resolveAccess(method, path, declaredAccess);
                    Map<String, Boolean> roleAccess = new LinkedHashMap<>();
                    for (AuthRole role : roles) {
                        roleAccess.put(role.getCode(), roleAllows(role, access));
                    }
                    Map<String, Object> endpoint = new LinkedHashMap<>();
                    endpoint.put("key", method + " " + path);
                    endpoint.put("method", method);
                    endpoint.put("path", path);
                    endpoint.put(
                            "operation",
                            handler.getBeanType().getSimpleName() + "." + handler.getMethod().getName()
                    );
                    endpoint.put("policy", access.policy());
                    endpoint.put("permissionMode", access.permissionMode());
                    endpoint.put("requiredPermissions", access.requiredPermissions());
                    endpoint.put("roleAccess", roleAccess);
                    endpoints.add(endpoint);
                }
            }
        }
        endpoints.sort(Comparator.comparing(item -> String.valueOf(item.get("key"))));

        List<Map<String, Object>> roleRows = roles.stream().map(role -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", role.getCode());
            item.put("name", role.getName());
            item.put("permissions", resolvedPermissions(role));
            return item;
        }).toList();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("generatedAt", Instant.now().toString());
        result.put("roles", roleRows);
        result.put("endpoints", endpoints);
        return result;
    }

    private DeclaredAccess resolveDeclaredAccess(HandlerMethod handler) {
        RequirePermissions methodPermission = AnnotatedElementUtils.findMergedAnnotation(
                handler.getMethod(), RequirePermissions.class);
        boolean methodAuthenticated = AnnotatedElementUtils.hasAnnotation(
                handler.getMethod(), AuthenticatedOnly.class);
        if (methodPermission != null || methodAuthenticated) {
            return new DeclaredAccess(methodPermission, methodAuthenticated);
        }
        RequirePermissions classPermission = AnnotatedElementUtils.findMergedAnnotation(
                handler.getBeanType(), RequirePermissions.class);
        boolean classAuthenticated = AnnotatedElementUtils.hasAnnotation(
                handler.getBeanType(), AuthenticatedOnly.class);
        return new DeclaredAccess(classPermission, classAuthenticated);
    }

    private ResolvedAccess resolveAccess(String method, String path, DeclaredAccess declaredAccess) {
        if (ApiAccessPolicy.isPublicApiPath(path)) {
            return new ResolvedAccess("PUBLIC", "NONE", List.of());
        }

        ConditionalPermissionRule conditional = findConditionalPermissionRule(method, path);
        if (conditional != null) {
            return new ResolvedAccess("CONDITIONAL_PERMISSION", "ANY", conditional.permissions());
        }

        String[] override = "ANY".equals(method)
                ? null
                : ApiAccessPolicy.requiredPermissionOverride(method, path);
        if (override != null) {
            return new ResolvedAccess("PERMISSION", "ALL", Arrays.asList(override));
        }

        if (declaredAccess.permission() != null && declaredAccess.authenticatedOnly()) {
            return new ResolvedAccess("INVALID", "NONE", List.of());
        }
        if (declaredAccess.authenticatedOnly()) {
            return new ResolvedAccess("AUTHENTICATED_ONLY", "NONE", List.of());
        }
        if (declaredAccess.permission() != null) {
            return new ResolvedAccess(
                    "PERMISSION",
                    "ALL",
                    Arrays.asList(declaredAccess.permission().value())
            );
        }
        return new ResolvedAccess("UNDECLARED", "NONE", List.of());
    }

    private ConditionalPermissionRule findConditionalPermissionRule(String method, String path) {
        if ("ANY".equals(method)) {
            return null;
        }
        return CONDITIONAL_PERMISSION_RULES.stream()
                .filter(rule -> rule.method().equalsIgnoreCase(method)
                        && PATH_MATCHER.match(rule.pathPattern(), path))
                .findFirst()
                .orElse(null);
    }

    private boolean roleAllows(AuthRole role, ResolvedAccess access) {
        if ("PUBLIC".equals(access.policy()) || "AUTHENTICATED_ONLY".equals(access.policy())) {
            return true;
        }
        if ("ADMIN".equalsIgnoreCase(role.getCode())
                && ("PERMISSION".equals(access.policy())
                || "CONDITIONAL_PERMISSION".equals(access.policy()))) {
            return true;
        }
        List<String> permissions = resolvedPermissions(role);
        if ("PERMISSION".equals(access.policy())) {
            return access.requiredPermissions().stream()
                    .allMatch(permission -> PermissionResolver.hasPermission(permissions, permission));
        }
        if ("CONDITIONAL_PERMISSION".equals(access.policy())) {
            return access.requiredPermissions().stream()
                    .anyMatch(permission -> PermissionResolver.hasPermission(permissions, permission));
        }
        return false;
    }

    private List<String> resolvedPermissions(AuthRole role) {
        if (role == null || !StringUtils.hasText(role.getPermissions())) {
            return List.of();
        }
        List<String> configured = Arrays.stream(role.getPermissions().split(","))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .distinct()
                .toList();
        return new ArrayList<>(PermissionResolver.resolve(configured));
    }

    private String normalizeSnapshotVersion(String version) {
        String normalized = StringUtils.hasText(version)
                ? version.trim()
                : "snapshot-" + Instant.now();
        if (normalized.length() > MAX_SNAPSHOT_VERSION_LENGTH) {
            throw new BusinessException(400, "权限矩阵版本名称不能超过 128 个字符");
        }
        if (normalized.chars().anyMatch(Character::isISOControl)) {
            throw new BusinessException(400, "权限矩阵版本名称不能包含控制字符");
        }
        return normalized;
    }

    private Map<String, Object> latestPermissionSnapshot() {
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                    SELECT version, matrix_json::text AS matrix_json, created_at
                    FROM app.permission_matrix_snapshot
                    ORDER BY id DESC
                    LIMIT 1
                    """);
            if (rows.isEmpty()) {
                return NO_SNAPSHOT;
            }
            Map<String, Object> row = rows.getFirst();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("version", row.get("version"));
            result.put("createdAt", row.get("created_at"));
            result.put("matrix", objectMapper.readValue(String.valueOf(row.get("matrix_json")), MAP_TYPE));
            return result;
        } catch (Exception exception) {
            logger.debug("Permission matrix snapshot unavailable: {}", exception.getClass().getSimpleName());
            return NO_SNAPSHOT;
        }
    }

    private Map<String, Object> diffPermissionMatrix(Map<String, Object> previous, Map<String, Object> current) {
        Map<String, Map<String, Object>> previousEndpoints = new LinkedHashMap<>();
        Map<String, Map<String, Object>> currentEndpoints = new LinkedHashMap<>();
        // 历史缺失、结构不全或同一键出现两次，都无法得出可信的新增、删除或变更。
        if (!indexEndpoints(previous.get("endpoints"), previousEndpoints)
                || !indexEndpoints(current.get("endpoints"), currentEndpoints)) {
            return NO_COMPARISON;
        }
        Set<String> keys = new LinkedHashSet<>();
        keys.addAll(previousEndpoints.keySet());
        keys.addAll(currentEndpoints.keySet());

        List<Map<String, Object>> changes = new ArrayList<>();
        for (String key : keys) {
            Map<String, Object> before = previousEndpoints.get(key);
            Map<String, Object> after = currentEndpoints.get(key);
            if (before == null) {
                changes.add(Map.of("key", key, "type", "ADDED", "after", after));
            } else if (after == null) {
                changes.add(Map.of("key", key, "type", "REMOVED", "before", before));
            } else if (!permissionComparable(before).equals(permissionComparable(after))) {
                changes.add(Map.of("key", key, "type", "CHANGED", "before", before, "after", after));
            }
        }
        return Map.of("available", true, "changeCount", changes.size(), "changes", changes);
    }

    private Map<String, Object> permissionComparable(Map<String, Object> value) {
        return Map.of(
                "policy", value.getOrDefault("policy", ""),
                "permissionMode", value.getOrDefault("permissionMode", "ALL"),
                "requiredPermissions", value.getOrDefault("requiredPermissions", List.of()),
                "roleAccess", value.getOrDefault("roleAccess", Map.of())
        );
    }

    private boolean indexEndpoints(Object raw, Map<String, Map<String, Object>> target) {
        if (!(raw instanceof List<?> list)) {
            return false;
        }
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> row) || !(row.get("key") instanceof String key) || key.isBlank()) {
                return false;
            }
            Map<String, Object> endpoint = castMap(row);
            if (!hasComparablePolicy(endpoint) || target.putIfAbsent(key, endpoint) != null) {
                return false;
            }
        }
        return true;
    }

    private boolean hasComparablePolicy(Map<String, Object> endpoint) {
        return endpoint.get("policy") instanceof String policy && !policy.isBlank()
                && endpoint.getOrDefault("permissionMode", "ALL") instanceof String mode && !mode.isBlank()
                && endpoint.get("requiredPermissions") instanceof List<?> permissions
                && permissions.stream().allMatch(OperationsDiagnosticsService::hasName)
                && endpoint.get("roleAccess") instanceof Map<?, ?> roles
                && roles.keySet().stream().allMatch(OperationsDiagnosticsService::hasName)
                && roles.values().stream().allMatch(Boolean.class::isInstance);
    }

    private static boolean hasName(Object value) {
        return value instanceof String name && !name.isBlank();
    }

    private Map<String, Object> castMap(Map<?, ?> value) {
        Map<String, Object> result = new LinkedHashMap<>();
        value.forEach((key, item) -> result.put(String.valueOf(key), item));
        return result;
    }

    private static ConditionalPermissionRule conditional(
            String method,
            String pathPattern,
            String... permissions
    ) {
        return new ConditionalPermissionRule(method, pathPattern, List.of(permissions));
    }

    private record DeclaredAccess(RequirePermissions permission, boolean authenticatedOnly) {
    }

    private record ResolvedAccess(String policy, String permissionMode, List<String> requiredPermissions) {
    }

    private record ConditionalPermissionRule(String method, String pathPattern, List<String> permissions) {
    }
}
