package com.weepwood.imgapi.service;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.ArchiveRecordMapper;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository;
import com.weepwood.imgapi.repository.ArchiveReadObservationRepository;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ArchiveReadModel.*;
import com.weepwood.imgapi.utils.AuthContext;
import com.weepwood.imgapi.utils.EncounterReadIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.sql.Connection;

/** Internal candidate only. No controller, export, cache or write integration. */
@Service
public class ArchiveReadAssemblyService {
    private final ArchiveRecordMapper masters;
    private final ArchiveIdentityObservationRepository identities;
    private final SearchService patients;
    private final ArchiveReadObservationRepository sources;
    private final MedicalAccess access;
    private final JdbcTemplate jdbc;

    public ArchiveReadAssemblyService(ArchiveRecordMapper masters, ArchiveIdentityObservationRepository identities,
            SearchService patients, ArchiveReadObservationRepository sources, MedicalAccess access, JdbcTemplate jdbc) {
        this.masters=masters;this.identities=identities;this.patients=patients;this.sources=sources;this.access=access;this.jdbc=jdbc;
    }

    // Do not join a caller's possibly weaker isolation or uncommitted write snapshot.
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ, timeout=5, propagation=Propagation.REQUIRES_NEW)
    public ReadView observe(long id) {
        if(id<=0) throw new BusinessException(400,"无效病案主档编号");
        var actor=AuthContext.getCurrentUser();
        if(actor==null || actor.getId()==null || actor.getId()<=0) throw new BusinessException(401,"请先登录");
        if(!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || !Integer.valueOf(Connection.TRANSACTION_REPEATABLE_READ)
                        .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()))
            throw new IllegalStateException("Archive read requires a read-only repeatable-read transaction");
        jdbc.execute("SET LOCAL statement_timeout='4s'");
        jdbc.execute("SET LOCAL lock_timeout='1s'");
        // Conservative union of existing reconciliation and exact patient read permissions.
        // No new disclosure endpoint; actual admission/audit remains a future gate.
        access.require(actor.getId(),"system:manage","record:manage","system:read","record:read","search:read");
        var master=masters.findIdentityById(id);
        if(master==null) return ArchiveReadModel.compose(id,new MasterObservation(null,null),null,null,null,null);
        if(!Long.valueOf(id).equals(master.id()) || EncounterReadIdentity.read(master.bah(),master.sjh())==null)
            return ArchiveReadModel.compose(id,new MasterObservation(master,null),null,null,null,null);
        var observed=new MasterObservation(master,identities.observe(master.bah(),master.sjh()));
        var gate=ArchiveReadModel.compose(id,observed,null,null,null,null);
        if(gate.identity().state()!=IdentityState.UNIQUE_OBSERVED) return gate;
        // No catch-and-continue on database errors: a failed PG statement may
        // abort the whole snapshot. Only invalid observed values degrade locally.
        return ArchiveReadModel.compose(id,observed,patients.observePatientByArchive(id,master.bah(),master.sjh()),
                sources.statistics(id),sources.images(id),sources.boxes(id));
    }
}
