package com.zjcxph.imgapi.integration.database;

import com.zjcxph.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.zjcxph.imgapi.common.AuthSession;
import com.zjcxph.imgapi.security.MedicalAccess;
import com.zjcxph.imgapi.service.ArchiveIdentityCommandCandidate;
import com.zjcxph.imgapi.service.ArchiveIdentityCommandCandidate.*;
import com.zjcxph.imgapi.utils.AuthContext;
import org.junit.jupiter.api.*;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.io.ClassPathResource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import javax.sql.DataSource;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import(MedicalAccess.class)
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveIdentityCommandPostgresqlExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource ds;
    @Autowired PlatformTransactionManager manager;
    @Autowired MedicalAccess access;
    static final long A=9007199255940993L,B=A+1;
    long actor;
    UUID material=UUID.randomUUID();
    ArchiveIdentityCommandCandidate service;
    @BeforeEach void setup(){
        assertThat(Boolean.getBoolean("mrr.test.w2.synthetic")).isTrue();
        assertThat(jdbc.queryForObject("SHOW data_directory",String.class)).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_archive",Long.class)).isZero();
        new ResourceDatabasePopulator(new ClassPathResource("contracts/w2-isolated-command-schema.sql")).execute(ds);
        actor=jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!','ADMIN','active',false) RETURNING id",Long.class,"synthetic-w2-"+UUID.randomUUID());
        auth();
        service=new ArchiveIdentityCommandCandidate(jdbc,access,manager,true,(a,m,b,s)->a==actor&&material.equals(m));
    }
    void auth(){var s=new AuthSession();s.setId(actor);AuthContext.setCurrentUser(s);}
    @AfterEach void cleanup(){
        AuthContext.clear();
        jdbc.execute("DROP TABLE IF EXISTS app.mrr_w2_event, app.mrr_w2_claim, app.mrr_w2_command");
        jdbc.update("DELETE FROM app.mr_archive");
        jdbc.update("DELETE FROM app.mr_auth_user WHERE id=?",actor);
    }
    Command command(UUID id,String bah,String sjh){
        Map<String,String> fields=new HashMap<>();fields.put("bah",bah);fields.put("sjh",sjh);
        return new Command(id,material,fields);
    }
    Command command(String bah,String sjh){return command(UUID.randomUUID(),bah,sjh);}
    long count(String table){return jdbc.queryForObject("SELECT count(*) FROM app."+table,Long.class);}
    void paired(UUID id,String outcome){
        var rows=jdbc.queryForList("SELECT phase,observation FROM app.mrr_w2_event WHERE operation_id=? ORDER BY phase",id);
        assertThat(rows).containsExactly(Map.of("phase","INTENT","observation","ADMITTED"),Map.of("phase","OUTCOME","observation",outcome));
    }
    @Test void lc14RejectsEveryExistingOrUnsafeIdentity(){
        for(var c:LegacyWriteDifferentialExperiment.CASES){
            jdbc.update("INSERT INTO app.mr_archive(id,bah,sjh) VALUES (?,?,?)",A,c.ab(),c.as());
            if(c.bb()!=null||c.bs()!=null)jdbc.update("INSERT INTO app.mr_archive(id,bah,sjh) VALUES (?,?,?)",B,c.bb(),c.bs());
            var before=jdbc.queryForList("SELECT * FROM app.mr_archive ORDER BY id");
            var cmd=command(c.bah(),c.sjh());
            var result=service.create(cmd);
            assertThat(result.state()).as(c.label()).isEqualTo(State.REJECTED);
            String expected=switch(c.m1()){
                case "UNIQUE_MATCH"->"EXISTING_MASTER";
                case "SHELF_ONLY_CANDIDATE"->"SHELF_ONLY";
                default->c.m1();
            };
            assertThat(result.reason()).as(c.label()).isEqualTo(expected);
            assertThat(jdbc.queryForList("SELECT * FROM app.mr_archive ORDER BY id")).isEqualTo(before);
            paired(cmd.operationId(),"REJECTED");
            assertThat(service.create(cmd)).isEqualTo(result);
            System.out.printf("W2_LC %s reason=%s mutation=0 replay=0%n",c.label(),result.reason());
            jdbc.update("DELETE FROM app.mr_archive WHERE id IN (?,?)",A,B);
        }
        assertThat(count("mrr_w2_command")).isEqualTo(14L);
        assertThat(count("mrr_w2_event")).isEqualTo(28L);
        assertThat(count("mrr_w2_claim")).isZero();
    }
    @Test void ownershipDefaultOffAuthorityAndDurableReplay(){
        var cmd=command("10112233","7654321");
        assertThat(new ArchiveIdentityCommandCandidate(jdbc,access,manager).create(cmd).state()).isEqualTo(State.OFF);
        assertThat(count("mrr_w2_command")).isZero();
        for(String field:List.of("id","archive_id","patient_name","patient_id","page_count","source_statistics_id","btype","oss_url")){
            assertThat(service.create(new Command(UUID.randomUUID(),material,Map.of("bah","123",field,"1"))).reason()).isEqualTo("FIELD_OWNERSHIP");
        }
        assertThat(count("mrr_w2_command")).isZero();
        var denied=new Command(UUID.randomUUID(),UUID.randomUUID(),cmd.fields());
        assertThat(service.create(denied).reason()).isEqualTo("AUTHORITY_REQUIRED");paired(denied.operationId(),"REJECTED");
        var result=service.create(cmd);
        assertThat(result.state()).isEqualTo(State.COMMITTED);
        paired(cmd.operationId(),"COMMITTED");
        var recreated=new ArchiveIdentityCommandCandidate(jdbc,access,manager,true,(a,m,b,s)->false);
        assertThat(recreated.create(cmd)).isEqualTo(result);
        assertThat(recreated.create(command(cmd.operationId(),"10112234","7654322")).reason()).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(count("mr_archive")).isEqualTo(1L);
        assertThat(count("mrr_w2_claim")).isEqualTo(1L);
        assertThat(count("mrr_w2_event")).isEqualTo(4L);
        System.out.println("W2_OWNERSHIP rejected_fields=8 off=1 authority_denied=1 committed=1 replay=1 conflict=1");
    }
    @Test void concurrentNormalizedAndCrossModeClaims() throws Exception{
        for(int round=0;round<3;round++){
            String shelf=Integer.toString(7654300+round);
            var one=command(shelf,null);
            var two=command(round==2?"10112233":shelf,"0"+shelf);
            var pool=Executors.newFixedThreadPool(2);var ready=new CountDownLatch(2);var go=new CountDownLatch(1);
            try{
                var futures=new ArrayList<Future<Result>>();
                for(var cmd:List.of(one,two))futures.add(pool.submit(()->{
                    auth();try{ready.countDown();if(!go.await(5,TimeUnit.SECONDS))throw new IllegalStateException();return service.create(cmd);}
                    finally{AuthContext.clear();}
                }));
                assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue();go.countDown();
                var outcomes=List.of(futures.get(0).get(15,TimeUnit.SECONDS),futures.get(1).get(15,TimeUnit.SECONDS));
                assertThat(outcomes.stream().map(Result::state).toList()).containsExactlyInAnyOrder(State.COMMITTED,State.REJECTED);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_w2_claim WHERE shelf_key=?",Long.class,shelf)).isEqualTo(1L);
                for(int i=0;i<2;i++)paired(List.of(one,two).get(i).operationId(),outcomes.get(i).state().name());
                System.out.printf("W2_RACE round=%d committed=1 rejected=1 cross_mode=%s%n",round+1,round==2);
            }finally{go.countDown();pool.shutdownNow();pool.awaitTermination(10,TimeUnit.SECONDS);}
        }
        assertThat(count("mr_archive")).isEqualTo(3L);
        assertThat(count("mrr_w2_event")).isEqualTo(12L);
    }
    @Test void auditFailureRollsBackAndNeverReplays(){
        var cmd=command("10112233","7654321");
        jdbc.execute("ALTER TABLE app.mrr_w2_event ADD CONSTRAINT ck_w2_test_intent CHECK(phase<>'INTENT')");
        try{assertThatThrownBy(()->service.create(cmd)).isInstanceOf(org.springframework.dao.DataAccessException.class);}
        finally{jdbc.execute("ALTER TABLE app.mrr_w2_event DROP CONSTRAINT ck_w2_test_intent");}
        assertThat(count("mrr_w2_command")).isZero();assertThat(count("mr_archive")).isZero();
        jdbc.execute("ALTER TABLE app.mrr_w2_event ADD CONSTRAINT ck_w2_test_outcome CHECK(phase<>'OUTCOME')");
        try{assertThatThrownBy(()->service.create(cmd)).isInstanceOf(org.springframework.dao.DataAccessException.class);}
        finally{jdbc.execute("ALTER TABLE app.mrr_w2_event DROP CONSTRAINT ck_w2_test_outcome");}
        assertThat(count("mr_archive")).isZero();assertThat(count("mrr_w2_claim")).isZero();
        assertThat(count("mrr_w2_command")).isEqualTo(1L);assertThat(count("mrr_w2_event")).isEqualTo(1L);
        assertThat(service.create(cmd).state()).isEqualTo(State.IN_PROGRESS);
        assertThat(count("mr_archive")).isZero();
        System.out.println("W2_AUDIT intent_failure=1 outcome_failure=1 rollback=1 unresolved_intent=1 replay_writes=0");
    }
}
