package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.dto.resp.BAHStatisticsDTO;
import com.weepwood.imgapi.dto.resp.DateStatisticsDTO;
import com.weepwood.imgapi.entity.Statistics;
import com.weepwood.imgapi.mapper.StatisticsMapper;
import com.weepwood.imgapi.service.impl.StatisticsServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("StatisticsServiceImpl 统计服务测试")
class StatisticsServiceImplTest {

    @Mock
    private StatisticsMapper statisticsMapper;

    @InjectMocks
    private StatisticsServiceImpl statisticsService;

    private Statistics mockStat;

    @BeforeEach
    void setUp() {
        mockStat = new Statistics();
        mockStat.setBah("00789508");
        mockStat.setType("CT");
        mockStat.setPages(10);
    }

    @Nested
    @DisplayName("查询方法")
    class QueryTests {

        @Test
        @DisplayName("条件分页拒绝非法页码")
        void invalidPage() {
            assertThatThrownBy(() -> statisticsService.findWithConditionAndPagination(0, 10, null, null, null, null, null, null, "date", "desc"))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("findByBah — 按病案号查询")
        void findByBah() {
            when(statisticsMapper.findByBah("00789508", "789508")).thenReturn(List.of(mockStat));
            assertThat(statisticsService.findByBah("00789508")).hasSize(1);
        }

        @Test
        @DisplayName("findByDate — 按日期查询")
        void findByDate() {
            when(statisticsMapper.findByDate("2026-01-01")).thenReturn(List.of(mockStat));
            assertThat(statisticsService.findByDate("2026-01-01")).hasSize(1);
        }
    }

    @Nested
    @DisplayName("聚合统计")
    class AggregationTests {

        @Test
        @DisplayName("getBAHStatistics — 返回BAH统计列表")
        void getBAHStatistics() {
            BAHStatisticsDTO dto = new BAHStatisticsDTO();
            dto.setBah("00789508");
            when(statisticsMapper.getBAHStatistics()).thenReturn(List.of(dto));
            assertThat(statisticsService.getBAHStatistics()).hasSize(1);
        }

        @Test
        @DisplayName("getDateStatistics — 返回日期统计列表")
        void getDateStatistics() {
            DateStatisticsDTO dto = new DateStatisticsDTO();
            dto.setDate("2026-01-01");
            when(statisticsMapper.getDateStatistics()).thenReturn(List.of(dto));
            assertThat(statisticsService.getDateStatistics()).hasSize(1);
        }

        @Test
        @DisplayName("getTotalStatistics — 返回总量统计Map")
        void getTotalStatistics() {
            Map<String, Object> totals = Map.of("totalRecords", 100L, "totalPages", 240L, "uniqueBAHCount", 50L);
            when(statisticsMapper.getTotalStatistics()).thenReturn(totals);
            assertThat(statisticsService.getTotalStatistics()).isEqualTo(totals);
        }

        @Test
        @DisplayName("getTypeStatistics — 返回类型统计")
        void getTypeStatistics() {
            when(statisticsMapper.getTypeStatistics()).thenReturn(List.of(Map.of("type", "CT", "count", 30)));
            assertThat(statisticsService.getTypeStatistics()).hasSize(1);
        }
    }

    @Nested
    @DisplayName("条件查询")
    class ConditionQueryTests {

        @Test
        @DisplayName("findWithConditionAndPagination — 多条件分页查询")
        void findWithConditionAndPagination() {
            when(statisticsMapper.findWithConditionAndPagination(0, 10, "007", null, null, "CT", "2026-01-01", "2026-01-31", "date", "desc"))
                    .thenReturn(List.of(mockStat));
            var result = statisticsService.findWithConditionAndPagination(1, 10, "007", null, null, "CT", "2026-01-01", "2026-01-31", "date", "desc");
            assertThat(result).hasSize(1);
        }

        @Test
        @DisplayName("findWithConditionAndPagination — 含 bah/sjh 条件")
        void findWithConditionAndPagination_withBahAndSjh() {
            when(statisticsMapper.findWithConditionAndPagination(0, 10, null, "78", "SJH001", null, null, null, "date", "desc"))
                    .thenReturn(List.of(mockStat));
            var result = statisticsService.findWithConditionAndPagination(1, 10, null, "0078", "SJH001", null, null, null, "date", "desc");
            assertThat(result).hasSize(1);
        }

        @Test
        @DisplayName("findWithConditionForExport — 允许额外读取一条用于判断导出超限")
        void findWithConditionForExport() {
            when(statisticsMapper.findWithConditionAndPagination(
                    0, 100_001, "007", null, null, "CT", "2026-01-01", "2026-12-31", "date", "asc"))
                    .thenReturn(List.of(mockStat));

            var result = statisticsService.findWithConditionForExport(
                    100_001, "007", null, null, "CT", "2026-01-01", "2026-12-31");

            assertThat(result).containsExactly(mockStat);
            verify(statisticsMapper).findWithConditionAndPagination(
                    0, 100_001, "007", null, null, "CT", "2026-01-01", "2026-12-31", "date", "asc");
        }

        @Test
        @DisplayName("findWithConditionForExport — 超过允许读取的行数时抛异常")
        void findWithConditionForExport_invalidLimit() {
            assertThatThrownBy(() -> statisticsService.findWithConditionForExport(
                    100_002, null, null, null, null, null, null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("导出读取条数必须在1-100001之间");
        }

        @Test
        void exportPreflightUsesOneExtraRow() {
            when(statisticsMapper.getExportCount("term", "1234", "5678", "CT", null, null, 100001))
                    .thenReturn(100001L);
            assertThat(statisticsService.getExportCount("term", "00001234", "5678", "CT", null, null))
                    .isEqualTo(100001L);
        }

        @Test
        @DisplayName("满页明细和精确计数使用相同的条件及规范化编号")
        void pageUsesTheSameNormalizedFiltersForCounting() {
            when(statisticsMapper.findWithConditionAndPagination(
                    0, 1, "007", "78", "9001", "CT", "2026-01-01", "2026-01-31", "pages", "asc"))
                    .thenReturn(List.of(mockStat));
            when(statisticsMapper.getTotalCountByCondition("007", "78", "9001", "CT", "2026-01-01", "2026-01-31"))
                    .thenReturn(5L);
            var result = statisticsService.getPageSnapshot(
                    1, 1, "007", "0078", "009001", "CT", "2026-01-01", "2026-01-31", "pages", "asc");
            assertThat(result.getList()).containsExactly(mockStat);
            assertThat(result.getTotal()).isEqualTo(5L);
        }

        @Test
        @DisplayName("getTotalCountByCondition — 条件总数")
        void getTotalCountByCondition() {
            when(statisticsMapper.getTotalCountByCondition("007", null, null, "CT", null, null)).thenReturn(5L);
            assertThat(statisticsService.getTotalCountByCondition("007", null, null, "CT", null, null)).isEqualTo(5L);
        }

        @Test
        @DisplayName("getDateStatisticsByCondition — 条件日期统计")
        void getDateStatisticsByCondition() {
            DateStatisticsDTO dto = new DateStatisticsDTO();
            dto.setDate("2026-01-01");
            when(statisticsMapper.getDateStatisticsByCondition("2026-01-01", "2026-01-31", "CT")).thenReturn(List.of(dto));
            assertThat(statisticsService.getDateStatisticsByCondition("2026-01-01", "2026-01-31", "CT")).hasSize(1);
        }
    }
}
