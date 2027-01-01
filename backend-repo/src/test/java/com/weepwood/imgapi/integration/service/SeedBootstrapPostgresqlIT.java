package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.service.SeedBootstrapService;
import com.weepwood.imgapi.utils.PasswordUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(SeedBootstrapService.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SeedBootstrapPostgresqlIT extends PostgresqlIntegrationTestSupport {
    private static final String MARKER = "!mrr-disabled-published-seed-v1!";
    private static final String SYNTHETIC = "abcdefghijklmno123456789ABCDEFGH";
    @Autowired JdbcTemplate jdbc;
    @Autowired SeedBootstrapService service;
    @TempDir Path directory;
    private Map<String, Object> original;
    private long auditBefore;

    @BeforeEach
    void setUp() {
        original = jdbc.queryForMap("SELECT id, password_hash, password_version, must_change_password, temporary_password_expires_at, password_reset_at, updated_at FROM app.mr_auth_user WHERE username='br_admin'");
        auditBefore = jdbc.queryForObject("SELECT COALESCE(MAX(id),0) FROM app.mr_security_change_audit", Long.class);
        jdbc.update("UPDATE app.mr_auth_user SET password_hash=?, password_version=7, must_change_password=true WHERE username='br_admin'", MARKER);
    }

    @AfterEach
    void tearDown() {
        jdbc.execute("ALTER TABLE app.mr_security_change_audit DROP CONSTRAINT IF EXISTS synthetic_reject_bootstrap");
        jdbc.update("DELETE FROM app.mr_security_change_audit WHERE id>? AND event_type='SYSTEM_SEED_BOOTSTRAPPED' AND target_user_id=?", auditBefore, original.get("id"));
        jdbc.update("UPDATE app.mr_auth_user SET password_hash=?, password_version=?, must_change_password=?, temporary_password_expires_at=?, password_reset_at=?, updated_at=? WHERE id=?",
                original.get("password_hash"), original.get("password_version"), original.get("must_change_password"),
                original.get("temporary_password_expires_at"), original.get("password_reset_at"), original.get("updated_at"), original.get("id"));
    }

    @Test
    void actualSpringTransactionUpdatesOnlyOnceAndRecordsSystemAudit() throws Exception {
        Path file = directory.resolve("initial.txt");
        Files.writeString(file, SYNTHETIC);
        assertThat(service.bootstrap(file)).isTrue();
        var row = jdbc.queryForMap("SELECT password_hash,password_version,must_change_password FROM app.mr_auth_user WHERE username='br_admin'");
        assertThat(PasswordUtil.matches(SYNTHETIC, (String) row.get("password_hash"))).isTrue();
        assertThat(row.get("password_version")).isEqualTo(8);
        assertThat(row.get("must_change_password")).isEqualTo(true);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_security_change_audit WHERE id>? AND event_type='SYSTEM_SEED_BOOTSTRAPPED' AND actor_user_id IS NULL AND target_user_id=?", Integer.class, auditBefore, original.get("id"))).isEqualTo(1);
        assertThat(service.bootstrap(file)).isFalse();
    }

    @Test
    void auditFailureRollsBackTheActualPasswordUpdate() throws Exception {
        Path file = directory.resolve("initial.txt");
        Files.writeString(file, SYNTHETIC);
        jdbc.execute("ALTER TABLE app.mr_security_change_audit ADD CONSTRAINT synthetic_reject_bootstrap CHECK (event_type <> 'SYSTEM_SEED_BOOTSTRAPPED') NOT VALID");
        assertThatThrownBy(() -> service.bootstrap(file)).isInstanceOf(RuntimeException.class);
        var row = jdbc.queryForMap("SELECT password_hash,password_version FROM app.mr_auth_user WHERE username='br_admin'");
        assertThat(row.get("password_hash")).isEqualTo(MARKER);
        assertThat(row.get("password_version")).isEqualTo(7);
    }

    @Test
    void concurrentBootstrapAttemptsProduceOneUpdateAndOneAudit() throws Exception {
        Path file = directory.resolve("concurrent.txt");
        Files.writeString(file, SYNTHETIC);
        var gate = new java.util.concurrent.CountDownLatch(1);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> { gate.await(); return service.bootstrap(file); });
            var second = pool.submit(() -> { gate.await(); return service.bootstrap(file); });
            gate.countDown();
            assertThat(java.util.List.of(first.get(15, java.util.concurrent.TimeUnit.SECONDS),
                    second.get(15, java.util.concurrent.TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_security_change_audit WHERE id>? AND event_type='SYSTEM_SEED_BOOTSTRAPPED' AND target_user_id=?", Integer.class, auditBefore, original.get("id"))).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT password_version FROM app.mr_auth_user WHERE username='br_admin'", Integer.class)).isEqualTo(8);
    }
}
