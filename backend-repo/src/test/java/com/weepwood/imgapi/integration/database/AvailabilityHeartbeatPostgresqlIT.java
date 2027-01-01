package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.repository.SystemAvailabilityRepository;
import com.weepwood.imgapi.service.SystemAvailabilityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class AvailabilityHeartbeatPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    private SystemAvailabilityRepository periods;

    @BeforeEach
    void setup() {
        // A full application test on this disposable cluster commits an open heartbeat at startup.
        // Preserve closed history; each scenario supplies its own current period.
        jdbc.update("DELETE FROM app.system_availability_period WHERE ended_at IS NULL");
        periods = new SystemAvailabilityRepository(jdbc);
        assertThat(periods.findOpenPeriod()).isEmpty();
    }

    private SystemAvailabilityService service() {
        // 子事务使用保存点，本次观察失败后外层合成样本仍在，测试结束统一回滚。
        var tx = new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        return new SystemAvailabilityService(periods, jdbc, tx, true, 120_000, 3_000, "", 365, "UTC");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void missingGapOrRecoveryWriteRollsBackTheWholeObservationAndNextHeartbeatRepairsIt(boolean skipDown) {
        Instant heartbeat = Instant.now().minusSeconds(600).truncatedTo(ChronoUnit.SECONDS);
        Instant start = heartbeat.minusSeconds(90);
        periods.insertOpen("UP", start, heartbeat, null);
        var original = periods.findOpenPeriod().orElseThrow();
        jdbc.execute("""
                CREATE FUNCTION pg_temp.skip_period() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN IF NEW.status=TG_ARGV[0] THEN RETURN NULL; END IF; RETURN NEW; END $$
                """);
        jdbc.execute("""
                CREATE TRIGGER skip_period BEFORE INSERT ON app.system_availability_period
                FOR EACH ROW EXECUTE FUNCTION pg_temp.skip_period('%s')
                """.formatted(skipDown ? "DOWN" : "UP"));
        var monitor = service();
        try {
            if (skipDown) monitor.initialize();
            else monitor.heartbeat();
            assertThat(periods.findOverlapping(start, Instant.now())).containsExactly(original);
            assertThat(monitor.getSummary(2)).containsEntry("currentStatus", "NO_DATA").containsEntry("heartbeatExpired", true);

            jdbc.execute("DROP TRIGGER skip_period ON app.system_availability_period");
            monitor.heartbeat();
            monitor.heartbeat();
            var recovered = periods.findOverlapping(start, Instant.now());
            assertThat(recovered).extracting(SystemAvailabilityRepository.Period::status).containsExactly("UP", "DOWN", "UP");
            assertThat(recovered.getFirst().endedAt()).isEqualTo(heartbeat.plusSeconds(120));
            assertThat(recovered.get(1).startedAt()).isEqualTo(recovered.getFirst().endedAt());
            assertThat(recovered.get(1).endedAt()).isEqualTo(recovered.getLast().startedAt());
            assertThat(recovered.getLast().endedAt()).isNull();
            assertThat(monitor.getSummary(2)).containsEntry("currentStatus", "UP").containsEntry("heartbeatExpired", false);
        } finally {
            monitor.shutdown();
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void overlappingWriterYieldsInsteadOfBlockingAndCanTryAgainAfterRelease() {
        var owner = new TransactionTemplate(manager);
        var contender = new TransactionTemplate(manager);
        contender.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        long id = jdbc.queryForObject("""
                INSERT INTO app.system_availability_period(status,started_at,last_heartbeat_at)
                VALUES ('UP', NOW() - INTERVAL '1 minute', NOW() - INTERVAL '10 seconds') RETURNING id
                """, Long.class);
        try {
            var before = periods.findOpenPeriod().orElseThrow();
            owner.executeWithoutResult(tx -> {
                assertThat(periods.findOpenPeriod()).contains(before);
                assertThatThrownBy(() -> contender.executeWithoutResult(another -> {
                    jdbc.execute("SET LOCAL statement_timeout = '2s'");
                    periods.findOpenPeriod();
                })).isInstanceOfSatisfying(DataAccessException.class, error ->
                        assertThat(error.getMostSpecificCause()).isInstanceOfSatisfying(java.sql.SQLException.class,
                                cause -> assertThat(cause.getSQLState()).isEqualTo("55P03")));
            });
            var monitor = service();
            try {
                monitor.heartbeat();
                var after = periods.findOpenPeriod().orElseThrow();
                assertThat(after.id()).isEqualTo(id);
                assertThat(after.lastHeartbeatAt()).isAfter(before.lastHeartbeatAt());
            } finally {
                monitor.shutdown();
            }
        } finally {
            jdbc.update("DELETE FROM app.system_availability_period WHERE id=?", id);
        }
    }

    @Test
    void delayedObservationsCannotMoveTheLastConfirmedHeartbeatBackwards() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        periods.insertOpen("UP", now.minusSeconds(600), now, null);
        var original = periods.findOpenPeriod().orElseThrow();
        assertThatThrownBy(() -> periods.updateHeartbeat(original.id(), now.minusSeconds(5), null))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> periods.close(original.id(), now.minusSeconds(5)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(periods.findOpenPeriod()).contains(original);
        periods.close(original.id(), now);
        assertThatThrownBy(() -> periods.updateHeartbeat(original.id(), now.plusSeconds(5), null))
                .isInstanceOf(IllegalStateException.class);
        assertThat(periods.findOpenPeriod()).isEmpty();
    }
}
