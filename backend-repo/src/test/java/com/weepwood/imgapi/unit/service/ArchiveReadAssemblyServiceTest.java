package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.entity.PatientReadObservation;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.ArchiveRecordMapper;
import com.weepwood.imgapi.mapper.ArchiveRecordMapper.IdentityRow;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.Observation;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.RegistrationState;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.ReviewState;
import com.weepwood.imgapi.repository.ArchiveReadObservationRepository;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ArchiveReadAssemblyService;
import com.weepwood.imgapi.service.ArchiveReadModel.*;
import com.weepwood.imgapi.service.SearchService;
import com.weepwood.imgapi.utils.AuthContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Connection;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ArchiveReadAssemblyServiceTest {
    private static final long ID=42L;
    private final ArchiveRecordMapper masters=mock(ArchiveRecordMapper.class);
    private final ArchiveIdentityObservationRepository identities=mock(ArchiveIdentityObservationRepository.class);
    private final SearchService patients=mock(SearchService.class);
    private final ArchiveReadObservationRepository sources=mock(ArchiveReadObservationRepository.class);
    private final MedicalAccess access=mock(MedicalAccess.class);
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final ArchiveReadAssemblyService service=new ArchiveReadAssemblyService(masters,identities,patients,sources,access,jdbc);

    @BeforeEach
    void context() {
        var actor=new AuthSession();
        actor.setId(7L);
        AuthContext.setCurrentUser(actor);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.setCurrentTransactionReadOnly(true);
        TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(Connection.TRANSACTION_REPEATABLE_READ);
    }

    @AfterEach
    void cleanup() {
        AuthContext.clear();
        TransactionSynchronizationManager.setActualTransactionActive(false);
        TransactionSynchronizationManager.setCurrentTransactionReadOnly(false);
        TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(null);
    }

    private void unique() {
        when(masters.findIdentityById(ID)).thenReturn(new IdentityRow(ID,"000123",null));
        when(identities.observe("000123",null)).thenReturn(new Observation("COMPLETE","UNIQUE_MATCH","42",1,
                RegistrationState.UNKNOWN,0,0,1,ReviewState.REGISTRATION_REQUIRED,null));
    }

    @Test
    void checksAuthorizationBeforeDataAndReusesExistingReadersInOrder() {
        unique();
        when(patients.observePatientByArchive(ID,"000123",null)).thenReturn(new PatientReadObservation("42","UNLINKED",null,null));
        when(sources.statistics(ID)).thenReturn(new StatisticsObservation("42","SINGLE_SOURCE_CANDIDATE","17",1,1));
        when(sources.images(ID)).thenReturn(new ImageObservation("42",1001L));
        when(sources.boxes(ID)).thenReturn(new BoxObservation("42",51));
        var result=service.observe(ID);
        assertThat(result.identity().state()).isEqualTo(IdentityState.UNIQUE_OBSERVED);
        assertThat(result.patient().state()).isEqualTo(PatientState.UNLINKED);
        assertThat(result.registration().candidateStatisticsId()).isEqualTo("17");
        assertThat(result.images().state()).isEqualTo(CoverageState.LIMIT_REACHED);
        assertThat(result.images().activeLinkedRowCount()).isNull();
        assertThat(result.images().activeLinkedRowCountLowerBound()).isEqualTo(1001L);
        assertThat(result.physicalLocation().state()).isEqualTo(LocationState.LIMIT_REACHED);
        var ordered=inOrder(jdbc,access,masters,identities,patients,sources);
        ordered.verify(jdbc).execute("SET LOCAL statement_timeout='4s'");
        ordered.verify(jdbc).execute("SET LOCAL lock_timeout='1s'");
        ordered.verify(access).require(7L,"system:manage","record:manage","system:read","record:read","search:read");
        ordered.verify(masters).findIdentityById(ID);
        ordered.verify(identities).observe("000123",null);
        ordered.verify(patients).observePatientByArchive(ID,"000123",null);
        ordered.verify(sources).statistics(ID);
        ordered.verify(sources).images(ID);
        ordered.verify(sources).boxes(ID);
        verifyNoMoreInteractions(masters,identities,patients,sources);
    }

    @Test
    void noMasterStopsAllOtherReads() {
        assertThat(service.observe(ID).identity().state()).isEqualTo(IdentityState.MASTER_NOT_FOUND);
        verifyNoInteractions(identities,patients,sources);
    }

    @Test
    void invalidOrWrongMasterStopsBeforeResolver() {
        when(masters.findIdentityById(ID)).thenReturn(new IdentityRow(ID,"123","456"),new IdentityRow(43L,"123",null));
        for(int i=0;i<2;i++) assertThat(service.observe(ID).identity().state()).isEqualTo(IdentityState.REVIEW_REQUIRED);
        verifyNoInteractions(identities,patients,sources);
    }

    @Test
    void ambiguousResolutionDoesNotReadSourceAttributes() {
        when(masters.findIdentityById(ID)).thenReturn(new IdentityRow(ID,"123",null));
        when(identities.observe("123",null)).thenReturn(new Observation("COMPLETE","AMBIGUOUS",null,2,
                RegistrationState.UNKNOWN,0,0,1,ReviewState.IDENTITY_REVIEW_REQUIRED,null));
        assertThat(service.observe(ID).identity().state()).isEqualTo(IdentityState.REVIEW_REQUIRED);
        verifyNoInteractions(patients,sources);
    }

    @Test
    void noActorOrInvalidTargetNeverQueries() {
        AuthContext.clear();
        assertThatThrownBy(()->service.observe(ID)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(401));
        assertThatThrownBy(()->service.observe(0)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(400));
        verifyNoInteractions(jdbc,access,masters,identities,patients,sources);
    }

    @Test
    void deniesUnverifiedTransactionContextBeforeQuery() {
        TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(Connection.TRANSACTION_READ_COMMITTED);
        assertThatThrownBy(()->service.observe(ID)).isInstanceOf(IllegalStateException.class);
        TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(Connection.TRANSACTION_REPEATABLE_READ);
        TransactionSynchronizationManager.setCurrentTransactionReadOnly(false);
        assertThatThrownBy(()->service.observe(ID)).isInstanceOf(IllegalStateException.class);
        TransactionSynchronizationManager.setCurrentTransactionReadOnly(true);
        TransactionSynchronizationManager.setActualTransactionActive(false);
        assertThatThrownBy(()->service.observe(ID)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(jdbc,access,masters,identities,patients,sources);
    }

    @Test
    void authorizationFailureDoesNotReadMedicalData() {
        when(access.require(7L,"system:manage","record:manage","system:read","record:read","search:read"))
                .thenThrow(new BusinessException(403,"没有操作权限"));
        assertThatThrownBy(()->service.observe(ID)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(403));
        verifyNoInteractions(masters,identities,patients,sources);
    }

    @Test
    void databaseTimeoutAbortsAssemblyInsteadOfReturningFalseZeroOrPartialResult() {
        unique();
        when(sources.statistics(ID)).thenThrow(new QueryTimeoutException("synthetic"));
        assertThatThrownBy(()->service.observe(ID)).isInstanceOf(QueryTimeoutException.class);
        verify(sources,never()).images(anyLong());
        verify(sources,never()).boxes(anyLong());
    }

    @Test
    void assemblyDeclaresIndependentReadOnlySnapshotWithBudget() throws Exception {
        var tx=ArchiveReadAssemblyService.class.getMethod("observe",long.class).getAnnotation(Transactional.class);
        assertThat(tx.readOnly()).isTrue();
        assertThat(tx.isolation()).isEqualTo(Isolation.REPEATABLE_READ);
        assertThat(tx.propagation()).isEqualTo(Propagation.REQUIRES_NEW);
        assertThat(tx.timeout()).isEqualTo(5);
    }
}
