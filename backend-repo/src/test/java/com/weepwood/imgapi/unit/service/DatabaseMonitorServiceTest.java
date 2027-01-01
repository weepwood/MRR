package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.service.DatabaseMonitorService;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;

import javax.sql.DataSource;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DatabaseMonitorServiceTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DatabaseMonitorService service = new DatabaseMonitorService(jdbc, mock(DataSource.class));

    @ParameterizedTest
    @ValueSource(strings = {"notStarted", "unavailable", "partial", "closed"})
    void incompletePoolMetricsAreUnavailableInsteadOfPartlyValid(String state) {
        var dataSource = mock(HikariDataSource.class);
        when(dataSource.getMaximumPoolSize()).thenReturn(12);
        var pool = mock(HikariPoolMXBean.class);
        if ("unavailable".equals(state)) {
            when(dataSource.getHikariPoolMXBean()).thenThrow(new IllegalStateException("synthetic"));
        } else if (!"notStarted".equals(state)) {
            when(dataSource.getHikariPoolMXBean()).thenReturn(pool);
            when(pool.getActiveConnections()).thenReturn(3);
            if ("partial".equals(state)) {
                when(pool.getIdleConnections()).thenThrow(new IllegalStateException("synthetic"));
            } else {
                when(dataSource.isClosed()).thenReturn(true);
            }
        }
        var result = new DatabaseMonitorService(jdbc, dataSource).getOverview();
        var metrics = (Map<?, ?>) result.get("hikari");
        assertThat(metrics.get("available")).isEqualTo(false);
        for (String key : List.of("active", "idle", "total", "pending")) {
            assertThat(metrics.containsKey(key)).as(key).isFalse();
        }
    }

    @Test
    void completePoolSnapshotRetainsRealZeroValues() {
        var dataSource = mock(HikariDataSource.class);
        var pool = mock(HikariPoolMXBean.class);
        when(dataSource.getHikariPoolMXBean()).thenReturn(pool);
        when(dataSource.getMaximumPoolSize()).thenReturn(12);
        when(dataSource.getMinimumIdle()).thenReturn(4);
        when(pool.getIdleConnections()).thenReturn(4);
        when(pool.getTotalConnections()).thenReturn(4);
        assertThat(new DatabaseMonitorService(jdbc, dataSource).getOverview().get("hikari"))
                .isEqualTo(Map.of("available", true, "active", 0, "idle", 4, "total", 4, "pending", 0,
                        "maximum_pool_size", 12, "minimum_idle", 4));
        assertThat(service.getOverview().get("hikari")).isEqualTo(Map.of("available", false));
    }

    @Test
    void boundedProjectionNeverReturnsRawQueryText() throws Exception {
        PreparedStatement statement = mock(PreparedStatement.class);
        when(jdbc.query(anyString(), any(PreparedStatementSetter.class),
                org.mockito.ArgumentMatchers.<RowMapper<Map<String, Object>>>any())).thenAnswer(call -> {
            String sql = call.getArgument(0);
            assertThat(sql).contains("queryid::text AS query_id", "'[SQL 已隐藏]' AS query_template",
                    "ORDER BY total_exec_time DESC", "LIMIT ?")
                    .doesNotContain("REGEXP_REPLACE(query", "LEFT(query");
            call.<PreparedStatementSetter>getArgument(1).setValues(statement);
            return List.of(Map.of("query_id", "123", "query_template", "[SQL 已隐藏]", "calls", 3L));
        });
        assertThat(service.getSlowQueries(1000)).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("query_template", "[SQL 已隐藏]"));
        verify(statement).setInt(1, 100);
        verify(statement).setQueryTimeout(3);
    }

    @Test
    void emptySuccessfulCollectionRemainsEmpty() {
        when(jdbc.query(anyString(), any(PreparedStatementSetter.class),
                org.mockito.ArgumentMatchers.<RowMapper<Map<String, Object>>>any())).thenReturn(List.of());
        assertThat(service.getSlowQueries(20)).isEmpty();
    }

    @Test
    void collectionFailureIsNotAnEmptySuccessOrRawException() {
        when(jdbc.query(anyString(), any(PreparedStatementSetter.class),
                org.mockito.ArgumentMatchers.<RowMapper<Map<String, Object>>>any()))
                .thenThrow(new QueryTimeoutException("synthetic-private-detail"));
        assertThatThrownBy(() -> service.getSlowQueries(20))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(503);
                    assertThat(e.getReasonCode()).isEqualTo("SLOW_QUERY_STATS_UNAVAILABLE");
                    assertThat(e.getMessage()).doesNotContain("synthetic-private-detail");
                });
    }
}
