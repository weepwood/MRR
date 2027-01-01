package com.weepwood.imgapi.service;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.utils.AuthContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Internal candidate only: deliberately not a Spring bean or HTTP route.
 * ADAPTER is a verified dual-read adapter, not an approved single-path rollout.
 */
public class ArchiveReadRollout {
    public enum Mode { OFF, SHADOW, ADAPTER }
    public enum Reason { CONFIG, INVALID_CONFIG, DIFFERENCE, CANDIDATE_FAILURE }
    public record State(Mode mode,int sampleBps,int maxConcurrent,long generation,boolean tripped,Reason reason) {}
    public record Counts(long shadows,long adapted,long skipped,long trips,int active,int peak) {}
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(ArchiveReadRollout.class);
    private final ArchiveReconciliationService legacy;
    private final JdbcTemplate jdbc;
    private final MedicalAccess access;
    private final TransactionTemplate tx;
    private State state=new State(Mode.OFF,0,1,0,false,Reason.CONFIG);
    private final Set<Long> activeActors=new HashSet<>();
    private int peak;
    private long shadows,adapted,skipped,trips;
    public ArchiveReadRollout(ArchiveReconciliationService legacy,JdbcTemplate jdbc,MedicalAccess access,PlatformTransactionManager manager) {
        this.legacy=legacy;this.jdbc=jdbc;this.access=access;
        tx=new TransactionTemplate(manager);
        tx.setReadOnly(true);tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);tx.setTimeout(5);
    }
    public synchronized State state(){return state;}
    public synchronized Counts counts(){return new Counts(shadows,adapted,skipped,trips,activeActors.size(),peak);}
    /** Trusted in-process configuration; no request parameter is consulted. A trip is latched until restart/explicit reviewed replacement. */
    public synchronized void configure(String requested,int sampleBps,int maxConcurrent){
        Mode next;
        Reason reason=Reason.CONFIG;
        try{next=Mode.valueOf(requested);if(sampleBps<0||sampleBps>10000||maxConcurrent<1||maxConcurrent>2)throw new IllegalArgumentException();}
        catch(IllegalArgumentException|NullPointerException e){next=Mode.OFF;sampleBps=0;maxConcurrent=1;reason=Reason.INVALID_CONFIG;}
        if(state.tripped()&&next!=Mode.OFF)return;
        if(next==Mode.ADAPTER&&state.mode()!=Mode.SHADOW&&state.mode()!=Mode.ADAPTER)throw new IllegalStateException("Shadow required");
        state=new State(next,sampleBps,maxConcurrent,state.generation()+1,state.tripped(),reason);
        log.info("Archive rollout state={} reason={}",next,reason);
    }
    private synchronized void trip(Reason reason){
        if(!state.tripped()){
            state=new State(Mode.OFF,0,state.maxConcurrent(),state.generation()+1,true,reason);
            trips++;log.warn("Archive rollout disabled: reason={}",reason);
        }
    }
    private synchronized boolean acquire(State ticket,long actor){
        if(state.generation()!=ticket.generation()||activeActors.size()>=ticket.maxConcurrent()||activeActors.contains(actor)){
            skipped++;return false;
        }
        activeActors.add(actor);peak=Math.max(peak,activeActors.size());return true;
    }
    private synchronized void release(long actor){activeActors.remove(actor);}
    private synchronized ArchiveReconciliationService.Page choose(State ticket,ArchiveReconciliationService.Page old,ArchiveReconciliationService.Page candidate){
        if(!old.equals(candidate)){trip(Reason.DIFFERENCE);return old;}
        shadows++;
        if(ticket.mode()==Mode.ADAPTER&&state.generation()==ticket.generation()){adapted++;return candidate;}
        return old;
    }
    public ArchiveReconciliationService.Page page(String kind,Long after,Long upper,int limit){
        State ticket=state();
        if(ticket.mode()==Mode.OFF||!"MASTER".equals(kind)||ThreadLocalRandom.current().nextInt(10000)>=ticket.sampleBps())
            return legacy.page(kind,after,upper,limit);
        var actor=AuthContext.getCurrentUser();
        if(actor==null||actor.getId()==null)return legacy.page(kind,after,upper,limit);
        long id=actor.getId();
        if(!acquire(ticket,id))return legacy.page(kind,after,upper,limit);
        try{
            return tx.execute(status->{
                // The existing path remains the authority, including invalid inputs and permission denial.
                var old=legacy.page(kind,after,upper,limit);
                Object savepoint=status.createSavepoint();
                try{
                    try{access.require(id,"system:manage","record:manage","system:read","record:read","search:read");}
                    catch(BusinessException denied){
                        if(denied.getCode()!=403)throw denied;
                        status.releaseSavepoint(savepoint);
                        synchronized(this){skipped++;}
                        return old;
                    }
                    var candidate=candidate(after,old.upperId(),limit);
                    status.releaseSavepoint(savepoint);
                    return choose(ticket,old,candidate);
                }catch(RuntimeException failure){
                    trip(Reason.CANDIDATE_FAILURE);
                    // SQL errors may abort PG transactions. Only a successful rollback
                    // to the same-snapshot savepoint permits returning the prior old result.
                    status.rollbackToSavepoint(savepoint);
                    status.releaseSavepoint(savepoint);
                    return old;
                }
            });
        }finally{release(id);}
    }
    protected ArchiveReconciliationService.Page candidate(Long after,String upper,int limit){
        if(upper==null)return new ArchiveReconciliationService.Page(List.of(),null,null);
        var rows=jdbc.queryForList("""
            WITH page AS MATERIALIZED (
                SELECT id,bah,sjh FROM app.mr_archive WHERE id>? AND id<=? ORDER BY id LIMIT ?
            )
            SELECT p.id::text AS id,k.identity_state,r.resolution_state,r.candidate_count_lower_bound,r.rule_version
            FROM page p CROSS JOIN LATERAL app.archive_identity_key_v1(p.bah,p.sjh) k
            CROSS JOIN LATERAL app.resolve_archive_identity_v1(p.bah,p.sjh) r ORDER BY p.id
            """,after==null?Long.MIN_VALUE:after,Long.parseLong(upper),limit+1);
        var visible=List.copyOf(rows.subList(0,Math.min(limit,rows.size())));
        return new ArchiveReconciliationService.Page(visible,upper,rows.size()>limit?String.valueOf(visible.getLast().get("id")):null);
    }
}
