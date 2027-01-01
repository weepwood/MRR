package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.config.ImageDeliveryProperties;
import com.weepwood.imgapi.controller.OperationsDiagnosticsController;
import com.weepwood.imgapi.service.*;
import com.weepwood.imgapi.utils.AuthContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class OperationsStatusBoundaryTest {
    private final OperationsCenterService center = mock(OperationsCenterService.class);
    private final OperationsDiagnosticsService diagnostics = mock(OperationsDiagnosticsService.class);
    private final MaintenanceModeService maintenance = mock(MaintenanceModeService.class);
    private final DatabaseCheckService checks = mock(DatabaseCheckService.class);
    private final ImageSourceDiagnosticsService images = mock(ImageSourceDiagnosticsService.class);
    private final IntegrityDiagnosticsService integrity = mock(IntegrityDiagnosticsService.class);
    private final OperationsDiagnosticsController controller = new OperationsDiagnosticsController(
            diagnostics, center, images, integrity, maintenance, new ImageDeliveryProperties(), checks);

    @AfterEach
    void clear() {
        AuthContext.clear();
    }

    @Test
    void minimalReadOnlyViewDefaultsToDegradedAndOmitsPrivateDiagnostics() {
        when(center.readiness()).thenReturn(Map.of("private", "hidden"));
        assertThat(controller.readOnly().getData()).isEqualTo(Map.of("readOnly", true, "automaticReadOnly", true,
                "maintenanceReadOnly", false, "mode", "READ_ONLY_DEGRADED", "checkedAt", ""));
        when(center.readiness()).thenReturn(Map.of("readOnly", false, "mode", "READY", "private", "hidden"));
        assertThat(controller.readOnly().getData()).containsEntry("readOnly", false)
                .containsEntry("mode", "READY").doesNotContainKey("private");
        verify(center, never()).refreshReadiness();
    }

    @Test
    void maintenanceUsesActorAndLiveDrainStateWithoutModifyingSharedSnapshot() {
        Map<String, Object> initial = Map.of("databaseCheck", "old");
        when(maintenance.getStatus()).thenReturn(initial);
        when(maintenance.enable("planned", "operator")).thenReturn(initial);
        when(maintenance.disable("operator")).thenReturn(initial);
        when(checks.drainState()).thenReturn("ACTIVE", "DRAINING", "IDLE");
        var actor = new AuthSession();
        actor.setUsername("operator");
        AuthContext.setCurrentUser(actor);
        assertThat(controller.maintenance().getData()).containsEntry("databaseCheck", "ACTIVE");
        assertThat(controller.enableMaintenance(Map.of("reason", "planned")).getData()).containsEntry("databaseCheck", "DRAINING");
        assertThat(controller.disableMaintenance().getData()).containsEntry("databaseCheck", "IDLE");
        verify(maintenance).enable("planned", "operator");
        verify(maintenance).disable("operator");
        assertThat(initial).containsEntry("databaseCheck", "old");
    }

    @Test
    void separateReadAndRefreshActionsForwardTheirOwnSnapshots() {
        Map<String, Object> report = Map.of("status", "checked");
        when(center.runFullDiagnostics()).thenReturn(report);
        when(center.diagnosticReport()).thenReturn(report);
        when(center.readiness()).thenReturn(report);
        when(center.refreshReadiness()).thenReturn(report);
        when(images.diagnose("A", "B", 10)).thenReturn(report);
        when(integrity.getSnapshot()).thenReturn(report);
        when(diagnostics.savePermissionSnapshot("v1")).thenReturn(report);
        assertThat(controller.diagnosticReport().getData()).isEqualTo(report);
        assertThat(controller.readiness().getData()).isEqualTo(report);
        verify(center, never()).runFullDiagnostics();
        verify(center, never()).refreshReadiness();
        assertThat(controller.runDiagnostics().getData()).isEqualTo(report);
        assertThat(controller.refreshReadiness().getData()).isEqualTo(report);
        assertThat(controller.diagnoseImageSource("A", "B", 10).getData()).isEqualTo(report);
        assertThat(controller.integrity().getData()).isEqualTo(report);
        assertThat(controller.savePermissionSnapshot(Map.of("version", "v1")).getData()).isEqualTo(report);
    }
}
