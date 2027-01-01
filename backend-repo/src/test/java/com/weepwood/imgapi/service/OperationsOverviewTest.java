package com.weepwood.imgapi.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class OperationsOverviewTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DeploymentReadinessService readiness = mock(DeploymentReadinessService.class);
    private final MaintenanceModeService maintenance = mock(MaintenanceModeService.class);
    private final OperationsCenterService service = new OperationsCenterService(
            jdbc, readiness, maintenance, mock(IntegrityDiagnosticsService.class),
            mock(OperationsDiagnosticsService.class));

    @BeforeEach
    void setUp() {
        when(readiness.getSnapshot()).thenReturn(Map.of(
                "ready", false, "readOnly", true, "checkedAt", "2026-11-02T01:00:00Z",
                "checks", List.of(Map.of("code", "database", "name", "数据库连接", "severity", "CRITICAL",
                        "passed", false, "message", "synthetic raw exception",
                        "details", Map.of("path", "synthetic private path")))));
        when(maintenance.getStatus()).thenReturn(Map.of("enabled", true, "reason", "synthetic private reason"));
        when(maintenance.isEnabled()).thenReturn(true);
    }

    @Test
    void historyOnlyUsesPassiveCountersAndDistinguishesMissingFromZero() {
        var nas = mock(com.weepwood.imgapi.storage.NasArchiveImageSource.class);
        var http = mock(com.weepwood.imgapi.storage.HttpArchiveImageSource.class);
        var nginx = mock(com.weepwood.imgapi.storage.NginxArchiveImageSource.class);
        var oss = mock(com.weepwood.imgapi.storage.OssArchiveImageSource.class);
        service.setNasSource(nas);
        service.setNetworkSources(http, nginx, oss);
        var at = java.time.Instant.parse("2026-11-02T01:02:00Z");
        var checked = at.minusSeconds(35);
        when(readiness.getSnapshot()).thenReturn(Map.of("checkedAt", checked.toString(), "readOnly", true,
                "checks", List.of(
                Map.of("code","database","severity","CRITICAL","passed",false),
                Map.of("code","flyway","severity","CRITICAL","passed",true),
                Map.of("code","scan-code-key-indexes","severity","WARNING","passed",false,
                        "details",Map.of("totalBytes",123L,"path","synthetic")))));
        when(nas.runtimeSnapshot()).thenReturn(Map.of("nodes", List.of(Map.of("state","OPEN")), "waiting", 2));
        when(http.runtimeSnapshot()).thenReturn(Map.of("nodes", List.of(Map.of("state","CLOSED")), "waiting", 0));
        when(nginx.runtimeSnapshot()).thenReturn(Map.of("nodes", List.of(Map.of("state","HALF_OPEN_READY"),
                Map.of("state","OPEN")), "waiting", 3));
        when(oss.runtimeSnapshot()).thenReturn(Map.of("nodes", List.of(), "waiting", 0),
                Map.of("nodes", List.of()), Map.of("waiting", 0));
        var sample = service.historySample(at);
        assertThat(sample.readinessCheckedAt()).isEqualTo(checked);
        assertThat(sample.sampledAt()).isEqualTo(at);
        assertThat(sample.criticalFailures()).isOne();
        assertThat(sample.mode()).isEqualTo("READ_ONLY_DEGRADED");
        assertThat(sample.scanTotalBytes()).isEqualTo(123L);
        assertThat(sample.storageOpenNodes()).isEqualTo(2);
        assertThat(sample.storageWaiting()).isEqualTo(5);
        assertThat(sample.toString()).doesNotContain("synthetic");
        assertThat(service.historySample(at).storageWaiting()).isNull();
        assertThat(service.historySample(at).storageOpenNodes()).isNull();
        verify(readiness, never()).refreshSnapshot();
        verifyNoInteractions(jdbc);
    }

    @Test
    void missingAndFutureSnapshotsNeverStartHistoryBuckets() {
        var at = java.time.Instant.parse("2026-11-02T01:02:00Z");
        when(readiness.getSnapshot()).thenReturn(
                Map.of("checkedAt", java.time.Instant.EPOCH.toString()),
                Map.of("checkedAt", at.plusSeconds(1).toString()),
                Map.of("checkedAt", at.toString()));
        assertThat(service.historySample(at)).isNull();
        assertThat(service.historySample(at)).isNull();
        var sample = service.historySample(at);
        assertThat(sample.storageOpenNodes()).isNull();
        assertThat(sample.storageWaiting()).isNull();
        assertThat(sample.scanTotalBytes()).isNull();
        verifyNoInteractions(jdbc);
    }

    @Test
    void auditUnavailableMustNotLookLikeAnEmptyAudit() {
        when(jdbc.queryForList(anyString(), eq(100))).thenThrow(new DataAccessResourceFailureException("synthetic private detail"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.recentOperations(100))
                .isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class,
                        error -> assertThat(error.getCode()).isEqualTo(503))
                .hasMessage("运维操作审计暂不可用，请稍后重试");
        when(jdbc.queryForList(anyString(), eq(200))).thenReturn(List.of());
        assertThat(service.recentOperations(500)).isEmpty();
        verify(jdbc).queryForList(anyString(), eq(200));
    }

    @Test
    void overviewReturnsSafeSummaryWithBothReadOnlyReasons() {
        when(jdbc.queryForList(anyString(), eq(1))).thenReturn(List.of(
                Map.of("error_message", "synthetic raw audit", "request_uri", "/private")));
        when(jdbc.queryForList(anyString())).thenReturn(List.of());
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(0L);

        var result = service.overview();

        assertThat(result.toString()).contains("database", "automaticReadOnly=true", "maintenanceReadOnly=true")
                .doesNotContain("synthetic", "/private", "error_message");
        assertThat(result.get("recentServerErrorsAvailable")).isEqualTo(true);
        assertThat(((Map<?, ?>) result.get("taskSummary")).get("available")).isEqualTo(true);
        verify(readiness, never()).refreshSnapshot();
    }

    @Test
    void overviewExposesOnlyWhitelistedIndexCapacityEvidence() {
        when(readiness.getSnapshot()).thenReturn(Map.of(
                "ready", true, "readOnly", false, "checkedAt", "2026-11-02T01:00:00Z",
                "checks", List.of(Map.of("code", "scan-code-key-indexes", "name", "索引", "severity", "WARNING",
                        "passed", true, "message", "synthetic private",
                        "details", Map.of("state", "READY", "estimatedRows", 30000000L,
                                "totalBytes", 20015456256L, "twoIndexReferenceBytes", 1892573184L,
                                "path", "synthetic private path")))));
        var result = service.overview();
        assertThat(result.toString()).contains("estimatedRows=30000000", "totalBytes=20015456256",
                "twoIndexReferenceBytes=1892573184", "state=READY").doesNotContain("synthetic private");
    }

    @Test
    void exportedOverviewAndChecksUseOneFreshObservationWithoutFreeText() {
        when(readiness.refreshSnapshot()).thenReturn(Map.of(
                "ready", true, "readOnly", false, "checkedAt", "2026-11-02T02:00:00Z",
                "checks", List.of(Map.of("code", "scan-code-key-indexes", "name", "索引",
                        "severity", "WARNING", "passed", true, "message", "synthetic internal message",
                        "details", Map.of("state", "READY", "totalBytes", 999L, "path", "synthetic path")))));
        when(maintenance.getStatus()).thenReturn(
                Map.of("enabled", true, "updatedBy", "synthetic actor", "reason", "synthetic maintenance"),
                Map.of("enabled", false));
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(12L, 0L);
        when(jdbc.queryForList(anyString())).thenReturn(List.of(Map.of("status", "FAILED", "count", 3L)), List.of());

        var report = service.diagnosticReport();
        Map<?, ?> overview = (Map<?, ?>) report.get("overview");
        Map<?, ?> effective = (Map<?, ?>) overview.get("readiness");
        Map<?, ?> checks = (Map<?, ?>) report.get("diagnostics");
        assertThat(effective.get("checkedAt")).isEqualTo("2026-11-02T02:00:00Z");
        assertThat(effective.get("mode")).isEqualTo("READ_ONLY_MAINTENANCE").isEqualTo(checks.get("mode"));
        assertThat(check(checks, "maintenance-mode").get("passed")).isEqualTo(false);
        assertThat(check(checks, "maintenance-mode").get("details")).isEqualTo(Map.of("enabled", true));
        assertThat(check(checks, "background-tasks").get("details")).isEqualTo(overview.get("taskSummary"));
        assertThat(check(checks, "runtime-memory").get("details")).isEqualTo(overview.get("runtime"));
        var errors = (Map<?, ?>) check(checks, "recent-server-errors").get("details");
        assertThat(errors.get("count")).isEqualTo(overview.get("recentServerErrors")).isEqualTo(12L);
        assertThat(check(checks, "scan-code-key-indexes").get("details"))
                .isEqualTo(Map.of("state", "READY", "totalBytes", 999L));
        assertThat(report.toString()).doesNotContain("synthetic");
        verify(readiness).refreshSnapshot();
        verify(readiness, never()).getSnapshot();
        verify(maintenance).getStatus();
        verify(jdbc).queryForList(anyString());
        verify(jdbc).queryForObject(anyString(), eq(Long.class));
    }

    @Test
    void maintenanceFlagAndDetailsCannotComeFromDifferentStates() {
        when(maintenance.isEnabled()).thenReturn(false);
        when(readiness.getSnapshot()).thenReturn(Map.of("ready", true, "readOnly", false));
        var result = service.readiness();
        assertThat(result.get("mode")).isEqualTo("READ_ONLY_MAINTENANCE");
        assertThat(result.get("readOnly")).isEqualTo(true);
        assertThat(result.get("maintenanceReadOnly")).isEqualTo(true);
        assertThat(result.get("maintenance").toString()).contains("synthetic private reason");
        verify(maintenance, never()).isEnabled();
    }

    @Test
    void oneFailedCounterDoesNotRecoverHalfwayThroughTheSameReport() {
        var snapshot = readiness.getSnapshot();
        when(readiness.refreshSnapshot()).thenReturn(snapshot);
        var unavailable = new DataAccessResourceFailureException("synthetic data failure");
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenThrow(unavailable).thenReturn(0L);
        when(jdbc.queryForList(anyString())).thenReturn(List.of());
        var report = service.diagnosticReport();
        assertThat(((Map<?, ?>) report.get("overview")).get("recentServerErrorsAvailable")).isEqualTo(false);
        var checks = (Map<?, ?>) report.get("diagnostics");
        assertThat(check(checks, "recent-server-errors").get("passed")).isEqualTo(false);
        assertThat(check(checks, "background-tasks").get("passed")).isEqualTo(true);
        assertThat(report.toString()).doesNotContain("synthetic");
    }

    @Test
    void fullDiagnosticsReportUnavailableCountersAsWarningsWithoutClaimingZero() {
        when(readiness.refreshSnapshot()).thenReturn(Map.of("ready", true, "readOnly", false,
                "checkedAt", "2026-11-02T02:00:00Z", "checks", List.of()));
        var outage = new DataAccessResourceFailureException("synthetic counter failure");
        when(jdbc.queryForList(anyString())).thenThrow(outage);
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenThrow(outage);

        var report = service.diagnosticReport();
        var result = (Map<?, ?>) report.get("diagnostics");
        for (String code : List.of("recent-server-errors", "background-tasks")) {
            var failed = check(result, code);
            assertThat(failed.get("passed")).isEqualTo(false);
            assertThat(failed.get("severity")).isEqualTo("WARNING");
            assertThat(failed.get("message").toString()).contains("不可用");
            var details = (Map<?, ?>) failed.get("details");
            assertThat(details.get("available")).isEqualTo(false);
            assertThat(details.containsKey("count") || details.containsKey("active")).isFalse();
        }
        assertThat(((Number) ((Map<?, ?>) result.get("summary")).get("warnings")).longValue())
                .isGreaterThanOrEqualTo(2);
        assertThat(report.toString()).doesNotContain(outage.getMessage());
    }

    @Test
    void eachDiagnosticCounterRecoversIndependentlyAndKeepsItsThreshold() {
        when(readiness.refreshSnapshot()).thenReturn(Map.of("readOnly", false, "checks", List.of()));
        when(jdbc.queryForList(anyString())).thenThrow(new DataAccessResourceFailureException("unavailable"))
                .thenReturn(List.of(), List.of(Map.of("status", "PENDING", "count", 19L)),
                        List.of(Map.of("status", "PENDING", "count", 19L), Map.of("status", "PROCESSING", "count", 1L)),
                        List.of(Map.of("status", "FAILED", "count", 1L)));
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(0L, null, 10L, 11L, 0L);

        assertCounterChecks(false, true);  // 任务查询失败，错误数为零
        assertCounterChecks(true, false);  // 无任务，错误计数缺失
        assertCounterChecks(true, true);   // 19 个任务、10 次错误
        assertCounterChecks(false, false); // 20 个任务、11 次错误
        assertCounterChecks(false, true);  // 有失败任务，错误计数恢复
    }

    private void assertCounterChecks(boolean tasksPassed, boolean errorsPassed) {
        var result = service.runFullDiagnostics();
        assertThat(check(result, "background-tasks").get("passed")).isEqualTo(tasksPassed);
        assertThat(check(result, "recent-server-errors").get("passed")).isEqualTo(errorsPassed);
    }

    private static Map<?, ?> check(Map<?, ?> result, String code) {
        return ((List<?>) result.get("checks")).stream().map(Map.class::cast)
                .filter(item -> code.equals(item.get("code"))).findFirst().orElseThrow();
    }

    @Test
    void unavailableCountsAreDistinguishedFromSuccessfulZero() {
        var failure = new DataAccessResourceFailureException("synthetic database failure");
        when(jdbc.queryForList(anyString())).thenThrow(failure);
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenThrow(failure);

        var result = service.overview();

        assertThat(result.get("recentServerErrors")).isEqualTo(0L);
        assertThat(result.get("recentServerErrorsAvailable")).isEqualTo(false);
        assertThat(((Map<?, ?>) result.get("taskSummary")).get("available")).isEqualTo(false);
        assertThat(result.toString()).doesNotContain(failure.getMessage());
    }
}
