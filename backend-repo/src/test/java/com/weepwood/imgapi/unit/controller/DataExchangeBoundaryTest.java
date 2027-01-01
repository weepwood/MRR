package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.controller.DataExchangeController;
import com.weepwood.imgapi.dto.resp.DataExchangeImportResult;
import com.weepwood.imgapi.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class DataExchangeBoundaryTest {
    private final PatientImportService patients = mock(PatientImportService.class);
    private final StatisticsDataExchangeService statistics = mock(StatisticsDataExchangeService.class);
    private final ArchiveBoxDataExchangeService boxes = mock(ArchiveBoxDataExchangeService.class);
    private final ScanDataExchangeService scans = mock(ScanDataExchangeService.class);
    private final DataExchangeController controller = new DataExchangeController(
            patients, statistics, boxes, scans, mock(DataExchangeExportService.class));
    private final MockMultipartFile file = new MockMultipartFile("file", "upload\\sample.csv", "text/csv", new byte[]{1});

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void dryRunAndCommitUseDistinctServiceFlagsAndReceipts(boolean dryRun) throws Exception {
        var result = mock(DataExchangeImportResult.class);
        when(statistics.importStatistics(file, dryRun)).thenReturn(result);
        when(boxes.importArchiveBoxes(file, dryRun)).thenReturn(result);
        when(scans.importScans(file, dryRun)).thenReturn(result);
        for (var receipt : List.of(controller.importStatistics(file, dryRun), controller.importArchiveBoxes(file, dryRun),
                controller.importScan(file, dryRun))) {
            assertThat(receipt.getData()).isSameAs(result);
            assertThat(receipt.getMessage()).contains(dryRun ? "校验完成" : "导入完成");
        }
    }

    @Test
    void failedReadsNeverExposePrivateDiagnostics() throws Exception {
        var failure = new IOException("private detail");
        when(patients.importPatients(file, true)).thenThrow(failure);
        when(statistics.importStatistics(file, true)).thenThrow(failure);
        when(boxes.importArchiveBoxes(file, true)).thenThrow(failure);
        when(scans.importScans(file, true)).thenThrow(failure);
        for (var receipt : List.of(controller.importPatients(file, true), controller.importStatistics(file, true),
                controller.importArchiveBoxes(file, true), controller.importScan(file, true))) {
            assertThat(receipt.getMessage()).isEqualTo("导入文件读取失败，请检查文件格式和编码");
            assertThat(receipt.getData()).isNull();
        }
    }

    @Test
    void validationErrorsReturnActionableFeedback() throws Exception {
        var failure = new IllegalArgumentException("缺列");
        when(statistics.importStatistics(file, false)).thenThrow(failure);
        when(boxes.importArchiveBoxes(file, false)).thenThrow(failure);
        when(scans.importScans(file, false)).thenThrow(failure);
        assertThat(controller.importStatistics(file, false).getMessage()).isEqualTo("缺列");
        assertThat(controller.importArchiveBoxes(file, false).getMessage()).isEqualTo("缺列");
        assertThat(controller.importScan(file, false).getMessage()).isEqualTo("缺列");
    }

    @Test
    void templatesHaveExactImportHeadersAndNoDataRows() throws Exception {
        var stats = new MockHttpServletResponse();
        var archive = new MockHttpServletResponse();
        var scan = new MockHttpServletResponse();
        controller.downloadStatisticsTemplate(stats);
        controller.downloadArchiveBoxTemplate(archive);
        controller.downloadScanTemplate(scan);
        checkTemplate(stats, "mr_statistics_template.csv", StatisticsDataExchangeService.TEMPLATE_HEADERS);
        checkTemplate(archive, "mr_archive_box_record_template.csv", ArchiveBoxDataExchangeService.TEMPLATE_HEADERS);
        checkTemplate(scan, "mr_scan_template.csv", ScanDataExchangeService.TEMPLATE_HEADERS);
    }

    private void checkTemplate(MockHttpServletResponse response, String filename, List<String> columns) {
        assertThat(response.getHeader("Content-Disposition")).contains(filename);
        assertThat(new String(response.getContentAsByteArray(), StandardCharsets.UTF_8))
                .isEqualTo("\uFEFF" + String.join(",", columns) + "\r\n");
    }
}
