package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.controller.LogController;
import com.weepwood.imgapi.dto.resp.PageResult;
import com.weepwood.imgapi.entity.Log;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.LogMapper;
import com.weepwood.imgapi.service.LogService;
import com.weepwood.imgapi.service.LogPageService;
import com.weepwood.imgapi.service.impl.LogServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.mock;

@MybatisTest(properties = "mybatis.mapper-locations=classpath*:mapper/*.xml")
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({LogSnapshotPostgresqlIT.Wiring.class, LogPageService.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class LogSnapshotPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired Wiring wiring;
    @Autowired JdbcTemplate jdbc;
    @Autowired LogService logs;
    @Autowired LogPageService pages;
    LogController controller;

    static class Wiring {
        final String marker = "log" + UUID.randomUUID().toString().substring(0, 12);
        String after;

        @Bean
        LogService logService(LogMapper mapper, JdbcTemplate jdbc, PlatformTransactionManager manager) {
            var writer = new TransactionTemplate(manager);
            writer.setPropagationBehavior(Propagation.REQUIRES_NEW.value());
            var observed = mock(LogMapper.class, call -> {
                var result = delegatesTo(mapper).answer(call);
                if (call.getMethod().getName().equals(after)) {
                    // 在第一条查询实际返回之后，用独立连接提交清理。
                    after = null;
                    writer.executeWithoutResult(tx -> assertThat(jdbc.update(
                            "DELETE FROM app.access_log WHERE username=?", marker)).isOne());
                }
                return result;
            });
            return new LogServiceImpl(observed);
        }
    }

    @BeforeEach
    void setUp() {
        controller = new LogController(logs, pages, null, null);
    }

    @AfterEach
    void clean() {
        wiring.after = null;
        jdbc.update("DELETE FROM app.access_log WHERE username=?", wiring.marker);
    }

    private long insert(LocalDateTime when) {
        String key = wiring.marker;
        return jdbc.queryForObject("""
                INSERT INTO app.access_log(username,client_ip,request_uri,method,access_time,audit_action)
                VALUES (?,?,?,'GET',?,'LIST') RETURNING id
                """, Long.class, key, key, "/" + key, when);
    }

    @ParameterizedTest
    @ValueSource(strings = {"findAll", "findByClientIp", "findByRequestUri", "search", "searchAfter", "searchImageAudit"})
    void oneResponseKeepsItsRowsAndTotalTogetherWhenCleanupCommits(String query) {
        String key = wiring.marker;
        LocalDateTime time = LocalDateTime.of(2026, 1, 27, 12, 0);
        insert(time);
        long expected = query.equals("findAll") ? logs.getTotalLogCount() : 1L;
        wiring.after = query;
        PageResult<Log> result = switch (query) {
            case "findAll" -> controller.getAllLogs(1, 1).getData();
            case "findByClientIp" -> controller.getLogsByClientIp(key, 1, 1).getData();
            case "findByRequestUri" -> controller.getLogsByRequestUri("/" + key, 1, 1).getData();
            case "searchImageAudit" -> controller.searchImageAuditLogs(
                    1, 1, null, key, null, null, null, null, null).getData();
            case "searchAfter" -> controller.searchLogs(2, 1, null, key, null, null, null, null,
                    null, null, time.plusSeconds(1), 1L).getData();
            default -> search(1, null, null);
        };
        assertThat(wiring.after).isNull();
        assertThat(logs.getLogCountByClientIp(key)).isZero();
        assertThat(result.getList()).hasSize(1);
        assertThat(result.getTotal()).isEqualTo(expected);
    }

    @Test
    void overviewTrendAndTopUsersDescribeTheSameImageAccesses() {
        insert(LocalDateTime.of(2026, 1, 27, 12, 0));
        wiring.after = "getImageAuditOverview";
        var result = controller.getImageAuditAnalytics(null, wiring.marker, null, null, null, null, null).getData();
        assertThat(wiring.after).isNull();
        assertThat(logs.getLogCountByClientIp(wiring.marker)).isZero();
        assertThat(result.getTotalAccesses()).isOne();
        assertThat(result.getTrend()).singleElement().satisfies(day -> assertThat(day.getCount()).isOne());
        assertThat(result.getTopUsers()).singleElement().satisfies(user -> assertThat(user.getCount()).isOne());
    }

    private PageResult<Log> search(int page, LocalDateTime time, Long id) {
        return controller.searchLogs(page, 1, null, wiring.marker, null, null,
                null, null, null, null, time, id).getData();
    }

    @Test
    void sameTimeRowsUseDescendingIdsAndPastTheLastPageKeepsTheMatchedTotal() {
        var time = LocalDateTime.of(2026, 1, 27, 12, 0);
        long first = insert(time);
        long second = insert(time);
        String key = wiring.marker;
        for (int page = 1; page <= 2; page++) {
            var byIp = controller.getLogsByClientIp(key, page, 1).getData();
            var byUri = controller.getLogsByRequestUri("/" + key, page, 1).getData();
            var byAction = controller.searchImageAuditLogs(
                    page, 1, null, key, null, "LIST", null, null, null).getData();
            for (var result : java.util.List.of(byIp, byUri, byAction)) {
                assertThat(result.getTotal()).isEqualTo(2);
                assertThat(result.getList()).extracting(Log::getId).containsExactly(page == 1 ? second : first);
            }
        }
        var empty = controller.searchImageAuditLogs(3, 1, null, key, null, "LIST", null, null, null).getData();
        assertThat(empty.getList()).isEmpty();
        assertThat(empty.getTotal()).isEqualTo(2);
    }

    @Test
    void cursorRoundTripsBothMicrosecondsAndIdsAcrossPages() {
        var time = LocalDateTime.of(2026, 1, 27, 12, 0, 0, 123456000);
        long oldest = insert(time.minusNanos(1000));
        long middle = insert(time);
        long latest = insert(time);
        var first = search(1, null, null);
        assertThat(first.getNextCursorId()).isEqualTo(latest);
        assertThat(LocalDateTime.parse(first.getNextCursorAccessTime())).isEqualTo(time);
        var second = search(2, LocalDateTime.parse(first.getNextCursorAccessTime()), first.getNextCursorId());
        assertThat(second.getNextCursorId()).isEqualTo(middle);
        var third = search(3, LocalDateTime.parse(second.getNextCursorAccessTime()), second.getNextCursorId());
        assertThat(third.getList()).extracting(Log::getId).containsExactly(oldest);
        assertThat(third.getNextCursorId()).isNull();
        assertThat(third.getNextCursorAccessTime()).isNull();
    }

    @Test
    void legacyRowsWithoutTimeRemainAvailableByPageNumberWithoutInventingACursor() {
        long dated = insert(LocalDateTime.of(2026, 1, 27, 12, 0));
        long unknown = insert(null);
        var first = search(1, null, null);
        assertThat(first.getList()).extracting(Log::getId).containsExactly(unknown);
        assertThat(first.getTotal()).isEqualTo(2L);
        assertThat(first.getNextCursorId()).isNull();
        assertThat(first.getNextCursorAccessTime()).isNull();
        assertThat(search(2, null, null).getList()).extracting(Log::getId).containsExactly(dated);
    }
}
