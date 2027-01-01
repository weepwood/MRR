package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.entity.AuthUser;
import com.weepwood.imgapi.mapper.AuthUserMapper;
import com.weepwood.imgapi.security.*;
import com.weepwood.imgapi.service.*;
import com.weepwood.imgapi.utils.PasswordUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BackendRestartServiceTest {
    // Only the immutable fixture is shared. Each test still verifies a fresh user with the real encoder.
    private static final String FIXTURE_PASSWORD_HASH = PasswordUtil.encode("synthetic-password");

    private final BackendRestartGate gate = new BackendRestartGate();
    private final BackendRestartLauncher launcher = mock(BackendRestartLauncher.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final MedicalAccess access = mock(MedicalAccess.class);
    private final AuthUserMapper users = mock(AuthUserMapper.class);
    private final LoginRateLimiter limiter = mock(LoginRateLimiter.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final DatabaseCheckService checks = mock(DatabaseCheckService.class);
    private final BackendRestartService service = new BackendRestartService(gate, launcher, jdbc, access, users, limiter, manager, checks);

    @BeforeEach void prepare() {
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(checks.drainState()).thenReturn("IDLE");
        when(launcher.available()).thenReturn(true);
        when(launcher.provisioned()).thenReturn(true);
        var actor = new AuthSession(); actor.setId(1L); actor.setRoleCode("ADMIN");
        when(access.requireCurrentWrite("system:manage")).thenReturn(actor);
        var user = new AuthUser(); user.setPasswordHash(FIXTURE_PASSWORD_HASH);
        when(users.findById(1L)).thenReturn(user);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class))).thenReturn(false);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        when(launcher.request()).thenReturn(BackendRestartLauncher.Outcome.ACCEPTED);
    }
    @Test void statusMustExplicitlyAccountForTheTransientCheck() {
        assertThat(service.status()).containsEntry("databaseCheck", "IDLE");
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"PREFLIGHT", "RUNNING", "CANCELLING", "UNKNOWN", "UNRECOGNIZED"})
    void transientWorkRejectsBeforeAuditOrDispatchAndReleasesGate(String state) {
        when(checks.drainState()).thenAnswer(call -> {
            assertThat(gate.isRestarting()).isTrue();
            return state;
        });
        assertThatThrownBy(() -> service.request("synthetic-password"))
                .isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class, ex ->
                        assertThat(ex.getCode()).isEqualTo(409));
        assertThat(gate.isRestarting()).isFalse();
        verifyNoInteractions(jdbc);
        verify(launcher, never()).request();
    }

    @Test void disabledOrIncorrectPasswordNeverDispatches() {
        when(launcher.available()).thenReturn(false);
        assertThatThrownBy(() -> service.request("synthetic-password")).isInstanceOf(RuntimeException.class);
        when(launcher.available()).thenReturn(true);
        assertThatThrownBy(() -> service.request("wrong-password")).isInstanceOf(RuntimeException.class);
        assertThat(gate.isRestarting()).isFalse();
        verify(launcher, never()).request();
    }
    @Test void activeJobsOrUnavailableTaskRejectAndReleaseGate() {
        when(jdbc.queryForObject(anyString(), eq(Boolean.class))).thenReturn(true);
        assertThatThrownBy(() -> service.request("synthetic-password")).isInstanceOf(RuntimeException.class);
        assertThat(gate.isRestarting()).isFalse();
        when(launcher.provisioned()).thenReturn(false);
        assertThatThrownBy(() -> service.request("synthetic-password")).isInstanceOf(RuntimeException.class);
        verify(launcher, never()).request();
    }
    @Test void dispatchOnlyAfterAuditCommitAndRejectRepeat() {
        assertThat(service.request("synthetic-password")).containsEntry("accepted", true);
        var order = inOrder(jdbc, manager, launcher);
        order.verify(jdbc).update(anyString(), any(Object[].class));
        order.verify(manager).commit(any());
        order.verify(launcher).request();
        assertThat(gate.isRestarting()).isTrue();
        assertThatThrownBy(() -> service.request("synthetic-password")).isInstanceOf(RuntimeException.class);
        verify(launcher, times(1)).request();
    }
    @Test void failedAuditNeverDispatchesAndUnknownDispatchStaysFenced() {
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(0);
        assertThatThrownBy(() -> service.request("synthetic-password")).isInstanceOf(RuntimeException.class);
        assertThat(gate.isRestarting()).isFalse();
        verify(launcher, never()).request();
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        when(launcher.request()).thenReturn(BackendRestartLauncher.Outcome.UNKNOWN);
        assertThat(service.request("synthetic-password")).containsEntry("uncertain", true);
        assertThat(gate.isRestarting()).isTrue();
    }
    @Test void definiteLaunchFailureReleasesGate() {
        when(launcher.request()).thenReturn(BackendRestartLauncher.Outcome.NOT_STARTED);
        assertThatThrownBy(() -> service.request("synthetic-password")).isInstanceOf(RuntimeException.class);
        assertThat(gate.isRestarting()).isFalse();
    }
}
