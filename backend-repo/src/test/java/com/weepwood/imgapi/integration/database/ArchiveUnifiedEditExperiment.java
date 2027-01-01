package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.*;
import com.weepwood.imgapi.service.impl.DataQualityServiceImpl;
import com.weepwood.imgapi.utils.AuthContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.weepwood.imgapi.integration.database.ArchiveUnifiedEditCommand.*;

@MybatisTest(properties={"app.data-quality.repair-enabled=true","app.data-quality.async-enabled=false"})
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({MedicalAccess.class,DataQualityRepairOrderService.class,ArchiveUnifiedEditExperiment.Dependencies.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveUnifiedEditExperiment extends PostgresqlIntegrationTestSupport {
    @TestConfiguration static class Dependencies {
        @Bean DataQualityService quality(JdbcTemplate jdbc){return new DataQualityServiceImpl(jdbc,new SimpleMeterRegistry());}
    }
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager manager;
    @Autowired MedicalAccess access;
    @Autowired DataQualityRepairOrderService orders;
    @MockitoBean CacheManager caches;
    @MockitoBean DeploymentReadinessService readiness;
    @MockitoBean MaintenanceModeService maintenance;
    long proposer,approver,doctor,nurse;
    boolean guarded;
    ArchiveUnifiedEditCommand command;
    static final List<String> TABLES=List.of("mr_scan","mr_archive_box_record","mr_statistics","mr_patient","mr_archive");
    @BeforeEach void setup() throws Exception{
        assertThat(Boolean.getBoolean("mrr.test.w4.edit.synthetic")).isTrue();
        assertThat(db.queryForObject("SHOW data_directory",String.class)).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(db.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        for(String table:TABLES)assertThat(count(table)).as(table).isZero();
        assertThat(count("mrr_data_quality_repair_order")).isZero();
        guarded=true;
        db.execute(new ClassPathResource("contracts/w4-unified-edit.sql").getContentAsString(StandardCharsets.UTF_8));
        proposer=actor("ADMIN");approver=actor("ADMIN");doctor=actor("DOCTOR");nurse=actor("NURSE");
        command=new ArchiveUnifiedEditCommand(db,access,orders,manager,true);
        assertThat(AopUtils.isAopProxy(orders)).isTrue();
    }
    @AfterEach void cleanup(){
        AuthContext.clear();if(!guarded)return;
        db.execute("DROP TABLE IF EXISTS app.mrr_test_w4_edit_event,app.mrr_test_w4_edit_command,app.mrr_test_w4_edit_revision");
        db.update("DELETE FROM app.mrr_data_quality_repair_event");
        db.update("DELETE FROM app.mrr_data_quality_repair_order");
        db.update("DELETE FROM app.mrr_data_quality_issue");
        db.update("DELETE FROM app.mrr_data_quality_run");
        for(String table:TABLES)db.update("DELETE FROM app."+table);
        for(long id:new long[]{proposer,approver,doctor,nurse})if(id>0)db.update("DELETE FROM app.mr_auth_user WHERE id=?",id);
    }
    long actor(String role){return db.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!',?,'active',false) RETURNING id",Long.class,"synthetic-w4-edit-"+UUID.randomUUID(),role);}
    void as(long actor){var session=new AuthSession();session.setId(actor);AuthContext.setCurrentUser(session);}
    long count(String table){return db.queryForObject("SELECT count(*) FROM app."+table,Long.class);}
    record Fixture(Family family,long source,long master,long issue,long order){}
    Fixture fixture(Family f,int n){
        String bah=Integer.toString(7632100+n);
        long source=f==Family.SCAN?
            db.queryForObject("INSERT INTO app.mr_scan(bah,filename,uploadflag,pages) VALUES (?,'synthetic.png',1,5) RETURNING id",Long.class,bah):
            db.queryForObject("INSERT INTO app.mr_archive_box_record(bah,box_no,status,remark) VALUES (?,'A','NORMAL','initial') RETURNING id",Long.class,bah);
        assertThat(fk(f,source)).isNull();
        long master=db.queryForObject("INSERT INTO app.mr_archive(bah) VALUES (?) RETURNING id",Long.class,bah);
        long run=db.queryForObject("INSERT INTO app.mrr_data_quality_run(status,triggered_by) VALUES ('SUCCESS','synthetic') RETURNING id",Long.class);
        String check=f==Family.SCAN?"SCAN_ARCHIVE_LINK_MISSING_ESTIMATED":"BOX_ARCHIVE_LINK_MISSING";
        long issue=db.queryForObject("INSERT INTO app.mrr_data_quality_issue(run_id,check_code,check_name,severity,entity_type,entity_id,bah,detail) VALUES (?,?,'synthetic','WARNING',?,?,?,'synthetic') RETURNING id",Long.class,run,check,f.table,Long.toString(source),bah);
        as(proposer);
        long order=orders.propose(issue,proposer).id();
        as(approver);assertThat(orders.approve(order,approver).status()).isEqualTo("APPROVED");
        return new Fixture(f,source,master,issue,order);
    }
    Long fk(Family f,long source){return db.queryForObject("SELECT archive_id FROM app."+f.table+" WHERE id=?",Long.class,source);}
    String row(Family f,long source){return db.queryForObject("SELECT to_jsonb(s)::text FROM app."+f.table+" s WHERE id=?",String.class,source);}
    String master(long id){return db.queryForObject("SELECT to_jsonb(a)::text FROM app.mr_archive a WHERE id=?",String.class,id);}
    String unchanged(Family f,long source,Action action){
        String exclude=action==Action.APPLY?"-'archive_id'":f==Family.SCAN?"-'pages'":"-'remark'-'updated_at'";
        return db.queryForObject("SELECT (to_jsonb(s)"+exclude+")::text FROM app."+f.table+" s WHERE id=?",String.class,source);
    }
    Command make(Fixture f,Action action,Version v,Map<String,String> fields){
        return new Command(UUID.randomUUID(),f.family,f.source,action,v.revision(),v.snapshot(),action==Action.APPLY?f.order:null,fields);
    }
    Map<String,String> edit(Family f,String value){return Map.of(f.field,value);}
    void paired(Command c,String state){
        assertThat(db.queryForList("SELECT phase,observation FROM app.mrr_test_w4_edit_event WHERE operation_id=? ORDER BY phase",c.operation()))
            .containsExactly(Map.of("phase","INTENT","observation","ADMITTED"),Map.of("phase","OUTCOME","observation",state));
        assertThat(db.queryForObject("SELECT state FROM app.mrr_test_w4_edit_command WHERE operation_id=?",String.class,c.operation())).isEqualTo(state);
    }
    void denied(Runnable action,int code){
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(code));
    }
    @ParameterizedTest @EnumSource(value=Family.class,names={"SCAN","BOX"})
    void sharedVersionRejectsStaleWorkOrderAndEditReplay(Family f){
        var x=fixture(f,1);var v=command.version(f,x.source);
        String beforeMaster=master(x.master),before=unchanged(f,x.source,Action.EDIT);
        var apply=make(x,Action.APPLY,v,Map.of());
        var edit=make(x,Action.EDIT,v,edit(f,f==Family.SCAN?"9":"changed"));
        as(doctor);
        assertThat(command.run(edit)).isEqualTo(new Result("COMMITTED","APPLIED"));paired(edit,"COMMITTED");
        assertThat(command.run(edit)).isEqualTo(new Result("COMMITTED","APPLIED")); // no re-execution
        assertThat(command.version(f,x.source).revision()).isEqualTo(1);
        assertThat(unchanged(f,x.source,Action.EDIT)).isEqualTo(before);
        as(approver);
        assertThat(command.run(apply)).isEqualTo(new Result("REJECTED","REVISION_CHANGED"));paired(apply,"REJECTED");
        var current=make(x,Action.APPLY,command.version(f,x.source),Map.of());
        assertThat(command.run(current)).isEqualTo(new Result("REJECTED","ORDER_CONFLICT"));paired(current,"REJECTED");
        assertThat(orders.get(x.order).status()).isEqualTo("APPROVED");
        assertThat(fk(f,x.source)).isNull();
        assertThat(master(x.master)).isEqualTo(beforeMaster);
        assertThat(count("mrr_test_w4_edit_event")).isEqualTo(6);
        assertThat(orders.events(x.order,0)).extracting(DataQualityRepairOrderService.Event::action).containsExactly("PROPOSED","APPROVED");
        System.out.printf("W4_EDIT_VERSION family=%s edit=1 replay=1 stale=1 fingerprint_reject=1 paired=3%n",f);
    }
    @ParameterizedTest @EnumSource(value=Family.class,names={"SCAN","BOX"})
    void realOrderApplySharesFenceAndRejectsStaleOrdinaryEdit(Family f){
        var x=fixture(f,2);var v=command.version(f,x.source);
        String protectedSource=unchanged(f,x.source,Action.APPLY),beforeMaster=master(x.master);
        var apply=make(x,Action.APPLY,v,Map.of());
        var stale=make(x,Action.EDIT,v,edit(f,f==Family.SCAN?"9":"changed"));
        as(approver);
        assertThat(command.run(apply)).isEqualTo(new Result("COMMITTED","APPLIED"));paired(apply,"COMMITTED");
        assertThat(command.run(apply)).isEqualTo(new Result("COMMITTED","APPLIED"));
        assertThat(fk(f,x.source)).isEqualTo(x.master);
        assertThat(unchanged(f,x.source,Action.APPLY)).isEqualTo(protectedSource);
        assertThat(master(x.master)).isEqualTo(beforeMaster);
        assertThat(orders.events(x.order,0)).extracting(DataQualityRepairOrderService.Event::action).containsExactly("PROPOSED","APPROVED","APPLIED");
        as(doctor);
        assertThat(command.run(stale)).isEqualTo(new Result("REJECTED","REVISION_CHANGED"));paired(stale,"REJECTED");
        assertThat(command.version(f,x.source).revision()).isEqualTo(1);
        assertThat(count("mrr_test_w4_edit_event")).isEqualTo(4);
        System.out.printf("W4_EDIT_APPLY family=%s real_apply=1 replay=1 stale_edit=1 paired=2%n",f);
    }
    @ParameterizedTest @EnumSource(value=Family.class,names={"SCAN","BOX"})
    void whitelistAndRealRoleAuthorization(Family f){
        var x=fixture(f,3);var v=command.version(f,x.source);
        var before=row(f,x.source);
        assertThat(new ArchiveUnifiedEditCommand(db,access,orders,manager).run(null).state()).isEqualTo("OFF");
        as(doctor);
        for(String field:List.of("bah","sjh","archive_id","id","btype","type_version","source_ref","migration_claim_id","patient_name","unexpected")){
            assertThat(command.run(make(x,Action.EDIT,v,Map.of(field,"1"))).reason()).isEqualTo("FIELD_OWNERSHIP");
        }
        assertThat(command.run(make(x,Action.APPLY,v,Map.of("archive_id","1"))).reason()).isEqualTo("FIELD_OWNERSHIP");
        denied(()->command.run(make(x,Action.APPLY,v,Map.of())),403);
        as(nurse);denied(()->command.run(make(x,Action.EDIT,v,edit(f,"7"))),403);
        AuthContext.clear();denied(()->command.run(make(x,Action.EDIT,v,edit(f,"7"))),401);
        assertThat(count("mrr_test_w4_edit_event")).isZero();
        as(proposer);
        var wrong=make(x,Action.APPLY,v,Map.of());
        assertThat(command.run(wrong).reason()).isEqualTo("ORDER_REQUIRED");paired(wrong,"REJECTED");
        assertThat(row(f,x.source)).isEqualTo(before);
        assertThat(command.version(f,x.source)).isEqualTo(v);
        assertThat(count("mrr_test_w4_edit_event")).isEqualTo(2);
        System.out.printf("W4_EDIT_ACL family=%s whitelist_reject=11 auth_reject=3 wrong_approver=1 off=1%n",f);
    }
    @ParameterizedTest @EnumSource(value=Family.class,names={"SCAN","BOX"})
    void outcomeFailureRollsBackRealOrderAndNoReplay(Family f){
        var x=fixture(f,4);var v=command.version(f,x.source);
        var apply=make(x,Action.APPLY,v,Map.of());
        var before=row(f,x.source);
        clearInvocations(caches);
        db.execute("ALTER TABLE app.mrr_test_w4_edit_event ADD CHECK (phase<>'OUTCOME')");
        as(approver);
        assertThatThrownBy(()->command.run(apply)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(row(f,x.source)).isEqualTo(before);
        assertThat(command.version(f,x.source)).isEqualTo(v);
        assertThat(orders.get(x.order).status()).isEqualTo("APPROVED");
        assertThat(orders.events(x.order,0)).extracting(DataQualityRepairOrderService.Event::action).containsExactly("PROPOSED","APPROVED");
        assertThat(db.queryForList("SELECT phase,observation FROM app.mrr_test_w4_edit_event WHERE operation_id=?",apply.operation()))
            .containsExactly(Map.of("phase","INTENT","observation","ADMITTED"));
        verifyNoInteractions(caches);
        assertThat(command.run(apply)).isEqualTo(new Result("IN_PROGRESS","ADMITTED"));
        assertThat(row(f,x.source)).isEqualTo(before);
        System.out.printf("W4_EDIT_AUDIT family=%s outcome_failure=1 rolled_back=1 intent_gap=1 replay_no_write=1%n",f);
    }
    @ParameterizedTest @EnumSource(value=Family.class,names={"SCAN","BOX"})
    void sameVersionCompetitionAndIdempotencyBinding(Family f) throws Exception{
        var x=fixture(f,5);var v=command.version(f,x.source);
        var a=make(x,Action.EDIT,v,edit(f,"7"));var b=make(x,Action.EDIT,v,edit(f,"8"));
        var pool=Executors.newFixedThreadPool(2);var ready=new CountDownLatch(2);var start=new CountDownLatch(1);
        try{
            java.util.function.Function<Command,Callable<Result>> task=c->()->{
                as(doctor);
                try{ready.countDown();if(!start.await(5,TimeUnit.SECONDS))throw new IllegalStateException("barrier");
                    return command.run(c);}
                finally{AuthContext.clear();}
            };
            var fa=pool.submit(task.apply(a));var fb=pool.submit(task.apply(b));
            assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue();start.countDown();
            Result ra=fa.get(15,TimeUnit.SECONDS),rb=fb.get(15,TimeUnit.SECONDS);
            assertThat(List.of(ra,rb)).containsExactlyInAnyOrder(new Result("COMMITTED","APPLIED"),new Result("REJECTED","REVISION_CHANGED"));
            paired(a,ra.state());paired(b,rb.state());
            var winner=ra.state().equals("COMMITTED")?a:b;
            var finalRow=row(f,x.source);
            assertThat(command.version(f,x.source).revision()).isEqualTo(1);
            as(doctor);
            assertThat(command.run(winner).state()).isEqualTo("COMMITTED");
            var changed=new Command(winner.operation(),f,x.source,Action.EDIT,v.revision(),v.snapshot(),null,edit(f,"10"));
            assertThat(command.run(changed).reason()).isEqualTo("IDEMPOTENCY_CONFLICT");
            as(approver);assertThat(command.run(winner).reason()).isEqualTo("IDEMPOTENCY_CONFLICT");
            assertThat(row(f,x.source)).isEqualTo(finalRow);
            assertThat(count("mrr_test_w4_edit_event")).isEqualTo(4);
        }finally{start.countDown();pool.shutdownNow();assertThat(pool.awaitTermination(15,TimeUnit.SECONDS)).isTrue();}
        System.out.printf("W4_EDIT_RACE family=%s contenders=2 committed=1 stale=1 replay=1 idempotency_conflict=2 paired=2%n",f);
    }
    @ParameterizedTest @EnumSource(value=Family.class,names={"SCAN","BOX"})
    void externalAbaSnapshotAndIntentFailure(Family f){
        var x=fixture(f,6);var v=command.version(f,x.source);var initial=row(f,x.source);
        // Each JDBC statement commits independently, simulating a bypass outside the candidate ledger.
        if(f==Family.SCAN){
            db.update("UPDATE app.mr_scan SET pages=8 WHERE id=?",x.source);
            db.update("UPDATE app.mr_scan SET pages=5 WHERE id=?",x.source);
        }else{
            db.update("UPDATE app.mr_archive_box_record SET remark='changed' WHERE id=?",x.source);
            db.update("UPDATE app.mr_archive_box_record SET remark='initial' WHERE id=?",x.source);
        }
        assertThat(row(f,x.source)).isEqualTo(initial);
        var current=command.version(f,x.source);
        assertThat(current.revision()).isEqualTo(v.revision());assertThat(current.snapshot()).isNotEqualTo(v.snapshot());
        as(doctor);
        var old=make(x,Action.EDIT,v,edit(f,"9"));
        assertThat(command.run(old).reason()).isEqualTo("REVISION_CHANGED");paired(old,"REJECTED");
        db.execute("ALTER TABLE app.mrr_test_w4_edit_event ADD CHECK (phase<>'INTENT') NOT VALID");
        var fresh=make(x,Action.EDIT,current,edit(f,"9"));
        assertThatThrownBy(()->command.run(fresh)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(db.queryForObject("SELECT count(*) FROM app.mrr_test_w4_edit_command WHERE operation_id=?",Long.class,fresh.operation())).isZero();
        assertThat(row(f,x.source)).isEqualTo(initial);
        assertThat(command.version(f,x.source)).isEqualTo(current);
        assertThat(count("mrr_test_w4_edit_event")).isEqualTo(2);
        System.out.printf("W4_EDIT_ABA family=%s external_aba_reject=1 intent_failure=1 admission_residue=0 paired=1%n",f);
    }

}
