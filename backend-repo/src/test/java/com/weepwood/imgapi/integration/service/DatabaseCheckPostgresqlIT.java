package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.service.*;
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
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class DatabaseCheckPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    private DatabaseCheckService service() throws Exception {
        var query = new DatabaseCheckQuery(jdbc, transactions, new CensusExecutionGate(jdbc,0));
        return new DatabaseCheckService(query, Runnable::run, mock(DeploymentReadinessService.class),
                mock(MaintenanceModeService.class), new com.weepwood.imgapi.security.BackendRestartGate(), 90, true);
    }

    @Test void readsAllSourcesWithoutWritingOrExposingRawCodes() throws Exception {
        var checks = service();
        var id = jdbc.queryForObject("""
                INSERT INTO app.mr_patient(bah,sjh,idcard,name) VALUES
                ('19348501','982341','private-fixture','hidden-name') RETURNING id
                """,Long.class);
        try {
            var result = checks.start();
            assertThat(result.status()).as(result.message()).isEqualTo("SUCCESS");
            assertThat(result.guards()).hasSize(28).anyMatch(g -> "只读事务".equals(g.item()) && "通过".equals(g.result()));
            assertThat(result.findings().stream().filter(f -> "总行数".equals(f.item()))).hasSize(5);
            assertThat(result.findings()).anyMatch(f -> "住院".equals(f.source()) && "未关联".equals(f.item()) && f.count()>0);
            String csv = new String(checks.export(result.id()),StandardCharsets.UTF_8);
            assertThat(csv).contains("只读事务,通过","主档防重建,通过","主档编号保护,通过",
                    "扫描归属保护,通过","统计归属保护,通过","装箱归属保护,通过","扫描","住院","统计","装箱","主档","交叉检查")
                    .doesNotContain("private-fixture","19348501","982341","hidden-name",result.id());
            assertThat(jdbc.queryForObject("select archive_id is null from app.mr_patient where id=?",Boolean.class,id)).isTrue();
        } finally {
            jdbc.update("delete from app.mr_patient where id=?",id);
        }
    }

    private String summary() throws Exception {
        return new org.springframework.core.io.ClassPathResource("governance/summary.sql")
                .getContentAsString(StandardCharsets.UTF_8);
    }

    // Change only this test instance. The app never accepts a query from the client.
    private DatabaseCheckService withSummary(String sql, int seconds, java.util.concurrent.Executor executor)
            throws Exception {
        var query = new DatabaseCheckQuery(jdbc, transactions, new CensusExecutionGate(jdbc,0));
        org.springframework.test.util.ReflectionTestUtils.setField(query, "summary", sql);
        return new DatabaseCheckService(query, executor, mock(DeploymentReadinessService.class),
                mock(MaintenanceModeService.class), new com.weepwood.imgapi.security.BackendRestartGate(), seconds, true);
    }

    private void rejected(DatabaseCheckService service, String message) {
        var result = service.start();
        assertThat(result.status()).as(result.message()).isEqualTo("FAILED");
        assertThat(result.message()).contains(message);
        assertThat(result.findings()).isEmpty();
        assertThatThrownBy(() -> service.export(result.id())).isInstanceOf(BusinessException.class);
    }

    @Test void comparesClassificationFaultsWithTheActualSourceByActivity() throws Exception {
        // The worker requires its own read-only transaction. Isolate these two committed fixtures.
        jdbc.update("""
                insert into app.mr_scan(bah,sjh,uploadflag,filename) values
                ('19103001','907001',1,'t06-one.jpg'), ('19103001','907001',0,'t06-two.jpg')
                """);
        try {
            String filter = " where filename in ('t06-one.jpg','t06-two.jpg')";
            var source = jdbc.queryForMap("""
                    select count(*) n,count(*) filter(where uploadflag<>0) active,
                        count(*) filter(where uploadflag=0) inactive from app.mr_scan
                    """ + filter);
            assertThat(source).containsEntry("n",2L).containsEntry("active",1L).containsEntry("inactive",1L);
            String sql = summary().replace("FROM app.mr_scan GROUP BY", "FROM app.mr_scan" + filter + " GROUP BY");
            var control = withSummary(sql,90,Runnable::run).start();
            assertThat(control.status()).as(control.message()).isEqualTo("SUCCESS");
            var counts = control.findings().stream().filter(f -> "扫描".equals(f.source())).collect(
                    java.util.stream.Collectors.groupingBy(DatabaseCheckReport.Finding::scope,
                            java.util.stream.Collectors.summingLong(DatabaseCheckReport.Finding::count)));
            assertThat(counts).containsExactlyInAnyOrderEntriesOf(java.util.Map.of("全部",2L,"有效",1L,"失效",1L));
            for (String fault : java.util.List.of(
                    "select * from observed where activity<>'失效'",
                    "select * from observed union all select * from observed where activity='有效'",
                    "select * from observed where activity<>'失效' union all select * from observed where activity='有效'")) {
                String mutated = sql.replace("FROM observed GROUP BY", "FROM (" + fault + ") faulty GROUP BY");
                assertThat(mutated).isNotEqualTo(sql);
                rejected(withSummary(mutated,90,Runnable::run),"核对失败");
            }
            String resolver = "app.resolve_archive_identity_v1(pairs.bah,pairs.sjh)";
            for (String fault : java.util.List.of(" where false", " union all select * from " + resolver)) {
                String mutated = sql.replace(resolver, "(select * from " + resolver + fault + ")");
                assertThat(mutated).isNotEqualTo(sql);
                rejected(withSummary(mutated,90,Runnable::run),"核对失败");
            }
        } finally {
            jdbc.update("delete from app.mr_scan where filename in ('t06-one.jpg','t06-two.jpg')");
            jdbc.update("delete from app.mr_archive where bah='19103001' and sjh='907001'");
        }
    }

    @Test void noResultTimeoutAndCancellationCannotPublishOrDownload() throws Exception {
        rejected(withSummary("select * from (" + summary() + ") q where false",90,Runnable::run),"核对失败");
        String slow = "select * from pg_sleep(10) /* t06_cancel_fixture */";
        rejected(withSummary(slow,1,Runnable::run),"超时");
        try (var workers = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var checks = withSummary(slow,30,workers);
            var id = checks.start().id();
            try {
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(5)).until(() ->
                        jdbc.queryForObject("""
                                select exists (select 1 from pg_stat_activity where pid<>pg_backend_pid()
                                    and state='active' and query like '%t06_cancel_fixture%')
                                """, Boolean.class));
                assertThat(checks.start().id()).isEqualTo(id);
            } finally {
                checks.cancel(id);
            }
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(5))
                    .until(() -> "CANCELLED".equals(checks.latest().status()));
            assertThat(checks.latest().findings()).isEmpty();
            assertThatThrownBy(() -> checks.export(id)).isInstanceOf(BusinessException.class);
        }
        assertThat(service().start().status()).isEqualTo("SUCCESS");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"preflight", "summary", "timeout", "shutdown"})
    void maintenanceTracksTheRealStatementUntilRollback(String phase) throws Exception {
        var maintenance = mock(MaintenanceModeService.class);
        var query = new DatabaseCheckQuery(jdbc, transactions, new CensusExecutionGate(jdbc,0));
        boolean preflight = phase.equals("preflight");
        boolean timeout = phase.equals("timeout");
        org.springframework.test.util.ReflectionTestUtils.setField(query, preflight ? "preflight" : "summary",
                "select * from pg_sleep(12) /* t10_drain_fixture */");
        String active = """
                SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE datname=current_database()
                    AND pid<>pg_backend_pid() AND state='active' AND query LIKE '%t10_drain_fixture%')
                """;
        try (var workers = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var checks = new DatabaseCheckService(query, workers, mock(DeploymentReadinessService.class), maintenance,
                    new com.weepwood.imgapi.security.BackendRestartGate(), timeout ? 2 : 30, true);
            var id = checks.start().id();
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(5)).until(() ->
                    Boolean.TRUE.equals(jdbc.queryForObject(active, Boolean.class)));
            org.mockito.Mockito.when(maintenance.isEnabled()).thenReturn(true);
            assertThat(checks.drainState()).isEqualTo(preflight ? "PREFLIGHT" : "RUNNING");
            assertThatThrownBy(checks::start).isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> checks.export(id)).isInstanceOf(BusinessException.class);
            if (phase.equals("shutdown")) {
                org.springframework.test.util.ReflectionTestUtils.invokeMethod(checks, "shutdown");
            } else if (!timeout) {
                assertThat(checks.cancel(id).status()).isIn("CANCELLING", "CANCELLED");
            }
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(5)).until(() ->
                    checks.latest().completedAt() != null);
            assertThat(checks.latest().status()).isEqualTo(timeout ? "FAILED" : "CANCELLED");
            if (timeout) assertThat(checks.latest().message()).contains("超时");
            assertThat(checks.latest().findings()).isEmpty();
            assertThat(jdbc.queryForObject(active, Boolean.class)).isFalse();
            assertThat(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM pg_locks WHERE locktype='advisory'
                    AND database=(SELECT oid FROM pg_database WHERE datname=current_database())
                    AND classid=1297240657 AND objid=1 AND objsubid=2 AND granted)
                """,Boolean.class)).isFalse();
            assertThat(checks.drainState()).isEqualTo(phase.equals("shutdown") ? "UNKNOWN" : "IDLE");
            assertThatThrownBy(() -> checks.export(id)).isInstanceOf(BusinessException.class);
        }
    }

    @Test void smallDocumentChecksAlsoSuppressTheRelatedPatientTotal() throws Exception {
        // Use a fixture-only source to keep the 0/1/4/5 thresholds independent of other test classes.
        String sql = summary().replace("app.mr_patient", "fixture_patients")
                .replace("WITH sources", """
                        WITH fixture_patients AS (
                            SELECT * FROM app.mr_patient WHERE name='t07-card-fixture'
                        ), sources""");
        jdbc.update("""
                insert into app.mr_patient(bah,name,idcard)
                select (19507000+i)::text,'t07-card-fixture',(102030405060708000+i)::text
                from generate_series(1,10) i
                """);
        try {
            for (int n : new int[]{0,1,4,5}) {
                jdbc.update("update app.mr_patient set idcard=null where name='t07-card-fixture' and bah::int<=?",
                        19507000+n);
                var checks = withSummary(sql,90,Runnable::run);
                var run = checks.start();
                assertThat(run.status()).as(run.message()).isEqualTo("SUCCESS");
                assertThat(run.findings()).anyMatch(f -> f.detail().equals("缺少证件") && f.count()==n);
                boolean small = n>0 && n<5;
                String csv = new String(checks.export(run.id()),StandardCharsets.UTF_8);
                assertThat(csv).contains("证件,住院行,交叉检查,缺少证件," + (small ? "不足5" : n) + "\r\n")
                        .contains("住院,全部,总行数,合计," + (small ? "已隐藏" : "10") + "\r\n")
                        .doesNotContain(run.id(),"t07-card-fixture","1950700","1020304","source_id","archive_id");
            }
        } finally {
            jdbc.update("delete from app.mr_patient where name='t07-card-fixture'");
        }
    }

    @Test void competingGovernanceLockRejectsTask() throws Exception {
        var checks = service();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertThat(jdbc.queryForObject("select "+CensusExecutionGate.TRY_LOCK_SQL,Boolean.class)).isTrue();
            var result = checks.start();
            assertThat(result.status()).isEqualTo("FAILED");
            assertThat(result.message()).contains("其他治理任务");
            assertThatThrownBy(() -> checks.export(result.id())).isInstanceOf(BusinessException.class);
            assertThat(result.findings()).isEmpty();
        });
    }
}
