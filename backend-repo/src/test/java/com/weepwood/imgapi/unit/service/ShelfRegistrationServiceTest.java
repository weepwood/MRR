package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ShelfRegistrationServiceTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DeploymentReadinessService readiness = mock(DeploymentReadinessService.class);
    private final MaintenanceModeService maintenance = mock(MaintenanceModeService.class);
    private final MedicalAccess access = mock(MedicalAccess.class);
    private final String ref = "00000000-0000-4000-8000-000000000001";

    private ShelfRegistrationService service(boolean enabled, String sources) {
        return new ShelfRegistrationService(jdbc, readiness, maintenance, access, enabled, sources);
    }

    @Test void disabledByDefaultEvenWithSource() {
        assertThatThrownBy(() -> service(false,"ledger").append("123","ledger",0,"VACANT",ref))
                .isInstanceOf(BusinessException.class).hasMessageContaining("关闭");
        verifyNoInteractions(jdbc, access);
    }

    @Test void maintenanceBlocksWrite() {
        when(maintenance.isEnabled()).thenReturn(true);
        assertThatThrownBy(() -> service(true,"ledger").append("123","ledger",0,"VACANT",ref))
                .isInstanceOf(BusinessException.class).hasMessageContaining("关闭");
        verifyNoInteractions(jdbc, access);
    }

    @Test void unknownSourceCannotCreateEvidence() {
        assertThatThrownBy(() -> service(true,"").append("123","ledger",0,"VACANT",ref))
                .isInstanceOf(BusinessException.class).hasMessageContaining("来源");
        verifyNoInteractions(jdbc, access);
    }

    @Test void rejectsMalformedEvidenceAndShelf() {
        var service = service(true,"ledger");
        assertThatThrownBy(() -> service.append("123","ledger",0,"VACANT","untrusted raw text"))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.append("9223372036854775808","ledger",0,"VACANT",ref))
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(jdbc, access);
    }

    @Test void authorizationFailurePrecedesAnyDatabaseWrite() {
        when(access.requireCurrentWrite("system:manage","record:manage"))
                .thenThrow(new BusinessException(403,"denied"));
        assertThatThrownBy(() -> service(true,"ledger").append("000123","ledger",0,"VACANT",ref))
                .isInstanceOf(BusinessException.class).hasMessage("denied");
        verifyNoInteractions(jdbc);
    }

    @Test void rechecksMaintenanceAfterAuthorization() {
        when(maintenance.isEnabled()).thenReturn(false,true);
        var actor = new AuthSession(); actor.setId(11L);
        when(access.requireCurrentWrite("system:manage","record:manage")).thenReturn(actor);
        assertThatThrownBy(() -> service(true,"ledger").append("123","ledger",0,"VACANT",ref))
                .isInstanceOf(BusinessException.class).hasMessageContaining("关闭");
        verifyNoInteractions(jdbc);
    }

    @Test void evidenceRejectsUnconfiguredSourceAndInvalidDigest() {
        assertThatThrownBy(() -> service(true,"ledger").recordEvidence("123","unknown",0,"VACANT",ref,"a".repeat(64)))
                .isInstanceOf(BusinessException.class).hasMessageContaining("来源");
        assertThatThrownBy(() -> service(true,"ledger").recordEvidence("123","ledger",0,"VACANT",ref,"invalid"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("证据");
        verifyNoInteractions(jdbc, access);
    }

    @Test void zeroUuidCannotStandForEvidenceOrAnArtifact() {
        var service = service(true,"ledger");
        var zero = "00000000-0000-0000-0000-000000000000";
        assertThatThrownBy(() -> service.recordEvidence("123","ledger",0,"ALLOCATED",zero,"a".repeat(64)))
                .isInstanceOf(BusinessException.class).hasMessageContaining("证据");
        assertThatThrownBy(() -> service.append("123","ledger",0,"ALLOCATED",zero))
                .isInstanceOf(BusinessException.class).hasMessageContaining("证据");
        verifyNoInteractions(jdbc, access);
    }

    @Test void evidenceWriteRequiresCurrentAuthorization() {
        when(access.requireCurrentWrite("system:manage","record:manage"))
                .thenThrow(new BusinessException(403,"denied"));
        assertThatThrownBy(() -> service(true,"ledger").recordEvidence("123","ledger",0,"VACANT",ref,"a".repeat(64)))
                .isInstanceOf(BusinessException.class).hasMessage("denied");
        verifyNoInteractions(jdbc);
    }
}
