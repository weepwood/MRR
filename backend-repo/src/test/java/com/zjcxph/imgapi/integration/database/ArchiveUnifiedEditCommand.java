package com.zjcxph.imgapi.integration.database;

import com.zjcxph.imgapi.exception.BusinessException;
import com.zjcxph.imgapi.security.MedicalAccess;
import com.zjcxph.imgapi.service.DataQualityRepairOrderService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Isolated command envelope, never a Bean or a replacement for the live service. */
final class ArchiveUnifiedEditCommand {
    enum Family {
        SCAN("mr_scan","pages"), BOX("mr_archive_box_record","remark");
        final String table, field;
        Family(String table,String field){this.table=table;this.field=field;}
    }
    enum Action { EDIT, APPLY }
    record Command(UUID operation, Family family, long source, Action action, long version,
                   String snapshot, Long order, Map<String,String> fields) {
        @Override public String toString(){return "UnifiedEditCommand[redacted]";}
    }
    record Version(long revision,String snapshot){}
    record Result(String state,String reason){}
    private final JdbcTemplate db;
    private final MedicalAccess access;
    private final DataQualityRepairOrderService orders;
    private final TransactionTemplate tx;
    private final boolean enabled;
    ArchiveUnifiedEditCommand(JdbcTemplate db,MedicalAccess access,DataQualityRepairOrderService orders,
                              PlatformTransactionManager manager){this(db,access,orders,manager,false);}
    ArchiveUnifiedEditCommand(JdbcTemplate db,MedicalAccess access,DataQualityRepairOrderService orders,
                              PlatformTransactionManager manager,boolean enabled){
        this.db=db;this.access=access;this.orders=orders;this.enabled=enabled;
        tx=new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setTimeout(12);
    }
    private long authorize(Action action){
        return (action==Action.EDIT?access.requireCurrentWrite("record:edit"):
            access.requireCurrentWrite("system:manage","record:manage")).getId();
    }
    private static Result reject(String reason){return new Result("REJECTED",reason);}
    private String snapshot(Family f,long id,boolean lock){
        return db.query("SELECT encode(sha256(convert_to(jsonb_build_array(to_jsonb(s),s.xmin::text)::text,'UTF8')),'hex') FROM app."
                +f.table+" s WHERE id=?"+(lock?" FOR UPDATE":""),(r,n)->r.getString(1),id).stream().findFirst().orElse(null);
    }
    Version version(Family f,long id){
        return tx.execute(t->new Version(db.queryForObject("SELECT coalesce((SELECT revision FROM app.mrr_test_w4_edit_revision WHERE family=? AND source_id=?),0)",Long.class,f.name(),id),snapshot(f,id,false)));
    }
    private static String digest(Command c){
        try{
            var md=MessageDigest.getInstance("SHA-256");
            for(String value:Arrays.asList(c.family.name(),Long.toString(c.source),c.action.name(),Long.toString(c.version),
                    c.snapshot,Objects.toString(c.order,null),c.fields.get(c.family.field))){
                if(value==null){md.update((byte)0);continue;}
                byte[] bytes=value.getBytes(StandardCharsets.UTF_8);md.update((byte)1);
                md.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());md.update(bytes);
            }
            return HexFormat.of().formatHex(md.digest());
        }catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static boolean valid(Command c){
        return c!=null&&c.operation!=null&&!c.operation.equals(new UUID(0,0))&&c.family!=null&&c.action!=null&&c.source>0
            &&(c.family!=Family.SCAN||c.source<=Integer.MAX_VALUE)&&c.version>=0&&c.snapshot!=null&&c.snapshot.matches("[0-9a-f]{64}")&&c.fields!=null;
    }
    private static boolean fieldsAllowed(Command c){
        if(c.action==Action.APPLY)return c.order!=null&&c.order>0&&c.fields.isEmpty();
        if(c.order!=null||!c.fields.keySet().equals(Set.of(c.family.field)))return false;
        String value=c.fields.get(c.family.field);
        if(c.family==Family.BOX)return value!=null&&value.length()<=1000;
        try{return value!=null&&Integer.parseInt(value)>=0;}catch(NumberFormatException e){return false;}
    }
    private Result finish(UUID id,Result result){
        if(db.update("UPDATE app.mrr_test_w4_edit_command SET state=?,reason=? WHERE operation_id=? AND state='IN_PROGRESS'",result.state,result.reason,id)!=1)
            throw new IllegalStateException("command terminal conflict");
        db.update("INSERT INTO app.mrr_test_w4_edit_event VALUES (?,'OUTCOME',?)",id,result.state);
        return result;
    }
    Result run(Command input){
        if(!enabled)return new Result("OFF","DISABLED");
        if(!valid(input))return reject("INVALID_COMMAND");
        var c=new Command(input.operation,input.family,input.source,input.action,input.version,input.snapshot,input.order,
            Collections.unmodifiableMap(new HashMap<>(input.fields)));
        if(!fieldsAllowed(c))return reject("FIELD_OWNERSHIP");
        String digest=digest(c);
        Result prior=tx.execute(t->{
            long actor=authorize(c.action);
            int n=db.update("INSERT INTO app.mrr_test_w4_edit_command VALUES (?,?,?,'IN_PROGRESS','ADMITTED') ON CONFLICT DO NOTHING",c.operation,actor,digest);
            if(n==1){
                db.update("INSERT INTO app.mrr_test_w4_edit_event VALUES (?,'INTENT','ADMITTED')",c.operation);
                return null;
            }
            var row=db.queryForMap("SELECT actor_id,digest,state,reason FROM app.mrr_test_w4_edit_command WHERE operation_id=?",c.operation);
            return Objects.equals(row.get("actor_id"),actor)&&Objects.equals(row.get("digest"),digest)?
                new Result((String)row.get("state"),(String)row.get("reason")):reject("IDEMPOTENCY_CONFLICT");
        });
        if(prior!=null)return prior;
        try{return tx.execute(t->{
            long actor=authorize(c.action);
            var admission=db.queryForMap("SELECT actor_id,digest,state FROM app.mrr_test_w4_edit_command WHERE operation_id=? FOR NO KEY UPDATE",c.operation);
            if(!Objects.equals(admission.get("actor_id"),actor)||!digest.equals(admission.get("digest"))||!"IN_PROGRESS".equals(admission.get("state")))
                throw new IllegalStateException("admission changed");
            // Same legacy order -> master -> source lock order for APPLY.
            if(c.action==Action.APPLY){
                var rows=db.queryForList("SELECT entity_type,entity_id,status,approved_by,approved_at>clock_timestamp()-interval '24 hours' AS fresh FROM app.mrr_data_quality_repair_order WHERE id=? FOR UPDATE",c.order);
                if(rows.size()!=1)return finish(c.operation,reject("ORDER_REQUIRED"));
                var order=rows.getFirst();
                if(!c.family.table.equals(order.get("entity_type"))||!Long.toString(c.source).equals(String.valueOf(order.get("entity_id")))
                    ||!"APPROVED".equals(order.get("status"))||!Objects.equals(actor,order.get("approved_by"))||!Boolean.TRUE.equals(order.get("fresh")))
                    return finish(c.operation,reject("ORDER_REQUIRED"));
                db.execute("LOCK TABLE app.mr_archive IN SHARE MODE NOWAIT");
            }
            String current=snapshot(c.family,c.source,true);
            if(current==null)return finish(c.operation,reject("SOURCE_MISSING"));
            db.update("INSERT INTO app.mrr_test_w4_edit_revision(family,source_id) VALUES (?,?) ON CONFLICT DO NOTHING",c.family.name(),c.source);
            long rev=db.queryForObject("SELECT revision FROM app.mrr_test_w4_edit_revision WHERE family=? AND source_id=? FOR UPDATE",Long.class,c.family.name(),c.source);
            if(rev!=c.version||!current.equals(c.snapshot))return finish(c.operation,reject("REVISION_CHANGED"));
            if(c.action==Action.EDIT){
                String value=c.fields.get(c.family.field);
                int n=c.family==Family.SCAN?
                    db.update("UPDATE app.mr_scan SET pages=? WHERE id=?",Integer.parseInt(value),c.source):
                    db.update("UPDATE app.mr_archive_box_record SET remark=?,updated_at=clock_timestamp() WHERE id=?",value,c.source);
                if(n!=1)throw new IllegalStateException("edit source missing");
            }else{
                var candidate=db.queryForMap("SELECT r.resolution_state,r.archive_id FROM app."+c.family.table+
                    " s CROSS JOIN LATERAL app.resolve_archive_identity_v1(s.bah,s.sjh) r WHERE s.id=?",c.source);
                Long target=db.queryForObject("SELECT target_archive_id FROM app.mrr_data_quality_repair_order WHERE id=?",Long.class,c.order);
                if(!"UNIQUE_MATCH".equals(candidate.get("resolution_state"))||!Objects.equals(target,candidate.get("archive_id")))
                    return finish(c.operation,reject("IDENTITY_REVIEW_REQUIRED"));
                // Real proxy: legacy approval, fingerprint, candidate checks and business audit are not bypassed.
                var result=orders.apply(c.order,actor);
                if(!"APPLIED".equals(result.status()))throw new IllegalStateException("order did not apply");
            }
            if(db.update("UPDATE app.mrr_test_w4_edit_revision SET revision=revision+1 WHERE family=? AND source_id=? AND revision=?",c.family.name(),c.source,rev)!=1)
                throw new IllegalStateException("revision update failed");
            return finish(c.operation,new Result("COMMITTED","APPLIED"));
        });}catch(BusinessException e){
            // TransactionTemplate has completed rollback before a known business conflict reaches here.
            // Unknown database/commit errors are deliberately left IN_PROGRESS.
            if(!Integer.valueOf(409).equals(e.getCode()))throw e;
            return tx.execute(t->finish(c.operation,reject("ORDER_CONFLICT")));
        }
    }
}
