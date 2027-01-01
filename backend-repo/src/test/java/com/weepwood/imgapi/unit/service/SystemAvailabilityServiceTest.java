package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.repository.SystemAvailabilityRepository;
import com.weepwood.imgapi.repository.SystemAvailabilityRepository.Period;
import com.weepwood.imgapi.service.SystemAvailabilityService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SystemAvailabilityServiceTest {

    @Mock
    private SystemAvailabilityRepository repository;

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Test
    void calendarWindowExcludesPreviousDayAndClipsCrossingIncidents() {
        var start = LocalDate.now(ZoneOffset.UTC).minusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        var down = new Period(1, "DOWN", start.minusSeconds(600), start.plusSeconds(15), start, "服务心跳中断");
        when(repository.findOverlapping(any(), any())).thenReturn(List.of(down));
        var service = createService();
        var summary = service.getSummary(2);
        assertEquals(start, summary.get("rangeStartedAt"));
        assertEquals(15L, summary.get("downtimeSeconds"));
        assertEquals(15L, service.getDaily(2).getFirst().get("downtimeSeconds"));
        var incident = service.getIncidents(2).getFirst();
        assertEquals(start, incident.get("startedAt"));
        assertEquals(15L, incident.get("durationSeconds"));
    }

    @Test
    void staleHeartbeatStopsCoverageWithoutInventingRecoveryOrExposingInternalReason() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        var last = now.minusSeconds(600);
        var up = new Period(1, "UP", last.minusSeconds(60), null, last, null);
        var down = new Period(2, "DOWN", last.minusSeconds(60), null, last, "internal diagnostics");
        when(repository.findOverlapping(any(), any())).thenReturn(List.of(up), List.of(up), List.of(down));
        var service = createService();
        var summary = service.getSummary(2);
        assertEquals("NO_DATA", summary.get("currentStatus"));
        assertEquals(last, summary.get("lastCheckedAt"));
        assertEquals(180L, summary.get("monitoredSeconds"));
        assertEquals("NO_DATA", service.getMinuteAvailability().getLast().get("status"));
        var incident = service.getIncidents(2).getFirst();
        assertEquals(false, incident.get("ongoing"));
        assertEquals(true, incident.get("observationLost"));
        assertEquals(180L, incident.get("durationSeconds"));
        assertEquals("服务不可用", incident.get("reason"));
    }

    @Test
    void fractionalDurationsAreAggregatedBeforeRounding() {
        Instant start = Instant.now().minusSeconds(60);
        var split = start.plusMillis(800);
        var end = split.plusMillis(800);
        when(repository.findOverlapping(any(), any())).thenReturn(List.of(
                new Period(1, "UP", start, split, start, null),
                new Period(2, "DOWN", split, end, split, null)));
        var summary = createService().getSummary(2);
        assertEquals(50.0, summary.get("uptimePercentage"));
    }

    @Test
    void summaryUsesRecordedDurationInsteadOfHeartbeatCount() {
        Instant now = Instant.now();
        Period down = new Period(
                1L,
                "DOWN",
                now.minusSeconds(7_200),
                now.minusSeconds(3_600),
                now.minusSeconds(3_600),
                "服务心跳中断"
        );
        Period up = new Period(
                2L,
                "UP",
                now.minusSeconds(3_600),
                null,
                now,
                null
        );
        when(repository.findOverlapping(any(), any())).thenReturn(List.of(down, up));

        SystemAvailabilityService service = createService();
        Map<String, Object> summary = service.getSummary(2);

        assertEquals("UP", summary.get("currentStatus"));
        assertNotNull(summary.get("uptimePercentage"));
        double uptimePercentage = ((Number) summary.get("uptimePercentage")).doubleValue();
        assertTrue(uptimePercentage >= 49.9 && uptimePercentage <= 50.1);
        assertTrue(((Number) summary.get("downtimeSeconds")).longValue() >= 3_599);
    }

    @Test
    void startupConvertsAStaleUpHeartbeatIntoADowntimePeriod() {
        Instant lastHeartbeat = Instant.now().minusSeconds(600);
        Instant inferredDownAt = lastHeartbeat.plusSeconds(120);
        Period staleUp = new Period(
                10L,
                "UP",
                lastHeartbeat.minusSeconds(3_600),
                null,
                lastHeartbeat,
                null
        );
        Period inferredDown = new Period(
                11L,
                "DOWN",
                inferredDownAt,
                null,
                Instant.now(),
                "服务心跳中断"
        );
        when(repository.findOpenPeriod())
                .thenReturn(Optional.of(staleUp))
                .thenReturn(Optional.of(inferredDown));
        when(jdbcTemplate.queryForObject("SELECT 1", Integer.class)).thenReturn(1);

        SystemAvailabilityService service = createService();
        service.initialize();

        verify(repository).close(10L, inferredDownAt);
        verify(repository).insertOpen(eq("DOWN"), eq(inferredDownAt), any(), eq("服务心跳中断"));
        verify(repository).close(eq(11L), any());
        verify(repository).insertOpen(eq("UP"), any(), any(), isNull());
        verify(repository, org.mockito.Mockito.never()).deleteEndedBefore(any());
    }

    @Test
    void longRunningServiceHasIndependentBoundedRetentionAndRecoversFromCleanupFailure() {
        var service = createService();
        org.mockito.Mockito.when(repository.deleteEndedBefore(any()))
                .thenThrow(new org.springframework.dao.QueryTimeoutException("synthetic timeout"))
                .thenReturn(3);
        service.cleanupHistory();
        service.cleanupHistory();
        verify(repository, org.mockito.Mockito.times(2)).deleteEndedBefore(any());
        org.mockito.Mockito.verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void retentionMetricsDistinguishNeverRunFailureSuccessAndEmptyBatch() {
        var service = createService();
        var registry = new SimpleMeterRegistry();
        try {
            service.registerRetentionMetrics(registry);
            assertEquals(1, registry.get("mrr.status.retention.enabled").gauge().value());
            assertEquals(0, registry.get("mrr.status.retention.last.success.timestamp").gauge().value());
            when(repository.deleteEndedBefore(any()))
                    .thenThrow(new org.springframework.dao.QueryTimeoutException("synthetic"))
                    .thenReturn(3).thenThrow(new org.springframework.dao.QueryTimeoutException("synthetic"))
                    .thenReturn(0);
            service.cleanupHistory();
            assertEquals(1, registry.get("mrr.status.retention.failures").gauge().value());
            assertEquals(0, registry.get("mrr.status.retention.last.success.timestamp").gauge().value());
            service.cleanupHistory();
            double success = registry.get("mrr.status.retention.last.success.timestamp").gauge().value();
            assertTrue(success > 0);
            assertEquals(3, registry.get("mrr.status.retention.last.deleted").gauge().value());
            assertEquals(3, registry.get("mrr.status.retention.deleted").gauge().value());
            service.cleanupHistory();
            assertEquals(2, registry.get("mrr.status.retention.failures").gauge().value());
            assertEquals(success, registry.get("mrr.status.retention.last.success.timestamp").gauge().value());
            assertEquals(3, registry.get("mrr.status.retention.last.deleted").gauge().value());
            service.cleanupHistory();
            assertEquals(0, registry.get("mrr.status.retention.last.deleted").gauge().value());
            assertEquals(3, registry.get("mrr.status.retention.deleted").gauge().value());
            assertEquals(2, registry.get("mrr.status.retention.failures").gauge().value());
            org.mockito.Mockito.verifyNoInteractions(jdbcTemplate);
        } finally {
            registry.close();
        }
    }

    @Test
    void disabledRetentionDoesNotRunOrReportSuccess() {
        var service = new SystemAvailabilityService(repository, jdbcTemplate, TransactionOperations.withoutTransaction(),
                false, 120000, 3000, "", 30, "UTC");
        var registry = new SimpleMeterRegistry();
        try {
            service.registerRetentionMetrics(registry);
            service.cleanupHistory();
            assertEquals(0, registry.get("mrr.status.retention.enabled").gauge().value());
            assertEquals(0, registry.get("mrr.status.retention.last.success.timestamp").gauge().value());
            org.mockito.Mockito.verifyNoInteractions(repository, jdbcTemplate);
        } finally {
            registry.close();
        }
    }

    @Test
    void minuteAvailabilityMarksAnyMinuteWithDowntimeAsDown() {
        Instant currentMinute = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        Period up = new Period(
                1L,
                "UP",
                currentMinute.minus(2, ChronoUnit.MINUTES),
                null,
                currentMinute,
                null
        );
        Period down = new Period(
                2L,
                "DOWN",
                currentMinute.minus(3, ChronoUnit.MINUTES),
                currentMinute.minus(2, ChronoUnit.MINUTES),
                currentMinute.minus(2, ChronoUnit.MINUTES),
                "服务心跳中断"
        );
        when(repository.findOverlapping(any(), any())).thenReturn(List.of(up, down));

        SystemAvailabilityService service = createService();
        List<Map<String, Object>> minutes = service.getMinuteAvailability();

        assertEquals(1_440, minutes.size());
        Map<String, Object> downtimeMinute = minutes.stream()
                .filter(item -> currentMinute.minus(3, ChronoUnit.MINUTES).equals(item.get("startedAt")))
                .findFirst()
                .orElseThrow();
        assertEquals("DOWN", downtimeMinute.get("status"));
    }

    @Test
    void minuteAvailabilityForDateCoversTheSelectedCalendarDay() {
        LocalDate date = LocalDate.of(2026, 7, 16);
        Instant expectedStart = date.atStartOfDay(ZoneOffset.UTC).toInstant();
        when(repository.findOverlapping(eq(expectedStart), eq(expectedStart.plus(1, ChronoUnit.DAYS))))
                .thenReturn(List.of());

        SystemAvailabilityService service = createService();
        List<Map<String, Object>> minutes = service.getMinuteAvailability(date);

        assertEquals(1_440, minutes.size());
        assertEquals(expectedStart, minutes.getFirst().get("startedAt"));
        assertEquals(expectedStart.plus(1_439, ChronoUnit.MINUTES), minutes.getLast().get("startedAt"));
        verify(repository).findOverlapping(expectedStart, expectedStart.plus(1, ChronoUnit.DAYS));
    }

    @Test
    void minuteAvailabilityDoesNotProjectAnOpenPeriodIntoFutureMinutes() {
        LocalDate tomorrow = LocalDate.now(ZoneOffset.UTC).plusDays(1);
        Instant now = Instant.now();
        Period ongoingUp = new Period(1L, "UP", now.minus(1, ChronoUnit.HOURS), null, now, null);
        when(repository.findOverlapping(any(), any())).thenReturn(List.of(ongoingUp));

        SystemAvailabilityService service = createService();
        List<Map<String, Object>> minutes = service.getMinuteAvailability(tomorrow);

        assertEquals("NO_DATA", minutes.getFirst().get("status"));
    }

    private SystemAvailabilityService createService() {
        return new SystemAvailabilityService(
                repository,
                jdbcTemplate,
                TransactionOperations.withoutTransaction(),
                true,
                120_000,
                3_000,
                "",
                365,
                "UTC"
        );
    }
}
