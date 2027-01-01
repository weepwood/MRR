package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.repository.SystemAvailabilityRepository;
import com.weepwood.imgapi.service.SystemAvailabilityService;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;
import java.time.Instant;
import static org.assertj.core.api.Assertions.assertThat;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class AvailabilityRetentionPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;

    @Test
    void historicalDayAndIncidentUseSameLocalMidnight() {
        jdbc.update("DELETE FROM app.system_availability_period");
        var service = new SystemAvailabilityService(new SystemAvailabilityRepository(jdbc), jdbc,
                TransactionOperations.withoutTransaction(), true, 120000, 3000, "", 365, "Asia/Shanghai");
        try {
            var day = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).minusDays(1);
            var start = day.atStartOfDay().atOffset(java.time.ZoneOffset.ofHours(8));
            jdbc.update("""
                    INSERT INTO app.system_availability_period(status, started_at, ended_at, last_heartbeat_at, reason)
                    VALUES ('DOWN', ?, ?, ?, 'internal')
                    """, start.minusSeconds(5), start.plusSeconds(60), start.plusSeconds(60));
            assertThat(service.getSummary(2)).containsEntry("downtimeSeconds", 60L);
            assertThat(service.getDaily(2).getFirst()).containsEntry("downtimeSeconds", 60L);
            assertThat(service.getIncidents(2).getFirst()).containsEntry("durationSeconds", 60L)
                    .containsEntry("reason", "服务不可用");
            var minutes = service.getMinuteAvailability(day);
            assertThat(minutes.getFirst()).containsEntry("status", "DOWN");
            assertThat(minutes.get(1)).containsEntry("status", "NO_DATA");
        } finally {
            service.shutdown();
        }
    }

    @Test
    void boundedCleanupPreservesOpenRecentAndCutoffPeriods() {
        // Test transaction rolls back all fixtures and cleanup. No production DB.
        jdbc.update("DELETE FROM app.system_availability_period");
        jdbc.update("""
                INSERT INTO app.system_availability_period(status, started_at, ended_at, last_heartbeat_at)
                SELECT 'UP', '2000-01-01T00:00:00Z'::timestamptz + i * interval '1 second',
                    '2000-01-02T00:00:00Z'::timestamptz, '2000-01-02T00:00:00Z'::timestamptz
                FROM generate_series(1,1001) i
                """);
        jdbc.update("""
                INSERT INTO app.system_availability_period(status, started_at, ended_at, last_heartbeat_at)
                VALUES
                ('UP','2000-01-01T00:00:00Z','2001-01-01T00:00:00Z','2001-01-01T00:00:00Z'),
                ('DOWN','2001-01-01T00:00:00Z','2001-01-02T00:00:00Z','2001-01-02T00:00:00Z'),
                ('UP','2000-01-01T00:00:00Z',NULL,'2001-01-02T00:00:00Z')
                """);
        var repository = new SystemAvailabilityRepository(jdbc);
        var cutoff = Instant.parse("2001-01-01T00:00:00Z");
        assertThat(repository.deleteEndedBefore(cutoff)).isEqualTo(1000);
        assertThat(repository.deleteEndedBefore(cutoff)).isEqualTo(1);
        assertThat(repository.deleteEndedBefore(cutoff)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.system_availability_period", Long.class)).isEqualTo(3L);
        assertThat(repository.findOpenPeriod()).isPresent();
    }
}
