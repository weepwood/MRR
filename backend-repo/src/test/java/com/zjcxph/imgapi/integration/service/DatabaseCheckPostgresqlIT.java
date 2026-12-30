package com.zjcxph.imgapi.integration.service;

import com.zjcxph.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.zjcxph.imgapi.service.*;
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
                mock(MaintenanceModeService.class), 90, true);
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
            assertThat(result.guards()).hasSize(23).anyMatch(g -> "只读事务".equals(g.item()) && "通过".equals(g.result()));
            assertThat(result.findings().stream().filter(f -> "总行数".equals(f.item()))).hasSize(5);
            assertThat(result.findings()).anyMatch(f -> "住院".equals(f.source()) && "未关联".equals(f.item()) && f.count()>0);
            String csv = new String(checks.export(result.id()),StandardCharsets.UTF_8);
            assertThat(csv).contains("只读事务,通过","扫描","住院","统计","装箱","主档","交叉检查")
                    .doesNotContain("private-fixture","19348501","982341","hidden-name",result.id());
            assertThat(jdbc.queryForObject("select archive_id is null from app.mr_patient where id=?",Boolean.class,id)).isTrue();
        } finally {
            jdbc.update("delete from app.mr_patient where id=?",id);
        }
    }

    // T03: use an independent source oracle. A self-consistent report can still be wrong.
    @Test
    @Transactional
    void comparesClassificationFaultsWithTheActualSourceByActivity() throws Exception {
        jdbc.execute("truncate app.mr_scan cascade");
        jdbc.update("""
                insert into app.mr_scan(bah,sjh,uploadflag,filename) values
                ('19103001','907001',1,'one.jpg'), ('19103001','907001',0,'two.jpg')
                """);
        var source = jdbc.queryForObject("""
                select count(*), count(*) filter(where uploadflag<>0), count(*) filter(where uploadflag=0)
                from app.mr_scan
                """, (rs, n) -> new ScanCounts(rs.getLong(1), rs.getLong(2), rs.getLong(3)));
        assertThat(source).isEqualTo(new ScanCounts(2,1,1));
        var sql = new org.springframework.core.io.ClassPathResource("governance/summary.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(scanCounts(sql)).isEqualTo(source);
        var faults = java.util.Map.of(
                "select * from observed where activity<>'失效'", new ScanCounts(1,1,0),
                "select * from observed union all select * from observed where activity='有效'", new ScanCounts(3,2,1),
                "select * from observed where activity<>'失效' union all select * from observed where activity='有效'",
                new ScanCounts(2,2,0));
        for (var fault : faults.entrySet()) {
            String mutated = sql.replace("FROM observed GROUP BY", "FROM (" + fault.getKey() + ") faulty GROUP BY");
            assertThat(mutated).isNotEqualTo(sql);
            var result = scanCounts(mutated);
            assertThat(result).isEqualTo(fault.getValue()).isNotEqualTo(source);
        }
    }

    private record ScanCounts(long total, long active, long inactive) {}

    private ScanCounts scanCounts(String sql) {
        var rows = jdbc.query(sql, (rs, n) -> new DatabaseCheckReport.Observation(
                rs.getString("source"), rs.getString("scope"), rs.getString("link_state"),
                rs.getString("finding"), rs.getLong("row_count")));
        var report = DatabaseCheckReport.validate(rows);
        java.util.function.ToLongFunction<String> count = scope -> report.stream()
                .filter(f -> f.source().equals("扫描") && f.scope().equals(scope))
                .mapToLong(DatabaseCheckReport.Finding::count).sum();
        return new ScanCounts(count.applyAsLong("全部"), count.applyAsLong("有效"), count.applyAsLong("失效"));
    }

    @Test void competingGovernanceLockRejectsTask() throws Exception {
        var checks = service();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertThat(jdbc.queryForObject("select "+CensusExecutionGate.TRY_LOCK_SQL,Boolean.class)).isTrue();
            var result = checks.start();
            assertThat(result.status()).isEqualTo("FAILED");
            assertThat(result.message()).contains("其他治理任务");
            assertThat(result.findings()).isEmpty();
        });
    }
}
