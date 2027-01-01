package com.weepwood.imgapi.integration.database;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.AuthRoleMapper;
import com.weepwood.imgapi.service.DeploymentReadinessService;
import com.weepwood.imgapi.service.OperationsDiagnosticsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class OperationsSnapshotPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    private final RequestMappingHandlerMapping mapping = mock(RequestMappingHandlerMapping.class);
    private OperationsDiagnosticsService service;

    @RequirePermissions("synthetic:read")
    public void syntheticAction() {}

    @BeforeEach
    void setup() throws Exception {
        service = new OperationsDiagnosticsService(jdbc, mock(AuthRoleMapper.class), mapping,
                new ObjectMapper(), mock(DeploymentReadinessService.class));
        setEndpoint("/api/synthetic/first");
    }

    private void setEndpoint(String path) throws Exception {
        var route = RequestMappingInfo.paths(path).methods(RequestMethod.GET).build();
        when(mapping.getHandlerMethods()).thenReturn(Map.of(route,
                new HandlerMethod(this, getClass().getMethod("syntheticAction"))));
    }

    @Test
    void firstVisitHasNoBaselineAndDoesNotInventChanges() {
        var matrix = service.permissionMatrix(true);
        assertThat((List<?>) matrix.get("endpoints")).hasSize(1);
        assertThat(matrix.get("diff")).isEqualTo(Map.of("available", false, "changes", List.of()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"endpoints\":[null]}", "{\"endpoints\":[{\"key\":\"incomplete\"}]}"})
    void incompleteLatestSnapshotDoesNotFabricateADiff(String json) {
        service.savePermissionSnapshot("previous");
        jdbc.update("INSERT INTO app.permission_matrix_snapshot(version,matrix_json) VALUES ('partial',?::jsonb)", json);
        assertThat(service.permissionMatrix(true).get("diff")).isEqualTo(Map.of("available", false, "changes", List.of()));
    }

    @Test
    void comparesOnlyConfirmedSnapshotsAndRespectsDisabledComparison() throws Exception {
        assertThat(service.savePermissionSnapshot(" test ")).containsEntry("saved", true).containsEntry("version", "test");
        var matrix = service.permissionMatrix(true);
        assertThat(matrix).containsEntry("previousVersion", "test");
        assertThat(matrix.get("diff")).isEqualTo(Map.of("available", true, "changeCount", 0, "changes", List.of()));
        setEndpoint("/api/synthetic/second");
        assertThat(service.permissionMatrix(false).get("diff")).isEqualTo(Map.of("available", false, "changes", List.of()));
        var diff = (Map<?, ?>) service.permissionMatrix(true).get("diff");
        assertThat(diff.get("changeCount")).isEqualTo(2);
        assertThat((List<?>) diff.get("changes")).extracting(change -> ((Map<?, ?>) change).get("type").toString())
                .containsExactlyInAnyOrder("ADDED", "REMOVED");
        assertThatThrownBy(() -> service.savePermissionSnapshot("test"))
                .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.getCode()).isEqualTo(409));
    }

    @Test
    void legacySnapshotWithNoModeStillDefaultsToAll() {
        service.savePermissionSnapshot("v1");
        jdbc.update("""
                UPDATE app.permission_matrix_snapshot SET matrix_json=matrix_json #- '{endpoints,0,permissionMode}'
                WHERE version='v1'
                """);
        assertThat(service.permissionMatrix(true).get("diff"))
                .isEqualTo(Map.of("available", true, "changeCount", 0, "changes", List.of()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"permissionMode", "requiredPermissions", "roleAccess"})
    void invalidComparisonFieldsDoNotFabricateChanges(String field) {
        service.savePermissionSnapshot("v1");
        jdbc.update("""
                UPDATE app.permission_matrix_snapshot SET matrix_json=jsonb_set(matrix_json,
                    ARRAY['endpoints','0',?], '""'::jsonb) WHERE version='v1'
                """, field);
        assertThat(service.permissionMatrix(true).get("diff")).isEqualTo(Map.of("available", false, "changes", List.of()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"key\": 17}", "{\"key\": \"  \"}", "{\"policy\": \"  \"}",
            "{\"permissionMode\": 1}", "{\"requiredPermissions\": [\"synthetic:read\", 2]}",
            "{\"roleAccess\": {\"viewer\": \"false\"}}", "{\"requiredPermissions\": [\" \"]}",
            "{\"roleAccess\": {\"  \": true}}"
    })
    void invalidHistoryCannotCreateFalsePolicyChanges(String patch) {
        service.savePermissionSnapshot("before");
        jdbc.update("""
                UPDATE app.permission_matrix_snapshot
                SET matrix_json = jsonb_set(matrix_json, '{endpoints,0}', matrix_json->'endpoints'->0 || ?::jsonb)
                WHERE version='before'
                """, patch);
        var matrix = service.permissionMatrix(true);
        assertThat(matrix).containsEntry("previousVersion", "before");
        assertThat((List<?>) matrix.get("endpoints")).hasSize(1);
        assertThat(matrix.get("diff")).isEqualTo(Map.of("available", false, "changes", List.of()));
        service.savePermissionSnapshot("recovered");
        assertThat(service.permissionMatrix(true).get("diff"))
                .isEqualTo(Map.of("available", true, "changeCount", 0, "changes", List.of()));
    }

    @Test
    void ambiguousCurrentRoutesStayVisibleWithoutReplacingTheLastComparableSnapshot() throws Exception {
        String path = "/api/synthetic/first";
        service.savePermissionSnapshot("before");
        var first = RequestMappingInfo.paths(path).methods(RequestMethod.GET).params("view=list").build();
        var second = RequestMappingInfo.paths(path).methods(RequestMethod.GET).params("view=detail").build();
        var handler = new HandlerMethod(this, getClass().getMethod("syntheticAction"));
        when(mapping.getHandlerMethods()).thenReturn(Map.of(first, handler, second, handler));
        var current = service.permissionMatrix(true);
        assertThat((List<?>) current.get("endpoints")).hasSize(2);
        assertThat(current.get("diff")).isEqualTo(Map.of("available", false, "changes", List.of()));
        assertThatThrownBy(() -> service.savePermissionSnapshot("ambiguous"))
                .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.getCode()).isEqualTo(409));
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM app.permission_matrix_snapshot WHERE version='ambiguous'
                """, Long.class)).isZero();
        setEndpoint(path);
        var restored = service.permissionMatrix(true);
        assertThat(restored).containsEntry("previousVersion", "before");
        assertThat(restored.get("diff"))
                .isEqualTo(Map.of("available", true, "changeCount", 0, "changes", List.of()));
    }

    @Test
    void duplicateEndpointKeysInvalidateComparisonButAnExplicitEmptyListIsComparable() {
        service.savePermissionSnapshot("v1");
        jdbc.update("""
                UPDATE app.permission_matrix_snapshot SET matrix_json=jsonb_set(matrix_json, '{endpoints}',
                    (matrix_json->'endpoints') || (matrix_json->'endpoints')) WHERE version='v1'
                """);
        assertThat(service.permissionMatrix(true).get("diff")).isEqualTo(Map.of("available", false, "changes", List.of()));
        jdbc.update("UPDATE app.permission_matrix_snapshot SET matrix_json='{\"endpoints\":[]}' WHERE version='v1'");
        var changes = (Map<?, ?>) service.permissionMatrix(true).get("diff");
        assertThat(changes.get("available")).isEqualTo(true);
        assertThat(changes.get("changeCount")).isEqualTo(1);
    }

    @Test
    void skippedSnapshotInsertCannotBeAcknowledged() {
        jdbc.execute("CREATE FUNCTION pg_temp.skip_snapshot() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END $$");
        jdbc.execute("""
                CREATE TRIGGER skip_snapshot BEFORE INSERT ON app.permission_matrix_snapshot
                FOR EACH ROW EXECUTE FUNCTION pg_temp.skip_snapshot()
                """);
        assertThatThrownBy(() -> service.savePermissionSnapshot("skipped"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("保存权限矩阵快照失败");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.permission_matrix_snapshot WHERE version='skipped'", Long.class)).isZero();
    }
}
