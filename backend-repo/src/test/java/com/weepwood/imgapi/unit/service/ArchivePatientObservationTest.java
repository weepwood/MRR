package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.entity.ArchivePatientObservation;
import com.weepwood.imgapi.mapper.SearchMapper;
import com.weepwood.imgapi.service.impl.SearchServiceImpl;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ArchivePatientObservationTest {
    private final SearchMapper mapper = mock(SearchMapper.class);
    private final SearchServiceImpl service = new SearchServiceImpl(mapper);

    private static ArchivePatientObservation master() {
        var row = new ArchivePatientObservation();
        row.setMasterId(42L);
        row.setMasterBah("10000001");
        row.setMasterSjh("20000001");
        row.setResolvedArchiveId(42L);
        row.setResolutionState("UNIQUE_MATCH");
        row.setCandidateCountLowerBound(1);
        row.setRuleVersion(1);
        return row;
    }

    @Test
    void missingMasterIsNotUnlinked() {
        when(mapper.observeArchivePatient(42L)).thenReturn(List.of());
        var result = service.getPatientByArchive(42L, "10000001", "20000001");
        assertThat(result.state()).isEqualTo("REVIEW_REQUIRED");
        assertThat(result.patient()).isNull();
    }

    @Test
    void onlyMatchingMasterWithoutPatientIsUnlinked() {
        when(mapper.observeArchivePatient(42L)).thenReturn(List.of(master()));
        assertThat(service.getPatientByArchive(42L, "10000001", "20000001").state()).isEqualTo("UNLINKED");
        assertThat(service.getPatientByArchive(42L, "10000001", "20000002").state()).isEqualTo("REVIEW_REQUIRED");
    }

    @Test
    void duplicateObservationDoesNotBecomeUnlinked() {
        when(mapper.observeArchivePatient(42L)).thenReturn(List.of(master(), master()));
        assertThat(service.getPatientByArchive(42L, "10000001", "20000001").state()).isEqualTo("REVIEW_REQUIRED");
    }

    @Test
    void incompletePatientObservationDoesNotBecomeUnlinked() {
        var row = master();
        row.setPatientArchiveId(42L);
        when(mapper.observeArchivePatient(42L)).thenReturn(List.of(row));
        assertThat(service.getPatientByArchive(42L, "10000001", "20000001").state()).isEqualTo("REVIEW_REQUIRED");
    }

    @Test
    void partialOuterJoinPayloadIsNotUnlinked() {
        var row=master();
        row.setName("synthetic");
        when(mapper.observeArchivePatient(42L)).thenReturn(List.of(row));
        var result=service.observePatientByArchive(42L,"10000001","20000001");
        assertThat(result.state()).isEqualTo("REVIEW_REQUIRED");
        assertThat(result.sourceId()).isNull();
        assertThat(result.header()).isNull();
    }

    @Test
    void malformedMapperResultDoesNotExposePatient() {
        when(mapper.observeArchivePatient(42L)).thenReturn(null,java.util.Collections.singletonList(null));
        for(int i=0;i<2;i++) {
            var result=service.observePatientByArchive(42L,"10000001","20000001");
            assertThat(result.state()).isEqualTo("REVIEW_REQUIRED");
            assertThat(result.sourceId()).isNull();
            assertThat(result.header()).isNull();
        }
    }

    @Test
    void sourceReferenceIsTakenFromSameValidatedRowAndLegacyJsonIsUnchanged() throws Exception {
        var row=master();
        row.setPatientId(37); row.setPatientArchiveId(42L);
        row.setPatientBah("10000001"); row.setPatientSjh("20000001"); row.setName("synthetic-private");
        when(mapper.observeArchivePatient(42L)).thenReturn(List.of(row));
        var result=service.observePatientByArchive(42L,"10000001","20000001");
        assertThat(result.state()).isEqualTo("LINKED");
        assertThat(result.sourceId()).isEqualTo("37");
        assertThat(result.header().name()).isEqualTo("synthetic-private");
        org.mockito.Mockito.verify(mapper).observeArchivePatient(42L);
        var json=tools.jackson.databind.json.JsonMapper.builder().build();
        assertThat(json.writeValueAsString(result)).isEqualTo("{\"state\":\"LINKED\"}");
        assertThat(result.toString()).doesNotContain("37","42","synthetic-private");
        var old=service.getPatientByArchive(42L,"10000001","20000001");
        var tree=json.readTree(json.writeValueAsString(old));
        assertThat(tree.size()).isEqualTo(3);
        assertThat(tree.get("archiveId").asString()).isEqualTo("42");
        assertThat(tree.get("state").asString()).isEqualTo("LINKED");
        assertThat(tree.get("patient").get("name").asString()).isEqualTo("synthetic-private");
        assertThat(tree.has("sourceId")).isFalse();
        assertThat(tree.get("patient").has("sourceId")).isFalse();
    }

    @Test
    void refusesAmbiguousOrInvalidResolverEvidenceEvenWithPatientPayload() {
        for (int variant=0; variant<6; variant++) {
            var row=master();
            row.setPatientId(37); row.setPatientArchiveId(42L);
            row.setPatientBah("10000001"); row.setPatientSjh("20000001");
            row.setName("synthetic-private");
            switch (variant) {
                case 0 -> row.setResolutionState("AMBIGUOUS");
                case 1 -> row.setResolvedArchiveId(43L);
                case 2 -> row.setCandidateCountLowerBound(2);
                case 3 -> row.setRuleVersion(2);
                case 4 -> row.setResolutionState(null);
                case 5 -> row.setResolvedArchiveId(null);
                default -> throw new AssertionError();
            }
            when(mapper.observeArchivePatient(42L)).thenReturn(List.of(row));
            var observed=service.observePatientByArchive(42L,"10000001","20000001");
            assertThat(observed.state()).isEqualTo("REVIEW_REQUIRED");
            assertThat(observed.header()).isNull();
            assertThat(observed.sourceId()).isNull();
        }
    }

    @Test
    void matchingPatientObservationRemainsLinked() {
        var row = master();
        row.setPatientId(1);
        row.setPatientArchiveId(42L);
        row.setPatientBah("010000001");
        row.setPatientSjh("020000001");
        row.setName("Synthetic");
        when(mapper.observeArchivePatient(42L)).thenReturn(List.of(row));
        var result = service.getPatientByArchive(42L, "10000001", "20000001");
        assertThat(result.state()).isEqualTo("LINKED");
        assertThat(result.patient().name()).isEqualTo("Synthetic");
    }
}
