package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.PatientImportService;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import com.weepwood.imgapi.utils.AuthContext;
import org.junit.jupiter.api.*;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static com.weepwood.imgapi.integration.database.ArchiveUnifiedEditCommand.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({MedicalAccess.class,PatientImportService.class,TabularImportFileReader.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchivePatientUnifiedCommandExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager manager;
    @Autowired MedicalAccess access;
    @Autowired PatientImportService patients;
    ArchiveUnifiedEditCommand command;
    long doctor,nurse,admin;
    boolean guarded;
    static final List<String> TABLES=List.of("mr_patient","mr_scan","mr_archive_box_record","mr_statistics","mr_archive");
    @BeforeEach void setup() throws Exception{
        assertThat(Boolean.getBoolean("mrr.test.w4.patient.synthetic")).isTrue();
        assertThat(db.queryForObject("SHOW data_directory",String.class)).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(db.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        for(String table:TABLES)assertThat(count(table)).as(table).isZero();
        guarded=true;
        db.execute(new ClassPathResource("contracts/w4-unified-edit.sql").getContentAsString(StandardCharsets.UTF_8));
        doctor=actor("DOCTOR");nurse=actor("NURSE");admin=actor("ADMIN");as(doctor);
        assertThat(AopUtils.isAopProxy(patients)).isTrue();
        command=new ArchiveUnifiedEditCommand(db,access,null,manager,true,patients);
    }
    @AfterEach void cleanup(){
        AuthContext.clear();if(!guarded)return;
        db.execute("DROP TABLE IF EXISTS app.mrr_test_w4_edit_event,app.mrr_test_w4_edit_command,app.mrr_test_w4_edit_revision");
        for(String table:TABLES)db.update("DELETE FROM app."+table);
        for(long actor:new long[]{doctor,nurse,admin})if(actor>0)db.update("DELETE FROM app.mr_auth_user WHERE id=?",actor);
    }
    long actor(String role){return db.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!',?,'active',false) RETURNING id",Long.class,"synthetic-w4-patient-"+UUID.randomUUID(),role);}
    void as(long actor){var session=new AuthSession();session.setId(actor);AuthContext.setCurrentUser(session);}
    long count(String table){return db.queryForObject("SELECT count(*) FROM app."+table,Long.class);}
    long master(String bah,String sjh){return db.queryForObject("INSERT INTO app.mr_archive(bah,sjh,patient_name,inpatient_department) VALUES (?,?,'synthetic-master','archive-dept') RETURNING id",Long.class,bah,sjh);}
    long patient(String bah,String sjh,Long fk){return db.queryForObject("INSERT INTO app.mr_patient(bah,sjh,archive_id,name,department,bingqu,chuangwei) VALUES (?,?,?,'synthetic-patient','old','old','old') RETURNING id",Long.class,bah,sjh,fk);}
    Map<String,List<String>> protectedRows(){
        var m=new TreeMap<String,List<String>>();
        for(String t:TABLES)if(!t.equals("mr_patient"))m.put(t,db.queryForList("SELECT to_jsonb(s)::text FROM app."+t+" s ORDER BY id",String.class));
        return m;
    }
    List<String> sourceRows(){return db.queryForList("SELECT to_jsonb(p)::text FROM app.mr_patient p ORDER BY id",String.class);}
    Map<String,String> fields(String bah,String sjh){
        var m=new HashMap<>(Map.of("bah",bah,"name","synthetic-only","idcard","synthetic-id","ruyuan","2026-01-01",
            "admissiontime","2026-01-01 10:00:00","department","synthetic-dept","bingqu","ward","chuangwei","bed"));
        if(sjh!=null)m.put("sjh",sjh);return m;
    }
    Command create(Map<String,String> fields){return new Command(UUID.randomUUID(),Family.PATIENT,0,Action.CREATE_SOURCE,0,ABSENT,null,fields);}
    Command edit(long id,Version v,Map<String,String> fields){return new Command(UUID.randomUUID(),Family.PATIENT,id,Action.EDIT,v.revision(),v.snapshot(),null,fields);}
    void pair(Command c,String terminal){
        assertThat(db.queryForList("SELECT phase,observation FROM app.mrr_test_w4_edit_event WHERE operation_id=? ORDER BY phase",c.operation()))
            .containsExactly(Map.of("phase","INTENT","observation","ADMITTED"),Map.of("phase","OUTCOME","observation",terminal));
        assertThat(db.queryForObject("SELECT state FROM app.mrr_test_w4_edit_command WHERE operation_id=?",String.class,c.operation())).isEqualTo(terminal);
    }
    void run(Command c,String reason,String state){
        assertThat(command.run(c)).isEqualTo(new Result(state,reason));pair(c,state);
    }
    @Test void realImportSourceOnlyWithAndWithoutMasterAndDistinctEncounters(){
        long existing=master("10310001","7910001");
        db.update("INSERT INTO app.mr_scan(archive_id,bah,sjh,uploadflag) VALUES (?,?,?,1)",existing,"10310001","7910001");
        db.update("INSERT INTO app.mr_archive_box_record(archive_id,bah,sjh,box_no) VALUES (?,?,?,'synthetic')",existing,"10310001","7910001");
        var before=protectedRows();
        for(var input:List.of(fields("10310001","7910001"),fields("10310001","7910002"),fields("0012345",null))){
            var c=create(input);run(c,"SOURCE_CREATED","COMMITTED");
            var rows=sourceRows();
            assertThat(command.run(c)).isEqualTo(new Result("COMMITTED","SOURCE_CREATED"));
            assertThat(sourceRows()).isEqualTo(rows);
        }
        assertThat(count("mr_patient")).isEqualTo(3);
        assertThat(db.queryForObject("SELECT count(*) FROM app.mr_patient WHERE archive_id IS NULL",Long.class)).isEqualTo(3);
        assertThat(db.queryForMap("SELECT bah,name,idcard,ruyuan::text AS ruyuan,admissiontime,department,bingqu,chuangwei FROM app.mr_patient WHERE bah='0012345'"))
            .containsExactlyInAnyOrderEntriesOf(Map.of("bah","0012345","name","synthetic-only","idcard","synthetic-id","ruyuan","2026-01-01",
                "admissiontime","2026-01-01 10:00:00","department","synthetic-dept","bingqu","ward","chuangwei","bed"));
        assertThat(protectedRows()).isEqualTo(before);
        assertThat(count("mr_archive")).isEqualTo(1);assertThat(count("mrr_test_w4_edit_event")).isEqualTo(6);
        System.out.println("W4_PATIENT_CREATE source_commits=3 source_replay=3 master_new=0 link_new=0 pairs=3");
    }
    @Test void ambiguityAndConflictRejectedWithoutSourceOrMasterChanges(){
        master("10310002","7910002");master("10310002","07910002");
        master("10310003","7910003");
        patient("10310004","7910004",null);
        patient("10310005",null,null);
        patient("10310006","7910006",null);
        var before=protectedRows();var sources=sourceRows();
        var cases=List.of(
            Map.entry(fields("10310002","7910002"),"IDENTITY_AMBIGUOUS"),
            Map.entry(fields("10399999","7910003"),"IDENTITY_CODE_CONFLICT"),
            Map.entry(fields("10310004","07910004"),"IDENTITY_PATIENT_PEER"),
            Map.entry(fields("10310005","7910005"),"IDENTITY_PATIENT_PEER"),
            Map.entry(fields("10399999","7910006"),"IDENTITY_PATIENT_PEER"),
            Map.entry(fields("10310007",null),"IDENTITY_INCOMPLETE"),
            Map.entry(fields("12345","12346"),"IDENTITY_INCOMPLETE"));
        for(var c:cases)run(create(c.getKey()),c.getValue(),"REJECTED");
        assertThat(sourceRows()).isEqualTo(sources);assertThat(protectedRows()).isEqualTo(before);
        assertThat(count("mrr_test_w4_edit_event")).isEqualTo(14);
        System.out.println("W4_PATIENT_AMBIGUITY master_ambiguous=1 master_conflict=1 peer_conflict=3 incomplete=2 pairs=7 source_changes=0");
    }
    @Test void sourceFieldOwnershipAndRealRoleGate(){
        var c=create(fields("10310008","7910008"));
        assertThat(new ArchiveUnifiedEditCommand(db,access,null,manager).run(c).state()).isEqualTo("OFF");
        for(String field:List.of("id","archive_id","patient_name","page_count","box_no","source_ref","unknown")){
            var bad=fields("10310008","7910008");bad.put(field,"1");
            assertThat(command.run(create(bad)).reason()).isEqualTo("FIELD_OWNERSHIP");
        }
        as(nurse);assertThatThrownBy(()->command.run(c)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(403));
        AuthContext.clear();assertThatThrownBy(()->command.run(c)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(401));
        as(doctor);run(c,"SOURCE_CREATED","COMMITTED");
        long id=db.queryForObject("SELECT id FROM app.mr_patient",Long.class);
        var v=command.version(Family.PATIENT,id);
        for(String field:List.of("id","archive_id","bah","sjh","name","idcard","ruyuan","admissiontime","patient_name","unknown"))
            assertThat(command.run(edit(id,v,Map.of(field,"1"))).reason()).isEqualTo("FIELD_OWNERSHIP");
        assertThat(command.run(new Command(UUID.randomUUID(),Family.PATIENT,id,Action.APPLY,v.revision(),v.snapshot(),1L,Map.of())).reason()).isEqualTo("FIELD_OWNERSHIP");
        assertThat(count("mrr_test_w4_edit_event")).isEqualTo(2);
        assertThat(count("mr_archive")).isZero();assertThat(count("mr_patient")).isEqualTo(1);
        System.out.println("W4_PATIENT_ACL whitelist_reject=18 permission_reject=2 off=1 source_commit=1 pairs=1");
    }
    @Test void linkedSourceEditPreservesIdentityAndRejectsStaleVersionAndWrongTarget(){
        long target=master("10310009","7910009"),wrong=master("10310010","7910010");
        long id=patient("10310009","7910009",target),wrongId=patient("10310011","7910011",wrong);
        var before=protectedRows();var v=command.version(Family.PATIENT,id);
        String untouched=db.queryForObject("SELECT (to_jsonb(p)-'department'-'bingqu'-'chuangwei')::text FROM app.mr_patient p WHERE id=?",String.class,id);
        var c=edit(id,v,Map.of("department","new","bingqu","new-ward","chuangwei","new-bed"));
        run(c,"APPLIED","COMMITTED");
        assertThat(command.run(c).state()).isEqualTo("COMMITTED");
        assertThat(command.version(Family.PATIENT,id).revision()).isEqualTo(1);
        assertThat(db.queryForMap("SELECT department,bingqu,chuangwei FROM app.mr_patient WHERE id=?",id))
            .containsExactlyInAnyOrderEntriesOf(Map.of("department","new","bingqu","new-ward","chuangwei","new-bed"));
        assertThat(db.queryForObject("SELECT (to_jsonb(p)-'department'-'bingqu'-'chuangwei')::text FROM app.mr_patient p WHERE id=?",String.class,id)).isEqualTo(untouched);
        run(edit(id,v,Map.of("department","stale")),"REVISION_CHANGED","REJECTED");
        run(edit(wrongId,command.version(Family.PATIENT,wrongId),Map.of("department","bad")),"IDENTITY_LINK_CONFLICT","REJECTED");
        assertThat(command.run(new Command(c.operation(),Family.PATIENT,id,Action.EDIT,v.revision(),v.snapshot(),null,Map.of("department","different"))).reason()).isEqualTo("IDEMPOTENCY_CONFLICT");
        as(admin);assertThat(command.run(c).reason()).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(protectedRows()).isEqualTo(before);assertThat(count("mrr_test_w4_edit_event")).isEqualTo(6);
        System.out.println("W4_PATIENT_EDIT source_update=1 replay=1 stale=1 wrong_link=1 idempotency_conflict=2 pairs=3");
    }
    @Test void auditFaultsRollbackRealPatientImportAndPreventReplay(){
        var c=create(fields("10310012","7910012"));
        db.execute("ALTER TABLE app.mrr_test_w4_edit_event ADD CHECK (phase<>'OUTCOME')");
        assertThatThrownBy(()->command.run(c)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(count("mr_patient")).isZero();assertThat(count("mr_archive")).isZero();
        assertThat(command.run(c)).isEqualTo(new Result("IN_PROGRESS","ADMITTED"));
        assertThat(db.queryForList("SELECT phase,observation FROM app.mrr_test_w4_edit_event WHERE operation_id=?",c.operation()))
            .containsExactly(Map.of("phase","INTENT","observation","ADMITTED"));
        db.execute("ALTER TABLE app.mrr_test_w4_edit_event ADD CHECK (phase<>'INTENT') NOT VALID");
        var other=create(fields("10310013","7910013"));
        assertThatThrownBy(()->command.run(other)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(count("mrr_test_w4_edit_command")).isEqualTo(1);assertThat(count("mrr_test_w4_edit_event")).isEqualTo(1);
        assertThat(count("mr_patient")).isZero();assertThat(count("mr_archive")).isZero();
        System.out.println("W4_PATIENT_AUDIT intent_failure=1 outcome_failure=1 retained_gap=1 replay_no_write=1 residual=0");
    }
    @Test void normalizedIdentityConcurrentCreatesAndNativeValidation(){
        var first=create(fields("10310014","7910014"));
        var alias=create(fields("10310014","07910014"));
        var pool=Executors.newFixedThreadPool(2);
        var ready=new CountDownLatch(2);var gate=new CountDownLatch(1);
        try{
            java.util.function.Function<Command,Callable<Result>> task=c->()->{
                as(doctor);
                try{ready.countDown();if(!gate.await(5,TimeUnit.SECONDS))throw new IllegalStateException("barrier");
                    return command.run(c);
                }finally{AuthContext.clear();}
            };
            var a=pool.submit(task.apply(first));var b=pool.submit(task.apply(alias));
            assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue();gate.countDown();
            var ra=a.get(15,TimeUnit.SECONDS);var rb=b.get(15,TimeUnit.SECONDS);
            assertThat(List.of(ra,rb)).containsExactlyInAnyOrder(new Result("COMMITTED","SOURCE_CREATED"),new Result("REJECTED","IDENTITY_PATIENT_PEER"));
            pair(first,ra.state());pair(alias,rb.state());
        }catch(Exception e){throw new IllegalStateException(e);}
        finally{
            gate.countDown();pool.shutdownNow();
            try{assertThat(pool.awaitTermination(15,TimeUnit.SECONDS)).isTrue();}
            catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
        }
        assertThat(count("mr_patient")).isEqualTo(1);
        var before=sourceRows();var invalid=fields("10310015","7910015");invalid.put("ruyuan","2026-02-30");
        run(create(invalid),"SOURCE_INVALID","REJECTED");
        assertThat(sourceRows()).isEqualTo(before);assertThat(count("mr_archive")).isZero();
        assertThat(db.queryForObject("SELECT count(*) FROM app.mr_patient WHERE archive_id IS NOT NULL",Long.class)).isZero();
        assertThat(count("mrr_test_w4_edit_event")).isEqualTo(6);
        System.out.println("W4_PATIENT_RACE contenders=2 source_commit=1 peer_reject=1 native_invalid=1 pairs=3 master_new=0 link_new=0");
    }

}
