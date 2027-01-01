package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.audit.MedicalAuditGapMonitor;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ArchiveReadRollout;
import com.weepwood.imgapi.service.ArchiveReconciliationService;
import com.weepwood.imgapi.service.ArchiveReconciliationService.Page;
import com.weepwood.imgapi.utils.AuthContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class AuditAndRolloutPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    private final MedicalAccess access = mock(MedicalAccess.class);
    private final ArchiveReconciliationService legacy = mock(ArchiveReconciliationService.class);

    private AuthSession actor() {
        var session = new AuthSession();
        session.setId(42L);
        AuthContext.setCurrentUser(session);
        return session;
    }

    @AfterEach
    void clear() {
        AuthContext.clear();
    }

    private void event(String id, boolean completed, String target, int ageMinutes) {
        jdbc.update("""
                insert into app.medical_audit_event
                  (event_id, correlation_id, request_id, phase, actor_id, method, route, target,
                   observed_at, observation, http_status)
                values (?, ?, ?, ?, 42, 'GET', '/synthetic', ?,
                        localtimestamp - (? * interval '1 minute'), ?, ?)
                """, UUID.randomUUID().toString(), id, id, completed ? "OUTCOME" : "INTENT",
                target, ageMinutes, completed ? "HTTP_COMPLETED" : "ADMITTED", completed ? "200" : null);
    }

    @Test
    void acknowledgementIsAuthorizedAndDoesNotInventCompletion() {
        String gap = UUID.randomUUID().toString();
        String mismatch = UUID.randomUUID().toString();
        String recent = UUID.randomUUID().toString();
        var metrics = new SimpleMeterRegistry();
        try {
            var monitor = new MedicalAuditGapMonitor(jdbc, access, manager, metrics);
            var baseline = monitor.sweep();
            event(gap, false, null, 11);
            event(mismatch, false, "A", 12);
            event(mismatch, true, "B", 1);
            event(recent, false, null, 1);
            assertThat(monitor.sweep()).isEqualTo(new MedicalAuditGapMonitor.Sweep(2, 0, baseline.openLowerBound() + 2));
            assertThat(monitor.sweep().detected()).isZero();
            assertThatThrownBy(() -> monitor.acknowledge("bad")).isInstanceOf(IllegalArgumentException.class);
            verifyNoInteractions(access);
            when(access.requireCurrentWrite("system:manage", "record:manage"))
                    .thenThrow(new BusinessException(403, "denied")).thenReturn(actor());
            assertThatThrownBy(() -> monitor.acknowledge(gap)).isInstanceOf(BusinessException.class);
            assertThat(monitor.acknowledge(gap)).isTrue();
            assertThat(monitor.acknowledge(gap)).isFalse();
            assertThat(jdbc.queryForMap("select acknowledged_by, recovered_at from app.medical_audit_gap where correlation_id=?", gap))
                    .containsEntry("acknowledged_by", 42L).containsEntry("recovered_at", null);
            assertThat(jdbc.queryForObject("select count(*) from app.medical_audit_event where correlation_id=?", Long.class, gap)).isOne();
            event(gap, true, null, 0);
            monitor.scheduledSweep();
            assertThat(metrics.get("mrr.medical.audit.gap.monitor.healthy").gauge().value()).isEqualTo(1);
            assertThat(metrics.get("mrr.medical.audit.gap.open.lower.bound").gauge().value()).isEqualTo(baseline.openLowerBound() + 1);
            assertThat(jdbc.queryForList("select correlation_id from app.medical_audit_gap where correlation_id in (?,?,?) and recovered_at is null",
                    String.class, gap, mismatch, recent)).containsExactly(mismatch);
        } finally {
            metrics.close();
            jdbc.update("delete from app.medical_audit_gap where correlation_id in (?,?,?)", gap, mismatch, recent);
            jdbc.update("delete from app.medical_audit_event where correlation_id in (?,?,?)", gap, mismatch, recent);
        }
    }

    @Test
    void readAdapterRequiresShadowAndLatchesOffOnDifference() {
        var adapter = new ArchiveReadRollout(legacy, jdbc, access, manager);
        var empty = new Page(List.of(), null, null);
        when(legacy.page("MASTER", null, null, 5)).thenReturn(empty);
        assertThat(adapter.page("MASTER", null, null, 5)).isSameAs(empty);
        adapter.configure("SHADOW", 10001, 1);
        assertThat(adapter.state().reason()).isEqualTo(ArchiveReadRollout.Reason.INVALID_CONFIG);
        assertThatIllegalStateException().isThrownBy(() -> adapter.configure("ADAPTER", 10000, 1));
        adapter.configure("SHADOW", 10000, 1);
        assertThat(adapter.page("MASTER", null, null, 5)).isSameAs(empty);
        verifyNoInteractions(access);
        actor();
        when(access.require(eq(42L), any(String[].class))).thenThrow(new BusinessException(403, "denied")).thenReturn(actor());
        assertThat(adapter.page("MASTER", null, null, 5)).isSameAs(empty);
        assertThat(adapter.counts().skipped()).isOne();
        assertThat(adapter.page("MASTER", null, null, 5)).isSameAs(empty);
        adapter.configure("ADAPTER", 10000, 2);
        assertThat(adapter.page("MASTER", null, null, 5)).isEqualTo(empty).isNotSameAs(empty);
        assertThat(adapter.counts()).isEqualTo(new ArchiveReadRollout.Counts(2, 1, 1, 0, 0, 1));
        // No positive row ID can satisfy id > 1 and id <= 1.
        var old = new Page(List.of(Map.of("id", "synthetic")), "1", null);
        when(legacy.page("MASTER", 1L, 1L, 5)).thenReturn(old);
        assertThat(adapter.page("MASTER", 1L, 1L, 5)).isSameAs(old);
        assertThat(adapter.state().reason()).isEqualTo(ArchiveReadRollout.Reason.DIFFERENCE);
        adapter.configure("SHADOW", 10000, 1);
        assertThat(adapter.state().mode()).isEqualTo(ArchiveReadRollout.Mode.OFF);
        assertThat(adapter.counts().trips()).isOne();
    }

    @Test
    void candidateSqlFailureRollsBackToSavepointBeforeReturningLegacyPage() {
        var adapter = new ArchiveReadRollout(legacy, jdbc, access, manager) {
            @Override protected Page candidate(Long after, String upper, int limit) {
                jdbc.queryForObject("select 1/0", Integer.class);
                throw new AssertionError("database error expected");
            }
        };
        actor();
        var page = new Page(List.of(), null, null);
        when(legacy.page("MASTER", null, null, 1)).thenReturn(page);
        adapter.configure("SHADOW", 10000, 1);
        assertThat(adapter.page("MASTER", null, null, 1)).isSameAs(page);
        assertThat(adapter.state().reason()).isEqualTo(ArchiveReadRollout.Reason.CANDIDATE_FAILURE);
        assertThat(adapter.counts().active()).isZero();
        assertThat(jdbc.queryForObject("select 1", Integer.class)).isOne();
    }
}
