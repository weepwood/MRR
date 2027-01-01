package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.controller.ScanController;
import com.weepwood.imgapi.dto.req.ScanRequest;
import com.weepwood.imgapi.dto.resp.CursorPageResult;
import com.weepwood.imgapi.dto.resp.PageResult;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.service.ArchiveExportService;
import com.weepwood.imgapi.service.ScanService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("ScanController 扫描控制器测试")
class ScanControllerTest {

    @Mock
    private ScanService scanService;

    @Mock
    private ArchiveExportService archiveExportService;

    @InjectMocks
    private ScanController scanController;

    private Scan mockScan;
    private ScanRequest validRequest;

    @BeforeEach
    void setUp() {
        mockScan = new Scan();
        mockScan.setId(1);
        mockScan.setBah("00789508");
        mockScan.setBrxh("605746");
        mockScan.setFilename("test.jpg");
        mockScan.setBtype(1);
        mockScan.setPages(2);

        validRequest = new ScanRequest();
        validRequest.setBah("00789508");
        validRequest.setBrxh("605746");
        validRequest.setFilename("new.jpg");
        validRequest.setBtype(2);
        validRequest.setPages(1);
    }

    @Test
    @DisplayName("GET findAll — 兼容接口固定请求 1000 条上限")
    void findAll() {
        when(scanService.findAll(1000)).thenReturn(List.of(mockScan));

        Result<List<Scan>> result = scanController.findAll();

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).hasSize(1);
    }

    @Test
    @DisplayName("GET cursor — 返回游标分页")
    void findAfterId() {
        CursorPageResult<Scan> page = CursorPageResult.of(List.of(mockScan), 1L, true, 100);
        when(scanService.findAfterId(0, 100)).thenReturn(page);

        Result<CursorPageResult<Scan>> result = scanController.findAfterId(0, 100);

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData().getNextCursorId()).isEqualTo(1L);
    }

    @Test
    void findById_found() {
        when(scanService.findById(1)).thenReturn(mockScan);
        Result<Scan> result = scanController.findById(1);
        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData().getBah()).isEqualTo("00789508");
    }

    @Test
    void findById_notFound() {
        when(scanService.findById(999)).thenReturn(null);
        Result<Scan> result = scanController.findById(999);
        assertThat(result.getCode()).isEqualTo(400);
        assertThat(result.getMessage()).contains("未找到");
    }

    @Test
    void creationLogOmitsMedicalIdentifiers() {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(ScanController.class);
        var events = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try {
            validRequest.setBah("synthetic-private-bah");
            when(scanService.create(any())).thenReturn(mockScan);
            assertThat(scanController.create(validRequest).getData()).isSameAs(mockScan);
            assertThat(events.list).noneMatch(event -> event.getFormattedMessage().contains("synthetic-private-bah"));
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }

    @Test
    void create_success() {
        when(scanService.create(any())).thenReturn(mockScan);
        Result<Scan> result = scanController.create(validRequest);
        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).isNotNull();
    }

    @Test
    void create_fail() {
        when(scanService.create(any())).thenReturn(null);
        Result<Scan> result = scanController.create(validRequest);
        assertThat(result.getCode()).isEqualTo(400);
        assertThat(result.getMessage()).contains("失败");
    }

    @Test
    void deleteById_success() {
        when(scanService.softDeleteById(1)).thenReturn(true);
        Result<String> result = scanController.deleteById(1);
        assertThat(result.getCode()).isEqualTo(200);
    }

    @Test
    void deleteById_notFound() {
        when(scanService.softDeleteById(999)).thenReturn(false);
        Result<String> result = scanController.deleteById(999);
        assertThat(result.getCode()).isEqualTo(400);
        assertThat(result.getMessage()).contains("不存在");
    }

    @Test
    void deleteById_nullId() {
        Result<String> result = scanController.deleteById(null);
        assertThat(result.getCode()).isEqualTo(400);
        assertThat(result.getMessage()).contains("不能为空");
    }

    @Test
    void update_success() {
        when(scanService.update(any())).thenReturn(mockScan);
        Result<Scan> result = scanController.update(1, validRequest);
        assertThat(result.getCode()).isEqualTo(200);
    }

    @Test
    void update_fail() {
        when(scanService.update(any())).thenReturn(null);
        Result<Scan> result = scanController.update(999, validRequest);
        assertThat(result.getCode()).isEqualTo(400);
    }

    @Test
    void findByBah() {
        when(scanService.findByBah("00789508")).thenReturn(List.of(mockScan));
        Result<List<Scan>> result = scanController.findByBah("00789508");
        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).hasSize(1);
    }

    @Test
    void findByBah_empty() {
        Result<List<Scan>> result = scanController.findByBah("");
        assertThat(result.getCode()).isEqualTo(400);
    }

    @Test
    void findByBrxh() {
        when(scanService.findByBrxh("605746")).thenReturn(List.of(mockScan));
        Result<List<Scan>> result = scanController.findByBrxh("605746");
        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).hasSize(1);
    }

    @Test
    void findAllWithPagination() {
        when(scanService.findAllWithPagination(eq(1), eq(10))).thenReturn(List.of(mockScan));

        Result<PageResult<Scan>> result = scanController.findAllWithPagination(1, 10);

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData().getList()).hasSize(1);
        assertThat(result.getData().getTotal()).isEqualTo(1);
        verify(scanService, never()).countByCondition(any());
    }

    @Test
    void emptyFirstPageHasExactZeroWithoutCounting() {
        when(scanService.findByConditionWithPagination(validRequest, 1, 20)).thenReturn(List.of());
        var result = scanController.findByConditionWithPagination(1, 20, validRequest).getData();
        assertThat(result.getTotal()).isZero();
        assertThat(result.getTotalPages()).isZero();
        verify(scanService, never()).countByCondition(any());
    }

    @Test
    void shortFirstFilteredPageDerivesExactTotalWithoutCounting() {
        when(scanService.findByConditionWithPagination(validRequest, 1, 20)).thenReturn(List.of(mockScan));
        var result = scanController.findByConditionWithPagination(1, 20, validRequest).getData();
        assertThat(result.getTotal()).isEqualTo(1L);
        assertThat(result.hasNext()).isFalse();
        verify(scanService, never()).countByCondition(any());
    }

    @Test
    void fullFirstPageStillCountsToDistinguishMoreResults() {
        when(scanService.findAllWithPagination(1, 1)).thenReturn(List.of(mockScan));
        when(scanService.countByCondition(any())).thenReturn(500L);
        var result = scanController.findAllWithPagination(1, 1).getData();
        assertThat(result.getTotal()).isEqualTo(500L);
        assertThat(result.hasNext()).isTrue();
        verify(scanService).countByCondition(any());
    }

    @Test
    void nonemptyShortLaterUnfilteredPageDerivesTotalWithoutCounting() {
        when(scanService.findAllWithPagination(3, 10)).thenReturn(List.of(mockScan));
        var result = scanController.findAllWithPagination(3, 10).getData();
        assertThat(result.getTotal()).isEqualTo(21L);
        assertThat(result.getTotalPages()).isEqualTo(3);
        assertThat(result.hasNext()).isFalse();
        verify(scanService, never()).countByCondition(any());
    }

    @Test
    void nonemptyShortLaterFilteredPageDerivesTotalWithoutCounting() {
        when(scanService.findByConditionWithPagination(validRequest, 4, 20)).thenReturn(List.of(mockScan));
        var result = scanController.findByConditionWithPagination(4, 20, validRequest).getData();
        assertThat(result.getTotal()).isEqualTo(61L);
        assertThat(result.getTotalPages()).isEqualTo(4);
        assertThat(result.hasNext()).isFalse();
        verify(scanService, never()).countByCondition(any());
    }

    @Test
    void fullLaterPageStillCounts() {
        when(scanService.findByConditionWithPagination(validRequest, 2, 1)).thenReturn(List.of(mockScan));
        when(scanService.countByCondition(validRequest)).thenReturn(50L);
        var result = scanController.findByConditionWithPagination(2, 1, validRequest).getData();
        assertThat(result.getTotal()).isEqualTo(50L);
        assertThat(result.hasNext()).isTrue();
        verify(scanService).countByCondition(validRequest);
    }

    @Test
    void rejectsOffsetsBeyondMapperIntegerRangeBeforeDatabaseAccess() {
        assertThatThrownBy(() -> scanController.findAllWithPagination(4_294_969, 1000))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("分页");
        assertThatThrownBy(() -> scanController.findByConditionWithPagination(Integer.MAX_VALUE, 1000, validRequest))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("分页");
        verifyNoInteractions(scanService);
    }

    @Test
    void emptyLaterPageStillCountsInsteadOfInventingTotal() {
        when(scanService.findByConditionWithPagination(validRequest, 5, 20)).thenReturn(List.of());
        when(scanService.countByCondition(validRequest)).thenReturn(13L);
        var result = scanController.findByConditionWithPagination(5, 20, validRequest).getData();
        assertThat(result.getTotal()).isEqualTo(13L);
        assertThat(result.getTotalPages()).isEqualTo(1);
        verify(scanService).countByCondition(validRequest);
    }

    @Test
    @DisplayName("POST condition — 兼容接口固定请求 1000 条上限")
    void findByCondition() {
        when(scanService.findByCondition(any(), eq(1000))).thenReturn(List.of(mockScan));

        Result<List<Scan>> result = scanController.findByCondition(validRequest);

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).hasSize(1);
    }
}
