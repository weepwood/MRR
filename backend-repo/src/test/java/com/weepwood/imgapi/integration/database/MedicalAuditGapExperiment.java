package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.audit.MedicalAuditAdmissionInterceptor;
import com.weepwood.imgapi.audit.MedicalAuditGapMonitor;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.controller.ArchiveReconciliationController;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.interceptors.AuthorizationInterceptor;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ArchiveReconciliationService;
import com.weepwood.imgapi.utils.AuthContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.*;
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
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({MedicalAuditAdmissionInterceptor.class,MedicalAccess.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class MedicalAuditGapExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    @Autowired MedicalAuditAdmissionInterceptor gate;
    @Autowired MedicalAccess access;
    static final String PATH="/api/v1/system/data-relations/reconciliation/rows";
    static final String MARK="synthetic-gap-secret";
    long actor;
    final String trace="synthetic-gap-"+UUID.randomUUID();
    SimpleMeterRegistry metrics;
    MedicalAuditGapMonitor monitor;
    final ArchiveReconciliationService business=mock(ArchiveReconciliationService.class);

    @BeforeEach void setup(){
        assertThat(Boolean.getBoolean("mrr.test.r3.gap.synthetic")).isTrue();
        assertThat(jdbc.queryForObject("SELECT current_setting('data_directory')",String.class)).matches(SyntheticPostgresLab::matches, "isolated runner data directory");
        actor=jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!','ADMIN','active',false) RETURNING id",Long.class,trace);
        metrics=new SimpleMeterRegistry();
        monitor=new MedicalAuditGapMonitor(jdbc,access,manager,metrics);
        when(business.page("MASTER",null,null,50)).thenReturn(new ArchiveReconciliationService.Page(List.of(),null,null));
    }
    @AfterEach void cleanup(){
        AuthContext.clear();
        jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT IF EXISTS ck_test_gap_intent");
        jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT IF EXISTS ck_test_gap_outcome");
        jdbc.execute("ALTER TABLE app.medical_audit_gap DROP CONSTRAINT IF EXISTS ck_test_gap_store");
        jdbc.update("DELETE FROM app.medical_audit_gap WHERE correlation_id IN (SELECT correlation_id FROM app.medical_audit_event WHERE actor_id=?)",actor);
        jdbc.update("DELETE FROM app.medical_audit_event WHERE actor_id=?",actor);
        jdbc.update("DELETE FROM app.mr_auth_user WHERE id=?",actor);
        metrics.close();
    }
    AuthSession session(){var s=new AuthSession();s.setId(actor);s.setRoleCode("ADMIN");return s;}
    long events(){return jdbc.queryForObject("SELECT count(*) FROM app.medical_audit_event WHERE actor_id=?",Long.class,actor);}
    String correlation(){return jdbc.queryForObject("SELECT correlation_id FROM app.medical_audit_event WHERE actor_id=? AND phase='INTENT'",String.class,actor);}
    void age(){assertThat(jdbc.update("UPDATE app.medical_audit_event SET observed_at=CURRENT_TIMESTAMP-interval '11 minutes' WHERE actor_id=? AND phase='INTENT'",actor)).isEqualTo(1);}
    double gauge(String name){return metrics.get("mrr.medical.audit.gap."+name).gauge().value();}
    org.springframework.test.web.servlet.MockMvc mvc(){return MockMvcBuilders.standaloneSetup(new ArchiveReconciliationController(business)).addInterceptors(gate).build();}
    org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request(){return get(PATH).param("kind","MASTER").param("ignored",MARK).requestAttr("requestId",trace).requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,session());}
    @Test void realIntentAndOutcomeFailuresPreserveFacts() throws Exception {
        jdbc.execute("ALTER TABLE app.medical_audit_event ADD CONSTRAINT ck_test_gap_intent CHECK(phase<>'INTENT') NOT VALID");
        mvc().perform(request()).andExpect(status().isServiceUnavailable());
        verifyNoInteractions(business);assertThat(events()).isZero();
        jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT ck_test_gap_intent");
        jdbc.execute("ALTER TABLE app.medical_audit_event ADD CONSTRAINT ck_test_gap_outcome CHECK(phase<>'OUTCOME') NOT VALID");
        mvc().perform(request()).andExpect(status().isOk());
        verify(business,times(1)).page("MASTER",null,null,50);
        assertThat(events()).isEqualTo(1);
        assertThat(monitor.sweep().detected()).isZero();
        age();
        jdbc.execute("ALTER TABLE app.medical_audit_gap ADD CONSTRAINT ck_test_gap_store CHECK(false) NOT VALID");
        assertThatThrownBy(monitor::sweep).isInstanceOf(RuntimeException.class);
        assertThat(gauge("monitor.healthy")).isZero();
        assertThat(gauge("open.lower.bound")).isEqualTo(-1);
        jdbc.execute("ALTER TABLE app.medical_audit_gap DROP CONSTRAINT ck_test_gap_store");
        assertThat(monitor.sweep().detected()).isEqualTo(1);
        assertThat(gauge("monitor.healthy")).isEqualTo(1);
        assertThat(monitor.sweep().detected()).isZero();
        assertThatThrownBy(()->monitor.acknowledge(correlation())).isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
        AuthContext.setCurrentUser(session());
        assertThat(monitor.acknowledge(correlation())).isTrue();
        assertThat(monitor.acknowledge(correlation())).isFalse();
        jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT ck_test_gap_outcome");
        assertThat(monitor.sweep().recovered()).isZero();
        assertThat(events()).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT * FROM app.medical_audit_gap WHERE correlation_id=?",correlation()))
            .containsEntry("acknowledged_by",actor).containsEntry("recovered_at",null);
        verify(business,times(1)).page("MASTER",null,null,50);
        System.out.println("G04_FAULT intent_rejected=1 zero_business=1 outcome_failed=1 durable_gap=1 storage_fault=1 retry=1 ack=1 duplicate_ack=1 unresolved_after_db_recovery=1 replay=0");
    }
    @Test void conflictingOutcomeIsDetectedWhetherItArrivesBeforeOrAfterSweep() {
        for (String target : List.of("same", "different", "late")) {
            String id=UUID.randomUUID().toString();
            jdbc.update("""
                INSERT INTO app.medical_audit_event
                (event_id,correlation_id,request_id,phase,actor_id,method,route,target,observed_at,observation)
                VALUES (?,?,?,'INTENT',?,'GET',?,NULL,CURRENT_TIMESTAMP-interval '11 minutes','ADMITTED')
                """,UUID.randomUUID().toString(),id,trace,actor,PATH);
            if (target.equals("late")) assertThat(monitor.sweep().detected()).isEqualTo(1);
            jdbc.update("""
                INSERT INTO app.medical_audit_event
                (event_id,correlation_id,request_id,phase,actor_id,method,route,target,observed_at,observation,http_status)
                VALUES (?,?,?,'OUTCOME',?,'GET',?,?,CURRENT_TIMESTAMP,'HTTP_COMPLETED','200')
                """,UUID.randomUUID().toString(),id,trace,actor,PATH,target.equals("same") ? null : target);
            var sweep=monitor.sweep();
            assertThat(sweep.detected()).isEqualTo(target.equals("different") ? 1 : 0);
            assertThat(sweep.recovered()).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.medical_audit_gap WHERE correlation_id=? AND recovered_at IS NULL",Long.class,id))
                .isEqualTo(target.equals("same") ? 0L : 1L);
        }
        assertThat(monitor.sweep()).isEqualTo(new MedicalAuditGapMonitor.Sweep(0,0,2));
        verifyNoInteractions(business);
    }
    @Test void authenticDelayedCompletionRecoversWithoutReplay() throws Exception {
        var controller=new ArchiveReconciliationController(business);
        var handler=new HandlerMethod(controller,ArchiveReconciliationController.class.getMethod("rows",String.class,Long.class,Long.class,int.class,jakarta.servlet.http.HttpServletResponse.class));
        var req=new MockHttpServletRequest("GET",PATH);
        req.setAttribute("requestId",trace);
        req.setAttribute(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,session());
        req.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,PATH);
        req.setQueryString("kind=MASTER&ignored="+MARK);
        var res=new MockHttpServletResponse();
        assertThat(gate.preHandle(req,res,handler)).isTrue();
        assertThat(gate.preHandle(req,res,handler)).isTrue();
        assertThat(events()).isEqualTo(1);
        age();
        assertThat(monitor.sweep().detected()).isEqualTo(1);
        AuthContext.setCurrentUser(session());
        assertThat(monitor.acknowledge(correlation())).isTrue();
        // Same original request completes once; no synthetic success reconstruction.
        controller.rows("MASTER",null,null,50,res);
        res.setStatus(200);
        gate.afterCompletion(req,res,handler,null);
        gate.afterCompletion(req,res,handler,null);
        assertThat(events()).isEqualTo(2);
        assertThat(monitor.sweep().recovered()).isEqualTo(1);
        assertThat(monitor.sweep().recovered()).isZero();
        assertThat(jdbc.queryForObject("SELECT recovered_at IS NOT NULL AND acknowledged_at IS NOT NULL FROM app.medical_audit_gap WHERE correlation_id=?",Boolean.class,correlation())).isTrue();
        assertThat(jdbc.queryForMap("SELECT * FROM app.medical_audit_gap WHERE correlation_id=?",correlation()).toString()).doesNotContain(MARK);
        verify(business,times(1)).page("MASTER",null,null,50);
        verifyNoMoreInteractions(business);
        System.out.println("G04_RECOVERY original_outcome=1 dispatch_dedup=1 close=1 duplicate_close=1 replay=0");
    }
}
