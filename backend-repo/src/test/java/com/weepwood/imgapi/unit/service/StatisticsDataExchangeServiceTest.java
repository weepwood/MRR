package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.StatisticsDataExchangeService;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import org.junit.jupiter.api.Test;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class StatisticsDataExchangeServiceTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final StatisticsDataExchangeService service = new StatisticsDataExchangeService(
            jdbc, new TabularImportFileReader(), mock(MedicalAccess.class), mock(CacheManager.class));

    private MockMultipartFile file(String rows) {
        String csv = String.join(",", StatisticsDataExchangeService.TEMPLATE_HEADERS) + "\n" + rows;
        return new MockMultipartFile("file", "synthetic.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void fieldBoundariesCannotTurnConflictingRegistrationsIntoDuplicates() throws Exception {
        var result = service.importStatistics(file("""
                10000001,C01,U01,2026-01-02,test,12,20000001,A\001B,C,,
                10000001,C01,U01,2026-01-02,test,12,20000001,A,B\001C,,
                """), true);
        assertThat(result.canImport()).isFalse();
        assertThat(result.duplicateRows()).isZero();
        assertThat(result.errorRows()).isEqualTo(1);
        verifyNoInteractions(jdbc);
    }

    @Test
    void repeatedRowsRetainFirstRegistrationWithoutRewritingEntireStage() throws Exception {
        String row = "10000001,C01,U01,2026-01-02,test,12,20000001,A,B,,\n";
        var result = service.importStatistics(file(row.repeat(500)), true);
        assertThat(result.canImport()).isTrue();
        assertThat(result.validRows()).isOne();
        assertThat(result.duplicateRows()).isEqualTo(499);
        verify(jdbc, never()).update(contains("set bah = app.normalize_medical_record_code"));
    }
}
