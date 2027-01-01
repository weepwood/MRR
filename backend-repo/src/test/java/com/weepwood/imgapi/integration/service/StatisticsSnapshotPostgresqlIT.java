package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.controller.StatisticsController;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.StatisticsMapper;
import com.weepwood.imgapi.service.StatisticsService;
import com.weepwood.imgapi.service.impl.StatisticsServiceImpl;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

@MybatisTest(properties = "mybatis.mapper-locations=classpath*:mapper/*.xml")
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(StatisticsSnapshotPostgresqlIT.Wiring.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class StatisticsSnapshotPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired StatisticsService service;
    @Autowired StatisticsMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired Wiring wiring;

    static class Wiring {
        final String marker = UUID.randomUUID().toString();

        @Bean
        StatisticsService statisticsService(StatisticsMapper mapper, JdbcTemplate jdbc, PlatformTransactionManager manager) {
            var writer = new TransactionTemplate(manager);
            writer.setPropagationBehavior(TransactionTemplate.PROPAGATION_REQUIRES_NEW);
            var observed = mock(StatisticsMapper.class, delegatesTo(mapper));
            doAnswer(call -> {
                var totals = mapper.getTotalStatistics();
                // 在真实总量查询和后续分组查询之间提交另一笔写入。
                writer.executeWithoutResult(tx -> jdbc.update(
                        "INSERT INTO app.mr_statistics(bah, type, pages, date) VALUES (?, ?, 7, ?)",
                        marker, marker, LocalDate.now().toString()));
                return totals;
            }).when(observed).getTotalStatistics();
            doAnswer(call -> {
                var rows = delegatesTo(mapper).answer(call);
                int offset = call.getArgument(0);
                // 满页读完后删除唯一记录，越界空页读完后补一条。写事务须真正提交。
                writer.executeWithoutResult(tx -> {
                    if (offset == 0) {
                        jdbc.update("DELETE FROM app.mr_statistics WHERE type=?", marker);
                    } else {
                        jdbc.update("INSERT INTO app.mr_statistics(bah,type,pages,date) VALUES (?,?,8,'2026-01-02')",
                                UUID.randomUUID().toString(), marker);
                    }
                });
                return rows;
            }).when(observed).findWithConditionAndPagination(anyInt(), anyInt(), any(), any(), any(), any(),
                    any(), any(), any(), any());
            return new StatisticsServiceImpl(observed);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void pageAndTotalReflectTheSameSnapshotDuringConcurrentChanges(int page) {
        try {
            jdbc.update("INSERT INTO app.mr_statistics(bah,type,pages,date) VALUES (?,?,7,'2026-01-01')",
                    wiring.marker, wiring.marker);
            var result = new StatisticsController(service).getAllStatistics(page, 1, null, null, null,
                    wiring.marker, null, null, null, null).getData();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_statistics WHERE type=?",
                    Long.class, wiring.marker)).isEqualTo(page == 1 ? 0L : 2L);
            assertThat(result.getList()).hasSize(page == 1 ? 1 : 0);
            assertThat(result.getTotal()).isOne();
            assertThat(result.getTotalPages()).isOne();
        } finally {
            jdbc.update("DELETE FROM app.mr_statistics WHERE type=?", wiring.marker);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aggregateReadsShareTheFirstQuerySnapshot(boolean dashboard) {
        var controller = new StatisticsController(service);
        var today = LocalDate.now();
        var types = mapper.getTypeStatistics();
        var trend = mapper.getDateStatisticsByCondition(today.minusDays(30).toString(), today.toString(), null);
        var top = mapper.getDashboardBAHStatistics();
        try {
            var result = (dashboard ? controller.getDashboardData() : controller.getTotalStatistics()).getData();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_statistics WHERE type=?", Long.class, wiring.marker)).isOne();
            if (dashboard) {
                assertThat(result).containsEntry("recentTrend", trend).containsEntry("topBAH", top);
            } else {
                assertThat(result).containsEntry("byType", types);
            }
        } finally {
            jdbc.update("DELETE FROM app.mr_statistics WHERE type=? AND bah=?", wiring.marker, wiring.marker);
        }
    }
}
