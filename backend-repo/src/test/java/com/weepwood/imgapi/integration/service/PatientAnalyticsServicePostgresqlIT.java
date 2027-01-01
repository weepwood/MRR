package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.dto.resp.PatientAnalyticsSummary;
import com.weepwood.imgapi.dto.resp.PatientMultiRecordGroup;
import com.weepwood.imgapi.entity.Patient;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.service.PatientAnalyticsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@MybatisTest
@Import(PatientAnalyticsService.class)
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "mybatis.mapper-locations=classpath*:mapper/*.xml",
        "mybatis.configuration.map-underscore-to-camel-case=true"
})
@DisplayName("患者统计 PostgreSQL 16 + Flyway 集成测试")
class PatientAnalyticsServicePostgresqlIT extends PostgresqlIntegrationTestSupport {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PatientAnalyticsService patientAnalyticsService;

    @BeforeEach
    void resetPatients() {
        jdbcTemplate.execute("truncate table app.mr_patient restart identity");
        jdbcTemplate.update("""
                insert into app.mr_patient
                    (bah, name, idcard, ruyuan, admissiontime, department, bingqu, chuangwei)
                values
                    ('00000001', '张三', '330101199001010011', date '2026-01-01', null, '内科', '一病区', '01'),
                    ('00000002', '张三', '330101199001010011', date '2026-01-02', null, '外科', '二病区', '02'),
                    ('00000003', '李四', null, null, '2026-02-03 10:00:00', '内科', '一病区', '03'),
                    ('00000004', '李四', '   ', null, '2026-02-04 11:00:00', '内科', '一病区', '04'),
                    ('00000005', '王五', '330101199002020022', date '2025-12-31', null, '儿科', '三病区', '05')
                """);
    }

    @Test
    void usesTheWholeLegacyDayAcrossCountsGroupsAndMissingRecordPages() {
        jdbcTemplate.execute("truncate app.mr_patient");
        jdbcTemplate.update("""
                insert into app.mr_patient(bah,name,ruyuan,admissiontime,department) values
                ('1','test',null,'2024-2-9 09:08:07','A'),
                ('2','test',null,'2024-02-09 09:08:07','A'),
                ('3','test',null,' 2024/2/29T21:08:07 ','B'),
                ('4','test',date '2023-12-31','2024-1-1 00:01','C'),
                ('5','test',null,'2023-2-29 10:00','C'),
                ('6','test',null,'09:08','C'),
                ('7','test',null,'2024-02-291','C'),
                ('8','test',null,'2024-13-01','C')
                """);
        var summary = patientAnalyticsService.getSummary(2024);
        assertThat(summary.yearArchives()).isEqualTo(3);
        assertThat(summary.dateCounts()).filteredOn(day -> day.count() > 0).containsExactly(
                new PatientAnalyticsSummary.DateCount("2024-02-09", 2),
                new PatientAnalyticsSummary.DateCount("2024-02-29", 1));
        assertThat(summary.departmentCounts()).containsExactly(
                new PatientAnalyticsSummary.DepartmentCount("A", 2),
                new PatientAnalyticsSummary.DepartmentCount("B", 1));
        assertThat(patientAnalyticsService.getSummary(2023).yearArchives()).isOne();
        assertThat(patientAnalyticsService.findMissingIdCardRecords(1, 2))
                .extracting(Patient::getBah).containsExactly("3", "2");
        assertThat(patientAnalyticsService.findMissingIdCardRecords(2, 2))
                .extracting(Patient::getBah).containsExactly("1", "4");
        var group = patientAnalyticsService.findMultiRecordGroups(1, 10, true).getFirst();
        assertThat(group.firstAdmissionDate()).hasToString("2023-12-31");
        assertThat(group.lastAdmissionDate()).hasToString("2024-02-29");
        assertThat(jdbcTemplate.queryForObject("select admissiontime from app.mr_patient where bah='4'",String.class))
                .isEqualTo("2024-1-1 00:01");
    }

    @Test
    void repeatedAdmissionsWithOneTrimmedBahAreNotMultipleArchives() {
        jdbcTemplate.update("""
                insert into app.mr_patient(bah,name,idcard) values
                ('00000005', '重复入院', ' 330101199002020022 '),
                ('00000006', '别名', ' 330101199001010011 ')
                """);
        assertThat(patientAnalyticsService.countMultiRecordGroups(false)).isOne();
        assertThat(patientAnalyticsService.countMultiRecordGroups(true)).isEqualTo(2);
        var confirmed = patientAnalyticsService.findMultiRecordGroups(1, 10, false);
        assertThat(confirmed).hasSize(1);
        assertThat(confirmed.getFirst().archiveNumbers()).containsExactly("00000001", "00000002", "00000006");
    }

