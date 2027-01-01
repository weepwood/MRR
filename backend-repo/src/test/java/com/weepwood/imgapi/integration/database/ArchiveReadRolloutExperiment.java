package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.audit.MedicalAuditAdmissionInterceptor;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.controller.ArchiveReconciliationController;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.interceptors.AuthorizationInterceptor;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ArchiveReadRollout;
import com.weepwood.imgapi.service.ArchiveReconciliationService;
import com.weepwood.imgapi.utils.AuthContext;
import org.junit.jupiter.api.*;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({ArchiveReconciliationService.class,MedicalAccess.class,MedicalAuditAdmissionInterceptor.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveReadRolloutExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    @Autowired ArchiveReconciliationService legacy;
    @Autowired MedicalAccess access;
    @Autowired MedicalAuditAdmissionInterceptor gate;
    static final long BASE=9007199254740992L;
    static final String PATH="/api/v1/system/data-relations/reconciliation/rows";
    long actor,second,third,restricted;
    final List<Long> actors=new ArrayList<>();
    final AtomicInteger reads=new AtomicInteger();
    final AtomicReference<String> fault=new AtomicReference<>("NONE");
    final CountDownLatch entered=new CountDownLatch(2),release=new CountDownLatch(1);
    ArchiveReadRollout rollout;
    @BeforeEach void setup(){
        assertThat(Boolean.getBoolean("mrr.test.r3.rollout.synthetic")).isTrue();
        assertThat(jdbc.queryForObject("SHOW data_directory",String.class)).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_archive",Long.class)).isZero();
        jdbc.update("INSERT INTO app.mr_archive(id,bah) SELECT ?+n,(8000000+n)::text FROM generate_series(1,101) n",BASE);
        actor=actor("ADMIN");second=actor("ADMIN");third=actor("ADMIN");
        jdbc.update("INSERT INTO app.mr_auth_role(code,name,permissions) VALUES ('R3_G08_M','synthetic','system:manage,record:manage')");
        restricted=actor("R3_G08_M");
        rollout=new ArchiveReadRollout(legacy,jdbc,access,manager){
            @Override protected ArchiveReconciliationService.Page candidate(Long after,String upper,int limit){
                reads.incrementAndGet();
                switch(fault.get()){
                    case "SQL" -> jdbc.queryForObject("SELECT 1/0",Integer.class);
                    case "BLOCK" -> {
                        entered.countDown();
                        try{if(!release.await(5,TimeUnit.SECONDS))throw new IllegalStateException("fixture timeout");}
                        catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
                    }
                    default -> {}
                }
                var page=super.candidate(after,upper,limit);
                if(fault.get().equals("DIFF"))return new ArchiveReconciliationService.Page(page.rows(),page.upperId(),"wrong-cursor");
                return page;
            }
        };
    }
    long actor(String role){
        long id=jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!',?,'active',false) RETURNING id",Long.class,"synthetic-g08-"+UUID.randomUUID(),role);
        actors.add(id);return id;
    }
    @AfterEach void cleanup(){
        AuthContext.clear();release.countDown();
        jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT IF EXISTS ck_test_rollout_intent");
        for(long id:actors){
            jdbc.update("DELETE FROM app.medical_audit_event WHERE actor_id=?",id);
            jdbc.update("DELETE FROM app.mr_auth_user WHERE id=?",id);
        }
        jdbc.update("DELETE FROM app.mr_auth_role WHERE code='R3_G08_M'");
        jdbc.update("DELETE FROM app.mr_archive WHERE id>? AND id<=?",BASE,BASE+101);
    }
    AuthSession session(long id){var s=new AuthSession();s.setId(id);return s;}
    ArchiveReconciliationService.Page direct(long id,Long after,Long upper,boolean candidate){
        AuthContext.setCurrentUser(session(id));
        try{return candidate?rollout.page("MASTER",after,upper,50):legacy.page("MASTER",after,upper,50);}
        finally{AuthContext.clear();}
    }
    String request(long id,Long after,Long upper,boolean routed) throws Exception{
        var adapter=mock(ArchiveReconciliationService.class);
        when(adapter.page(anyString(),nullable(Long.class),nullable(Long.class),anyInt())).thenAnswer(c->rollout.page(c.getArgument(0),c.getArgument(1),c.getArgument(2),c.getArgument(3)));
        var mvc=MockMvcBuilders.standaloneSetup(new ArchiveReconciliationController(routed?adapter:legacy)).addInterceptors(gate).build();
        String trace="synthetic-g08-"+UUID.randomUUID();
        var req=get(PATH).param("kind","MASTER").requestAttr("requestId",trace).requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,session(id));
        if(after!=null)req.param("after",after.toString());
        if(upper!=null)req.param("upper",upper.toString());
        AuthContext.setCurrentUser(session(id));
        String body;
        try{body=mvc.perform(req).andExpect(status().isOk()).andExpect(header().string("Cache-Control","private, no-store")).andReturn().getResponse().getContentAsString();}
        finally{AuthContext.clear();}
        var events=jdbc.queryForList("SELECT phase,correlation_id,actor_id,http_status FROM app.medical_audit_event WHERE request_id=? ORDER BY phase",trace);
        assertThat(events).hasSize(2);
        assertThat(events.get(0)).containsEntry("phase","INTENT").containsEntry("actor_id",id);
        assertThat(events.get(1)).containsEntry("phase","OUTCOME").containsEntry("actor_id",id).containsEntry("http_status","200");
        assertThat(events.get(0).get("correlation_id")).isEqualTo(events.get(1).get("correlation_id"));
        assertThat(body).doesNotContain("bah","sjh","patient","wrong-cursor");
        var json=(tools.jackson.databind.node.ObjectNode)tools.jackson.databind.json.JsonMapper.builder().build().readTree(body);
        assertThat(json.has("timestamp")).isTrue();
        java.time.LocalDateTime.parse(json.get("timestamp").asText());
        json.remove("timestamp");
        return json.toString();
    }
    @Test void transitionsDifferenceRollbackAndAudit() throws Exception{
        assertThat(rollout.state().mode()).isEqualTo(ArchiveReadRollout.Mode.OFF);
        var old=request(actor,null,null,false);
        assertThat(request(actor,null,null,true)).isEqualTo(old);
        assertThat(reads).hasValue(0);
        rollout.configure("nonsense",10000,2);
        assertThat(rollout.state().mode()).isEqualTo(ArchiveReadRollout.Mode.OFF);
        rollout.configure("SHADOW",0,2);
        assertThat(request(actor,null,null,true)).isEqualTo(old);
        assertThat(reads).hasValue(0);
        rollout.configure("SHADOW",10000,2);
        assertThat(request(actor,null,null,true)).isEqualTo(old);
        assertThat(reads).hasValue(1);
        assertThat(request(restricted,null,null,true)).isEqualTo(old);
        assertThat(reads).hasValue(1);
        rollout.configure("ADAPTER",10000,2);
        assertThat(request(actor,null,null,true)).isEqualTo(old);
        var secondPage=request(actor,BASE+50,BASE+101,false);
        assertThat(request(actor,BASE+50,BASE+101,true)).isEqualTo(secondPage);
        assertThat(rollout.counts().adapted()).isEqualTo(2);
        fault.set("DIFF");
        assertThat(request(actor,BASE+50,BASE+101,true)).isEqualTo(secondPage);
        assertThat(rollout.state().mode()).isEqualTo(ArchiveReadRollout.Mode.OFF);
        assertThat(rollout.state().reason()).isEqualTo(ArchiveReadRollout.Reason.DIFFERENCE);
        int before=reads.get();
        rollout.configure("SHADOW",10000,2);
        assertThat(request(actor,BASE+50,BASE+101,true)).isEqualTo(secondPage);
        assertThat(reads).hasValue(before);
        assertThat(rollout.counts().trips()).isEqualTo(1);
        System.out.println("G08_TRANSITIONS response_equal=7 audit_pairs=9 shadow=1 adapter=2 mismatch=1 latched=1 restricted_skip=1 zero_sample=1");
    }
    @Test void realSqlAbortAndAuditAdmissionFailure() throws Exception{
        var old=request(actor,null,null,false);
        rollout.configure("SHADOW",10000,2);
        fault.set("SQL");
        assertThat(request(actor,null,null,true)).isEqualTo(old);
        assertThat(rollout.state().reason()).isEqualTo(ArchiveReadRollout.Reason.CANDIDATE_FAILURE);
        assertThat(rollout.state().mode()).isEqualTo(ArchiveReadRollout.Mode.OFF);
        assertThat(request(actor,null,null,true)).isEqualTo(old);
        assertThat(reads).hasValue(1);
        // Admission failure must not reach the service even when fallback is OFF.
        var adapter=mock(ArchiveReconciliationService.class);
        var mvc=MockMvcBuilders.standaloneSetup(new ArchiveReconciliationController(adapter)).addInterceptors(gate).build();
        jdbc.execute("ALTER TABLE app.medical_audit_event ADD CONSTRAINT ck_test_rollout_intent CHECK(phase<>'INTENT') NOT VALID");
        try{
            mvc.perform(get(PATH).param("kind","MASTER").requestAttr("requestId","synthetic-g08-denied").requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,session(actor))).andExpect(status().isServiceUnavailable());
            verifyNoInteractions(adapter);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.medical_audit_event WHERE request_id='synthetic-g08-denied'",Long.class)).isZero();
        }finally{jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT ck_test_rollout_intent");}
        System.out.println("G08_SQL real_abort=1 recovered_response=1 off_response=1 audit_pairs=3 admission_503=1 admission_business=0");
    }
    @Test void concurrentLimitAndInFlightOff() throws Exception{
        var expected=direct(actor,null,null,false);
        rollout.configure("SHADOW",10000,2);
        assertThat(direct(actor,null,null,true)).isEqualTo(expected);
        rollout.configure("ADAPTER",10000,2);
        fault.set("BLOCK");
        var pool=Executors.newFixedThreadPool(2);
        try{
            var first=pool.submit(()->direct(actor,null,null,true));
            var other=pool.submit(()->direct(second,null,null,true));
            assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            int before=reads.get();
            assertThat(direct(actor,null,null,true)).isEqualTo(expected);
            assertThat(direct(third,null,null,true)).isEqualTo(expected);
            assertThat(reads).hasValue(before);
            rollout.configure("OFF",0,2);
            release.countDown();
            assertThat(first.get(10,TimeUnit.SECONDS)).isEqualTo(expected);
            assertThat(other.get(10,TimeUnit.SECONDS)).isEqualTo(expected);
            assertThat(rollout.counts().adapted()).isZero();
            assertThat(rollout.counts().active()).isZero();
            assertThat(rollout.counts().peak()).isEqualTo(2);
            assertThat(rollout.counts().skipped()).isEqualTo(2);
            System.out.println("G08_CONCURRENCY peak=2 saturated_skip=2 inflight_old=2 adapted_after_off=0 active_after=0");
        }finally{release.countDown();pool.shutdownNow();}
    }
}
