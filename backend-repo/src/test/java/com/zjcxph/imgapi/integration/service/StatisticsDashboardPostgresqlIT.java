package com.zjcxph.imgapi.integration.service;

import com.zjcxph.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.zjcxph.imgapi.mapper.StatisticsMapper;
import com.zjcxph.imgapi.service.impl.StatisticsServiceImpl;
import com.zjcxph.imgapi.controller.StatisticsController;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@MybatisTest
@org.springframework.test.context.TestPropertySource(properties = "mybatis.mapper-locations=classpath*:mapper/*.xml")
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class StatisticsDashboardPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired StatisticsMapper mapper;
    @Autowired JdbcTemplate jdbc;

    @Test void deepDatePageKeepsFiltersTiesAndLastPartialPage() {
        jdbc.execute("TRUNCATE TABLE app.mr_statistics RESTART IDENTITY CASCADE");
        jdbc.update("""
                insert into app.mr_statistics(bah, pages, date, type)
                select (i % 100)::text, i, case when i % 2 = 0 then '2025/01/01' else '2025-01-01' end,
                       case when i <= 10003 then 'included' else 'excluded' end
                from generate_series(1, 10100) i
                """);
        var expected = jdbc.queryForList("""
                select id from app.mr_statistics where type = 'included'
                order by replace(date, '/', '-') desc, bah, id offset 10000 limit 10
                """, Long.class);
        assertThat(expected).hasSize(3);
        assertThat(mapper.findWithConditionAndPagination(10000, 10, null, null, null,
                "included", "2025-01-01", "2025-01-01", "date", "desc"))
                .extracting(row -> row.getId()).containsExactlyElementsOf(expected);
        assertThat(mapper.findWithConditionAndPagination(10010, 10, null, null, null,
                "included", null, null, "date", "desc")).isEmpty();
    }

    @Test void keywordFindsBothEncountersAndNarrowsByShelfAcrossExports() throws Exception {
        jdbc.execute("TRUNCATE TABLE app.mr_statistics RESTART IDENTITY CASCADE");
        jdbc.update("""
                insert into app.mr_statistics(bah,sjh,pages,date,type) values
                ('99000123','77000101',57,'2098-01-15','synthetic'),
                ('99000123','77000102',53,'2098-02-15','synthetic'),
                ('99000124','77000103',12,'2098-02-15','synthetic')
                """);
        assertThat(mapper.findWithConditionAndPagination(0, 10, "99000123", null, null,
                null, null, null, "date", "desc")).hasSize(2);
        assertThat(mapper.getTotalCountByCondition("99000123", null, "77000102", null, null, null)).isOne();
        assertThat(mapper.getExportCount("77000101", null, null, null, null, null, 100)).isOne();
        assertThat(mapper.getTotalCountByCondition("SYNTHETIC", null, null, null, null, null)).isEqualTo(3);
        assertThat(mapper.getTotalCountByCondition("%", null, null, null, null, null)).isZero();
        assertThat(mapper.getTotalCountByCondition("7700010_", null, null, null, null, null)).isZero();
        var export = new com.zjcxph.imgapi.service.DataExchangeExportService(jdbc);
        var csv = new java.io.StringWriter();
        export.exportStatistics("99000123", null, null, null, null, null, csv);
        assertThat(csv.toString()).contains("77000101", "77000102").doesNotContain("77000103");
        csv = new java.io.StringWriter();
        export.exportStatistics("77000101", null, null, null, null, null, csv);
        assertThat(csv.toString()).contains("99000123").doesNotContain("77000102", "77000103");
    }

    @Test void emptySummaryPreservesZerosAndResponseShape() {
        jdbc.execute("TRUNCATE TABLE app.mr_statistics RESTART IDENTITY CASCADE");
        var summary = new StatisticsController(new StatisticsServiceImpl(mapper)).getTotalStatistics().getData();
        assertThat(summary).containsEntry("uniqueBAHCount", 0L)
                .containsEntry("total", java.util.Map.of("totalRecords", 0L, "totalPages", 0L))
                .containsEntry("byType", java.util.List.of());
    }

    @Test void overviewCombinesBothSeparatorsForTheSameDay() {
        jdbc.execute("TRUNCATE TABLE app.mr_statistics RESTART IDENTITY CASCADE");
        jdbc.update("""
                insert into app.mr_statistics(bah,pages,date,type) values
                ('1',3,'2098-01-15','synthetic'), ('2',7,'2098/01/15','synthetic')
                """);
        assertThat(mapper.getDateStatistics()).containsExactly(
                new com.zjcxph.imgapi.dto.resp.DateStatisticsDTO("2098-01-15", 2L, 10L));
    }

    @Test void summaryPageIsAppliedAfterCanonicalGrouping() throws Exception {
        jdbc.execute("TRUNCATE TABLE app.mr_statistics RESTART IDENTITY CASCADE");
        jdbc.update("""
                insert into app.mr_statistics(bah,pages,date,type) values
                ('1',3,'2098-01-15','synthetic'), ('00000001',7,'2098-01-15','synthetic'),
                ('2',5,'2098-01-15','synthetic'), ('3',6,'2098-01-15','synthetic')
                """);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders
                .standaloneSetup(new StatisticsController(new StatisticsServiceImpl(mapper)))
                .setControllerAdvice(new com.zjcxph.imgapi.handler.GlobalExceptionHandler()).build();
        String path = "/api/v1/statistics/bah-summary";
        mvc.perform(get(path).param("page", "2")).andExpect(status().isBadRequest());
        mvc.perform(get(path).param("page", "").param("size", "")).andExpect(status().isBadRequest());
        mvc.perform(get(path).param("page", "1").param("size", "1001")).andExpect(status().isBadRequest());
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(3));
        mvc.perform(get(path).param("page", "2").param("size", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].bah").value("00000003"));
        mvc.perform(get(path).param("page", "1").param("size", "2"))
                .andExpect(jsonPath("$.data[0].recordCount").value(2))
                .andExpect(jsonPath("$.data[0].totalPages").value(10));
        mvc.perform(get(path).param("page", "3").param("size", "2"))
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test void boundedDashboardMatchesExistingCanonicalGroupingAndOrder() {
        // The isolated test transaction rolls back all synthetic fixtures.
        // Reset only the disposable integration database, inside that same transaction.
        jdbc.execute("TRUNCATE TABLE app.mr_statistics RESTART IDENTITY CASCADE");
        jdbc.update("""
                insert into app.mr_statistics(bah,pages,date,type)
                select i::text, i % 50 + 1, '2026-01-01', 'synthetic'
                from generate_series(1,20000) i
                """);
        jdbc.update("insert into app.mr_statistics(bah,pages,date,type) values ('00000001',99,'2026-01-01','synthetic')");
        var totals = mapper.getTotalStatistics();
        assertThat(totals).containsEntry("totalRecords", 20001L)
                .containsEntry("totalPages", 510099L)
                .containsEntry("uniqueBAHCount", 20000L);
        assertThat(mapper.getTypeStatistics()).singleElement().satisfies(row ->
                assertThat(row).containsEntry("recordCount", 20001L).containsEntry("totalPages", 510099L)
                        .containsEntry("recordcount", 20001L).containsEntry("totalpages", 510099L));
        long start=System.nanoTime();
        var full=mapper.getBAHStatistics();
        long fullMs=(System.nanoTime()-start)/1000000;
        start=System.nanoTime();
        var bounded=mapper.getDashboardBAHStatistics();
        long boundedMs=(System.nanoTime()-start)/1000000;
        assertThat(full).hasSize(20000);
        var service = new StatisticsServiceImpl(mapper);
        var pageSql = sessions.getConfiguration().getMappedStatement(StatisticsMapper.class.getName() + ".getBAHStatisticsPage")
                .getBoundSql(java.util.Map.of("offset", 19000, "limit", 1000)).getSql();
        var plan = jdbc.queryForList("EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF) " + pageSql,
                String.class, 1000, 19000);
        assertThat(plan.getFirst()).startsWith("Limit").contains("actual rows=1000");
        assertThat(service.getBAHStatisticsPage(20, 1000)).containsExactlyElementsOf(full.subList(19000, 20000));
        for (int[] invalid : new int[][] {{0, 10}, {1, 0}, {1, 1001}, {Integer.MAX_VALUE, 1000}}) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.getBAHStatisticsPage(invalid[0], invalid[1]))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(bounded).hasSize(10).containsExactlyElementsOf(full.subList(0,10));
        assertThat(bounded.getFirst().getRecordCount()).isEqualTo(2L);
        assertThat(bounded.getFirst().getTotalPages()).isEqualTo(101L);
        var dashboard=new StatisticsController(new StatisticsServiceImpl(mapper)).getDashboardData();
        assertThat(dashboard.getData().get("topBAH")).isEqualTo(bounded);
        System.out.printf("MRR_STATISTICS_DASHBOARD rows=%d/%d elapsed_ms=%d/%d%n",full.size(),bounded.size(),fullMs,boundedMs);
    }

    @Autowired org.apache.ibatis.session.SqlSessionFactory sessions;

    @Test void dailySummaryMatchesListAcrossLegacyDateSeparators() {
        String type = "synthetic-date-" + java.util.UUID.randomUUID();
        jdbc.update("""
                insert into app.mr_statistics(bah,pages,date,type) values
                ('97000001',3,'2098-01-15',?), ('97000002',7,'2098/01/15',?),
                ('97000003',11,'2098/01/16',?), ('97000004',17,'2098-01-17',?)
                """,type,type,type,type);
        var service = new StatisticsServiceImpl(mapper);
        assertThat(service.getTotalCountByCondition(null,null,null,type,"2098-01-15","2098-01-16")).isEqualTo(3L);
        var daily = service.getDateStatisticsByCondition("2098-01-15","2098-01-16",type);
        assertThat(daily).containsExactly(new com.zjcxph.imgapi.dto.resp.DateStatisticsDTO("2098-01-15",2L,10L),
                new com.zjcxph.imgapi.dto.resp.DateStatisticsDTO("2098-01-16",1L,11L));
    }

    @Test void paginationSortHasUniqueTieBreakerAndPreservesRows() {
        String type = "synthetic-order-" + java.util.UUID.randomUUID();
        jdbc.update("""
                insert into app.mr_statistics(bah,pages,date,type)
                select '97000005',10,'2098-01-15',? from generate_series(1,12)
                """,type);
        var args = new java.util.HashMap<String,Object>();
        args.put("offset",0);args.put("limit",4);args.put("type",type);args.put("sortBy","pages");args.put("sortOrder","desc");
        var sql = sessions.getConfiguration().getMappedStatement(StatisticsMapper.class.getName()+".findWithConditionAndPagination")
                .getBoundSql(args).getSql().replaceAll("\\s+"," ");
        assertThat(sql).matches("(?is).*ORDER BY pages DESC , bah ASC, id ASC LIMIT.*");
        var ids = jdbc.queryForList("select id from app.mr_statistics where type=? order by id",Long.class,type);
        for(int offset=0;offset<12;offset+=4) {
            var page = mapper.findWithConditionAndPagination(offset,4,null,null,null,type,null,null,"pages","desc");
            assertThat(page.stream().map(com.zjcxph.imgapi.entity.Statistics::getId).toList())
                    .containsExactlyElementsOf(ids.subList(offset,offset+4));
        }
    }


    @Test void exportPreflightStopsAtOverflowButPageCountRemainsExact() {
        jdbc.execute("TRUNCATE TABLE app.mr_statistics RESTART IDENTITY CASCADE");
        jdbc.update("""
                insert into app.mr_statistics(bah,sjh,pages,date,type,patientname)
                select '00001234','5678'||i,1,'2098/01/15','test','synthetic'
                from generate_series(1,5) i
                """);
        var service = new StatisticsServiceImpl(mapper);
        assertThat(mapper.getExportCount("synthetic", "1234", "5678", "test",
                "2098-01-15", "2098-01-15", 3)).isEqualTo(3L);
        assertThat(service.getExportCount("synthetic", "1234", "5678", "test",
                "2098-01-15", "2098-01-15")).isEqualTo(5L);
        assertThat(service.getTotalCountByCondition("synthetic", "1234", "5678", "test",
                "2098-01-15", "2098-01-15")).isEqualTo(5L);
        assertThat(service.getExportCount(null, null, null, "other", null, null)).isZero();
        assertThat(service.getExportCount(null, null, null, null, "2098-01-16", null)).isZero();
    }
}