    @Test
    @DisplayName("按年度统计身份证缺失、日期趋势和科室分布")
    void summarizesPatientDataQualityAndYearDistribution() {
        PatientAnalyticsSummary summary = patientAnalyticsService.getSummary(2026);

        assertThat(summary.totalRecords()).isEqualTo(5);
        assertThat(summary.totalArchives()).isEqualTo(5);
        assertThat(summary.yearArchives()).isEqualTo(4);
        assertThat(summary.missingIdCardRecords()).isEqualTo(2);
        assertThat(summary.confirmedMultiRecordGroups()).isEqualTo(1);
        assertThat(summary.suspectedMultiRecordGroups()).isEqualTo(1);
        assertThat(summary.dateCounts())
                .filteredOn(item -> item.count() > 0)
                .extracting(PatientAnalyticsSummary.DateCount::date, PatientAnalyticsSummary.DateCount::count)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("2026-01-01", 1L),
                        org.assertj.core.groups.Tuple.tuple("2026-01-02", 1L),
                        org.assertj.core.groups.Tuple.tuple("2026-02-03", 1L),
                        org.assertj.core.groups.Tuple.tuple("2026-02-04", 1L)
                );
        assertThat(summary.departmentCounts())
                .extracting(PatientAnalyticsSummary.DepartmentCount::department, PatientAnalyticsSummary.DepartmentCount::count)
                .contains(
                        org.assertj.core.groups.Tuple.tuple("内科", 3L),
                        org.assertj.core.groups.Tuple.tuple("外科", 1L)
                );
    }

    @Test
    @DisplayName("返回身份证缺失明细和同一患者多病案分组")
    void listsMissingIdCardsAndMultiRecordGroups() {
        List<Patient> missingRecords = patientAnalyticsService.findMissingIdCardRecords(1, 20);
        List<PatientMultiRecordGroup> groups = patientAnalyticsService.findMultiRecordGroups(1, 20, true);

        assertThat(missingRecords).extracting(Patient::getBah)
                .containsExactly("00000004", "00000003");
        assertThat(groups).hasSize(2);
        assertThat(groups.getFirst()).satisfies(group -> {
            assertThat(group.matchType()).isEqualTo("IDCARD");
            assertThat(group.maskedIdCard()).isEqualTo("330***********0011");
            assertThat(group.archiveNumbers()).containsExactly("00000001", "00000002");
        });
        assertThat(groups.getLast()).satisfies(group -> {
            assertThat(group.matchType()).isEqualTo("NAME_ONLY");
            assertThat(group.patientName()).isEqualTo("李四");
            assertThat(group.archiveNumbers()).containsExactly("00000003", "00000004");
        });
    }

    @Test
    void groupDetailsIncludeRepeatedVisitsWithoutMixingCardsOrUnconfirmedNames() {
        jdbcTemplate.execute("truncate app.mr_patient");
        jdbcTemplate.update("""
                insert into app.mr_patient(bah,name,idcard,ruyuan,admissiontime)
                values ('B','beta',' SYNTHETIC-001 ',date '2026-04-01','1999-01-01'),
                       ('A','alpha','SYNTHETIC-001',null,'2026-03-01T17:00:00'),
                       ('A ','alpha','SYNTHETIC-001',null,'bad'),
                       ('C','alpha',null,null,'2025-03-01'),
                       ('D','ALPHA',' ',null,'2025-03-02'),
                       ('X','alpha','SYNTHETIC-002',null,'2020-01-01'),
                       ('X','alpha','SYNTHETIC-002',null,'2020-01-02')
                """);
        var result = patientAnalyticsService.getMultiRecordPage(1, 1, true);
        assertThat(result.getTotal()).isEqualTo(2);
        assertThat(result.getList()).singleElement().satisfies(group -> {
            assertThat(group.archiveNumbers()).containsExactly("A", "B");
            assertThat(group.archiveCount()).isEqualTo(2);
            assertThat(group.recordCount()).isEqualTo(3);
            assertThat(group.patientName()).isEqualTo("alpha / beta");
            assertThat(group.firstAdmissionDate()).isEqualTo(java.time.LocalDate.of(2026, 3, 1));
            assertThat(group.lastAdmissionDate()).isEqualTo(java.time.LocalDate.of(2026, 4, 1));
        });
        var suspected = patientAnalyticsService.getMultiRecordPage(2, 1, true).getList().getFirst();
        assertThat(suspected.archiveNumbers()).containsExactly("C", "D");
        assertThat(suspected.maskedIdCard()).isNull();
        assertThat(patientAnalyticsService.getMultiRecordPage(1, 1, false).getTotal()).isOne();
    }

    @Test
    void groupTotalStaysExactOnFullLastAndOutOfRangePages() {
        var expected = patientAnalyticsService.findMultiRecordGroups(1, 10, true);
        assertThat(expected).hasSize(2);
        for (int page = 1; page <= 3; page++) {
            var result = patientAnalyticsService.getMultiRecordPage(page, 1, true);
            assertThat(result.getTotal()).isEqualTo(2);
            if (page < 3) assertThat(result.getList()).containsExactly(expected.get(page - 1));
            else assertThat(result.getList()).isEmpty();
        }
        assertThat(patientAnalyticsService.getMultiRecordPage(2, 1, false).getTotal()).isOne();
        jdbcTemplate.execute("truncate app.mr_patient cascade");
        assertThat(patientAnalyticsService.getMultiRecordPage(1, 1, true).getTotal()).isZero();
    }
}
