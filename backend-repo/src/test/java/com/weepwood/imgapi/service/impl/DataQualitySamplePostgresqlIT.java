package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.integration.LegacyArchiveRows;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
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
    void duplicatePageNeverCombinesIdsOrCodesFromThreeDifferentScans() {
        var check = DataQualityCheckCatalog.standardChecks().stream()
                .filter(row -> "DUPLICATE_SCAN_PAGE_RECENT".equals(row.code())).findFirst().orElseThrow();
        Long archive = jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('9821','8821') RETURNING id", Long.class);
        Long initial = jdbc.queryForObject(check.countSql(), Long.class);
        var ids = jdbc.queryForList("""
                INSERT INTO app.mr_scan(archive_id,bah,sjh,filename,pages,uploadflag)
                VALUES (?, '9821','8821','same.jpg',12,1),
                       (?, '009821','08821','same.jpg',12,1),
                       (?, '09821','008821','same.jpg',12,1),
                       (?, '0009821','0008821','same.jpg',12,0)
                RETURNING id
                """, Integer.class, archive, archive, archive, archive);
        assertThat(jdbc.queryForObject(check.countSql(), Long.class)).isEqualTo(initial + 2);
        var sample = jdbc.queryForMap("SELECT * FROM (" + check.sampleSql() + ") d WHERE entity_id=?",
                ids.getFirst().toString());
        assertThat(sample).containsEntry("bah","9821").containsEntry("sjh","8821");
        assertThat(sample.get("detail").toString()).contains("重复 3 条");
    }

    @Test
    void duplicateShelfUsesBothOriginalCodesFromTheSampledRow() {
        Long first = jdbc.queryForObject("""
                INSERT INTO app.mr_archive(bah,sjh) VALUES ('10188888','7811') RETURNING id
                """, Long.class);
        LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(bah,sjh) VALUES ('10177777','00007811')");
        var check = DataQualityCheckCatalog.standardChecks().stream()
                .filter(row -> "DUPLICATE_SJH".equals(row.code())).findFirst().orElseThrow();
        var sample = jdbc.queryForMap("SELECT * FROM (" + check.sampleSql() + ") d WHERE entity_id = ?",
                first.toString());
        assertThat(sample).containsEntry("bah", "10188888").containsEntry("sjh", "7811");
    }

    @Test
    void patientChecksKeepMissingWrongAndConflictingDocumentsSeparate() {
        var catalogue = DataQualityCheckCatalog.standardChecks();
        var missing = catalogue.stream().filter(c -> c.code().equals("PATIENT_ARCHIVE_UNLINKED")).findFirst().orElseThrow();
        var wrong = catalogue.stream().filter(c -> c.code().equals("PATIENT_ARCHIVE_LINK_MISMATCH")).findFirst().orElseThrow();
        var conflict = catalogue.stream().filter(c -> c.code().equals("PATIENT_SHELF_ID_CONFLICT")).findFirst().orElseThrow();
        long a = jdbc.queryForObject(missing.countSql(), Long.class);
        long b = jdbc.queryForObject(wrong.countSql(), Long.class);
        long c = jdbc.queryForObject(conflict.countSql(), Long.class);
        var masters = jdbc.queryForList("""
                insert into app.mr_archive(bah,sjh) values ('11152786','765243'),('11152786','765244'),
                ('12152786','765245'),('0755246','755246') returning id
                """, Long.class);
        jdbc.update("""
                insert into app.mr_patient(archive_id,bah,sjh,idcard) values
                (?, '11152786','00765243','private-fixture-a'),
                (?, '11152786','765244','private-fixture-a'),
                (?, '12152786','765249','private-fixture-b'),
                (?, '755246',null,'private-fixture-c'),
                (null,'00765243',null,'private-fixture-d'),
                (null,'11152786','765244','private-fixture-a'),
                (null,'11152786','765244','   '),
                (null,'11152786',null,null)
                """,masters.toArray());
        assertThat(jdbc.queryForObject(missing.countSql(), Long.class)).isEqualTo(a+4);
        assertThat(jdbc.queryForObject(wrong.countSql(), Long.class)).isEqualTo(b+1);
        assertThat(jdbc.queryForObject(conflict.countSql(), Long.class)).isEqualTo(c+1);
        for (var check : java.util.List.of(missing,wrong,conflict)) {
            var samples = jdbc.queryForList(check.sampleSql());
            assertThat(samples).hasSize(jdbc.queryForObject(check.countSql(), Integer.class));
            assertThat(samples.toString()).doesNotContain("private-fixture");
        }
    }
}
