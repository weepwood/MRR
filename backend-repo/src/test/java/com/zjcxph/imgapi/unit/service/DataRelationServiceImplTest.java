package com.zjcxph.imgapi.unit.service;

import com.zjcxph.imgapi.exception.BusinessException;
import com.zjcxph.imgapi.repository.DataRelationRepository;
import com.zjcxph.imgapi.service.impl.DataRelationServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DataRelationServiceImplTest {

    @Mock
    private DataRelationRepository repository;

    private DataRelationServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new DataRelationServiceImpl(repository);
    }

    @Test
    void missingPostgresStatisticsRemainUnknownAndAreExcludedFromHealthScore() {
        when(repository.archiveCoverage("mr_statistics")).thenReturn(Map.of());
        when(repository.archiveCoverage("mr_archive_box_record")).thenReturn(Map.of());
        when(repository.estimatedScanCoverage()).thenReturn(List.of(Map.of("estimated_total", 0, "null_fraction", 0, "statistics_available", false)));
        Map<String,Object> result = service.getOverview();
        var relations = (List<Map<String,Object>>) result.get("relations");
        Map<String,Object> scan = relations.stream().filter(row -> "mr_scan".equals(row.get("tableName"))).findFirst().orElseThrow();
        assertThat(scan).containsEntry("status", "UNKNOWN").containsEntry("coverage", null).containsEntry("coverageIncluded", false);
        assertThat(relations.stream().filter(row -> "mr_statistics".equals(row.get("tableName"))).findFirst().orElseThrow()).containsEntry("status", "UNKNOWN");
        assertThat(result.get("healthScore")).isNull();
    }

    @Test
    void sameBahPatientSamplesDoNotBecomeEncounterFieldComparisons() {
        when(repository.findArchive(42L)).thenReturn(Map.of("id",42L,"bah","10000001","sjh","456","patientName","Synthetic"));
        var samples=List.<Map<String,Object>>of(Map.of("id",1,"name","Synthetic other stay","bah","10000001"),
                Map.of("id",2,"name","Synthetic","bah","10000001"));
        when(repository.relatedPatients("10000001")).thenReturn(samples);
        when(repository.scanSummary(42L,"10000001","456")).thenReturn(Map.of());
        var result=service.getArchiveRelation(42L);
        assertThat(result.get("patients")).isEqualTo(samples);
        var comparisons=(List<Map<String,Object>>)result.get("comparisons");
        assertThat(comparisons).noneMatch(row->"mr_patient".equals(row.get("source")));
        assertThat(comparisons).anyMatch(row->"mr_statistics".equals(row.get("source")));
        assertThat((List<String>)result.get("warnings")).anyMatch(w->w.contains("同病案号") && w.contains("不能确认"));
    }

    @Test
    void searchesArchiveByNumericArchiveId() {
        List<Map<String, Object>> rows = List.of(Map.of("id", 42L));
        when(repository.searchByArchiveId(42L)).thenReturn(rows);

        List<Map<String, Object>> result = service.searchArchives("archive_id", "42", 20);

        assertThat(result).isSameAs(rows);
        verify(repository).searchByArchiveId(42L);
    }

    @Test
    void searchesCodeWithClampedLimit() {
        when(repository.searchByCode("sjh", "00000123", 50)).thenReturn(List.of());

        service.searchArchives("SJH", "00000123", 5_000);

        verify(repository).searchByCode("sjh", "00000123", 50);
    }

    @Test
    void rejectsUnsupportedSearchTypeBeforeDatabaseAccess() {
        assertThatThrownBy(() -> service.searchArchives("patient_name", "张三", 20))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("ARCHIVE_ID、BAH 或 SJH");
        verifyNoInteractions(repository);
    }

    @Test
    void rejectsBlankSearchValue() {
        assertThatThrownBy(() -> service.searchArchives("BAH", "   ", 20))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("查询值不能为空");
        verifyNoInteractions(repository);
    }

    @Test
    void rejectsNonNumericArchiveId() {
        assertThatThrownBy(() -> service.searchArchives("ARCHIVE_ID", "A-42", 20))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("必须是整数");
        verifyNoInteractions(repository);
    }
}
