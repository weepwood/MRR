package com.weepwood.imgapi.integration.mapper;

import com.weepwood.imgapi.integration.LegacyArchiveRows;
import com.weepwood.imgapi.entity.Patient;
import com.weepwood.imgapi.entity.Statistics;
import com.weepwood.imgapi.entity.ArchiveBoxRecord;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.ArchiveBoxRecordMapper;
import com.weepwood.imgapi.mapper.SearchMapper;
import com.weepwood.imgapi.mapper.StatisticsMapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "mybatis.mapper-locations=classpath*:mapper/*.xml",
        "mybatis.configuration.map-underscore-to-camel-case=true"
})
class NumericCodeLookupPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired SearchMapper search;
    @Autowired StatisticsMapper statistics;
    @Autowired ArchiveBoxRecordMapper boxes;
    @Autowired SqlSessionFactory sqlSessionFactory;

    @Test
    void patientStatisticsAndScanUseTheSameComparisonKey() {
        jdbc.update("INSERT INTO app.mr_patient(bah,name) VALUES (?,?), (?,?), (?,?)",
                "00062731", "synthetic-key-a", " 62731 ", "synthetic-key-b",
                "627310", "synthetic-key-unrelated");
        LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_statistics(bah,date,pages) VALUES (?, ?, 1), (?, ?, 2), (?, ?, 3)",
                "00062731", "2026-01-01", " 62731 ", "2026-01-02", "627310", "2026-01-03");
        LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_scan(bah,sjh,filename,folder,uploadflag) VALUES (?, ?, ?, ?, 1), (?, ?, ?, ?, 1)",
                "00062731", "62731-A", "synthetic-key-a.jpg", "synthetic-key",
                " 62731 ", "62731-B", "synthetic-key-b.jpg", "synthetic-key");

        assertThat(search.findPatientByBah("62731")).extracting(Patient::getName)
                .containsExactlyInAnyOrder("synthetic-key-a", "synthetic-key-b");
        // The statistics entity normalizes display codes; assert distinct records by date.
        assertThat(statistics.findByBah("62731")).extracting(Statistics::getDate)
                .containsExactly("2026-01-01", "2026-01-02");
        assertThat(search.findSjhByBah("62731", "62731"))
                .containsExactly("62731-A", "62731-B");
        assertThat(search.findPatientByBah("62732")).isEmpty();
    }

    @Test
    void idCardSourcesJoinOnlyTheirOwnArchiveWithoutScanExpansion() {
        long archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10006273','7006273') RETURNING id",Long.class);
        jdbc.update("INSERT INTO app.mr_patient(idcard,bah,sjh,archive_id,name) VALUES ('000000000000000','10006273','7006273',?,'Synthetic linked'),('000000000000000','10006273','7006274',NULL,'Synthetic unlinked')",archive);
        var rows=search.findArchiveSourcesByIdCard("000000000000000");
        assertThat(rows).allSatisfy(row -> assertThat(row.getIdCard()).isEqualTo("000000000000000"));
        assertThat(rows).hasSize(2);
        assertThat(rows.stream().filter(r->r.getArchiveId()!=null)).singleElement()
                .satisfies(row->{assertThat(row.getArchiveId()).isEqualTo(archive);assertThat(row.getMasterSjh()).isEqualTo("7006273");});
        assertThat(rows.stream().filter(r->r.getArchiveId()==null)).singleElement()
                .satisfies(row->assertThat(row.getMasterSjh()).isNull());
    }

    @Test
    void archiveBoxRetainsExactAndNumericCompatibilityWithoutSubstringMatching() {
        jdbc.update("INSERT INTO app.mr_archive_box_record(bah,sjh,box_no) VALUES (?, ?, ?), (?, ?, ?), (?, ?, ?)",
                "00062741", "62741-A", "SYN-KEY",
                "627410", "62741-B", "SYN-KEY",
                null, "62741-C", "SYN-KEY");
        jdbc.update("INSERT INTO app.mr_statistics(bah,sjh,date,pages) VALUES (?, ?, ?, 1)",
                "00062741", "62741-C", "2026-01-01");

        jdbc.update("INSERT INTO app.mr_statistics(bah,sjh,date,pages) VALUES (?, ?, ?, 1)",
                "00062741", "62741-A", "2026-01-02");
        for (String query : java.util.List.of("62741", "00062741")) {
            assertThat(boxes.findPage(0, 10, null, query, "62741", null, null, "SYN-KEY",
                    null, "updatedAt", "desc")).extracting(ArchiveBoxRecord::getSjh)
                    .containsExactlyInAnyOrder("62741-A", "62741-B", "62741-C");
            assertThat(boxes.countPage(null, query, "62741", null, null, "SYN-KEY", null)).isEqualTo(3);
        }

        assertThat(boxes.findByRecordCode("62741", "62741"))
                .extracting(ArchiveBoxRecord::getSjh)
                .containsExactlyInAnyOrder("62741-A", "62741-C");
        assertThat(boxes.findByRecordCode("62741-B", "62741-B"))
                .extracting(ArchiveBoxRecord::getSjh).containsExactly("62741-B");
    }

    @Test
    void actualMappedSqlCanUseBothExpressionIndexes() {
        // A selective lookup needs a representative distribution; on an empty table
        // PostgreSQL may rationally choose the date index to satisfy ORDER BY.
        // Keep fixtures transactional and analyze the actual planner statistics.
        jdbc.update("INSERT INTO app.mr_statistics(bah,date,pages) SELECT (9000000 + n)::text, '2026-01-01', 1 FROM generate_series(1, 5000) n");
        jdbc.update("INSERT INTO app.mr_patient(bah,name) SELECT (9000000 + n)::text, 'synthetic-index-plan' FROM generate_series(1, 5000) n");
        jdbc.update("INSERT INTO app.mr_statistics(bah,date,pages) VALUES ('00062731','2026-01-01',1)");
        jdbc.update("INSERT INTO app.mr_patient(bah,name) VALUES ('00062731','synthetic-index-target')");
        jdbc.execute("ANALYZE app.mr_statistics");
        jdbc.execute("ANALYZE app.mr_patient");
        // Eligibility check, not a production performance benchmark.
        jdbc.execute("SET LOCAL enable_seqscan = off");
        assertThat(plan(SearchMapper.class, "findPatientByBah"))
                .contains("idx_mr_patient_bah_match_key");
        assertThat(plan(StatisticsMapper.class, "findByBah"))
                .contains("idx_mr_statistics_bah_match_key");
    }

    private String plan(Class<?> mapper, String method) {
        var mapped = sqlSessionFactory.getConfiguration()
                .getMappedStatement(mapper.getName() + "." + method);
        var sql = mapped.getBoundSql(Map.of("normalizedBah", "62731", "searchCode", "62731"));
        return String.join("\n", jdbc.queryForList("EXPLAIN " + sql.getSql(),
                String.class, "62731", "62731"));
    }
}
