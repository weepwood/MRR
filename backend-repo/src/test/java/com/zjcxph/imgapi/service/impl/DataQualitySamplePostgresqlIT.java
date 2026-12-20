package com.zjcxph.imgapi.service.impl;

import com.zjcxph.imgapi.integration.PostgresqlIntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class DataQualitySamplePostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;

    @Test
    void duplicateShelfUsesBothOriginalCodesFromTheSampledRow() {
        Long first = jdbc.queryForObject("""
                INSERT INTO app.mr_archive(bah,sjh) VALUES ('10188888','7811') RETURNING id
                """, Long.class);
        jdbc.update("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10177777','00007811')");
        var check = DataQualityCheckCatalog.standardChecks().stream()
                .filter(row -> "DUPLICATE_SJH".equals(row.code())).findFirst().orElseThrow();
        var sample = jdbc.queryForMap("SELECT * FROM (" + check.sampleSql() + ") d WHERE entity_id = ?",
                first.toString());
        assertThat(sample).containsEntry("bah", "10188888").containsEntry("sjh", "7811");
    }
}
