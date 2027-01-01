package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.service.DatabaseMonitorService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class DatabaseMonitorPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;

    @ParameterizedTest
    @CsvSource({"0,0,", "0,7,0.00", "7,0,100.00", "2,1,66.67"})
    void cacheHitRatioRequiresASampleAndPreservesMeasuredValues(long hits, long reads, BigDecimal expected) {
        // 仅当前测试事务的临时关系提供计数，不重置实例统计。
        jdbc.execute("""
                CREATE TEMP TABLE pg_stat_database ON COMMIT DROP AS
                SELECT datname,xact_commit,xact_rollback,deadlocks,temp_files,temp_bytes,blks_hit,blks_read
                FROM pg_catalog.pg_stat_database WHERE datname=current_database()
                """);
        assertThat(jdbc.update("UPDATE pg_temp.pg_stat_database SET blks_hit=?, blks_read=?", hits, reads)).isOne();
        var service = new DatabaseMonitorService(jdbc, jdbc.getDataSource());
        var overview = service.getOverview();
        assertThat(overview).containsKeys("connections", "contention", "database", "tables", "hikari");
        var metrics = (Map<?, ?>) overview.get("transactions");
        assertThat(metrics.get("commits")).isNotNull();
        if (expected == null) {
            assertThat(metrics.containsKey("cache_hit_ratio")).isFalse();
        } else {
            assertThat((BigDecimal) metrics.get("cache_hit_ratio")).isEqualByComparingTo(expected);
        }
    }
}
