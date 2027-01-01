package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.dto.resp.ArchivePatientReadResponse;
import com.weepwood.imgapi.dto.resp.ArchiveReadSummaryV1;
import com.weepwood.imgapi.dto.resp.ArchiveReadSummaryV1.Scope;
import com.weepwood.imgapi.entity.PatientReadObservation;
import com.weepwood.imgapi.mapper.ArchiveRecordMapper.IdentityRow;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.Observation;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.RegistrationState;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.ReviewState;
import com.weepwood.imgapi.service.ArchiveReadModel;
import com.weepwood.imgapi.service.ArchiveReadModel.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

class ArchiveReadSummaryV1Test {
    private static final long ID=9007199254740993L;
    private static final String KEY=Long.toString(ID);
    private static final IdentityRow MASTER=new IdentityRow(ID,"000123",null);
    private static final MasterObservation UNIQUE=new MasterObservation(MASTER,new Observation(
            "COMPLETE","UNIQUE_MATCH",KEY,1,RegistrationState.UNKNOWN,0,0,1,ReviewState.REGISTRATION_REQUIRED,null));
    private static final PatientReadObservation LINKED=new PatientReadObservation(KEY,"LINKED","37",
            new ArchivePatientReadResponse.Header("123",null,"synthetic-private-name","synthetic-private-department",null));
    private static final PatientReadObservation UNLINKED=new PatientReadObservation(KEY,"UNLINKED",null,null);

    private static ReadView view(String label) {
        return switch(label) {
            case "unique_minimal","unique_relations" -> ArchiveReadModel.compose(ID,UNIQUE,LINKED,
                    new StatisticsObservation(KEY,"SINGLE_SOURCE_CANDIDATE","17",1,1),new ImageObservation(KEY,6L),new BoxObservation(KEY,1));
            case "capped" -> ArchiveReadModel.compose(ID,UNIQUE,UNLINKED,
                    new StatisticsObservation(KEY,"LIMIT_REACHED",null,51,1),new ImageObservation(KEY,1001L),new BoxObservation(KEY,51));
            case "observed_zero" -> ArchiveReadModel.compose(ID,UNIQUE,UNLINKED,
                    new StatisticsObservation(KEY,"NO_LINKED_STATISTICS",null,0,1),new ImageObservation(KEY,0L),new BoxObservation(KEY,0));
            case "unknown" -> ArchiveReadModel.compose(ID,UNIQUE,null,null,null,null);
            case "missing" -> ArchiveReadModel.compose(ID,new MasterObservation(null,null),LINKED,null,null,null);
            case "conflict" -> ArchiveReadModel.compose(ID,new MasterObservation(MASTER,null),LINKED,null,null,null);
            case "not_observed" -> ArchiveReadModel.compose(ID,null,LINKED,null,null,null);
            default -> throw new IllegalArgumentException("Unexpected fixture");
        };
    }

    @Test
    void sharedContractMatchesActualProjectionAndSerialization() throws Exception {
        var json=JsonMapper.builder().build();
        try(var stream=getClass().getResourceAsStream("/contracts/archive-read-summary-v1.json")) {
            assertThat(stream).isNotNull();
            var fixtures=json.readTree(stream);
            assertThat(fixtures.size()).isEqualTo(8);
            for(var fixture:fixtures) {
                var expected=fixture.get("response");
                var summary=ArchiveReadSummaryV1.project(view(fixture.get("label").asString()),Scope.valueOf(expected.get("scope").asString()));
                assertThat(json.readTree(json.writeValueAsString(summary))).as(fixture.get("label").asString()).isEqualTo(expected);
                assertThat(json.writeValueAsString(summary)).doesNotContain("synthetic-private","sourceId","candidateStatisticsId","header");
            }
        }
    }

    @Test
    void identityOnlyDoesNotExposeRelationshipStatesAndStringIsRedacted() {
        var summary=ArchiveReadSummaryV1.project(view("unique_relations"),Scope.IDENTITY_ONLY);
        assertThat(summary.relations()).isNull();
        assertThat(summary.identity().archiveId()).isEqualTo(KEY);
        assertThat(summary.toString()).doesNotContain(KEY,"000123","synthetic-private");
    }

    @Test
    void malformedUniqueIdentityCannotBeProjected() {
        var valid=view("unique_relations");
        var invalid=new ReadView(new Identity(IdentityState.UNIQUE_OBSERVED,"01","123",null),
                valid.patient(),valid.registration(),valid.images(),valid.physicalLocation());
        assertThatThrownBy(()->ArchiveReadSummaryV1.project(invalid,Scope.RELATION_STATUS)).isInstanceOf(IllegalArgumentException.class);
    }
}
