package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.audit.MedicalAuditAdmissionInterceptor;
import com.weepwood.imgapi.audit.MedicalAuditGapMonitor;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.controller.ArchiveReconciliationController;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.interceptors.AuthorizationInterceptor;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ArchiveReadRollout;
import com.weepwood.imgapi.service.ArchiveReconciliationService;
import com.weepwood.imgapi.utils.AuthContext;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import javax.sql.DataSource;
import java.sql.Connection;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** P1 isolated evidence only; no production bean, endpoint, configuration or migration. */
@MybatisTest(properties={"spring.datasource.hikari.connection-timeout=1000","spring.datasource.hikari.maximum-pool-size=4","spring.datasource.hikari.minimum-idle=0"})
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({ArchiveReconciliationService.class,MedicalAccess.class,MedicalAuditAdmissionInterceptor.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveRestartHealthExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource ds;
    @Autowired PlatformTransactionManager manager;
    @Autowired ArchiveReconciliationService legacy;
    @Autowired MedicalAccess access;
    @Autowired MedicalAuditAdmissionInterceptor gate;
    static final long BASE=9007199254740992L;
    static final int N=1_000_000, OFFSET=654320, LIMIT=50;
    static final String PATH="/api/v1/system/data-relations/reconciliation/rows";
    static final String USER="synthetic-g07-restart";
    long actor;
    long count(String table){return jdbc.queryForObject("SELECT count(*) FROM app."+table,Long.class);}
    void guard(){
        assertThat(Boolean.getBoolean("mrr.test.g07.restart.synthetic")).isTrue();
        assertThat(jdbc.queryForObject("SHOW data_directory",String.class)).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(jdbc.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
    }
    String boot(){return jdbc.queryForObject("SELECT pg_postmaster_start_time()::text",String.class);}
    void seed(){
        assertThat(count("mr_archive")).isZero();
        long t=System.nanoTime();
        for(int start=1;start<=N;start+=10000)jdbc.update("""
            INSERT INTO app.mr_archive(id,bah,sjh)
            SELECT ?+i,CASE WHEN i%5=0 THEN (11000000+i/20)::text ELSE (1000000+i)::text END,
            (1000000+i)::text FROM generate_series(?,?) i
            """,BASE,start,start+9999);
        jdbc.execute("ANALYZE app.mr_archive");
        assertThat(count("mr_archive")).isEqualTo(N);
        jdbc.update("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!','ADMIN','active',false)",USER);
        jdbc.execute("CREATE TABLE app.mrr_test_g07_boot(stage text PRIMARY KEY, started text NOT NULL)");
        jdbc.update("INSERT INTO app.mrr_test_g07_boot VALUES ('seed',?)",boot());
        System.out.printf(Locale.ROOT,"G07_SEED masters=%d seconds=%.3f boot=%s shared_buffers=%s%n",N,(System.nanoTime()-t)/1e9,boot(),jdbc.queryForObject("SHOW shared_buffers",String.class));
    }
    AuthSession session(){var s=new AuthSession();s.setId(actor);return s;}
    void pageCheck(ArchiveReconciliationService.Page p){
        assertThat(p.rows()).hasSize(LIMIT);
        assertThat(p.rows().getFirst()).containsEntry("id",Long.toString(BASE+OFFSET+1)).containsEntry("resolution_state","UNIQUE_MATCH");
        assertThat(p.rows().getLast()).containsEntry("id",Long.toString(BASE+OFFSET+LIMIT));
        assertThat(p.upperId()).isEqualTo(Long.toString(BASE+N));
    }
    double gauge(SimpleMeterRegistry m,String suffix){return m.get("mrr.medical.audit.gap."+suffix).gauge().value();}

    /** Test-only sampled admission gate, not a capacity reservation or production rollout policy. */
    final class Interlock {
        final HikariDataSource pool;
        final SimpleMeterRegistry metrics;
        final AtomicInteger candidateCalls=new AtomicInteger(), businessCalls=new AtomicInteger();
        final ArchiveReadRollout rollout;
        boolean latched=true;
        Interlock(HikariDataSource pool,SimpleMeterRegistry metrics){
            this.pool=pool;this.metrics=metrics;
            rollout=new ArchiveReadRollout(legacy,jdbc,access,manager){
                @Override protected ArchiveReconciliationService.Page candidate(Long after,String upper,int limit){
                    candidateCalls.incrementAndGet();
                    return super.candidate(after,upper,limit);
                }
            };
        }
        String health(){
            var mx=pool.getHikariPoolMXBean();
            if(mx==null||pool.isClosed()||pool.getMaximumPoolSize()-mx.getActiveConnections()<2||mx.getThreadsAwaitingConnection()>0)return "POOL";
            if(gauge(metrics,"monitor.healthy")!=1||gauge(metrics,"open.lower.bound")!=0)return "AUDIT";
            return "HEALTHY";
        }
        void refresh(){
            if(!health().equals("HEALTHY")){
                latched=true;
                rollout.configure("OFF",0,1);
            }
        }
        boolean arm(){
            refresh();
            if(!health().equals("HEALTHY"))return false;
            latched=false;
            rollout.configure("SHADOW",10000,1);
            return true;
        }
        ArchiveReconciliationService.Page read(String kind,Long after,Long upper,int limit){
            businessCalls.incrementAndGet();
            refresh();
            return latched?legacy.page(kind,after,upper,limit):rollout.page(kind,after,upper,limit);
        }
    }
    record Response(String body,double milliseconds){}
    Response request(Interlock lock,int status,boolean expectPair) throws Exception{
        var adapter=mock(ArchiveReconciliationService.class);
        when(adapter.page(anyString(),nullable(Long.class),nullable(Long.class),anyInt()))
            .thenAnswer(c->lock.read(c.getArgument(0),c.getArgument(1),c.getArgument(2),c.getArgument(3)));
        var mvc=MockMvcBuilders.standaloneSetup(new ArchiveReconciliationController(adapter)).addInterceptors(gate).build();
        String trace="synthetic-g07-"+UUID.randomUUID();
        var req=get(PATH).param("kind","MASTER").param("after",Long.toString(BASE+OFFSET)).param("upper",Long.toString(BASE+N))
            .param("limit",Integer.toString(LIMIT)).requestAttr("requestId",trace).requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,session());
        long t=System.nanoTime();
        AuthContext.setCurrentUser(session());
        String body;
        try{body=mvc.perform(req).andExpect(status().is(status)).andExpect(header().string("Cache-Control","private, no-store")).andReturn().getResponse().getContentAsString();}
        finally{AuthContext.clear();}
        double ms=(System.nanoTime()-t)/1e6;
        // If exhausted, caller verifies persisted facts after releasing all connections.
        if(expectPair){
            var rows=jdbc.queryForList("SELECT phase,correlation_id,http_status FROM app.medical_audit_event WHERE request_id=? ORDER BY phase",trace);
            assertThat(rows).hasSize(2);
            assertThat(rows.get(0)).containsEntry("phase","INTENT");
            assertThat(rows.get(1)).containsEntry("phase","OUTCOME").containsEntry("http_status","200");
            assertThat(rows.get(0).get("correlation_id")).isEqualTo(rows.get(1).get("correlation_id"));
            assertThat(body).contains(Long.toString(BASE+OFFSET+1),Long.toString(BASE+OFFSET+LIMIT)).doesNotContain("bah","sjh","patient");
            var json=(tools.jackson.databind.node.ObjectNode)tools.jackson.databind.json.JsonMapper.builder().build().readTree(body);
            json.remove("timestamp");body=json.toString();
        }
        return new Response(body,ms);
    }
    void restart(String mode) throws Exception{
        String started=boot();
        assertThat(jdbc.queryForList("SELECT started FROM app.mrr_test_g07_boot",String.class)).doesNotContain(started);
        jdbc.update("INSERT INTO app.mrr_test_g07_boot VALUES (?,?)",mode,started);
        actor=jdbc.queryForObject("SELECT id FROM app.mr_auth_user WHERE username=?",Long.class,USER);
        var pool=ds.unwrap(HikariDataSource.class);
        assertThat(pool.getMaximumPoolSize()).isEqualTo(4);
        assertThat(pool.getConnectionTimeout()).isEqualTo(1000);
        var metrics=new SimpleMeterRegistry();
        try{
            var monitor=new MedicalAuditGapMonitor(jdbc,access,manager,metrics);
            var lock=new Interlock(pool,metrics);
            assertThat(lock.rollout.state().mode()).isEqualTo(ArchiveReadRollout.Mode.OFF);
            assertThat(lock.health()).isEqualTo("AUDIT");
            assertThat(lock.arm()).isFalse();
            assertThat(monitor.sweep().openLowerBound()).isZero();
            assertThat(lock.health()).isEqualTo("HEALTHY");
            if(mode.equals("shadow"))assertThat(lock.arm()).isTrue();
            // No previous master query in this JVM before this measurement. Flyway/catalog/monitor may warm other pages.
            Response first=request(lock,200,true);
            assertThat(lock.candidateCalls.get()).isEqualTo(mode.equals("shadow")?1:0);
            assertThat(lock.rollout.counts().trips()).isZero();
            double[] warm=new double[20];
            for(int i=0;i<warm.length;i++){
                Response r=request(lock,200,true);
                assertThat(r.body()).isEqualTo(first.body());
                warm[i]=r.milliseconds();
            }
            Arrays.sort(warm);
            System.out.printf(Locale.ROOT,"G07_FIRST mode=%s boot=%s first_ms=%.3f warm_p50_ms=%.3f warm_p95_ms=%.3f warm_n=%d shadow=%d%n",
                mode,started,first.milliseconds(),warm[9],warm[18],warm.length,lock.rollout.counts().shadows());
            assertThat(count("mr_archive")).isEqualTo(N);
            if(mode.equals("shadow"))healthCases(lock,monitor,first.body(),pool);
        }finally{metrics.close();}
    }
    void healthCases(Interlock lock,MedicalAuditGapMonitor monitor,String expected,HikariDataSource pool) throws Exception{
        int before=lock.candidateCalls.get();
        long events=count("medical_audit_event");
        List<Connection> held=new ArrayList<>();
        try{
            for(int i=0;i<3;i++)held.add(pool.getConnection());
            assertThat(lock.health()).isEqualTo("POOL");
            assertThat(request(lock,200,true).body()).isEqualTo(expected);
            assertThat(lock.candidateCalls.get()).isEqualTo(before);
            assertThat(lock.rollout.state().mode()).isEqualTo(ArchiveReadRollout.Mode.OFF);
            assertThat(lock.arm()).isFalse();
            held.add(pool.getConnection());
            int business=lock.businessCalls.get();
            Response exhausted=request(lock,503,false);
            assertThat(exhausted.milliseconds()).isBetween(750.0,2500.0);
            assertThat(lock.businessCalls.get()).isEqualTo(business);
            assertThat(lock.candidateCalls.get()).isEqualTo(before);
            System.out.printf(Locale.ROOT,"G07_POOL saturated=%d reserve_fallback=1 full_503=1 wait_ms=%.3f no_business=1%n",held.size(),exhausted.milliseconds());
        }finally{for(Connection c:held)c.close();}
        assertThat(count("medical_audit_event")).isEqualTo(events+2);
        assertThat(lock.health()).isEqualTo("HEALTHY");
        assertThat(request(lock,200,true).body()).isEqualTo(expected);
        assertThat(lock.candidateCalls.get()).isEqualTo(before);
        assertThat(lock.arm()).isTrue();
        assertThat(request(lock,200,true).body()).isEqualTo(expected);
        assertThat(lock.candidateCalls.get()).isEqualTo(++before);

        // Real admission of an original request, held before completion. Only its genuine OUTCOME closes the gap.
        var controller=new ArchiveReconciliationController(legacy);
        var handler=new HandlerMethod(controller,ArchiveReconciliationController.class.getMethod("rows",String.class,Long.class,Long.class,int.class,jakarta.servlet.http.HttpServletResponse.class));
        var req=new MockHttpServletRequest("GET",PATH);var res=new MockHttpServletResponse();
        String trace="synthetic-g07-held-"+UUID.randomUUID();
        req.setAttribute("requestId",trace);
        req.setAttribute(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,session());
        req.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,PATH);
        req.setQueryString("kind=MASTER");
        assertThat(gate.preHandle(req,res,handler)).isTrue();
        assertThat(jdbc.update("UPDATE app.medical_audit_event SET observed_at=clock_timestamp()-interval '11 minutes' WHERE request_id=? AND phase='INTENT'",trace)).isEqualTo(1);
        jdbc.execute("ALTER TABLE app.medical_audit_gap ADD CONSTRAINT ck_test_g07_monitor CHECK(false) NOT VALID");
        try{
            assertThatThrownBy(monitor::sweep).isInstanceOf(RuntimeException.class);
            assertThat(lock.health()).isEqualTo("AUDIT");
            assertThat(request(lock,200,true).body()).isEqualTo(expected);
            assertThat(lock.candidateCalls.get()).isEqualTo(before);
            assertThat(lock.arm()).isFalse();
        }finally{jdbc.execute("ALTER TABLE app.medical_audit_gap DROP CONSTRAINT ck_test_g07_monitor");}
        assertThat(monitor.sweep().openLowerBound()).isEqualTo(1);
        assertThat(lock.health()).isEqualTo("AUDIT");
        assertThat(request(lock,200,true).body()).isEqualTo(expected);
        assertThat(lock.arm()).isFalse();
        assertThat(lock.candidateCalls.get()).isEqualTo(before);
        events=count("medical_audit_event");int business=lock.businessCalls.get();
        jdbc.execute("ALTER TABLE app.medical_audit_event ADD CONSTRAINT ck_test_g07_intent CHECK(phase<>'INTENT') NOT VALID");
        try{
            request(lock,503,false);
            assertThat(lock.businessCalls.get()).isEqualTo(business);
            assertThat(count("medical_audit_event")).isEqualTo(events);
            assertThat(lock.candidateCalls.get()).isEqualTo(before);
        }finally{jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT ck_test_g07_intent");}
        AuthContext.setCurrentUser(session());
        try{pageCheck(legacy.page("MASTER",BASE+OFFSET,BASE+N,LIMIT));gate.afterCompletion(req,res,handler,null);}
        finally{AuthContext.clear();}
        assertThat(monitor.sweep().recovered()).isEqualTo(1);
        assertThat(lock.health()).isEqualTo("HEALTHY");
        assertThat(request(lock,200,true).body()).isEqualTo(expected);
        assertThat(lock.candidateCalls.get()).isEqualTo(before);
        assertThat(lock.arm()).isTrue();
        assertThat(request(lock,200,true).body()).isEqualTo(expected);
        assertThat(lock.candidateCalls.get()).isEqualTo(before+1);
        assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
        assertThat(lock.rollout.counts().trips()).isZero();
        assertThat(count("mr_archive")).isEqualTo(N);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.medical_audit_event WHERE request_id=? AND phase='OUTCOME'",Long.class,trace)).isEqualTo(1);
        System.out.printf("G07_HEALTH unknown_block=1 pool_fallback=1 pool_503=1 pool_rearm=1 monitor_failure_fallback=1 open_gap_fallback=1 audit_503=1 authentic_recovery=1 audit_rearm=1 auto_resume=0 active_connections=0 candidate=%d audit_events=%d%n",lock.candidateCalls.get(),count("medical_audit_event"));
    }
    @Test void run() throws Exception{
        guard();
        String mode=System.getProperty("mrr.test.g07.restart.mode","seed");
        if(mode.equals("seed"))seed();
        else{
            assertThat(mode).isIn("legacy","shadow");
            restart(mode);
        }
    }
}
