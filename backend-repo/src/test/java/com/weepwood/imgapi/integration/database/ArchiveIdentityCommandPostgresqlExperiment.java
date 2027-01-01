package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ArchiveIdentityCommandCandidate;
import com.weepwood.imgapi.service.ArchiveIdentityCommandCandidate.*;
import com.weepwood.imgapi.utils.AuthContext;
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
        jdbc.execute("DROP TABLE IF EXISTS app.mrr_w3_gap, app.mrr_w3_key, app.mrr_w2_event, app.mrr_w2_claim, app.mrr_w2_command");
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

    @Test void differentActorsAndDurableVersion() throws Exception {
        long second=jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!','ADMIN','active',false) RETURNING id",Long.class,"synthetic-w3-"+UUID.randomUUID());
        var entered=new CountDownLatch(2);
        var shared=new ArchiveIdentityCommandCandidate(jdbc,access,manager,true,(a,m,b,k)->{
            entered.countDown();try{if(!entered.await(3,TimeUnit.SECONDS))throw new IllegalStateException("distinct keys serialized");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}return true;
        });
        var pool=Executors.newFixedThreadPool(2);
        try {
            var c1=command("7654311",null);var c2=command("7654312",null);
            var f1=pool.submit(()->asActor(actor,()->shared.create(c1)));
            var f2=pool.submit(()->asActor(second,()->shared.create(c2)));
            assertThat(f1.get(15,TimeUnit.SECONDS).state()).isEqualTo(State.COMMITTED);
            assertThat(f2.get(15,TimeUnit.SECONDS).state()).isEqualTo(State.COMMITTED);
            assertThat(entered.getCount()).isZero();
            var race=new ArchiveIdentityCommandCandidate(jdbc,access,manager,true,(a,m,b,k)->true);
            var x=command("7654313",null);var y=command("10112233","07654313");
            var ready=new CountDownLatch(2);var go=new CountDownLatch(1);
            var fx=pool.submit(()->asActor(actor,()->{ready.countDown();go.await();return race.create(x);}));
            var fy=pool.submit(()->asActor(second,()->{ready.countDown();go.await();return race.create(y);}));
            assertThat(ready.await(3,TimeUnit.SECONDS)).isTrue();go.countDown();
            assertThat(List.of(fx.get(15,TimeUnit.SECONDS).state(),fy.get(15,TimeUnit.SECONDS).state())).containsExactlyInAnyOrder(State.COMMITTED,State.REJECTED);
            var stale=command("7654311",null);
            assertThat(race.create(new Command(stale.operationId(),material,stale.fields(),0L)).reason()).isEqualTo("REVISION_CHANGED");
            assertThat(count("mr_archive")).isEqualTo(3L);
            assertThat(jdbc.queryForObject("SELECT sum(revision) FROM app.mrr_w3_key",Long.class)).isEqualTo(3L);
            System.out.println("W3_CONCURRENCY distinct_keys_overlap=2 same_key_success=1 same_key_reject=1 stale_version_reject=1 revisions=3");
        }finally{pool.shutdownNow();pool.awaitTermination(10,TimeUnit.SECONDS);jdbc.update("DELETE FROM app.mr_auth_user WHERE id=?",second);}
    }
    <T> T asActor(long id,Callable<T> work)throws Exception{
        var a=new AuthSession();a.setId(id);AuthContext.setCurrentUser(a);
        try{return work.call();}finally{AuthContext.clear();}
    }
    @Test void gapRecoveryDoesNotReplay(){
        var c=command("7654315",null);
        jdbc.execute("ALTER TABLE app.mrr_w2_event ADD CONSTRAINT ck_w3_fail CHECK(phase<>'OUTCOME')");
        try{assertThatThrownBy(()->service.create(c)).isInstanceOf(org.springframework.dao.DataAccessException.class);}
        finally{jdbc.execute("ALTER TABLE app.mrr_w2_event DROP CONSTRAINT ck_w3_fail");}
        assertThat(service.detectGaps()).isZero();
        jdbc.update("UPDATE app.mrr_w2_event SET observed_at=clock_timestamp()-interval '11 minutes' WHERE operation_id=?",c.operationId());
        assertThat(service.detectGaps()).isEqualTo(1);
        assertThat(service.detectGaps()).isZero();
        AuthContext.clear();
        assertThatThrownBy(()->service.recoverGap(c.operationId())).isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
        auth();
        assertThat(service.recoverGap(c.operationId())).isTrue();
        assertThat(service.recoverGap(c.operationId())).isFalse();
        assertThat(service.create(c).reason()).isEqualTo("RECOVERED_NO_COMMIT");
        paired(c.operationId(),"REJECTED");
        assertThat(count("mr_archive")).isZero();
        assertThat(count("mrr_w2_claim")).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_w3_gap WHERE closed_at IS NOT NULL",Long.class)).isEqualTo(1L);
        System.out.println("W3_GAP detected=1 duplicate=0 unauthorized_reject=1 closed=1 replay_writes=0");
    }
    @Test void tenThousandCreates() throws Exception{
        int workers=10,n=10000;
        var ids=new ArrayList<Long>();ids.add(actor);
        for(int i=1;i<workers;i++)ids.add(jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!','ADMIN','active',false) RETURNING id",Long.class,"synthetic-w3-cap-"+UUID.randomUUID()));
        var candidate=new ArchiveIdentityCommandCandidate(jdbc,access,manager,true,(a,m,b,k)->true);
        var pool=Executors.newFixedThreadPool(workers);
        var times=new ConcurrentLinkedQueue<Long>();
        long start=System.nanoTime();
        try{
            var tasks=new ArrayList<Future<?>>();
            for(int w=0;w<workers;w++){
                final int worker=w;
                tasks.add(pool.submit(()->asActor(ids.get(worker),()->{
                    for(int i=worker;i<n;i+=workers){
                        var c=command(Integer.toString(6000000+i),null);
                        long t=System.nanoTime();var r=candidate.create(c);times.add(System.nanoTime()-t);
                        assertThat(r.state()).isEqualTo(State.COMMITTED);
                    }return null;
                })));
            }
            for(var f:tasks)f.get(180,TimeUnit.SECONDS);
            double seconds=(System.nanoTime()-start)/1e9;
            var sorted=times.stream().sorted().toList();
            assertThat(sorted).hasSize(n);
            assertThat(count("mr_archive")).isEqualTo((long)n);
            assertThat(count("mrr_w2_claim")).isEqualTo((long)n);
            assertThat(count("mrr_w2_command")).isEqualTo((long)n);
            assertThat(count("mrr_w2_event")).isEqualTo(2L*n);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_w3_key WHERE revision=1",Long.class)).isEqualTo((long)n);
            System.out.printf(Locale.ROOT,"W3_CAPACITY n=%d workers=%d seconds=%.3f ops_s=%.2f p50_ms=%.3f p95_ms=%.3f errors=0%n",n,workers,seconds,n/seconds,sorted.get(4999)/1e6,sorted.get(9499)/1e6);
        }finally{pool.shutdownNow();pool.awaitTermination(10,TimeUnit.SECONDS);for(long id:ids)if(id!=actor)jdbc.update("DELETE FROM app.mr_auth_user WHERE id=?",id);}
    }

    long newActor(String role){
        return jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!',?,'active',false) RETURNING id",Long.class,"synthetic-w3-fence-"+UUID.randomUUID(),role);
    }
    void awaitLatch(CountDownLatch l){
        try{if(!l.await(5,TimeUnit.SECONDS))throw new IllegalStateException("barrier timeout");}
        catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
    }
    void waitBlocked(String application)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while(System.nanoTime()<end){
            if(jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE application_name=? AND wait_event_type='Lock'",Long.class,application)>0)return;
            Thread.sleep(10);
        }
        throw new AssertionError("expected PostgreSQL lock wait not observed");
    }
    @Test void revocationBeforeAdmissionAndAfterExecutionFence() throws Exception{
        String role="W3_SYNTHETIC_WRITER";
        jdbc.update("INSERT INTO app.mr_auth_role(code,name,permissions) VALUES (?,?,'system:manage,record:manage')",role,role);
        long writer=newActor(role);
        var candidate=new ArchiveIdentityCommandCandidate(jdbc,access,manager,true,(a,m,b,k)->true);
        var pool=Executors.newFixedThreadPool(2);
        try{
            for(String change:List.of("role","disabled","password","token")){
                String token=UUID.randomUUID().toString().replace("-","").repeat(2);
                try(var conn=ds.getConnection()){
                    conn.setAutoCommit(false);
                    try(var st=conn.createStatement()){
                        st.execute("SELECT code FROM app.mr_auth_role WHERE code='ADMIN' FOR NO KEY UPDATE");
                        if(change.equals("role"))st.execute("UPDATE app.mr_auth_role SET permissions='' WHERE code='"+role+"'");
                        if(change.equals("disabled"))st.execute("UPDATE app.mr_auth_user SET status='disabled' WHERE id="+writer);
                        if(change.equals("password"))st.execute("UPDATE app.mr_auth_user SET password_version=password_version+1 WHERE id="+writer);
                        if(change.equals("token"))st.execute("INSERT INTO app.token_revocation VALUES ('"+token+"',clock_timestamp()+interval '1 hour')");
                    }
                    var c=command("7654321",null);
                    var started=new CountDownLatch(1);
                    var future=pool.submit(()->{
                        var session=new AuthSession();session.setId(writer);session.setPasswordVersion(1);
                        AuthContext.setCurrentUser(session,token);
                        started.countDown();
                        try{return candidate.create(c);}finally{AuthContext.clear();}
                    });
                    assertThat(started.await(2,TimeUnit.SECONDS)).isTrue();
                    // Observe the actual common-role row lock wait before committing revocation.
                    long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(1);
                    boolean blocked=false;
                    while(System.nanoTime()<end){
                        blocked=jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock' AND lower(query) LIKE '%mr_auth_role%for share%'",Long.class)>0;
                        if(blocked)break;Thread.sleep(10);
                    }
                    assertThat(blocked).as(change).isTrue();
                    conn.commit();
                    assertThatThrownBy(()->future.get(5,TimeUnit.SECONDS)).hasRootCauseInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
                    assertThat(count("mr_archive")).isZero();assertThat(count("mrr_w2_event")).isZero();
                }
                jdbc.update("UPDATE app.mr_auth_role SET permissions='system:manage,record:manage' WHERE code=?",role);
                jdbc.update("UPDATE app.mr_auth_user SET status='active',password_version=1 WHERE id=?",writer);
                jdbc.update("DELETE FROM app.token_revocation WHERE token_hash=?",token);
                System.out.println("W3_REVOKE before="+change+" blocked=1 rejected=1 writes=0");
            }
            var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
            var live=new ArchiveIdentityCommandCandidate(jdbc,access,manager,true,(a,m,b,k)->{entered.countDown();awaitLatch(release);return true;});
            var work=pool.submit(()->asActor(writer,()->live.create(command("7654322",null))));
            try{
                assertThat(entered.await(3,TimeUnit.SECONDS)).isTrue();
                var revoke=pool.submit(()->{
                    try(var conn=ds.getConnection();var st=conn.createStatement()){
                        conn.setAutoCommit(false);st.execute("SET LOCAL application_name='synthetic-w3-revoke'");
                        st.execute("SELECT code FROM app.mr_auth_role WHERE code='ADMIN' FOR NO KEY UPDATE");
                        st.execute("UPDATE app.mr_auth_role SET permissions='' WHERE code='"+role+"'");
                        conn.commit();return true;
                    }
                });
                waitBlocked("synthetic-w3-revoke");
                release.countDown();
                assertThat(work.get(5,TimeUnit.SECONDS).state()).isEqualTo(State.COMMITTED);
                assertThat(revoke.get(5,TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(()->asActor(writer,()->candidate.create(command("7654323",null)))).isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
                assertThat(count("mr_archive")).isEqualTo(1L);
                assertThat(count("mrr_w2_event")).isEqualTo(2L);
                System.out.println("W3_REVOKE after_fence=1 committed_before_revoke=1 next_denied=1");
            }finally{release.countDown();}
        }finally{pool.shutdownNow();pool.awaitTermination(10,TimeUnit.SECONDS);jdbc.update("DELETE FROM app.mr_auth_user WHERE id=?",writer);jdbc.update("DELETE FROM app.mr_auth_role WHERE code=?",role);}
    }
    @Test void recoveryWaitsForLiveExecutorAndClosesTrueOutcome() throws Exception{
        long operator=newActor("ADMIN");
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        var live=new ArchiveIdentityCommandCandidate(jdbc,access,manager,true,(a,m,b,k)->{entered.countDown();awaitLatch(release);return true;});
        var c=command("7654324",null);
        var pool=Executors.newFixedThreadPool(2);
        try{
            var work=pool.submit(()->asActor(actor,()->live.create(c)));
            assertThat(entered.await(3,TimeUnit.SECONDS)).isTrue();
            jdbc.update("UPDATE app.mrr_w2_event SET observed_at=clock_timestamp()-interval '11 minutes' WHERE operation_id=?",c.operationId());
            assertThat(live.detectGaps()).isEqualTo(1);
            var recovery=pool.submit(()->asActor(operator,()->live.recoverGap(c.operationId())));
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(1);boolean blocked=false;
            while(System.nanoTime()<end){
                blocked=jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock' AND lower(query) LIKE '%mrr_w2_command%for no key update%'",Long.class)>0;
                if(blocked)break;Thread.sleep(10);
            }
            assertThat(blocked).isTrue();
            release.countDown();
            assertThat(work.get(5,TimeUnit.SECONDS).state()).isEqualTo(State.COMMITTED);
            assertThat(recovery.get(5,TimeUnit.SECONDS)).isTrue();
            paired(c.operationId(),"COMMITTED");
            assertThat(count("mr_archive")).isEqualTo(1L);assertThat(count("mrr_w2_claim")).isEqualTo(1L);
            assertThat(live.recoverGap(c.operationId())).isFalse();
            System.out.println("W3_INFLIGHT blocked_recovery=1 committed=1 closed_true_outcome=1 duplicate_events=0");
        }finally{release.countDown();pool.shutdownNow();pool.awaitTermination(10,TimeUnit.SECONDS);jdbc.update("DELETE FROM app.mr_auth_user WHERE id=?",operator);}
    }
}
