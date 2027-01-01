package com.weepwood.imgapi.mapper;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * OcrMapper 批量写入明细的真实 SQL 验证（H2 PostgreSQL 模式）。
 * 重点覆盖 {@code insertItems} 的 {@code <foreach>} 批量 INSERT…SELECT 语句。
 */
@MybatisTest
@TestPropertySource(properties = {
        "mybatis.configuration.map-underscore-to-camel-case=true",
        "spring.flyway.enabled=false"
})
@Sql("classpath:schema-ocr-itest.sql")
@DisplayName("OcrMapper 批量写入集成测试 (H2)")
class OcrMapperIntegrationTest {

    @Autowired
    private OcrMapper ocrMapper;
    @Autowired
    private JdbcTemplate jdbc;

    private record Item(int scanId, int originalType, long originalTypeVersion) {
    }

    private void insertScan(int id, int btype, long typeVersion) {
        jdbc.update("INSERT INTO app.mr_scan(id, btype, type_version) VALUES (?, ?, ?)", id, btype, typeVersion);
    }

    private List<Item> itemsOf(String jobId) {
        return jdbc.query(
                "SELECT scan_id, original_type, original_type_version FROM app.mr_smart_classification_job_item "
                        + "WHERE job_id=? ORDER BY scan_id",
                (rs, rowNum) -> new Item(
                        rs.getInt("scan_id"),
                        rs.getInt("original_type"),
                        rs.getLong("original_type_version")),
                jobId);
    }

    @Test
    @DisplayName("insertItems — 一条语句写入整批明细，类型与版本取自 mr_scan")
    void insertItemsWritesWholeBatch() {
        insertScan(11, 2, 3L);
        insertScan(12, 5, 0L);
        insertScan(13, 7, 9L);
        insertScan(99, 1, 1L);

        ocrMapper.insertItems("job-1", List.of(11, 12, 13));

        assertThat(itemsOf("job-1")).containsExactly(
                new Item(11, 2, 3L),
                new Item(12, 5, 0L),
                new Item(13, 7, 9L));
    }

    @Test
    @DisplayName("insertItems — 不存在的扫描 ID 被忽略，不会产生多余明细")
    void insertItemsIgnoresUnknownScans() {
        insertScan(21, 4, 2L);

        ocrMapper.insertItems("job-2", List.of(21, 404));

        assertThat(itemsOf("job-2")).containsExactly(new Item(21, 4, 2L));
    }

    @Test
    @DisplayName("insertItems — 单元素批次同样可用")
    void insertItemsSupportsSingleElement() {
        insertScan(41, 8, 5L);

        ocrMapper.insertItems("job-4", List.of(41));

        assertThat(itemsOf("job-4")).containsExactly(new Item(41, 8, 5L));
    }

    @Test
    @DisplayName("insertItem — 单条写入保持原有行为")
    void insertItemStillWorks() {
        insertScan(31, 6, 4L);

        ocrMapper.insertItem("job-3", 31);

        assertThat(itemsOf("job-3")).containsExactly(new Item(31, 6, 4L));
    }
}
