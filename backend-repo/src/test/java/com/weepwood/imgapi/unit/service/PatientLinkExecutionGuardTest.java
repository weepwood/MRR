package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.DataQualityRepairOrderService;
import com.weepwood.imgapi.service.DataQualityService;
import com.weepwood.imgapi.service.DeploymentReadinessService;
import com.weepwood.imgapi.service.MaintenanceModeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.ResultSet;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Fail-closed entry checks only; no database or medical-record fixtures. */
class PatientLinkExecutionGuardTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DeploymentReadinessService readiness = mock(DeploymentReadinessService.class);
    private final MaintenanceModeService maintenance = mock(MaintenanceModeService.class);
    private final MedicalAccess access = mock(MedicalAccess.class);
    private final DataQualityService quality = mock(DataQualityService.class);
    private final UUID material = UUID.randomUUID();
    private final String sha = "a".repeat(64);

    private DataQualityRepairOrderService service(boolean enabled, boolean review, boolean execution) {
        var service = new DataQualityRepairOrderService(jdbc, quality, readiness, maintenance, enabled, access, org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class));
        ReflectionTestUtils.setField(service, "patientReviewEnabled", review);
        ReflectionTestUtils.setField(service, "patientLinkExecutionEnabled", execution);
        return service;
    }

    private void transaction(String isolation) {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        when(jdbc.queryForObject("SHOW transaction_isolation", String.class)).thenReturn(isolation);
    }

    @AfterEach
    void clearTransactionMarker() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void disabledExecutionNeverReadsOrderOrMedicalEvidence() {
        transaction("read committed");
        var service = service(true, true, false);
        assertThatThrownBy(() -> service.executePatientLink(42, 1001, material, sha, 12))
                .isInstanceOf(BusinessException.class).hasMessageContaining("关闭");
        assertThatThrownBy(() -> service.verifyPatientLink(42, 13))
                .isInstanceOf(BusinessException.class).hasMessageContaining("关闭");
        verifyNoInteractions(jdbc, quality);
    }

    @Test
    void reviewDisabledCannotBeOverriddenByExecutionFlag() {
        var service = service(true, false, true);
        assertThatThrownBy(() -> service.executePatientLink(42, 1001, material, sha, 12))
                .isInstanceOf(BusinessException.class).hasMessageContaining("复核已关闭");
        verifyNoInteractions(jdbc, quality);
    }

    @Test
    void globalDisableAlsoBlocksCompensation() {
        var service = service(false, true, true);
        assertThatThrownBy(() -> service.executePatientLink(42, 1001, material, sha, 12))
                .isInstanceOf(BusinessException.class).hasMessageContaining("修复工单已关闭");
        assertThatThrownBy(() -> service.compensatePatientLink(42, 12))
                .isInstanceOf(BusinessException.class).hasMessageContaining("修复工单已关闭");
        verifyNoInteractions(jdbc, access, quality);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void readOnlyOrMaintenanceBlocksEveryPatientMutation(boolean readOnly) {
        when(readiness.isReadOnly()).thenReturn(readOnly);
        when(maintenance.isEnabled()).thenReturn(!readOnly);
        var service = service(true, true, true);
        assertThatThrownBy(() -> service.executePatientLink(42, 1001, material, sha, 12))
                .isInstanceOf(BusinessException.class).hasMessageContaining("只读");
        assertThatThrownBy(() -> service.verifyPatientLink(42, 13))
                .isInstanceOf(BusinessException.class).hasMessageContaining("只读");
        assertThatThrownBy(() -> service.compensatePatientLink(42, 12))
                .isInstanceOf(BusinessException.class).hasMessageContaining("只读");
        verifyNoInteractions(jdbc, access, quality);
    }

    @Test
    void revokedOrUnauthorizedActorFailsBeforeEvidenceRead() {
        var service = service(true, true, true);
        when(access.requireWrite(12L, "system:manage", "record:manage"))
                .thenThrow(new BusinessException(403, "当前授权账号不可用"));
        assertThatThrownBy(() -> service.executePatientLink(42, 1001, material, sha, 12))
                .isInstanceOf(BusinessException.class).hasMessageContaining("授权");
        assertThatThrownBy(() -> service.compensatePatientLink(42, 12))
                .isInstanceOf(BusinessException.class).hasMessageContaining("授权");
        verify(access, times(2)).requireWrite(12L, "system:manage", "record:manage");
        verifyNoInteractions(jdbc, quality);
    }

    @Test
    void noTransactionFailsClosedEvenWithFlagsEnabled() {
        var service = service(true, true, true);
        assertThatThrownBy(() -> service.executePatientLink(42, 1001, material, sha, 12))
                .isInstanceOf(BusinessException.class).hasMessageContaining("READ COMMITTED");
        verifyNoInteractions(jdbc, quality);
    }

    @Test
    void repeatableReadCannotExecutePatientLink() {
        transaction("repeatable read");
        var service = service(true, true, true);
        assertThatThrownBy(() -> service.executePatientLink(42, 1001, material, sha, 12))
                .isInstanceOf(BusinessException.class).hasMessageContaining("READ COMMITTED");
        verify(jdbc).queryForObject("SHOW transaction_isolation", String.class);
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void invalidMaterialHashFailsBeforeOrderRead() {
        transaction("read committed");
        var service = service(true, true, true);
        assertThatThrownBy(() -> service.executePatientLink(42, 1001, material, "not-a-digest", 12))
                .isInstanceOf(BusinessException.class).hasMessageContaining("材料摘要");
        verify(jdbc).queryForObject("SHOW transaction_isolation", String.class);
        verifyNoMoreInteractions(jdbc);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test
    void genericEndpointsCannotApplyVerifyOrCompensatePatientOrders() throws Exception {
        var service = service(true, true, true);
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(42L);
        when(rs.getLong("target_archive_id")).thenReturn(1001L);
        when(rs.getLong("proposed_by")).thenReturn(11L);
        when(rs.getObject("approved_by", Long.class)).thenReturn(12L);
        when(rs.getString("entity_type")).thenReturn("mr_patient");
        when(rs.getString("entity_id")).thenReturn("7");
        when(rs.getString("status")).thenReturn("APPROVED", "APPLIED", "VERIFIED");
        doAnswer(invocation -> List.of(((RowMapper) invocation.getArgument(1)).mapRow(rs, 0)))
                .when(jdbc).query(anyString(), any(RowMapper.class), eq(42L));
        assertThatThrownBy(() -> service.apply(42, 12))
                .isInstanceOf(BusinessException.class).hasMessageContaining("尚未开放");
        assertThatThrownBy(() -> service.verify(42, 13))
                .isInstanceOf(BusinessException.class).hasMessageContaining("专用");
        assertThatThrownBy(() -> service.compensate(42, 12))
                .isInstanceOf(BusinessException.class).hasMessageContaining("专用");
        verify(jdbc, times(3)).query(anyString(), any(RowMapper.class), eq(42L));
        verifyNoMoreInteractions(jdbc);
    }
}
