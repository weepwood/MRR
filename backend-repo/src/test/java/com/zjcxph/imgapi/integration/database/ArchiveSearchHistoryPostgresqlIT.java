package com.zjcxph.imgapi.integration.database;

import com.zjcxph.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.zjcxph.imgapi.mapper.ArchiveSearchHistoryMapper;
import com.zjcxph.imgapi.service.ArchiveSearchHistoryService;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.HashSet;
import static org.assertj.core.api.Assertions.assertThat;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ArchiveSearchHistoryPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired ArchiveSearchHistoryMapper mapper;

    @Test void cursorIsBoundedStableAndOwnerScopedEvenAtIdenticalTimestamps() {
        jdbc.update("""
            INSERT INTO mr_archive_search_history(user_id,bah,success,searched_at,query_count)
            SELECT 870001, 'SYNTHETIC-' || CASE WHEN n <= 150 THEN 'REPEAT' ELSE n::text END,
                   true, TIMESTAMP '2026-12-01 12:00:00.123456', 1
            FROM generate_series(1,249) n
            """);
        jdbc.update("INSERT INTO mr_archive_search_history(user_id,bah,success,searched_at) VALUES (870002,'SYNTHETIC-OTHER',true,TIMESTAMP '2026-12-01 12:00:00.123456')");
        var service = new ArchiveSearchHistoryService(mapper);
        var first = service.listPage(870001L, 100, null, null);
        assertThat(first).hasSize(100).allMatch(row -> row.getUserId() == 870001L);
        var last = first.getLast();
        var second = service.listPage(870001L, 100, last.getSearchedAt(), last.getId());
        assertThat(second).hasSize(100).allMatch(row -> row.getId() < last.getId());
        var end = second.getLast();
        var third = service.listPage(870001L, 100, end.getSearchedAt(), end.getId());
        assertThat(third).hasSize(49);
        var ids = new HashSet<Long>();
        java.util.stream.Stream.of(first, second, third).flatMap(java.util.Collection::stream).forEach(row -> {
            assertThat(row.getUserId()).isEqualTo(870001L);
            assertThat(ids.add(row.getId())).isTrue();
        });
        assertThat(ids).hasSize(249);
        assertThat(service.listPage(870002L, 100, null, null)).hasSize(1);
        var finalRow = third.getLast();
        assertThat(service.listPage(870001L, 100, finalRow.getSearchedAt(), finalRow.getId())).isEmpty();
        assertThat(mapper.findByUserId(870001L)).hasSize(249);
    }
}
