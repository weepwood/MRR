package com.weepwood.imgapi.service;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.controller.DatabaseCheckController;
import com.weepwood.imgapi.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static com.weepwood.imgapi.service.DatabaseCheckReport.Observation;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DatabaseCheckServiceTest {
    private final DatabaseCheckQuery query = mock(DatabaseCheckQuery.class);
    private final AtomicReference<Runnable> job = new AtomicReference<>();
    private final MaintenanceModeService maintenance = mock(MaintenanceModeService.class);
    private final com.weepwood.imgapi.security.BackendRestartGate restart = new com.weepwood.imgapi.security.BackendRestartGate();
    private final DatabaseCheckService checks = new DatabaseCheckService(query,job::set,
            mock(DeploymentReadinessService.class),maintenance,restart,180,true);

    private List<Observation> data() {
        var rows = new ArrayList<Observation>();
        for (String s : List.of("主档","住院","扫描","统计","装箱"))
            rows.add(new Observation(s,"全部","TOTAL","ALL",s.equals("住院") ? 12 : 0));
        rows.add(new Observation("住院","全部","UNLINKED","NO_MATCH",3));
        rows.add(new Observation("住院","全部","LINKED_MATCH","UNIQUE_MATCH",9));
        rows.add(new Observation("住院","主档组","CROSS_CHECK","MULTIPLE_PATIENT_LINKS",0));
        rows.add(new Observation("统计","统计行","CROSS_CHECK","NO_ACTIVE_SCAN",0));
        rows.add(new Observation("证件","住院行","CROSS_CHECK","DOCUMENT_FORMAT",0));
        rows.add(new Observation("证件","住院行","CROSS_CHECK","DOCUMENT_MISSING",0));
        rows.add(new Observation("证件","上架号组","CROSS_CHECK","PATIENT_SHELF_ID_CONFLICT",1));
        return rows;
    }

    @Test void onlyCurrentSuccessCanDownloadAndSmallCellsHideTotals() {
        when(query.execute(any(),eq(180))).thenReturn(DatabaseCheckReport.validate(data()));
        var first = checks.start();
        assertThat(checks.start().id()).isEqualTo(first.id());
        assertThatThrownBy(() -> checks.export(first.id())).isInstanceOf(BusinessException.class);
        job.get().run();
        var response = new DatabaseCheckController(checks).export(first.id());
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        assertThat(new String(response.getBody(), StandardCharsets.UTF_8)).startsWith("\uFEFF类别")
                .contains("住院,全部,总行数,合计,已隐藏","住院,全部,未关联,无候选,不足5","编号吻合,唯一编号匹配,9")
                .doesNotContain(first.id(),",12\r",",3\r",",1\r");
        checks.start();
        assertThatThrownBy(() -> checks.export(first.id())).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> checks.cancel(first.id())).isInstanceOf(BusinessException.class);
    }

    @Test void suppressesOnlyTheAffectedTotalsAtTheSmallSampleBoundary() {
        for (var reason : List.of("DOCUMENT_MISSING","DOCUMENT_FORMAT","PATIENT_SHELF_ID_CONFLICT")) {
            for (int n : new int[]{0,1,4,5}) {
                var rows = data();
                rows.removeIf(row -> "住院".equals(row.source()) && !"CROSS_CHECK".equals(row.state())
                        && !"TOTAL".equals(row.state()));
                rows.add(new Observation("住院","全部","UNLINKED","NO_MATCH",12));
                rows.replaceAll(row -> "证件".equals(row.source())
                        ? new Observation(row.source(),row.scope(),row.state(),row.reason(),row.reason().equals(reason) ? n : 0)
                        : row);
                String csv = new String(DatabaseCheckReport.csv(List.of(),DatabaseCheckReport.validate(rows)),
                        StandardCharsets.UTF_8);
                assertThat(csv).contains("住院,全部,总行数,合计," + (n==1 || n==4 ? "已隐藏" : "12") + "\r\n")
                        .contains("统计,全部,总行数,合计,0\r\n");
            }
        }
    }

    @Test void cannotPublishPartialDuplicateUnknownOrMismatch() {
        var rows = data();
        rows.removeLast();
        assertThatThrownBy(() -> DatabaseCheckReport.validate(rows)).isInstanceOf(IllegalStateException.class);
        var bad = data();
        bad.add(new Observation("住院","全部","ORPHAN","NO_MATCH",1));
        assertThatThrownBy(() -> DatabaseCheckReport.validate(bad)).isInstanceOf(IllegalStateException.class);
        var unsafe = data();
        unsafe.add(new Observation("=invalid","全部","STOP","private",0));
        assertThatThrownBy(() -> DatabaseCheckReport.validate(unsafe)).isInstanceOf(IllegalStateException.class);
        var duplicate = data();
        duplicate.add(duplicate.getFirst());
        assertThatThrownBy(() -> DatabaseCheckReport.validate(duplicate)).isInstanceOf(IllegalStateException.class);
    }

    @Test void cancellationAndFailureNeverPublishDetails() {
        String id = checks.start().id();
        checks.cancel(id);
        job.get().run();
        verifyNoInteractions(query);
        assertThat(checks.latest().status()).isEqualTo("CANCELLED");
        assertThatThrownBy(() -> checks.export(id)).isInstanceOf(BusinessException.class);
        when(query.execute(any(),anyInt())).thenThrow(new IllegalStateException("private-fixture"));
        var next = checks.start();
        job.get().run();
        assertThat(checks.latest().status()).isEqualTo("FAILED");
        assertThat(checks.latest().message()).doesNotContain("private");
        assertThatThrownBy(() -> checks.export(next.id())).isInstanceOf(BusinessException.class);
    }

    @Test void cancellingAnExecutingStatementCannotPublishEvenIfItReturnsLate() throws Exception {
        var statement = mock(java.sql.PreparedStatement.class);
        var rows = DatabaseCheckReport.validate(data());
        when(query.execute(any(),anyInt())).thenAnswer(call -> {
            DatabaseCheckService.Run active = call.getArgument(0);
            active.bind(statement);
            checks.cancel(checks.latest().id());
            assertThat(checks.start().status()).isEqualTo("CANCELLING");
            active.unbind();
            return rows;
        });
        String id = checks.start().id();
        job.get().run();
        verify(statement).cancel();
        assertThat(checks.latest().status()).isEqualTo("CANCELLED");
        assertThat(checks.latest().findings()).isEmpty();
        assertThatThrownBy(() -> checks.export(id)).isInstanceOf(BusinessException.class);
    }

    @Test void absentWorkerResultCannotReplaceAnEarlierSuccessWithAnEmptyDownload() {
        when(query.execute(any(),anyInt())).thenReturn(DatabaseCheckReport.validate(data()))
                .thenReturn(List.of()).thenReturn(null);
        String oldId = checks.start().id();
        job.get().run();
        assertThat(checks.latest().status()).isEqualTo("SUCCESS");
        for (int i=0; i<2; i++) {
            var current = checks.start();
            job.get().run();
            assertThat(checks.latest().status()).isEqualTo("FAILED");
            assertThat(checks.latest().message()).contains("核对失败");
            assertThat(checks.latest().findings()).isEmpty();
            assertThatThrownBy(() -> checks.export(current.id())).isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> checks.export(oldId)).isInstanceOf(BusinessException.class);
        }
    }

    @Test void queueCancellationAndShutdownCannotClaimIdlePrematurely() {
        assertThat(checks.drainState()).isEqualTo("IDLE");
        var first = checks.start();
        assertThat(checks.drainState()).isEqualTo("PREFLIGHT");
        var info = new org.springframework.boot.actuate.info.Info.Builder();
        new com.weepwood.imgapi.config.DatabaseCheckInfo(checks).contribute(info);
        assertThat(info.build().getDetails()).containsOnlyKeys("databaseCheck");
        assertThat(info.build().getDetails().toString()).contains("PREFLIGHT", "sampledAt").doesNotContain(first.id());
        checks.cancel(first.id());
        assertThat(checks.drainState()).isEqualTo("CANCELLING");
        job.get().run();
        assertThat(checks.drainState()).isEqualTo("IDLE");
        assertThat(restart.begin()).isTrue();
        assertThatThrownBy(checks::start).isInstanceOf(BusinessException.class);
        restart.abort();
        var second = checks.start();
        checks.shutdown();
        job.get().run();
        assertThat(checks.drainState()).isEqualTo("UNKNOWN");
        assertThat(checks.latest().status()).isEqualTo("CANCELLED");
        assertThatThrownBy(checks::start).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> checks.export(second.id())).isInstanceOf(BusinessException.class);
        verifyNoInteractions(query);
    }

    @Test void maintenanceAndPermissionBoundary() {
        when(maintenance.isEnabled()).thenReturn(true);
        assertThatThrownBy(checks::start).isInstanceOf(BusinessException.class);
        assertThat(DatabaseCheckController.class.getAnnotation(RequirePermissions.class).value())
                .containsExactly("system:read","system:manage");
    }
}
