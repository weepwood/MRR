package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.dto.resp.ArchivePatientReadResponse;
import com.weepwood.imgapi.entity.PatientReadObservation;
import com.weepwood.imgapi.mapper.ArchiveRecordMapper.IdentityRow;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.Observation;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.RegistrationState;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.ReviewState;
import com.weepwood.imgapi.service.ArchiveReadModel;
import com.weepwood.imgapi.service.ArchiveReadModel.*;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class ArchiveReadModelTest {
    private static final long ID=9007199254740993L;
    private static final String ID_TEXT=Long.toString(ID);
    private static final IdentityRow MASTER=new IdentityRow(ID,"00000123",null);

    private static Observation resolution(String state,String id,int count,int version) {
        return new Observation("COMPLETE",state,id,count,RegistrationState.UNKNOWN,0,0,version,
                ReviewState.REGISTRATION_REQUIRED,null);
    }
    private static MasterObservation master() {
        return new MasterObservation(MASTER,resolution("UNIQUE_MATCH",ID_TEXT,1,1));
    }
    private static PatientReadObservation patient(String id,String state,String bah,String sjh) {
        return new PatientReadObservation(id,state,"37",new ArchivePatientReadResponse.Header(bah,sjh,"synthetic-private-name","synthetic-private-department",null));
    }
    private static StatisticsObservation candidate(String id,String sourceId,int n,int version) {
        return new StatisticsObservation(id,"SINGLE_SOURCE_CANDIDATE",sourceId,n,version);
    }

    @Test
    void composesIndependentObservationsWithoutPromotingCandidateOrCountsToAuthority() {
        var view=ArchiveReadModel.compose(ID,master(),patient(ID_TEXT,"LINKED","123","123"),
                candidate(ID_TEXT,"17",1,1),new ImageObservation(ID_TEXT,6L),new BoxObservation(ID_TEXT,1));
        assertThat(view.identity().state()).isEqualTo(IdentityState.UNIQUE_OBSERVED);
        assertThat(view.identity().archiveId()).isEqualTo(ID_TEXT);
        assertThat(view.identity().bah()).isEqualTo("00000123");
        assertThat(view.patient().state()).isEqualTo(PatientState.LINKED);
        assertThat(view.patient().sourceId()).isEqualTo("37");
        assertThat(view.registration().state().name()).isEqualTo("SINGLE_SOURCE_CANDIDATE");
        assertThat(view.registration().candidateStatisticsId()).isEqualTo("17");
        assertThat(view.images().activeLinkedRowCount()).isEqualTo(6L);
        assertThat(view.physicalLocation().state()).isEqualTo(LocationState.LINKED_ROWS_OBSERVED);
    }

    @Test
    void missingMasterAndUnqueriedMasterAreDifferentAndHideOtherObservations() {
        var supplied=patient(ID_TEXT,"LINKED","123",null);
        var noQuery=ArchiveReadModel.compose(ID,null,supplied,null,null,null);
        var noMaster=ArchiveReadModel.compose(ID,new MasterObservation(null,null),supplied,null,null,null);
        assertThat(noQuery.identity().state()).isEqualTo(IdentityState.NOT_OBSERVED);
        assertThat(noMaster.identity().state()).isEqualTo(IdentityState.MASTER_NOT_FOUND);
        assertThat(noMaster.patient().header()).isNull();
        assertThat(noMaster.patient().state()).isEqualTo(PatientState.NOT_OBSERVED);
    }

    @Test
    void wrongMasterUnknownRuleAmbiguityAndInvalidIdentitySuppressEveryDomain() {
        for (var bad:List.of(new MasterObservation(new IdentityRow(2L,"123",null),resolution("UNIQUE_MATCH",ID_TEXT,1,1)),
                new MasterObservation(MASTER,resolution("UNIQUE_MATCH","2",1,1)),
                new MasterObservation(MASTER,resolution("UNIQUE_MATCH",ID_TEXT,1,2)),
                new MasterObservation(MASTER,resolution("AMBIGUOUS",null,2,1)),
                new MasterObservation(MASTER,resolution("UNIQUE_MATCH",ID_TEXT,2,1)),
                new MasterObservation(MASTER,null),
                new MasterObservation(new IdentityRow(ID,"123","456"),resolution("UNIQUE_MATCH",ID_TEXT,1,1)))) {
            var view=ArchiveReadModel.compose(ID,bad,patient(ID_TEXT,"LINKED","123",null),
                    candidate(ID_TEXT,"17",1,1),new ImageObservation(ID_TEXT,5L),new BoxObservation(ID_TEXT,1));
            assertThat(view.identity().state()).isEqualTo(IdentityState.REVIEW_REQUIRED);
            assertThat(view.identity().archiveId()).isNull();
            assertThat(view.patient().header()).isNull();
            assertThat(view.registration().candidateStatisticsId()).isNull();
            assertThat(view.images().activeLinkedRowCount()).isNull();
            assertThat(view.physicalLocation().linkedCountLowerBound()).isNull();
        }
    }

    @Test
    void nullObservationsAreNotZeroOrUnlinked() {
        var view=ArchiveReadModel.compose(ID,master(),null,null,null,null);
        assertThat(view.patient().state()).isEqualTo(PatientState.NOT_OBSERVED);
        assertThat(view.registration().state().name()).isEqualTo("NOT_OBSERVED");
        assertThat(view.images().activeLinkedRowCount()).isNull();
        assertThat(view.physicalLocation().state()).isEqualTo(LocationState.NOT_OBSERVED);
    }

    @Test
    void observedZeroCountsDoNotClaimGlobalAbsenceOrMissingBox() {
        var view=ArchiveReadModel.compose(ID,master(),new PatientReadObservation(ID_TEXT,"UNLINKED",null,null),
                new StatisticsObservation(ID_TEXT,"NO_LINKED_STATISTICS",null,0,1),
                new ImageObservation(ID_TEXT,0L),new BoxObservation(ID_TEXT,0));
        assertThat(view.patient().state()).isEqualTo(PatientState.UNLINKED);
        assertThat(view.registration().state().name()).isEqualTo("NO_LINKED_STATISTICS");
        assertThat(view.images().state()).isEqualTo(CoverageState.LINKED_ROWS_OBSERVED);
        assertThat(view.images().activeLinkedRowCount()).isZero();
        assertThat(view.physicalLocation().state()).isEqualTo(LocationState.NO_LINKED_ROWS);
    }

    @Test
    void patientMismatchOrUnexpectedPayloadNeverBecomesLinkedHeader() {
        for(var invalid:List.of(patient("2","LINKED","123",null),patient(ID_TEXT,"LINKED","456",null),
                patient(ID_TEXT,"UNLINKED","123",null),patient(ID_TEXT,"UNKNOWN","123",null),
                new PatientReadObservation(ID_TEXT,"LINKED","37",null))) {
            var view=ArchiveReadModel.compose(ID,master(),invalid,null,null,null);
            assertThat(view.patient().state()).isEqualTo(PatientState.REVIEW_REQUIRED);
            assertThat(view.patient().header()).isNull();
        }
    }

    @Test
    void invalidCandidateCountIdVersionOrTargetIsRejectedWithoutReference() {
        for(var invalid:List.of(candidate("2","17",1,1),candidate(ID_TEXT,"17",2,1),
                candidate(ID_TEXT,"17",1,2),candidate(ID_TEXT,"2147483648",1,1),
                candidate(ID_TEXT,"017",1,1),new StatisticsObservation(ID_TEXT,"UNKNOWN","17",1,1),
                new StatisticsObservation(ID_TEXT,"NO_LINKED_STATISTICS","17",0,1),
                new StatisticsObservation(ID_TEXT,"LIMIT_REACHED",null,0,1))) {
            var view=ArchiveReadModel.compose(ID,master(),null,invalid,null,null);
            assertThat(view.registration().state().name()).isEqualTo("IDENTITY_REVIEW_REQUIRED");
            assertThat(view.registration().candidateStatisticsId()).isNull();
            assertThat(view.registration().linkedCountLowerBound()).isNull();
        }
    }

    @Test
    void existingStatisticsConflictAndBoundStatesArePreservedWithoutSelection() {
        for(var observed:List.of(new StatisticsObservation(ID_TEXT,"MULTIPLE_LINKED_SOURCES",null,2,1),
                new StatisticsObservation(ID_TEXT,"LIMIT_REACHED",null,51,1),
                new StatisticsObservation(ID_TEXT,"LIMIT_REACHED",null,1,1),
                new StatisticsObservation(ID_TEXT,"EVIDENCE_CONFLICT",null,1,1),
                new StatisticsObservation(ID_TEXT,"MULTIPLE_OBSERVED_SOURCES",null,1,1),
                new StatisticsObservation(ID_TEXT,"INVALID_STATISTICS",null,1,1))) {
            var result=ArchiveReadModel.compose(ID,master(),null,observed,null,null).registration();
            assertThat(result.state().name()).isEqualTo(observed.selectionState());
            assertThat(result.candidateStatisticsId()).isNull();
        }
    }

    @Test
    void invalidDomainDoesNotSuppressOtherValidDomainAndBoxLimitIsNotExactCount() {
        var result=ArchiveReadModel.compose(ID,master(),patient(ID_TEXT,"LINKED","123",null),
                null,new ImageObservation("2",5L),new BoxObservation(ID_TEXT,51));
        assertThat(result.patient().state()).isEqualTo(PatientState.LINKED);
        assertThat(result.images().state()).isEqualTo(CoverageState.REVIEW_REQUIRED);
        assertThat(result.images().activeLinkedRowCount()).isNull();
        assertThat(result.physicalLocation().state()).isEqualTo(LocationState.LIMIT_REACHED);
        assertThat(result.physicalLocation().linkedCountLowerBound()).isEqualTo(51);
        var bad=ArchiveReadModel.compose(ID,master(),null,null,new ImageObservation(ID_TEXT,-1L),new BoxObservation(ID_TEXT,52));
        assertThat(bad.images().state()).isEqualTo(CoverageState.REVIEW_REQUIRED);
        assertThat(bad.physicalLocation().state()).isEqualTo(LocationState.REVIEW_REQUIRED);
    }

    @Test
    void boundedImageObservationDistinguishesExactCountFromLowerBoundAndInvalidCount() {
        var exact=ArchiveReadModel.compose(ID,master(),null,null,new ImageObservation(ID_TEXT,1000L),null).images();
        assertThat(exact.state()).isEqualTo(CoverageState.LINKED_ROWS_OBSERVED);
        assertThat(exact.activeLinkedRowCount()).isEqualTo(1000L);
        assertThat(exact.activeLinkedRowCountLowerBound()).isEqualTo(1000L);
        var capped=ArchiveReadModel.compose(ID,master(),null,null,new ImageObservation(ID_TEXT,1001L),null).images();
        assertThat(capped.state()).isEqualTo(CoverageState.LIMIT_REACHED);
        assertThat(capped.activeLinkedRowCount()).isNull();
        assertThat(capped.activeLinkedRowCountLowerBound()).isEqualTo(1001L);
        var invalid=ArchiveReadModel.compose(ID,master(),null,null,new ImageObservation(ID_TEXT,1002L),null).images();
        assertThat(invalid.state()).isEqualTo(CoverageState.REVIEW_REQUIRED);
        assertThat(invalid.activeLinkedRowCount()).isNull();
        assertThat(invalid.activeLinkedRowCountLowerBound()).isNull();
    }

    @Test
    void linkedPatientRequiresCanonicalPositiveSourceRowReference() {
        var header=patient(ID_TEXT,"LINKED","123",null).header();
        for(String sourceId:new String[]{null,"0","-1","037","2147483648","invalid"}) {
            var view=ArchiveReadModel.compose(ID,master(),new PatientReadObservation(ID_TEXT,"LINKED",sourceId,header),null,null,null);
            assertThat(view.patient().state()).isEqualTo(PatientState.REVIEW_REQUIRED);
            assertThat(view.patient().sourceId()).isNull();
            assertThat(view.patient().header()).isNull();
        }
        var unlinked=ArchiveReadModel.compose(ID,master(),new PatientReadObservation(ID_TEXT,"UNLINKED","37",null),null,null,null);
        assertThat(unlinked.patient().state()).isEqualTo(PatientState.REVIEW_REQUIRED);
        assertThat(unlinked.patient().sourceId()).isNull();
    }

    @Test
    void internalViewCannotBeAccidentallySerializedAsPublicData() throws Exception {
        var view=ArchiveReadModel.compose(ID,master(),patient(ID_TEXT,"LINKED","123",null),
                candidate(ID_TEXT,"17",1,1),new ImageObservation(ID_TEXT,6L),new BoxObservation(ID_TEXT,1));
        var json=tools.jackson.databind.json.JsonMapper.builder().build();
        assertThat(json.writeValueAsString(view)).isEqualTo("{}");
        assertThat(json.writeValueAsString(view.patient())).isEqualTo("{\"state\":\"LINKED\"}");
        assertThat(json.writeValueAsString(view.identity())).isEqualTo("{\"state\":\"UNIQUE_OBSERVED\"}");
        assertThat(json.writeValueAsString(view.registration())).doesNotContain("candidateStatisticsId","17");
    }

    @Test
    void diagnosticStringDoesNotExposeSourceValuesOrIdentifiers() {
        var result=ArchiveReadModel.compose(ID,master(),patient(ID_TEXT,"LINKED","123",null),
                candidate(ID_TEXT,"17",1,1),null,null);
        assertThat(result.toString()+result.identity()+result.patient()+result.registration())
                .doesNotContain(ID_TEXT,"00000123","synthetic-private");
        assertThatThrownBy(()->ArchiveReadModel.compose(0,master(),null,null,null,null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
