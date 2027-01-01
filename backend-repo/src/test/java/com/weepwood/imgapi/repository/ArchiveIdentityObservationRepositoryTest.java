package com.weepwood.imgapi.repository;

import com.weepwood.imgapi.entity.ArchiveIdentitySource.SourceKind;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.SourceObservation;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.SourceState;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;

import static com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.RegistrationState.*;
import static com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.ReviewState.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ArchiveIdentityObservationRepositoryTest {
    private static final String REVISION = "a".repeat(64);

    // Existing state matrix, with a synthetic version only for eligible observations.
    private static ArchiveIdentityObservationRepository.Observation classify(
            String identity,String resolution,Long id,Integer candidates,Integer version,
            Integer count,Integer allocated,Integer vacant) {
        boolean eligible = "COMPLETE".equals(identity)
                && ("UNIQUE_MATCH".equals(resolution) || "NO_MATCH".equals(resolution))
                && count != null && count > 0 && count < 51 && count.equals(allocated)
                && Integer.valueOf(0).equals(vacant);
        return ArchiveIdentityObservationRepository.classify(identity,resolution,id,candidates,version,
                count,allocated,vacant,count,eligible ? REVISION : null);
    }

    @Test
    void allocatedAndUniqueIsOnlyExistingMasterReview() {
        var o = classify("COMPLETE","UNIQUE_MATCH",Long.MAX_VALUE,1,1,1,1,0);
        assertThat(o.observedArchiveId()).isEqualTo("9223372036854775807");
        assertThat(o.registrationState()).isEqualTo(ALLOCATED);
        assertThat(o.reviewState()).isEqualTo(EXISTING_MASTER_REVIEW);
    }

    @Test
    void allocatedButNoMasterStillRequiresCreationEvidence() {
        var o = classify("COMPLETE","NO_MATCH",null,0,1,2,2,0);
        assertThat(o.observedArchiveId()).isNull();
        assertThat(o.reviewState()).isEqualTo(CREATE_EVIDENCE_REQUIRED);
    }

    @Test
    void noActiveRegistrationCannotAuthorizeExistingOrNewMaster() {
        for (var o : List.of(
                classify("COMPLETE","UNIQUE_MATCH",42L,1,1,0,0,0),
                classify("COMPLETE","NO_MATCH",null,0,1,0,0,0))) {
            assertThat(o.registrationState()).isEqualTo(UNKNOWN);
            assertThat(o.reviewState()).isEqualTo(REGISTRATION_REQUIRED);
        }
    }

    @Test
    void vacantConflictingAndCappedRegistrationBlockReviewCandidate() {
        var vacant = classify("COMPLETE","UNIQUE_MATCH",42L,1,1,1,0,1);
        var mixed = classify("COMPLETE","NO_MATCH",null,0,1,2,1,1);
        var capped = classify("COMPLETE","UNIQUE_MATCH",42L,1,1,51,51,0);
        assertThat(vacant.registrationState()).isEqualTo(VACANT);
        assertThat(mixed.registrationState()).isEqualTo(CONFLICT);
        assertThat(vacant.reviewState()).isEqualTo(REGISTRATION_CONFLICT);
        assertThat(mixed.reviewState()).isEqualTo(REGISTRATION_CONFLICT);
        assertThat(capped.registrationState()).isEqualTo(ArchiveIdentityObservationRepository.RegistrationState.LIMIT_REACHED);
        assertThat(capped.reviewState()).isEqualTo(ArchiveIdentityObservationRepository.ReviewState.LIMIT_REACHED);
    }

    @Test
    void incompleteOrAmbiguousIdentityCannotBecomeAnExistingOrCreateCandidate() {
        for (var o : List.of(
                classify("COMPLETE","AMBIGUOUS",null,2,1,1,1,0),
                classify("COMPLETE","CODE_CONFLICT",null,1,1,1,1,0),
                classify("SHELF_ONLY","SHELF_ONLY_CANDIDATE",null,1,1,1,1,0),
                classify("SHELF_ONLY","NO_MATCH",null,0,1,1,1,0),
                classify("IDENTITY_INSUFFICIENT","IDENTITY_INSUFFICIENT",null,0,1,0,0,0),
                classify("INVALID_CODE","INVALID_CODE",null,0,1,0,0,0))) {
            assertThat(o.reviewState()).isEqualTo(IDENTITY_REVIEW_REQUIRED);
            assertThat(o.observedArchiveId()).isNull();
        }
        var missing = classify("IDENTITY_INSUFFICIENT","IDENTITY_INSUFFICIENT",null,0,1,0,0,0);
        assertThat(missing.registrationState()).isEqualTo(NOT_CHECKED);
        assertThat(missing.registrationCountLowerBound()).isNull();
    }

    @Test
    void malformedOrUnknownContractFailsClosed() {
        assertThatThrownBy(() -> classify("COMPLETE","UNIQUE_MATCH",null,1,1,1,1,0)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> classify("COMPLETE","UNIQUE_MATCH",0L,1,1,1,1,0)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> classify("COMPLETE","UNIQUE_MATCH",42L,2,1,1,1,0)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> classify("COMPLETE","NO_MATCH",42L,0,1,1,1,0)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> classify("COMPLETE","NO_MATCH",null,0,2,1,1,0)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> classify("COMPLETE","NO_MATCH",null,0,1,2,1,0)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> classify("COMPLETE","NO_MATCH",null,0,1,52,52,0)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> classify("INVALID_CODE","INVALID_CODE",null,0,1,1,1,0)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> classify("COMPLETE","UNKNOWN",null,0,1,0,0,0)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> classify("COMPLETE","NO_MATCH",null,0,1,null,0,0)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void singleReadBindsOriginalCodesAndMapsBoundedObservation() throws Exception {
        var jdbc = mock(JdbcTemplate.class);
        var statement = mock(PreparedStatement.class);
        var rs = mock(ResultSet.class);
        when(rs.getString("identity_state")).thenReturn("COMPLETE");
        when(rs.getString("resolution_state")).thenReturn("UNIQUE_MATCH");
        when(rs.getObject("archive_id",Long.class)).thenReturn(42L);
        when(rs.getObject("candidate_count_lower_bound",Integer.class)).thenReturn(1);
        when(rs.getObject("rule_version",Integer.class)).thenReturn(1);
        when(rs.getObject("n",Integer.class)).thenReturn(1);
        when(rs.getObject("allocated",Integer.class)).thenReturn(1);
        when(rs.getObject("vacant",Integer.class)).thenReturn(0);
        when(rs.getObject("latest_count",Integer.class)).thenReturn(2);
        when(rs.getString("revision_fingerprint")).thenReturn(REVISION);
        when(jdbc.query(anyString(), any(PreparedStatementSetter.class),
                org.mockito.ArgumentMatchers.<RowMapper<ArchiveIdentityObservationRepository.Observation>>any()))
                .thenAnswer(call -> {
                    String sql=call.getArgument(0);
                    assertThat(sql).contains("archive_identity_key_v1","resolve_archive_identity_v1",
                            "mrr_shelf_registration_event","DISTINCT ON (s.source_key)","s.revision DESC LIMIT 51",
                            "CAST(? AS text)","a.xmin::text","revision_fingerprint","e.state<>'REVOKED'");
                    assertThat(sql).doesNotContain("010000001","020000001");
                    PreparedStatementSetter setter=call.getArgument(1);
                    setter.setValues(statement);
                    RowMapper<ArchiveIdentityObservationRepository.Observation> mapper=call.getArgument(2);
                    return List.of(mapper.mapRow(rs,0));
                });
        var result=new ArchiveIdentityObservationRepository(jdbc).observe("010000001","020000001");
        assertThat(result.reviewState()).isEqualTo(EXISTING_MASTER_REVIEW);
        assertThat(result.toString()).doesNotContain("010000001","020000001");
        verify(statement).setQueryTimeout(4);
        verify(statement).setString(1,"010000001");
        verify(statement).setString(2,"020000001");
        verify(jdbc).query(anyString(), any(PreparedStatementSetter.class),
                org.mockito.ArgumentMatchers.<RowMapper<ArchiveIdentityObservationRepository.Observation>>any());
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void missingDuplicateOrUnavailableReadNeverBecomesNoMatch() {
        var jdbc=mock(JdbcTemplate.class);
        var repository=new ArchiveIdentityObservationRepository(jdbc);
        var row=classify("COMPLETE","NO_MATCH",null,0,1,0,0,0);
        when(jdbc.query(anyString(), any(PreparedStatementSetter.class),
                org.mockito.ArgumentMatchers.<RowMapper<ArchiveIdentityObservationRepository.Observation>>any()))
                .thenReturn(List.of(),List.of(row,row)).thenThrow(new QueryTimeoutException("synthetic"));
        assertThatThrownBy(()->repository.observe("123",null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->repository.observe("123",null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->repository.observe("123",null)).isInstanceOf(QueryTimeoutException.class);
    }

    @Test
    void revokedSourcesCountTowardBoundAndCannotBeMistakenForCompleteEvidence() {
        var capped = ArchiveIdentityObservationRepository.classify("COMPLETE","UNIQUE_MATCH",42L,1,1,1,1,0,51,null);
        assertThat(capped.registrationState()).isEqualTo(ArchiveIdentityObservationRepository.RegistrationState.LIMIT_REACHED);
        assertThat(capped.registrationCountLowerBound()).isEqualTo(1);
        assertThat(capped.latestRegistrationCountLowerBound()).isEqualTo(51);
        assertThat(capped.revisionFingerprint()).isNull();
        var revoked = ArchiveIdentityObservationRepository.classify("COMPLETE","NO_MATCH",null,0,1,0,0,0,2,null);
        assertThat(revoked.registrationState()).isEqualTo(UNKNOWN);
        assertThat(revoked.latestRegistrationCountLowerBound()).isEqualTo(2);
        assertThat(revoked.reviewState()).isEqualTo(REGISTRATION_REQUIRED);
    }

    @Test
    void incompleteOrMalformedRevisionFailsClosed() {
        for (String digest : java.util.Arrays.asList(null,"bad","A".repeat(64))) {
            assertThatThrownBy(() -> ArchiveIdentityObservationRepository.classify(
                    "COMPLETE","UNIQUE_MATCH",42L,1,1,1,1,0,1,digest)).isInstanceOf(IllegalStateException.class);
        }
        assertThatThrownBy(() -> ArchiveIdentityObservationRepository.classify(
                "COMPLETE","NO_MATCH",null,0,1,1,1,0,0,REVISION)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ArchiveIdentityObservationRepository.classify(
                "COMPLETE","NO_MATCH",null,0,1,0,0,0,1,REVISION)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void internalRevisionDoesNotEnterOrdinaryJsonOrDiagnosticText() throws Exception {
        var observation = classify("COMPLETE","UNIQUE_MATCH",42L,1,1,1,1,0);
        assertThat(observation.revisionFingerprint()).isEqualTo(REVISION);
        assertThat(observation.toString()).doesNotContain(REVISION);
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(observation))
                .doesNotContain("revisionFingerprint",REVISION);
    }

    @Test
    void fourSourceKindsUseFixedPrimaryKeyQueriesAndSameObservationStatement() throws Exception {
        for (SourceKind kind : SourceKind.values()) {
            var jdbc = mock(JdbcTemplate.class);
            var statement = mock(PreparedStatement.class);
            var rs = mock(ResultSet.class);
            long id = kind == SourceKind.BOX ? Long.MAX_VALUE : 17L;
            String table = switch (kind) {
                case STATISTICS -> "app.mr_statistics";
                case SCAN -> "app.mr_scan";
                case BOX -> "app.mr_archive_box_record";
                case PATIENT -> "app.mr_patient";
            };
            when(rs.getObject("source_id",Long.class)).thenReturn(id);
            when(rs.getString("source_state")).thenReturn("OBSERVED");
            when(rs.getString("source_bah")).thenReturn("010000001");
            when(rs.getString("source_sjh")).thenReturn("020000001");
            when(rs.getObject("source_archive_id",Long.class)).thenReturn(42L);
            when(rs.getString("source_fingerprint")).thenReturn("b".repeat(64));
            when(rs.getString("identity_state")).thenReturn("COMPLETE");
            when(rs.getString("resolution_state")).thenReturn("UNIQUE_MATCH");
            when(rs.getObject("archive_id",Long.class)).thenReturn(42L);
            when(rs.getObject("candidate_count_lower_bound",Integer.class)).thenReturn(1);
            when(rs.getObject("rule_version",Integer.class)).thenReturn(1);
            when(rs.getObject("n",Integer.class)).thenReturn(1);
            when(rs.getObject("allocated",Integer.class)).thenReturn(1);
            when(rs.getObject("vacant",Integer.class)).thenReturn(0);
            when(rs.getObject("latest_count",Integer.class)).thenReturn(2);
            when(rs.getString("revision_fingerprint")).thenReturn(REVISION);
            when(rs.getString("peer_state")).thenReturn("PARTIAL_NO_CONFLICT");
            when(rs.getObject("peer_statistics",Integer.class)).thenReturn(1);
            when(rs.getObject("peer_boxes",Integer.class)).thenReturn(1);
            when(rs.getObject("peer_patients",Integer.class)).thenReturn(1);
            when(rs.getString("peer_fingerprint")).thenReturn("c".repeat(64));
            when(jdbc.query(anyString(), any(PreparedStatementSetter.class),
                    org.mockito.ArgumentMatchers.<RowMapper<SourceObservation>>any())).thenAnswer(call -> {
                String sql=call.getArgument(0);
                assertThat(sql).contains("FROM "+table+" s","WHERE s.id=?","archive-source-observation-v1",
                        "to_jsonb(s),s.xmin::text","archive_identity_key_v1(i.bah,i.sjh)",
                        "resolve_archive_identity_v1(i.bah,i.sjh)","s.revision DESC LIMIT 51");
                assertThat(sql).doesNotContain("010000001","020000001","FOR UPDATE");
                assertThat(sql).contains("archive-peer-observation-v1","PARTIAL_NO_CONFLICT","patient_peers>1",
                        "app.numeric_code_key(x.bah)=o.bah_key","app.numeric_code_key(x.sjh)=o.shelf_key",
                        "x.archive_id=o.archive_id","ORDER BY kind,id");
                assertThat(sql).doesNotContain("FROM app.mr_scan x");
                if (kind == SourceKind.SCAN) assertThat(sql).contains("coalesce(s.uploadflag<>0,false)");
                if (kind == SourceKind.BOX) assertThat(sql).contains("coalesce(s.status='NORMAL',false)");
                PreparedStatementSetter setter=call.getArgument(1);
                setter.setValues(statement);
                RowMapper<SourceObservation> mapper=call.getArgument(2);
                return List.of(mapper.mapRow(rs,0));
            });
            var result = new ArchiveIdentityObservationRepository(jdbc).observeSource(kind,id);
            assertThat(result.state()).isEqualTo(SourceState.OBSERVED);
            assertThat(result.snapshot().kind()).isEqualTo(kind);
            assertThat(result.snapshot().sourceId()).isEqualTo(id);
            assertThat(result.snapshot().bah()).isEqualTo("010000001");
            assertThat(result.snapshot().sjh()).isEqualTo("020000001");
            assertThat(result.snapshot().linkedArchiveId()).isEqualTo(42L);
            assertThat(result.snapshot().sourceFingerprint()).isEqualTo("b".repeat(64));
            assertThat(result.identity().revisionFingerprint()).isEqualTo(REVISION);
            assertThat(result.peers().state()).isEqualTo(ArchiveIdentityPeerObservation.State.PARTIAL_NO_CONFLICT);
            assertThat(result.peers().fingerprint()).isEqualTo("c".repeat(64));
            assertThat(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(result))
                    .doesNotContain("snapshot","identity","peers","010000001",REVISION,"c".repeat(64));
            assertThat(result.toString()).doesNotContain("010000001",REVISION);
            verify(statement).setQueryTimeout(4);
            if (kind == SourceKind.BOX) verify(statement).setLong(1,id);
            else verify(statement).setInt(1,(int) id);
            verify(jdbc).query(anyString(), any(PreparedStatementSetter.class),
                    org.mockito.ArgumentMatchers.<RowMapper<SourceObservation>>any());
            verifyNoMoreInteractions(jdbc);
        }
    }

    @Test
    void missingDuplicateAndFailedSourceReadsAreDistinct() {
        var jdbc=mock(JdbcTemplate.class);
        var repository=new ArchiveIdentityObservationRepository(jdbc);
        var row=new SourceObservation(SourceState.INACTIVE,null,null,null);
        when(jdbc.query(anyString(), any(PreparedStatementSetter.class),
                org.mockito.ArgumentMatchers.<RowMapper<SourceObservation>>any()))
                .thenReturn(List.of(),List.of(row,row)).thenThrow(new QueryTimeoutException("synthetic"));
        assertThat(repository.observeSource(SourceKind.SCAN,17).state()).isEqualTo(SourceState.MISSING);
        assertThatThrownBy(()->repository.observeSource(SourceKind.SCAN,17)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->repository.observeSource(SourceKind.SCAN,17)).isInstanceOf(QueryTimeoutException.class);
    }

    @Test
    void inactiveAndOversizedSourcesDoNotYieldSnapshots() throws Exception {
        for (String state : List.of("INACTIVE","CODE_LIMIT")) {
            var jdbc=mock(JdbcTemplate.class);
            var rs=mock(ResultSet.class);
            when(rs.getObject("source_id",Long.class)).thenReturn(17L);
            when(rs.getString("source_state")).thenReturn(state);
            when(jdbc.query(anyString(),any(PreparedStatementSetter.class),
                    org.mockito.ArgumentMatchers.<RowMapper<SourceObservation>>any())).thenAnswer(call -> {
                RowMapper<SourceObservation> mapper=call.getArgument(2);
                return List.of(mapper.mapRow(rs,0));
            });
            var result=new ArchiveIdentityObservationRepository(jdbc).observeSource(SourceKind.SCAN,17);
            assertThat(result.state()).isEqualTo(SourceState.valueOf(state));
            assertThat(result.snapshot()).isNull();
            assertThat(result.identity()).isNull();
        }
    }

    @Test
    void wrongSourceIdAndInvalidSourceEvidenceAreRejected() throws Exception {
        var jdbc=mock(JdbcTemplate.class);
        var rs=mock(ResultSet.class);
        when(rs.getObject("source_id",Long.class)).thenReturn(18L,17L,17L);
        when(rs.getString("source_state")).thenReturn("OBSERVED","INACTIVE");
        when(rs.getString("source_fingerprint")).thenReturn("bad","b".repeat(64));
        when(jdbc.query(anyString(),any(PreparedStatementSetter.class),
                org.mockito.ArgumentMatchers.<RowMapper<SourceObservation>>any())).thenAnswer(call -> {
            RowMapper<SourceObservation> mapper=call.getArgument(2);
            return List.of(mapper.mapRow(rs,0));
        });
        var repository=new ArchiveIdentityObservationRepository(jdbc);
        for (int i=0;i<3;i++) {
            assertThatThrownBy(()->repository.observeSource(SourceKind.SCAN,17)).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void invalidSourceKeysAreRejectedBeforeJdbc() {
        var jdbc=mock(JdbcTemplate.class);
        var repository=new ArchiveIdentityObservationRepository(jdbc);
        assertThatThrownBy(()->repository.observeSource(null,17)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->repository.observeSource(SourceKind.BOX,0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->repository.observeSource(SourceKind.PATIENT,Long.MAX_VALUE)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(jdbc);
    }

    @Test
    void oversizedSourceInputRejectedBeforeJdbc() {
        var jdbc=mock(JdbcTemplate.class);
        var repository=new ArchiveIdentityObservationRepository(jdbc);
        assertThatThrownBy(()->repository.observe("1".repeat(2001),null)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(jdbc);
    }
}
