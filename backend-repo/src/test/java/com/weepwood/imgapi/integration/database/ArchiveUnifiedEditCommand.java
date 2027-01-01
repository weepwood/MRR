package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.DataQualityRepairOrderService;
import com.weepwood.imgapi.service.PatientImportService;
import org.springframework.mock.web.MockMultipartFile;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Isolated command envelope, never a Bean or a replacement for the live service. */
final class ArchiveUnifiedEditCommand {
    enum Family {
        SCAN("mr_scan","pages"), BOX("mr_archive_box_record","remark"), PATIENT("mr_patient","department");
        final String table, field;
        Family(String table,String field){this.table=table;this.field=field;}
    }
    enum Action { EDIT, APPLY, CREATE_SOURCE }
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
    private final PatientImportService patients;
    private final Runnable afterAdmission, beforeCommit;
    static final String ABSENT="0".repeat(64);
    static final List<String> PATIENT_COLUMNS=List.of("bah","sjh","name","idcard","ruyuan","admissiontime","department","bingqu","chuangwei");
    static final Set<String> PATIENT_EDIT=Set.of("department","bingqu","chuangwei");
    ArchiveUnifiedEditCommand(JdbcTemplate db,MedicalAccess access,DataQualityRepairOrderService orders,
                              PlatformTransactionManager manager){this(db,access,orders,manager,false);}
    ArchiveUnifiedEditCommand(JdbcTemplate db,MedicalAccess access,DataQualityRepairOrderService orders,
                              PlatformTransactionManager manager,boolean enabled){
        this(db,access,orders,manager,enabled,null);
    }
    ArchiveUnifiedEditCommand(JdbcTemplate db,MedicalAccess access,DataQualityRepairOrderService orders,
                              PlatformTransactionManager manager,boolean enabled,PatientImportService patients){
        this(db,access,orders,manager,enabled,patients,()->{});
    }
    ArchiveUnifiedEditCommand(JdbcTemplate db,MedicalAccess access,DataQualityRepairOrderService orders,
                              PlatformTransactionManager manager,boolean enabled,PatientImportService patients,Runnable afterAdmission){
        this(db,access,orders,manager,enabled,patients,afterAdmission,()->{});
    }
    ArchiveUnifiedEditCommand(JdbcTemplate db,MedicalAccess access,DataQualityRepairOrderService orders,
                              PlatformTransactionManager manager,boolean enabled,PatientImportService patients,Runnable afterAdmission,Runnable beforeCommit){
        this.db=db;this.access=access;this.orders=orders;this.enabled=enabled;this.patients=patients;
        this.afterAdmission=Objects.requireNonNull(afterAdmission);this.beforeCommit=Objects.requireNonNull(beforeCommit);
        tx=new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setTimeout(12);
    }
    private long authorize(Action action){
        return (action!=Action.APPLY?access.requireCurrentWrite("record:edit"):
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
            var values=new ArrayList<>(Arrays.asList(c.family.name(),Long.toString(c.source),c.action.name(),Long.toString(c.version),
                    c.snapshot,Objects.toString(c.order,null)));
            // Preserve old digest contract for the two previous command families.
            if(c.family==Family.PATIENT){
                values.add("PATIENT_FIELDS_V1");
                new TreeMap<>(c.fields).forEach((key,value)->{values.add(key);values.add(value);});
            }else values.add(c.fields.get(c.family.field));
            for(String value:values){
                if(value==null){md.update((byte)0);continue;}
                byte[] bytes=value.getBytes(StandardCharsets.UTF_8);md.update((byte)1);
                md.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());md.update(bytes);
            }
            return HexFormat.of().formatHex(md.digest());
        }catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static boolean valid(Command c){
        return c!=null&&c.operation!=null&&!c.operation.equals(new UUID(0,0))&&c.family!=null&&c.action!=null
            &&(c.action==Action.CREATE_SOURCE?c.family==Family.PATIENT&&c.source==0&&c.version==0&&ABSENT.equals(c.snapshot):c.source>0)
            &&(c.family==Family.BOX||c.source<=Integer.MAX_VALUE)&&c.version>=0&&c.snapshot!=null&&c.snapshot.matches("[0-9a-f]{64}")&&c.fields!=null;
    }
    private static boolean fieldsAllowed(Command c){
        if(c.family==Family.PATIENT){
            if(c.order!=null||c.action==Action.APPLY||c.fields.isEmpty()||c.fields.containsKey(null))return false;
            if(c.action==Action.CREATE_SOURCE){
                if(!PATIENT_COLUMNS.containsAll(c.fields.keySet())||c.fields.get("bah")==null)return false;
            }else if(!PATIENT_EDIT.containsAll(c.fields.keySet()))return false;
            return c.fields.values().stream().allMatch(v->v!=null&&v.length()<=2000);
        }
        if(c.action==Action.CREATE_SOURCE)return false;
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
        if("COMMITTED".equals(result.state))beforeCommit.run(); // still inside business transaction
        return result;
    }
    Result run(Command input){
        if(!enabled)return new Result("OFF","DISABLED");
        if(!valid(input))return reject("INVALID_COMMAND");
        var c=new Command(input.operation,input.family,input.source,input.action,input.version,input.snapshot,input.order,
            Collections.unmodifiableMap(new HashMap<>(input.fields)));
        if(!fieldsAllowed(c))return reject("FIELD_OWNERSHIP");
        if(c.family==Family.PATIENT&&patients==null)return reject("PATIENT_ADAPTER_REQUIRED");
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
        afterAdmission.run(); // test-only crash boundary, durable INTENT already committed
        try{return tx.execute(t->{
            long actor=authorize(c.action);
            var admission=db.queryForMap("SELECT actor_id,digest,state FROM app.mrr_test_w4_edit_command WHERE operation_id=? FOR NO KEY UPDATE",c.operation);
            if(!Objects.equals(admission.get("actor_id"),actor)||!digest.equals(admission.get("digest"))||!"IN_PROGRESS".equals(admission.get("state")))
                throw new IllegalStateException("admission changed");
            if(c.family==Family.PATIENT){
                // Isolated, conservative table fences. The real importer takes the same advisory lock.
                db.execute("SELECT pg_advisory_xact_lock(hashtext('mrr.patient.import'))");
                db.execute("LOCK TABLE app.mr_archive IN SHARE MODE NOWAIT");
                db.execute("LOCK TABLE app.mr_patient IN SHARE ROW EXCLUSIVE MODE NOWAIT");
                if(c.action==Action.CREATE_SOURCE)return createPatient(c);
            }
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
            if(c.family==Family.PATIENT){
                var row=db.queryForMap("SELECT bah,sjh,archive_id FROM app.mr_patient WHERE id=?",c.source);
                String reason=patientIdentity((String)row.get("bah"),(String)row.get("sjh"),(Long)row.get("archive_id"),c.source);
                if(reason!=null)return finish(c.operation,reject(reason));
                for(var e:new TreeMap<>(c.fields).entrySet()){
                    if(db.update("UPDATE app.mr_patient SET "+e.getKey()+"=? WHERE id=?",e.getValue(),c.source)!=1)
                        throw new IllegalStateException("patient source missing");
                }
            }else if(c.action==Action.EDIT){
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
    // Only complete M1 identity, no automatic association. Multiple plausible
    // patient encounters are rejected even if there is no master yet.
    private String patientIdentity(String bah,String sjh,Long linked,long self){
        var k=db.queryForMap("SELECT * FROM app.archive_identity_key_v1(?,?)",bah,sjh);
        var r=db.queryForMap("SELECT resolution_state,archive_id FROM app.resolve_archive_identity_v1(?,?)",bah,sjh);
        if(!"COMPLETE".equals(k.get("identity_state")))return "IDENTITY_INCOMPLETE";
        String state=(String)r.get("resolution_state");
        if(!Set.of("NO_MATCH","UNIQUE_MATCH").contains(state))return "IDENTITY_"+state;
        if(linked!=null&&(!"UNIQUE_MATCH".equals(state)||!linked.equals(r.get("archive_id"))))return "IDENTITY_LINK_CONFLICT";
        String b=(String)k.get("bah_key"),s=(String)k.get("shelf_key");
        boolean peer=Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS (
              SELECT 1 FROM app.mr_patient p
              CROSS JOIN LATERAL app.archive_identity_key_v1(p.bah,p.sjh) k
              WHERE p.id<>? AND (
                app.numeric_code_key(p.sjh)=?
                OR (length(?)<8 AND app.numeric_code_key(p.bah)=?)
                OR (app.numeric_code_key(p.bah)=? AND
                    (length(?)<8 OR k.identity_state<>'COMPLETE' OR k.shelf_key=?))
                OR p.archive_id=CAST(? AS bigint)
              ) LIMIT 1)
            """,Boolean.class,self,s,s,s,b,b,s,r.get("archive_id")));
        return peer?"IDENTITY_PATIENT_PEER":null;
    }
    private static String csv(String value){return "\""+Objects.toString(value,"").replace("\"","\"\"")+"\"";}
    private Result createPatient(Command c){
        String body=String.join(",",PATIENT_COLUMNS)+"\n"+String.join(",",PATIENT_COLUMNS.stream().map(k->csv(c.fields.get(k))).toList())+"\n";
        var file=new MockMultipartFile("file","synthetic.csv","text/csv",body.getBytes(StandardCharsets.UTF_8));
        try{
            var dry=patients.importPatients(file,true);
            if(!dry.canImport()||dry.validRows()!=1)return finish(c.operation,reject("SOURCE_INVALID"));
            var row=db.queryForMap("SELECT bah,sjh FROM pg_temp.mrr_patient_import_stage");
            String reason=patientIdentity((String)row.get("bah"),(String)row.get("sjh"),null,0);
            if(reason!=null)return finish(c.operation,reject(reason));
            var actual=patients.importPatients(file,false);
            if(!actual.canImport()||actual.insertedRows()!=1)throw new IllegalStateException("patient import postcondition");
            if(db.queryForObject("""
                SELECT count(*) FROM app.mr_patient p JOIN pg_temp.mrr_patient_import_stage s
                ON p.bah IS NOT DISTINCT FROM s.bah AND p.sjh IS NOT DISTINCT FROM s.sjh
                WHERE p.archive_id IS NULL
                """,Long.class)!=1)throw new IllegalStateException("patient source-only postcondition");
            return finish(c.operation,new Result("COMMITTED","SOURCE_CREATED"));
        }catch(IOException e){throw new UncheckedIOException(e);}
    }

}
