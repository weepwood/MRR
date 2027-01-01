package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.controller.StatisticsController;
import com.weepwood.imgapi.dto.resp.BAHStatisticsDTO;
import com.weepwood.imgapi.dto.resp.DateStatisticsDTO;
import com.weepwood.imgapi.dto.resp.PageResult;
import com.weepwood.imgapi.entity.Statistics;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.StatisticsMapper;
import com.weepwood.imgapi.service.StatisticsService;
import com.weepwood.imgapi.service.impl.StatisticsServiceImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("StatisticsController 统计控制器测试")
class StatisticsControllerTest {

    @Mock
    private StatisticsService statisticsService;

    @InjectMocks
    private StatisticsController controller;

    @Nested
    @DisplayName("getAllStatistics")
    class GetAllStatistics {
        private final StatisticsMapper mapper = mock(StatisticsMapper.class);
        private final StatisticsController pagedController = new StatisticsController(new StatisticsServiceImpl(mapper));

        @Test
        @DisplayName("page<1 抛异常")
        void invalidPage() {
            assertThatThrownBy(() -> pagedController.getAllStatistics(0, 10, null, null, null, null, null, null, null, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("空白参数规范化为null，sortBy默认date")
        void blankParamsAndDefaults() {
            when(mapper.findWithConditionAndPagination(anyInt(), anyInt(), any(), any(), any(), any(), any(), any(), any(), any()))
                    .thenReturn(List.of());

            Result<PageResult<Statistics>> r = pagedController.getAllStatistics(1, 20, "  ", "", "  \t", null, null, null, "", "  ");

            assertThat(r.getData().getTotal()).isZero();
            verify(mapper, never()).getTotalCountByCondition(any(), any(), any(), any(), any(), any());
            assertThat(r.getCode()).isEqualTo(200);
            verify(mapper).findWithConditionAndPagination(
                    eq(0), eq(20), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq("date"), eq("desc"));
        }

        @Test
        void partialDeepPageUsesOffsetAndReturnedRows() {
            when(mapper.findWithConditionAndPagination(eq(50000), eq(100), any(), any(), any(), any(), any(), any(), any(), any()))
                    .thenReturn(List.of(new Statistics(), new Statistics()));
            var result = pagedController.getAllStatistics(501, 100, "synthetic", null, null, null, null, null, null, null).getData();
            assertThat(result.getTotal()).isEqualTo(50002L);
            assertThat(result.getTotalPages()).isEqualTo(501);
            verify(mapper, never()).getTotalCountByCondition(any(), any(), any(), any(), any(), any());
        }

        @Test
        void fullAndOutOfRangePagesStillNeedExactFilteredCount() {
            when(mapper.findWithConditionAndPagination(anyInt(), eq(1), any(), any(), any(), any(), any(), any(), any(), any()))
                    .thenReturn(List.of(new Statistics()), List.of());
            when(mapper.getTotalCountByCondition("term", null, null, "T", null, null)).thenReturn(7L);
            for (int page : new int[]{1, 9}) {
                var result = pagedController.getAllStatistics(page, 1, " term ", null, null, "T", null, null, null, null);
                assertThat(result.getData().getTotal()).isEqualTo(7L);
            }
            verify(mapper, org.mockito.Mockito.times(2)).getTotalCountByCondition("term", null, null, "T", null, null);
        }

        @Test
        @DisplayName("传递非空 bah 和 sjh")
        void nonEmptyBahAndSjh() {
            when(mapper.findWithConditionAndPagination(anyInt(), anyInt(), any(), any(), any(), any(), any(), any(), any(), any()))
                    .thenReturn(List.of());

            pagedController.getAllStatistics(1, 20, null, "0078", "SJH001", null, null, null, null, null);

            verify(mapper).findWithConditionAndPagination(
                    eq(0), eq(20), isNull(), eq("78"), eq("SJH001"), isNull(), isNull(), isNull(), eq("date"), eq("desc"));
        }
    }

    @Test
    void statisticsQueryLogsKeepPagingButOmitSearchValues() {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(StatisticsController.class);
        var events = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try {
            var mapper = mock(StatisticsMapper.class);
            var endpoint = new StatisticsController(new StatisticsServiceImpl(mapper));
            String key = "synthetic-private";
            var date = java.time.LocalDate.of(2031, 5, 9);
            assertThat(endpoint.getAllStatistics(1, 20, key, key + "-bah", key + "-shelf", key + "-type",
                    date.toString(), null, key + "-sort", key + "-order").getData().getList()).isEmpty();
            assertThat(endpoint.getStatisticsByBah(key + "-bah").getCode()).isEqualTo(200);
            assertThat(endpoint.getStatisticsByDate(date.toString()).getCode()).isEqualTo(200);
            assertThat(endpoint.getDateStatisticsByCondition(date, date, key + "-type").getCode()).isEqualTo(200);
            assertThat(events.list).anyMatch(event -> event.getFormattedMessage().contains("page=1, size=20"));
            assertThat(events.list).allSatisfy(event -> {
                assertThat(event.getFormattedMessage()).doesNotContain(key, date.toString());
                assertThat(java.util.Arrays.toString(event.getArgumentArray())).doesNotContain(key, date.toString());
            });
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }

    @Nested
    @DisplayName("getStatisticsByBah")
    class GetStatisticsByBah {

        @Test
        @DisplayName("bah 为空返回 fail")
        void emptyBah() {
            Result<List<Statistics>> r = controller.getStatisticsByBah("");
            assertThat(r.getCode()).isEqualTo(400);
        }

        @Test
        @DisplayName("合法查询返回 success")
        void validBah() {
            when(statisticsService.findByBah("00789508")).thenReturn(List.of());
            Result<List<Statistics>> r = controller.getStatisticsByBah("00789508");
            assertThat(r.getCode()).isEqualTo(200);
        }
    }

    @Nested
    @DisplayName("getStatisticsByDate")
    class GetStatisticsByDate {

        @Test
        @DisplayName("date 为空返回 fail")
        void emptyDate() {
            Result<List<Statistics>> r = controller.getStatisticsByDate("");
            assertThat(r.getCode()).isEqualTo(400);
        }
    }

    @Nested
    @DisplayName("exportCsv")
    class ExportCsv {

        @Test
        @DisplayName("使用专用导出查询并写入带 BOM 的 CSV")
        void exportCsvUsesDedicatedQuery() throws Exception {
            Statistics item = new Statistics();
            item.setBah("00001234");
            item.setPatientId("1234567890123456");
            item.setInpatientDepartment("\tward");
            item.setDischargeDate("\rward");
            item.setCid("-1+2");
            item.setOpenerNo("@SUM(1,2)");
            item.setPatientName("张三");
            item.setDate("2026-01-02");
            item.setPages(3);
            when(statisticsService.getExportCount(
                    eq("张三"), isNull(), isNull(), eq("01-病案首页"),
                    eq("2026-01-01"), eq("2026-12-31"))).thenReturn(1L);
            when(statisticsService.findWithConditionForExport(
                    eq(100001), eq("张三"), isNull(), isNull(), eq("01-病案首页"),
                    eq("2026-01-01"), eq("2026-12-31")))
                    .thenReturn(List.of(item));
            MockHttpServletResponse response = new MockHttpServletResponse();

            controller.exportCsv(" 张三 ", null, null, "01-病案首页",
                    "2026-01-01", "2026-12-31", response);

            verify(statisticsService).findWithConditionForExport(
                    100001, "张三", null, null, "01-病案首页", "2026-01-01", "2026-12-31");
            assertThat(response.getContentType()).startsWith("text/csv");
            assertThat(response.getHeader("Cache-Control")).isEqualTo("private, no-store");
            assertThat(response.getContentAsString(StandardCharsets.UTF_8))
                    .startsWith("\uFEFF病案号,")
                    .contains("'00001234,张三")
                    .contains("'1234567890123456")
                    .contains("'\tward")
                    .contains("\"'\rward\"")
                    .contains("'-1+2")
                    .contains("\"'@SUM(1,2)\"")
                    .contains("2026-01-02")
                    .contains(",3,");
        }
    }

    @Test
    void exportRejectsMissingPreflightBeforeReadingRows() {
        when(statisticsService.getExportCount(null, null, null, null, null, null)).thenReturn(null);
        var response = new MockHttpServletResponse();
        assertThatThrownBy(() -> controller.exportCsv(null, null, null, null, null, null, response))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(503));
        verify(statisticsService, never()).findWithConditionForExport(
                anyInt(), any(), any(), any(), any(), any(), any());
        assertThat(response.getContentAsByteArray()).isEmpty();
    }

    @Test
    void exportRejectsMissingRowsAfterPreflightBeforeWritingHeaders() {
        when(statisticsService.getExportCount(null, null, null, null, null, null)).thenReturn(2L);
        when(statisticsService.findWithConditionForExport(100001, null, null, null, null, null, null))
                .thenReturn(List.of(new Statistics()));
        var response = new MockHttpServletResponse();
        assertThatThrownBy(() -> controller.exportCsv(null, null, null, null, null, null, response))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(409));
        assertThat(response.getHeader("Content-Disposition")).isNull();
        assertThat(response.getContentAsByteArray()).isEmpty();
    }

    @Test
    @DisplayName("统计导出超过上限时拒绝生成截断文件")
    void exportCsvRejectsMoreThanLimit() {
        when(statisticsService.getExportCount(null, null, null, null, null, null))
                .thenReturn(100_001L);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThatThrownBy(() -> controller.exportCsv(null, null, null, null, null, null, response))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(413);
        verify(statisticsService, never()).findWithConditionForExport(
                anyInt(), any(), any(), any(), any(), any(), any());
        assertThat(response.getContentAsByteArray()).isEmpty();
    }

    @Nested
    @DisplayName("透传类方法")
    class Delegation {

        @Test
        @DisplayName("getBAHStatistics — 透传 service")
        void getBAHStatistics() {
            when(statisticsService.getBAHStatistics()).thenReturn(List.of());
            Result<List<BAHStatisticsDTO>> r = controller.getBAHStatistics(null, null);
            assertThat(r.getCode()).isEqualTo(200);
        }

        @Test
        void incompleteOrEmptyPaginationNeverFallsBackToFullSummary() {
            assertThatThrownBy(() -> controller.getBAHStatistics("2", null)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> controller.getBAHStatistics(null, "5")).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> controller.getBAHStatistics("", "")).isInstanceOf(IllegalArgumentException.class);
            verify(statisticsService, never()).getBAHStatistics();
        }

        @Test
        @DisplayName("getDateStatistics — 透传 service")
        void getDateStatistics() {
            when(statisticsService.getDateStatistics()).thenReturn(List.of());
            Result<List<DateStatisticsDTO>> r = controller.getDateStatistics();
            assertThat(r.getCode()).isEqualTo(200);
        }

        @Test
        @DisplayName("getTotalStatistics — 聚合三个统计")
        void getTotalStatistics() {
            var mapper = mock(StatisticsMapper.class);
            var endpoint = new StatisticsController(new StatisticsServiceImpl(mapper));
            when(mapper.getTotalStatistics()).thenReturn(
                    Map.of("totalRecords", 20L, "totalPages", 80L, "uniqueBAHCount", 10L));
            when(mapper.getTypeStatistics()).thenReturn(List.of());

            Result<Map<String, Object>> r = endpoint.getTotalStatistics();

            assertThat(r.getCode()).isEqualTo(200);
            verify(mapper).getTotalStatistics();
            assertThat(r.getData()).containsEntry("uniqueBAHCount", 10L)
                    .containsEntry("total", Map.of("totalRecords", 20L, "totalPages", 80L));
            assertThat(r.getData()).containsKeys("total", "uniqueBAHCount", "byType");
        }

        @Test
        @DisplayName("getDashboardData — 聚合面板数据")
        void getDashboardData() {
            var mapper = mock(StatisticsMapper.class);
            var endpoint = new StatisticsController(new StatisticsServiceImpl(mapper));
            when(mapper.getTotalStatistics()).thenReturn(
                    Map.of("totalRecords", 20L, "totalPages", 80L, "uniqueBAHCount", 5L));
            when(mapper.getDateStatisticsByCondition(anyString(), anyString(), isNull()))
                    .thenReturn(List.of());
            var expected = List.of(new BAHStatisticsDTO("1", 2L, 30L));
            when(mapper.getDashboardBAHStatistics()).thenReturn(expected);
            Result<Map<String, Object>> r = endpoint.getDashboardData();
            verify(mapper, never()).getBAHStatistics();
            verify(mapper).getDashboardBAHStatistics();
            assertThat(r.getData().get("topBAH")).isEqualTo(expected);

            assertThat(r.getCode()).isEqualTo(200);
            verify(mapper).getTotalStatistics();
            assertThat(r.getData()).containsEntry("uniqueBAHCount", 5L)
                    .containsEntry("overview", Map.of("totalRecords", 20L, "totalPages", 80L));
            assertThat(r.getData()).containsKeys("overview", "uniqueBAHCount", "recentTrend", "topBAH");
        }
    }

    @Test
    @DisplayName("导出预检等于上限时，读到额外一条应拒绝截断")
    void exportCsvRejectsRowsAddedAfterCount() {
        when(statisticsService.getExportCount(null, null, null, null, null, null)).thenReturn(100_000L);
        Statistics item = new Statistics();
        when(statisticsService.findWithConditionForExport(
                anyInt(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull()))
                .thenAnswer(invocation -> Collections.nCopies(invocation.getArgument(0), item));
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThatThrownBy(() -> controller.exportCsv(null, null, null, null, null, null, response))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(413);
        assertThat(response.getContentAsByteArray()).isEmpty();
    }

}
