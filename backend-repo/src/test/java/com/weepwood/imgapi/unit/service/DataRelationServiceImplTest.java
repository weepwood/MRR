package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.repository.DataRelationRepository;
import com.weepwood.imgapi.service.impl.DataRelationServiceImpl;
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
    void scanPageKeepsNullPageCursorAndOnlyTheSixPublicFields() {
        var row = new java.util.LinkedHashMap<String, Object>();
        row.put("id", 12);
        row.put("archiveId", 8L);
        row.put("pages", null);
        row.put("btype", 3);
        row.put("uploadFlag", 1);
        row.put("migrationStatus", "pending");
        row.put("folder", "synthetic");
        row.put("extra", "internal");
        var cursor = new DataRelationRepository.ScanCursor(null, 12);
        when(repository.activeScanPage(8, null, 9, 1))
                .thenReturn(new DataRelationRepository.ScanPage(8, List.of(row), cursor));

        var page = service.activeScanPage(8, null, 9, 1);
        assertThat(page.archiveId()).isEqualTo(8L);
        assertThat(page.nextCursor().pages()).isNull();
        assertThat(page.nextCursor().id()).isEqualTo(12);
        assertThat(page.rows()).hasSize(1);
        assertThat(page.rows().getFirst()).containsOnlyKeys(
                "id", "archiveId", "pages", "btype", "uploadFlag", "migrationStatus")
                .containsEntry("pages", null).containsEntry("migrationStatus", "pending");
    }

    @Test
    void zeroDenominatorAndUnavailableScanCannotCertifyCoverage() {
        when(repository.archiveCoverage("mr_patient")).thenReturn(Map.of());
        when(repository.archiveCoverage("mr_statistics")).thenReturn(Map.of(
                "total_count", 0, "linked_count", 0, "statistics_available", true));
        when(repository.archiveCoverage("mr_archive_box_record")).thenReturn(Map.of(
                "total_count", 100000, "linked_count", 99999, "statistics_available", true));
        when(repository.estimatedScanCoverage()).thenReturn(List.of());
        var result = service.getOverview();
        var relations = (List<Map<String,Object>>) result.get("relations");
        assertThat(relations.getFirst()).containsEntry("status", "UNKNOWN")
                .containsEntry("coverage", null).containsEntry("coverageIncluded", false);
        assertThat(relations.get(1)).containsEntry("estimatedMissingCount", null);
        assertThat(result.get("healthScore")).isEqualTo(99.999);
    }

    @Test
    void missingPostgresStatisticsRemainUnknownAndAreExcludedFromHealthScore() {
        when(repository.archiveCoverage("mr_patient")).thenReturn(Map.of());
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
    void patientCoverageIsAnEstimateSeparateFromHealthAndIdentity() {
        var stats = Map.<String,Object>of("total_count",200L, "linked_count",150L,
                "statistics_available",true, "analyzed_at","synthetic-time");
        when(repository.archiveCoverage("mr_patient")).thenReturn(stats);
        when(repository.archiveCoverage("mr_archive_box_record")).thenReturn(Map.of());
        when(repository.archiveCoverage("mr_statistics")).thenReturn(Map.of(
                "total_count", 20L, "linked_count", 10L, "statistics_available", true));
        var result = service.getOverview();
        var relations = (List<Map<String,Object>>) result.get("relations");
        assertThat(relations.getLast()).containsEntry("source","PATIENT_ARCHIVE_ESTIMATE")
                .containsEntry("totalCount",200L).containsEntry("linkedCount",150L)
                .containsEntry("missingCount",50L).containsEntry("coverage",75.0)
                .containsEntry("coverageIncluded",false).containsEntry("status","UNKNOWN");
        assertThat(result.get("healthScore")).isEqualTo(50.0);
    }

    @Test
    void patientCoverageDoesNotPretendAllPatientsAreUnlinked() {
        when(repository.archiveCoverage("mr_patient")).thenReturn(Map.of());
        when(repository.archiveCoverage("mr_statistics")).thenReturn(Map.of());
        when(repository.archiveCoverage("mr_archive_box_record")).thenReturn(Map.of());
        when(repository.countTable("mr_patient")).thenReturn(200000L);
        var result=service.getOverview();
        var relations=(List<Map<String,Object>>)result.get("relations");
        assertThat(relations.stream().filter(row->"mr_patient".equals(row.get("tableName"))))
                .singleElement().satisfies(row->assertThat(row)
                    .containsEntry("totalCount",200000L).containsEntry("linkedCount",null)
                    .containsEntry("missingCount",null).containsEntry("coverage",null)
                    .containsEntry("source","PATIENT_LINK_NOT_MEASURED")
                    .containsEntry("status","UNKNOWN").containsEntry("coverageIncluded",false));
    }

    @Test
    void missingPatientEstimateDoesNotTurnUnknownOwnershipIntoZeroRows() {
        when(repository.archiveCoverage("mr_patient")).thenReturn(Map.of());
        when(repository.archiveCoverage("mr_statistics")).thenReturn(Map.of());
        when(repository.archiveCoverage("mr_archive_box_record")).thenReturn(Map.of());
        when(repository.countTable("mr_patient")).thenReturn(null);
        var relations = (List<Map<String,Object>>) service.getOverview().get("relations");
        assertThat(relations.stream().filter(row -> "mr_patient".equals(row.get("tableName"))))
                .singleElement().satisfies(row -> assertThat(row)
                        .containsEntry("totalCount", null).containsEntry("linkedCount", null)
                        .containsEntry("missingCount", null).containsEntry("coverage", null)
                        .containsEntry("source", "PATIENT_LINK_NOT_MEASURED")
                        .containsEntry("status", "UNKNOWN").containsEntry("coverageIncluded", false));
    }

    @Test
    void sameBahPatientSamplesDoNotBecomeEncounterFieldComparisons() {
        when(repository.findArchive(42L)).thenReturn(Map.of("id",42L,"bah","10000001","sjh","456","patientName","Synthetic"));
        var samples=List.<Map<String,Object>>of(Map.of("id",1,"name","Synthetic other stay","bah","10000001","relationMode","LEGACY_BAH_EXACT"),
                Map.of("id",2,"name","Synthetic","bah","10000001","relationMode","LEGACY_BAH_EXACT"));
        when(repository.patientRelationRows(42L)).thenReturn(samples);
        when(repository.scanSummary(42L,"10000001","456")).thenReturn(Map.of());
        var result=service.getArchiveRelation(42L);
        assertThat((List<Map<String,Object>>)result.get("patients")).hasSize(2).allSatisfy(row ->
                assertThat(row).containsEntry("bah","10000001").doesNotContainKey("name"));
        var comparisons=(List<Map<String,Object>>)result.get("comparisons");
        assertThat(comparisons).noneMatch(row->"mr_patient".equals(row.get("source")));
        assertThat(comparisons).anyMatch(row->"mr_statistics".equals(row.get("source")));
        assertThat((List<String>)result.get("warnings")).anyMatch(w->w.contains("同病案号") && w.contains("不能确认"));
    }

    @Test
    void exactPatientLinkIsIndependentOfCandidateLimitAndNeverUsesAnotherArchive() {
        when(repository.findArchive(42L)).thenReturn(Map.of("id",42L,"bah","10000001","sjh","456","resolutionState","UNIQUE_MATCH"));
        var exact=Map.<String,Object>of("id",1,"archiveId","42","relationMode","ARCHIVE_ID","bah","10000001","sjh","456","identityMatch",true);
        var rows=new java.util.ArrayList<Map<String,Object>>();
        for(int i=0;i<51;i++) rows.add(Map.of("id",100+i,"relationMode","LEGACY_BAH_EXACT"));
        rows.add(exact);
        rows.add(Map.of("id",999,"archiveId","43","relationMode","LEGACY_BAH_EXACT"));
        when(repository.patientRelationRows(42L)).thenReturn(rows);
        var result=service.getArchiveRelation(42L);
        var relation=(Map<String,Object>)result.get("patientRelation");
        assertThat(relation).containsEntry("state","LINKED").containsEntry("patient",exact)
                .containsEntry("candidateTruncated",true);
        assertThat((List<Map<String,Object>>)result.get("patients")).hasSize(50)
                .noneMatch(row->row.get("archiveId")!=null);
        assertThat((List<Map<String,Object>>)result.get("comparisons"))
                .noneMatch(row->"mr_patient".equals(row.get("source")));
    }

    @Test
    void duplicateOrMismatchedForeignKeyIsNotSelectedAndMissingLinkIsNotInvented() {
        when(repository.findArchive(42L)).thenReturn(Map.of("id",42L,"bah","10000001"));
        var exact=Map.<String,Object>of("id",1,"archiveId","42","relationMode","ARCHIVE_ID");
        var other=Map.<String,Object>of("id",2,"archiveId","43","relationMode","ARCHIVE_ID");
        when(repository.patientRelationRows(42L)).thenReturn(List.of(exact,other),List.of(other),List.of());
        for (String state:List.of("CONFLICT","CONFLICT","UNLINKED")) {
            var relation=(Map<String,Object>)service.getArchiveRelation(42L).get("patientRelation");
            assertThat(relation).containsEntry("state",state).containsEntry("patient",null);
        }
    }

    @Test
    void legacyAttributesAndFirstSampleComparisonsAreExplicitlyNonAuthoritative() {
        when(repository.findArchive(42L)).thenReturn(Map.of("id",42L,"bah","123","patientName","Synthetic","pageCount",3,"resolutionState","UNIQUE_MATCH"));
        when(repository.relatedStatistics(42L,"123",null)).thenReturn(List.of(
                Map.of("id",1,"archiveId",42L,"bah","123","patientName","Synthetic","relationMode","ARCHIVE_ID"),
                Map.of("id",2,"bah","456","patientName","Other synthetic","relationMode","ARCHIVE_ID")));
        when(repository.scanSummary(42L,"123",null)).thenReturn(Map.of("active_count",2));
        var result=service.getArchiveRelation(42L);
        assertThat((Map<String,Object>)result.get("attributeSemantics"))
                .containsEntry("attributeSource","LEGACY_MASTER_PROJECTION")
                .containsEntry("sourceStatisticsIdSemantics","LEGACY_BACKFILL_ANCHOR");
        var comparisons=(List<Map<String,Object>>)result.get("comparisons");
        assertThat(comparisons).filteredOn(row->"患者姓名".equals(row.get("field"))).singleElement()
                .satisfies(row->assertThat(row).containsEntry("status","EXACT")
                        .containsEntry("comparisonScope","FIRST_RETURNED_SAMPLE")
                        .containsEntry("canonicalSource","LEGACY_MASTER_PROJECTION"));
        assertThat(comparisons).filteredOn(row->"BAH".equals(row.get("field"))).allSatisfy(row->
                assertThat(row).containsEntry("canonicalSource","MASTER_IDENTITY")
                        .containsEntry("comparisonScope","FIRST_RETURNED_SAMPLE"));
        assertThat(comparisons).filteredOn(row->"mr_scan.activeCount".equals(row.get("source"))).singleElement()
                .satisfies(row->assertThat(row).containsEntry("status","CONFLICT")
                        .containsEntry("comparisonScope","CROSS_METRIC_REFERENCE"));
    }

    @Test
    void legacyPageDifferenceDoesNotClaimDuplicateImagesOrChangeExistingCount() {
        when(repository.findArchive(42L)).thenReturn(Map.of("id",42L,"bah","123"));
        when(repository.scanSummary(42L,"123",null)).thenReturn(
                Map.of("active_count",3,"distinct_page_count",2,"missing_page_value_count",1),
                Map.of("active_count",3,"distinct_page_count",3,"missing_page_value_count",0));
        var result=service.getArchiveRelation(42L);
        assertThat((Map<String,Object>)result.get("scanSummary")).containsEntry("duplicatePageCount",1L)
                .containsEntry("missingPageValueCount",1L).containsEntry("repeatedPageValueExcess",0L);
        assertThat((List<String>)result.get("warnings")).anyMatch(w->w.contains("空页值") && w.contains("不能据此认定重复影像"))
                .noneMatch(w->w.contains("存在重复页码"));
        var clean=service.getArchiveRelation(42L);
        assertThat((List<String>)clean.get("warnings")).noneMatch(w->w.contains("不能据此认定重复影像"));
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
