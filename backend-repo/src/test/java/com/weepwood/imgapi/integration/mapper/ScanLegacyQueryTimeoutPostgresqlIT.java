package com.weepwood.imgapi.integration.mapper;

import com.weepwood.imgapi.dto.req.ScanRequest;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.ScanMapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.postgresql.util.PSQLException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/** Proves driver cancellation against real PostgreSQL lock waits, not just mapper metadata. */
@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"mybatis.mapper-locations=classpath*:mapper/*.xml"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ScanLegacyQueryTimeoutPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired SqlSessionFactory sessions;

    enum LegacyRead { LIST, PAGE, CONDITION, CONDITION_PAGE, COUNT, CURSOR, CONDITION_CURSOR, LEGACY_CONDITION_CURSOR }

    private record Observation(Throwable failure, Duration elapsed, int originalPid, int reusedPid) {}
    private final EnumMap<LegacyRead, Future<Observation>> results = new EnumMap<>(LegacyRead.class);

    @BeforeAll
    void exerciseBlockedReads() throws Exception {
        // One real lock holder outside the four-slot reader pool. Never share a SqlSession.
        try (Connection blocker = DriverManager.getConnection(postgresqlJdbcUrl(), postgresqlUsername(), postgresqlPassword());
             var readers = Executors.newFixedThreadPool(4)) {
            blocker.setAutoCommit(false);
            var all = List.of(LegacyRead.values());
            for (int start = 0; start < all.size(); start += 4) {
                var batch = all.subList(start, Math.min(start + 4, all.size()));
                var finished = new CountDownLatch(batch.size());
                var released = new CountDownLatch(1);
                try (var statement = blocker.createStatement()) {
                    statement.execute("LOCK TABLE app.mr_scan IN ACCESS EXCLUSIVE MODE");
                    for (LegacyRead read : batch) {
                        results.put(read, readers.submit(() -> exercise(read, finished, released)));
                    }
                    // An unbounded read must still fail after the fallback releases the table.
                    finished.await(6, TimeUnit.SECONDS);
                } finally {
                    try { blocker.rollback(); }
                    finally { released.countDown(); }
                }
                // A second exclusive lock must not interfere with the first batch's recovery.
                for (var read : batch) results.get(read).get(10, TimeUnit.SECONDS);
            }
        }
    }

    private Observation exercise(LegacyRead read, CountDownLatch finished, CountDownLatch released) throws Exception {
        try (var session = sessions.openSession(true)) {
            ScanMapper reader = session.getMapper(ScanMapper.class);
            Connection connection = session.getConnection();
            assertThat(connection.getAutoCommit()).isTrue();
            int backend = backendPid(connection);
            long started = System.nanoTime();
            Throwable failure = catchThrowable(() -> invoke(reader, read));
            Duration elapsed = Duration.ofNanos(System.nanoTime() - started);
            finished.countDown();
            assertThat(released.await(8, TimeUnit.SECONDS)).isTrue();
            invoke(reader, read);
            return new Observation(failure, elapsed, backend, backendPid(connection));
        }
    }

    @ParameterizedTest(name = "{0} cancels its statement and recovers after lock release")
    @EnumSource(LegacyRead.class)
    void cancelsBlockedLegacyReadAndCanQueryAgain(LegacyRead read) throws Exception {
        var observed = results.get(read).get();
        Throwable root = observed.failure();
        assertThat(root).as("JDBC must cancel %s before the six-second fallback", read).isNotNull();
        while (root.getCause() != null) root = root.getCause();
        assertThat(root).isInstanceOf(PSQLException.class);
        assertThat(((PSQLException) root).getSQLState()).isEqualTo("57014");
        assertThat(observed.elapsed()).isLessThan(Duration.ofSeconds(6));
        assertThat(observed.reusedPid()).isEqualTo(observed.originalPid());
    }

    private int backendPid(Connection connection) throws java.sql.SQLException {
        try (var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT pg_backend_pid()")) {
            assertThat(result.next()).isTrue();
            return result.getInt(1);
        }
    }

    private void invoke(ScanMapper mapper, LegacyRead read) {
        switch (read) {
            case LIST -> mapper.findAll(1);
            case PAGE -> mapper.findAllWithPagination(0, 1);
            case CONDITION -> mapper.findByCondition(new ScanRequest(), 1);
            case CONDITION_PAGE -> mapper.findByConditionWithPagination(new ScanRequest(), 0, 1);
            case COUNT -> mapper.countByCondition(new ScanRequest());
            case CURSOR -> mapper.findAfterId(0, 1);
            case CONDITION_CURSOR -> mapper.findByConditionAfterId(new ScanRequest(), 0, 1);
            case LEGACY_CONDITION_CURSOR -> mapper.findLegacyConditionAfterId(new ScanRequest(), 0, 1);
        }
    }
}
