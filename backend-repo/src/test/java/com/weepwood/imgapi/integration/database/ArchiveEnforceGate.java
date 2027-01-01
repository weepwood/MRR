package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.exception.BusinessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import static com.weepwood.imgapi.integration.database.ArchiveUnifiedEditCommand.*;

/** Test-only controller. Its independent control transaction holds the row fence
 * across the unified command's two transactions. No production role or endpoint. */
final class ArchiveEnforceGate {
    record State(String mode,boolean latched,long generation){}
    private final JdbcTemplate db;
    private final ArchiveUnifiedEditCommand command;
    private final TransactionTemplate tx;
    private final boolean enabled;
    private final Runnable beforeCommand;
    enum Profile { SCAN_ONLY, EXTENDED }
    private final Profile profile;
    ArchiveEnforceGate(JdbcTemplate db,PlatformTransactionManager manager,ArchiveUnifiedEditCommand command){
        this(db,manager,command,false,()->{});
    }
    ArchiveEnforceGate(JdbcTemplate db,PlatformTransactionManager manager,ArchiveUnifiedEditCommand command,boolean enabled,Runnable beforeCommand){
        this(db,manager,command,enabled,beforeCommand,Profile.SCAN_ONLY);
    }
    ArchiveEnforceGate(JdbcTemplate db,PlatformTransactionManager manager,ArchiveUnifiedEditCommand command,boolean enabled,Runnable beforeCommand,Profile profile){
        this.db=db;this.command=command;this.enabled=enabled;this.beforeCommand=beforeCommand;this.profile=Objects.requireNonNull(profile);
        tx=new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setTimeout(25);
    }
    private State state(boolean locked){
        return db.queryForObject("SELECT mode,latched,generation FROM app.mrr_test_w5_gate WHERE singleton"+(locked?" FOR UPDATE":""),
            (r,n)->new State(r.getString(1),r.getBoolean(2),r.getLong(3)));
    }
    State state(){return state(false);}
    private State lock(){
        db.execute("SET LOCAL lock_timeout='8s'");
        db.execute("SET LOCAL statement_timeout='10s'");
        return state(true);
    }
    private boolean healthy(){
        if(!profile.name().equals(db.queryForObject("SELECT profile FROM app.mrr_test_w5_gate WHERE singleton",String.class)))return false;
        // Reject a restored legacy grant before admitting any new command.
        if(!Boolean.TRUE.equals(db.queryForObject("""
            SELECT NOT EXISTS(
              SELECT 1 FROM unnest(ARRAY['mrr_w5_legacy','mrr_w5_scheduler']) AS r(role_name)
              CROSS JOIN unnest(ARRAY['mr_scan','mr_archive_box_record','mr_patient','mr_statistics','mr_archive','mrr_data_quality_repair_order','mrr_data_quality_repair_event','mrr_test_w4_edit_command','mrr_test_w4_edit_event','mrr_test_w4_edit_revision']) AS t(table_name)
              WHERE has_any_column_privilege(r.role_name,'app.'||t.table_name,'INSERT,UPDATE')
                 OR has_table_privilege(r.role_name,'app.'||t.table_name,'DELETE,TRUNCATE,TRIGGER')
            )
            """,Boolean.class)))return false;
        return Boolean.TRUE.equals(db.queryForObject("""
            SELECT NOT EXISTS(
              SELECT 1 FROM app.mrr_test_w4_edit_command c
              LEFT JOIN app.mrr_test_w4_edit_event i ON i.operation_id=c.operation_id AND i.phase='INTENT'
              LEFT JOIN app.mrr_test_w4_edit_event o ON o.operation_id=c.operation_id AND o.phase='OUTCOME'
              WHERE c.state='IN_PROGRESS' OR i.operation_id IS NULL OR i.observation<>'ADMITTED'
                 OR o.operation_id IS NULL OR o.observation<>c.state
            )
            """,Boolean.class));
    }
    private State change(State s,String mode,boolean latched,String reason){
        long generation=s.generation+1;
        if(db.update("UPDATE app.mrr_test_w5_gate SET mode=?,latched=?,generation=? WHERE singleton AND generation=?",mode,latched,generation,s.generation)!=1)
            throw new IllegalStateException("gate generation mismatch");
        db.update("INSERT INTO app.mrr_test_w5_transition VALUES (?,?,?,?)",generation,mode,latched,reason);
        return new State(mode,latched,generation);
    }
    boolean enable(boolean approved){
        if(!enabled||!approved)return false; // synthetic operator approval only
        return Boolean.TRUE.equals(tx.execute(t->{
            State s=lock();
            if(s.latched||!healthy())return false;
            if(s.mode.equals("ENFORCE"))return true;
            change(s,"ENFORCE",false,"APPROVED_ENABLE");return true;
        }));
    }
    State off(){
        return tx.execute(t->{
            State s=lock();
            if(s.mode.equals("OFF"))return s;
            return change(s,"OFF",s.latched,"MANUAL_OFF");
        });
    }
    boolean reset(boolean approved){
        if(!enabled||!approved)return false;
        return Boolean.TRUE.equals(tx.execute(t->{
            State s=lock();
            if(!s.mode.equals("OFF")||!s.latched||!healthy())return false;
            change(s,"OFF",false,"APPROVED_RESET");return true;
        }));
    }
    Result run(Command c){
        if(!enabled)return new Result("OFF","DISABLED");
        return tx.execute(t->{
            State s=lock();
            if(s.latched)return new Result("OFF","CIRCUIT_OPEN");
            if(!s.mode.equals("ENFORCE"))return new Result("OFF","DISABLED");
            if(!healthy()){
                change(s,"OFF",true,"HEALTH_UNAVAILABLE");return new Result("OFF","CIRCUIT_OPEN");
            }
            if(!allowed(c))return new Result("REJECTED","DOMAIN_NOT_APPROVED");
            try{
                beforeCommand.run();
                return command.run(c);
            }catch(BusinessException e){
                if(Integer.valueOf(401).equals(e.getCode())||Integer.valueOf(403).equals(e.getCode()))
                    return new Result("REJECTED","AUTHORIZATION");
                change(s,"OFF",true,"EXECUTION_FAULT");
                return new Result("UNAVAILABLE","OUTCOME_UNKNOWN");
            }catch(RuntimeException e){
                // No invented terminal outcome. The command's independent INTENT
                // remains available for explicit recovery when the business tx fails.
                change(s,"OFF",true,"EXECUTION_FAULT");
                return new Result("UNAVAILABLE","OUTCOME_UNKNOWN");
            }
        });
    }
    private boolean allowed(Command c){
        if(c==null||c.family()==null||c.action()==null)return false;
        if(c.family()==Family.SCAN&&c.action()==Action.EDIT)return true;
        return profile==Profile.EXTENDED&&(
            c.family()==Family.BOX&&c.action()==Action.EDIT
            ||(c.family()==Family.SCAN||c.family()==Family.BOX)&&c.action()==Action.APPLY
            ||c.family()==Family.PATIENT&&(c.action()==Action.EDIT||c.action()==Action.CREATE_SOURCE));
    }
    /** Explicit recovery, under the same control row lock as every candidate.
     * IN_PROGRESS plus atomic business/OUTCOME means there was no business commit.
     * No automatic retry or invented success. */
    boolean recoverGap(UUID id,boolean approved){
        if(!enabled||!approved||id==null)return false;
        return Boolean.TRUE.equals(tx.execute(t->{
            State s=lock();
            if(!s.latched||!s.mode.equals("OFF")||!profile.name().equals(db.queryForObject("SELECT profile FROM app.mrr_test_w5_gate WHERE singleton",String.class)))return false;
            var rows=db.queryForList("SELECT state FROM app.mrr_test_w4_edit_command WHERE operation_id=? FOR UPDATE",id);
            if(rows.size()!=1||!"IN_PROGRESS".equals(rows.getFirst().get("state")))return false;
            var events=db.queryForList("SELECT phase,observation FROM app.mrr_test_w4_edit_event WHERE operation_id=?",id);
            if(!events.equals(List.of(Map.of("phase","INTENT","observation","ADMITTED"))))return false;
            if(db.update("UPDATE app.mrr_test_w4_edit_command SET state='REJECTED',reason='RECOVERED_NO_COMMIT' WHERE operation_id=? AND state='IN_PROGRESS'",id)!=1)
                throw new IllegalStateException("gap state changed");
            db.update("INSERT INTO app.mrr_test_w4_edit_event VALUES (?,'OUTCOME','REJECTED')",id);
            change(s,"OFF",true,"APPROVED_GAP_RECOVERY");
            return true;
        }));
    }

}
