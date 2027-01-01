package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.dto.resp.DataExchangeImportResult;
import com.weepwood.imgapi.service.ScanDataExchangeService;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
@DisplayName("ScanDataExchangeService 扫描记录交换测试")
class ScanDataExchangeServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private CacheManager cacheManager;

    private ScanDataExchangeService service;

    @BeforeEach
    void setUp() {
        service = new ScanDataExchangeService(
                jdbcTemplate,
                new TabularImportFileReader(),
                cacheManager,
                org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class)
        );
    }

    @Test
    @DisplayName("缺少必需字段时整批拒绝且不访问数据库")
    void rejectsMissingHeaders() throws Exception {
        MockMultipartFile file = csv("""
                sjh,bah,folder,filename
                24.04.07,00789124,24.04/24.04.07/00789124,0001.jpg
                """);

        DataExchangeImportResult result = service.importScans(file, true);

        assertThat(result.canImport()).isFalse();
        assertThat(result.totalRows()).isZero();
        assertThat(result.validRows()).isZero();
        assertThat(result.errors()).extracting("field").contains("brxh", "btype", "filesize");
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    @DisplayName("目录文件名缺失、非法图片类型和单位化文件大小会被拒绝")
    void rejectsInvalidValues() throws Exception {
        MockMultipartFile file = csv("""
                sjh,bah,brxh,folder,filename,btype,filesize
                ,10000000,1,,,16,12MB
                """);

        DataExchangeImportResult result = service.importScans(file, true);

        assertThat(result.canImport()).isFalse();
        assertThat(result.errorRows()).isEqualTo(1);
        assertThat(result.errors()).extracting("field")
                .contains("sjh", "folder", "filename", "btype", "filesize");
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    @DisplayName("错误超过展示上限时仍准确统计全部错误行")
    void countsErrorsBeyondDisplayLimit() throws Exception {
        StringBuilder content = new StringBuilder(
                "sjh,bah,brxh,folder,filename,btype,filesize\n"
        );
        for (int index = 1; index <= 201; index++) {
            content.append("SJH")
                    .append(index)
                    .append(",BAH")
                    .append(index)
                    .append(",BRXH")
                    .append(index)
                    .append(",folder")
                    .append(index)
                    .append(",")
                    .append(index)
                    .append(".jpg,99,100\n");
        }

        DataExchangeImportResult result = service.importScans(csv(content.toString()), true);

        assertThat(result.canImport()).isFalse();
        assertThat(result.errorRows()).isEqualTo(201);
        assertThat(result.errors()).hasSize(200);
        assertThat(result.errorsTruncated()).isTrue();
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void rejectedFileRetainsOnlyBaseNameAndImmutableDiagnostics() throws Exception {
        var file = new MockMultipartFile("file", "C:\\synthetic\\bad.csv", "text/csv",
                "sjh,bah,folder,filename\n1,2,f,1.jpg\n".getBytes(StandardCharsets.UTF_8));
        var result = service.importScans(file, false);
        assertThat(result.fileName()).isEqualTo("bad.csv");
        assertThat(result.dataset()).isEqualTo("MR_SCAN");
        assertThat(result.encoding()).isEqualTo("UTF-8");
        assertThat(result.dryRun()).isFalse();
        assertThat(result.canImport()).isFalse();
        assertThat(result.insertedRows()).isZero();
        assertThat(result.updatedRows()).isZero();
        assertThat(result.errors()).isNotEmpty();
        org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class, result.errors()::clear);
        verifyNoInteractions(jdbcTemplate, cacheManager);
    }

    private MockMultipartFile csv(String content) {
        return new MockMultipartFile(
                "file",
                "mr_scan.csv",
                "text/csv",
                content.getBytes(StandardCharsets.UTF_8)
        );
    }
}
