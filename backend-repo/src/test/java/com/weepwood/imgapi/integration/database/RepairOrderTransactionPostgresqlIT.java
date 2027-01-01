package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.integration.LegacyArchiveRows;
import com.weepwood.imgapi.config.CacheConfig;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import com.weepwood.imgapi.service.DataQualityRepairOrderService;
import com.weepwood.imgapi.service.DataQualityService;
import com.weepwood.imgapi.service.DeploymentReadinessService;
import com.weepwood.imgapi.service.MaintenanceModeService;
import com.weepwood.imgapi.service.impl.DataQualityServiceImpl;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.sql.Connection;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

// This cached Spring context only tests repair transactions; it must not claim
// quality jobs belonging to independent JVM/other integration test fixtures.
@MybatisTest(properties={"app.data-quality.repair-enabled=true","app.data-quality.async-enabled=false","app.data-quality.patient-review-enabled=true"})
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({DataQualityRepairOrderService.class,RepairOrderTransactionPostgresqlIT.Dependencies.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class RepairOrderTransactionPostgresqlIT extends PostgresqlIntegrationTestSupport {
    // MyBatis slices do not load JwtSecretConfiguration. Exercise real signing even in a fresh CI fork.
    @BeforeAll
    static void configureTestSigningKey() {
        com.weepwood.imgapi.utils.JwtUtil.configure(java.util.UUID.randomUUID().toString());
    }

    @Autowired TestJdbc jdbc;
    @Autowired DataSource dataSource;
    @Autowired DataQualityRepairOrderService service;
    @Autowired CacheManager caches;

    static class TestJdbc extends JdbcTemplate {
        boolean failAudit;
        String drift;
        String failReviewAction;
        TestJdbc(DataSource source) { super(source); }
        @Override public <T> T queryForObject(String sql,Class<T> type,Object... args) {
            if (failAudit && sql.contains("INSERT INTO app.mrr_data_quality_repair_event") && "APPLIED".equals(args[2]))
                throw new IllegalStateException("synthetic audit failure");
            if (failReviewAction!=null && sql.contains("INSERT INTO app.mrr_data_quality_repair_event") && failReviewAction.equals(args[2]))
                throw new IllegalStateException("synthetic review audit failure");
            T result = super.queryForObject(sql,type,args);
            if (drift != null && sql.contains("INSERT INTO app.mrr_data_quality_repair_event")) {
                if ("event".equals(drift)) update("UPDATE app.mrr_data_quality_repair_event SET actor_id=99 WHERE id=?", result);
                else if ("proposer".equals(drift)) {
                    update("UPDATE app.mrr_data_quality_repair_order SET proposed_by=99 WHERE id=?",args[0]);
                    update("UPDATE app.mrr_data_quality_repair_event SET actor_id=99 WHERE order_id=? AND action='PROPOSED'",args[0]);
                }
                else if ("prior".equals(drift)) update("UPDATE app.mrr_data_quality_repair_event SET actor_id=99 WHERE order_id=? AND action='APPROVED'",args[0]);
                else if ("duplicate".equals(drift)) update("""
                        INSERT INTO app.mrr_data_quality_repair_event(order_id,actor_id,action,before_archive_id,after_archive_id)
                        SELECT order_id,actor_id,action,before_archive_id,after_archive_id FROM app.mrr_data_quality_repair_event WHERE id=?
                        """,result);
                else update("UPDATE app.mrr_data_quality_repair_order SET status='APPROVED' WHERE id=?", args[0]);
            }
            return result;
        }
    }

    @TestConfiguration
    static class Dependencies {
        @Bean TestJdbc jdbcTemplate(DataSource ds) { return new TestJdbc(ds); }
        @Bean DataQualityService quality(JdbcTemplate jdbc) {
            return new DataQualityServiceImpl(jdbc,new SimpleMeterRegistry());
        }
        @Bean CacheManager cacheManager() { return new ConcurrentMapCacheManager(CacheConfig.SCAN_BY_ID); }
        @Bean DeploymentReadinessService readiness() { return mock(DeploymentReadinessService.class); }
        @Bean MaintenanceModeService maintenance() { return mock(MaintenanceModeService.class); }
        @Bean com.weepwood.imgapi.security.MedicalAccess medicalAccess() { return mock(com.weepwood.imgapi.security.MedicalAccess.class); }
    }

    @Test
    void patientReviewTransactionFencesWritersAndRollsBackAuditFailure() throws Exception {
        assertThat(AopUtils.isAopProxy(service)).isTrue();
        long archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('7654318') RETURNING id",Long.class);
        int patient=jdbc.queryForObject("INSERT INTO app.mr_patient(bah,name) VALUES ('7654318','Synthetic') RETURNING id",Integer.class);
        var ref=service.attestPatientReviewMaterial(patient,archive,java.util.UUID.randomUUID(),"a".repeat(64),11L);
        try {
            jdbc.failReviewAction="PROPOSED";
            assertThatThrownBy(()->service.proposePatientReview(patient,archive,ref,11L))
                .hasMessageContaining("synthetic review audit failure");
            jdbc.failReviewAction=null;
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_data_quality_repair_order WHERE entity_type='mr_patient' AND entity_id=?",Long.class,patient)).isZero();
            long order=service.proposePatientReview(patient,archive,ref,11L).id();
            for(String table:new String[]{"mr_archive","mr_patient","mr_statistics","mr_archive_box_record","mrr_shelf_registration_event","mrr_patient_review_revocation"}) {
                try(Connection writer=dataSource.getConnection()) {
                    writer.setAutoCommit(false);
                    try(var stmt=writer.createStatement()) {
                        stmt.execute("LOCK TABLE app."+table+" IN ROW EXCLUSIVE MODE");
                        assertThatThrownBy(()->service.approvePatientReview(order,archive,ref,12L))
                            .isInstanceOf(DataAccessException.class);
                    } finally {writer.rollback();}
                }
                assertThat(service.get(order).status()).isEqualTo("PROPOSED");
            }
            jdbc.failReviewAction="APPROVED";
            assertThatThrownBy(()->service.approvePatientReview(order,archive,ref,12L)).hasMessageContaining("synthetic review audit failure");
            jdbc.failReviewAction=null;
            assertThat(service.get(order).status()).isEqualTo("PROPOSED");
            assertThat(service.events(order,0)).extracting(DataQualityRepairOrderService.Event::action).containsExactly("PROPOSED");
            assertThat(service.approvePatientReview(order,archive,ref,12L).status()).isEqualTo("APPROVED");
            assertThatThrownBy(()->jdbc.update("UPDATE app.mrr_data_quality_repair_order SET status='APPLIED',applied_revision='synthetic' WHERE id=?",order))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThatThrownBy(()->jdbc.update("UPDATE app.mrr_data_quality_repair_order SET patient_evidence_fingerprint=NULL WHERE id=?",order))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(service.get(order).status()).isEqualTo("APPROVED");
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,patient)).isNull();
            assertThat(service.events(order,0)).extracting(DataQualityRepairOrderService.Event::action).containsExactly("PROPOSED","APPROVED");
        } finally {
            jdbc.failReviewAction=null;
            jdbc.update("DELETE FROM app.mrr_data_quality_repair_event WHERE order_id IN (SELECT id FROM app.mrr_data_quality_repair_order WHERE entity_type='mr_patient' AND entity_id=?)",patient);
            jdbc.update("DELETE FROM app.mrr_data_quality_repair_order WHERE entity_type='mr_patient' AND entity_id=?",patient);
            jdbc.update("DELETE FROM app.mr_patient WHERE id=?",patient);
            jdbc.update("DELETE FROM app.mr_archive WHERE id=?",archive);
        }
    }

    @Test
    void patientLinkExecutesOnlyAfterExplicitConfirmationAndCompensatesAtomically() throws Exception {
        long archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('7654317') RETURNING id",Long.class);
        int patient=jdbc.queryForObject("INSERT INTO app.mr_patient(bah,name) VALUES ('7654317','Synthetic') RETURNING id",Integer.class);
        String sha="a".repeat(64);
        var ref=service.attestPatientReviewMaterial(patient,archive,java.util.UUID.randomUUID(),sha,11L);
        var target=org.springframework.test.util.AopTestUtils.getUltimateTargetObject(service);
        try {
            long id=service.proposePatientReview(patient,archive,ref,11L).id();
            service.approvePatientReview(id,archive,ref,12L);
            assertThatThrownBy(()->service.executePatientLink(id,archive,ref,sha,12L)).hasMessageContaining("关闭");
            org.springframework.test.util.ReflectionTestUtils.setField(target,"patientLinkExecutionEnabled",true);
            assertThatThrownBy(()->service.executePatientLink(id,archive,ref,sha,11L)).hasMessageContaining("审批");
            assertThatThrownBy(()->service.executePatientLink(id,archive,ref,"b".repeat(64),12L)).hasMessageContaining("材料");
            try (Connection writer=dataSource.getConnection()) {
                writer.setAutoCommit(false);
                try (var stmt=writer.createStatement()) {
                    stmt.execute("LOCK TABLE app.mr_patient IN ROW EXCLUSIVE MODE");
                    assertThatThrownBy(()->service.executePatientLink(id,archive,ref,sha,12L))
                        .isInstanceOf(DataAccessException.class);
                } finally { writer.rollback(); }
            }
            String sourceBefore=jdbc.queryForObject("SELECT (to_jsonb(p)-'archive_id')::text FROM app.mr_patient p WHERE id=?",String.class,patient);
            String masterBefore=jdbc.queryForObject("SELECT to_jsonb(a)::text FROM app.mr_archive a WHERE id=?",String.class,archive);
            jdbc.failAudit=true;
            assertThatThrownBy(()->service.executePatientLink(id,archive,ref,sha,12L)).hasMessageContaining("synthetic audit failure");
            jdbc.failAudit=false;
            assertThat(service.get(id).status()).isEqualTo("APPROVED");
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,patient)).isNull();
            assertThat(service.executePatientLink(id,archive,ref,sha,12L).status()).isEqualTo("APPLIED");
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,patient)).isEqualTo(archive);
            assertThat(jdbc.queryForObject("SELECT (to_jsonb(p)-'archive_id')::text FROM app.mr_patient p WHERE id=?",String.class,patient)).isEqualTo(sourceBefore);
            assertThat(jdbc.queryForObject("SELECT to_jsonb(a)::text FROM app.mr_archive a WHERE id=?",String.class,archive)).isEqualTo(masterBefore);
            assertThatThrownBy(()->service.verify(id,13L)).hasMessageContaining("专用");
            assertThatThrownBy(()->service.verifyPatientLink(id,12L)).hasMessageContaining("不同");
            assertThatThrownBy(()->service.executePatientLink(id,archive,ref,sha,12L)).hasMessageContaining("状态");
            assertThatThrownBy(()->jdbc.update("UPDATE app.mrr_data_quality_repair_order SET patient_applied_fingerprint=repeat('f',64) WHERE id=?",id))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThatThrownBy(()->jdbc.update("UPDATE app.mrr_data_quality_repair_order SET status='PROPOSED' WHERE id=?",id))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(service.verifyPatientLink(id,13L).status()).isEqualTo("VERIFIED");
            assertThatThrownBy(()->service.compensate(id,12L)).hasMessageContaining("专用");
            service.revokePatientReviewMaterial(ref,13L);
            org.springframework.test.util.ReflectionTestUtils.setField(target,"patientLinkExecutionEnabled",false);
            jdbc.failReviewAction="COMPENSATED";
            assertThatThrownBy(()->service.compensatePatientLink(id,12L)).hasMessageContaining("synthetic review audit failure");
            jdbc.failReviewAction=null;
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,patient)).isEqualTo(archive);
            assertThat(service.compensatePatientLink(id,12L).status()).isEqualTo("COMPENSATED");
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,patient)).isNull();
            assertThat(jdbc.queryForObject("SELECT (to_jsonb(p)-'archive_id')::text FROM app.mr_patient p WHERE id=?",String.class,patient)).isEqualTo(sourceBefore);
            assertThat(service.events(id,0)).extracting(DataQualityRepairOrderService.Event::action)
                    .containsExactly("PROPOSED","APPROVED","APPLIED","VERIFIED","COMPENSATED");
        } finally {
            jdbc.failAudit=false;
            jdbc.failReviewAction=null;
            org.springframework.test.util.ReflectionTestUtils.setField(target,"patientLinkExecutionEnabled",false);
            jdbc.update("DELETE FROM app.mrr_data_quality_repair_event WHERE order_id IN (SELECT id FROM app.mrr_data_quality_repair_order WHERE entity_type='mr_patient' AND entity_id=?)",patient);
            jdbc.update("DELETE FROM app.mrr_data_quality_repair_order WHERE entity_type='mr_patient' AND entity_id=?",patient);
            jdbc.update("DELETE FROM app.mr_patient WHERE id=?",patient);
            jdbc.update("DELETE FROM app.mr_archive WHERE id=?",archive);
        }
    }

    @Test
    void patientExecutionCompetitionAndAttemptLedgerFaults() throws Exception {
        long archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('7654315') RETURNING id",Long.class);
        int patient=jdbc.queryForObject("INSERT INTO app.mr_patient(bah,name) VALUES ('7654315','Synthetic') RETURNING id",Integer.class);
        String sha="a".repeat(64);
        var target=org.springframework.test.util.AopTestUtils.getUltimateTargetObject(service);
        org.springframework.test.util.ReflectionTestUtils.setField(target,"patientLinkExecutionEnabled",true);
        long order=0;
        try {
            var ref=service.attestPatientReviewMaterial(patient,archive,java.util.UUID.randomUUID(),sha,11L);
            long id=service.proposePatientReview(patient,archive,ref,11L).id();
            order=id;
            service.approvePatientReview(id,archive,ref,12L);
            jdbc.execute("ALTER TABLE app.mrr_patient_execution_attempt ADD CONSTRAINT ck_test_intent_failure CHECK(phase<>'INTENT') NOT VALID");
            assertThatThrownBy(()->service.executePatientLink(id,archive,ref,sha,12L))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class)
                .satisfies(e->assertThat(((com.weepwood.imgapi.exception.BusinessException)e).getCode()).isEqualTo(503));
            jdbc.execute("ALTER TABLE app.mrr_patient_execution_attempt DROP CONSTRAINT ck_test_intent_failure");
            assertThat(service.get(id).status()).isEqualTo("APPROVED");
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,patient)).isNull();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_patient_execution_attempt WHERE order_id=?",Long.class,id)).isZero();

            long wrong=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('7654314') RETURNING id",Long.class);
            try {
                assertThatThrownBy(()->service.executePatientLink(id,wrong,ref,sha,12L)).hasMessageContaining("目标候选不一致");
            } finally { jdbc.update("DELETE FROM app.mr_archive WHERE id=?",wrong); }
            long duplicate=LegacyArchiveRows.queryForObject(jdbc, "INSERT INTO app.mr_archive(bah) VALUES ('07654315') RETURNING id",Long.class);
            try {
                assertThatThrownBy(()->service.executePatientLink(id,archive,ref,sha,12L)).isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
                assertThat(service.get(id).status()).isEqualTo("APPROVED");
                assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,patient)).isNull();
            } finally { jdbc.update("DELETE FROM app.mr_archive WHERE id=?",duplicate); }

            var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
            var ready=new java.util.concurrent.CountDownLatch(2);
            var gate=new java.util.concurrent.CountDownLatch(1);
            try {
                java.util.concurrent.Callable<Boolean> call=()->{
                    ready.countDown();gate.await();
                    try {return "APPLIED".equals(service.executePatientLink(id,archive,ref,sha,12L).status());}
                    catch(DataAccessException | com.weepwood.imgapi.exception.BusinessException e){return false;}
                };
                var first=pool.submit(call);var second=pool.submit(call);
                assertThat(ready.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                gate.countDown();
                assertThat(first.get(10,java.util.concurrent.TimeUnit.SECONDS)^second.get(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            } finally {pool.shutdownNow();}
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,patient)).isEqualTo(archive);
            assertThat(service.events(id,0)).extracting(DataQualityRepairOrderService.Event::action).containsExactly("PROPOSED","APPROVED","APPLIED");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_patient_execution_attempt WHERE order_id=? AND phase='INTENT'",Long.class,id)).isEqualTo(4L);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_patient_execution_attempt WHERE order_id=? AND observation='COMMITTED'",Long.class,id)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_patient_execution_attempt WHERE order_id=? AND observation='ROLLED_BACK'",Long.class,id)).isEqualTo(3L);
            assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM app.mrr_patient_execution_attempt i JOIN app.mrr_patient_execution_attempt o USING(correlation_id)
                WHERE i.order_id=? AND i.phase='INTENT' AND o.phase='OUTCOME' AND i.actor_id=o.actor_id AND i.action=o.action
                """,Long.class,id)).isEqualTo(4L);

            // Force a real database OUTCOME failure on compensation. Committed unlink remains committed.
            var logger=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(DataQualityRepairOrderService.class);
            var appender=new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
            appender.start();logger.addAppender(appender);
            try {
                jdbc.execute("ALTER TABLE app.mrr_patient_execution_attempt ADD CONSTRAINT ck_test_outcome_failure CHECK(phase<>'OUTCOME') NOT VALID");
                assertThat(service.compensatePatientLink(id,12L).status()).isEqualTo("COMPENSATED");
                assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,patient)).isNull();
                assertThat(jdbc.queryForList("SELECT observation FROM app.mrr_patient_execution_attempt WHERE order_id=? AND action='COMPENSATE'",String.class,id)).containsExactly("ADMITTED");
                assertThat(appender.list).anyMatch(e->e.getFormattedMessage().contains("Patient execution outcome unavailable"));
                assertThat(service.events(id,0)).extracting(DataQualityRepairOrderService.Event::action).containsExactly("PROPOSED","APPROVED","APPLIED","COMPENSATED");
            } finally {logger.detachAppender(appender);appender.stop();}
        } finally {
            jdbc.execute("ALTER TABLE app.mrr_patient_execution_attempt DROP CONSTRAINT IF EXISTS ck_test_intent_failure");
            jdbc.execute("ALTER TABLE app.mrr_patient_execution_attempt DROP CONSTRAINT IF EXISTS ck_test_outcome_failure");
            org.springframework.test.util.ReflectionTestUtils.setField(target,"patientLinkExecutionEnabled",false);
            jdbc.update("DELETE FROM app.mrr_patient_execution_attempt WHERE order_id=?",order);
            jdbc.update("DELETE FROM app.mrr_data_quality_repair_event WHERE order_id=?",order);
            jdbc.update("DELETE FROM app.mrr_data_quality_repair_order WHERE id=?",order);
            jdbc.update("DELETE FROM app.mr_patient WHERE id=?",patient);
            jdbc.update("DELETE FROM app.mr_archive WHERE id=?",archive);
        }
    }

    @Autowired com.weepwood.imgapi.mapper.AuthUserMapper users;
    @Autowired com.weepwood.imgapi.mapper.AuthRoleMapper roles;
    @Autowired com.weepwood.imgapi.security.MedicalAccess mockAccess;

    @Test
    void actualVerifiedJwtRevocationAndRoleWithdrawalRejectExecution() {
        String role="P1_SYNTHETIC_EXECUTOR";
        jdbc.update("INSERT INTO app.mr_auth_role(code,name,permissions) VALUES (?,?,'record:manage,system:manage')",role,role);
        long proposer=jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,password_version,must_change_password) VALUES ('synthetic-p1-proposer','synthetic',?,'active',1,false) RETURNING id",Long.class,role);
        long actor=jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,password_version,must_change_password) VALUES ('synthetic-p1-actor','synthetic',?,'active',1,false) RETURNING id",Long.class,role);
        long archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('7654313') RETURNING id",Long.class);
        int patient=jdbc.queryForObject("INSERT INTO app.mr_patient(bah,name) VALUES ('7654313','Synthetic') RETURNING id",Integer.class);
        var realAccess=new com.weepwood.imgapi.security.MedicalAccess(users,roles);
        var target=org.springframework.test.util.AopTestUtils.getUltimateTargetObject(service);
        // Only this isolated test delegates to the real database authorization implementation.
        org.mockito.Mockito.doAnswer(invocation->realAccess.requireWrite(invocation.getArgument(0),"system:manage","record:manage"))
            .when(mockAccess).requireWrite(org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.eq("system:manage"),org.mockito.ArgumentMatchers.eq("record:manage"));
        org.springframework.test.util.ReflectionTestUtils.setField(target,"patientLinkExecutionEnabled",true);
        long order=0;
        String hash=null;
        try {
            var submitter=new com.weepwood.imgapi.common.AuthSession();
            submitter.setId(proposer);submitter.setPasswordVersion(1);
            com.weepwood.imgapi.utils.AuthContext.setCurrentUser(submitter);
            String sha="a".repeat(64);
            var ref=service.attestPatientReviewMaterial(patient,archive,java.util.UUID.randomUUID(),sha,proposer);
            long id=service.proposePatientReview(patient,archive,ref,proposer).id();
            order=id;
            var approver=new com.weepwood.imgapi.common.AuthSession();
            approver.setId(actor);approver.setUsername("synthetic-p1-actor");approver.setPasswordVersion(1);
            var jwt=com.weepwood.imgapi.utils.JwtUtil.getToken(approver);
            var verified=com.weepwood.imgapi.utils.JwtUtil.verifyToken(jwt);
            hash=com.weepwood.imgapi.security.TokenBlacklist.tokenHash(verified.jti());
            com.weepwood.imgapi.utils.AuthContext.setCurrentUser(verified.session(),hash);
            service.approvePatientReview(id,archive,ref,actor);
            jdbc.update("UPDATE app.mr_auth_role SET permissions='record:read' WHERE code=?",role);
            assertThatThrownBy(()->service.executePatientLink(id,archive,ref,sha,actor))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class)
                .satisfies(e->assertThat(((com.weepwood.imgapi.exception.BusinessException)e).getCode()).isEqualTo(403));
            jdbc.update("UPDATE app.mr_auth_role SET permissions='record:manage,system:manage' WHERE code=?",role);
            new com.weepwood.imgapi.security.TokenBlacklist(jdbc).revoke(verified.jti(),verified.expiresAtMillis());
            // Reuse the same previously verified session and token hash after durable revocation.
            assertThatThrownBy(()->service.executePatientLink(id,archive,ref,sha,actor))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class)
                .satisfies(e->assertThat(((com.weepwood.imgapi.exception.BusinessException)e).getCode()).isEqualTo(403));
            assertThat(service.get(id).status()).isEqualTo("APPROVED");
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,patient)).isNull();
            assertThat(service.events(id,0)).extracting(DataQualityRepairOrderService.Event::action).containsExactly("PROPOSED","APPROVED");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_patient_execution_attempt WHERE order_id=?",Long.class,id)).isZero();
        } finally {
            com.weepwood.imgapi.utils.AuthContext.clear();
            org.mockito.Mockito.reset(mockAccess);
            org.springframework.test.util.ReflectionTestUtils.setField(target,"patientLinkExecutionEnabled",false);
            jdbc.update("DELETE FROM app.mrr_patient_execution_attempt WHERE order_id=?",order);
            jdbc.update("DELETE FROM app.mrr_data_quality_repair_event WHERE order_id=?",order);
            jdbc.update("DELETE FROM app.mrr_data_quality_repair_order WHERE id=?",order);
            jdbc.update("DELETE FROM app.mr_patient WHERE id=?",patient);
            jdbc.update("DELETE FROM app.mr_archive WHERE id=?",archive);
            if(hash!=null)jdbc.update("DELETE FROM app.token_revocation WHERE token_hash=?",hash);
            jdbc.update("DELETE FROM app.mr_auth_user WHERE id IN (?,?)",proposer,actor);
            jdbc.update("DELETE FROM app.mr_auth_role WHERE code=?",role);
        }
    }

    @Test
    void patientLinkRejectsRevokedStaleAndChangedAppliedEvidence() {
        long archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('7654316') RETURNING id",Long.class);
        int patient=jdbc.queryForObject("INSERT INTO app.mr_patient(bah,name) VALUES ('7654316','Synthetic') RETURNING id",Integer.class);
        String sha="a".repeat(64);
        var target=org.springframework.test.util.AopTestUtils.getUltimateTargetObject(service);
        org.springframework.test.util.ReflectionTestUtils.setField(target,"patientLinkExecutionEnabled",true);
        try {
            var ref=service.attestPatientReviewMaterial(patient,archive,java.util.UUID.randomUUID(),sha,11L);
            long first=service.proposePatientReview(patient,archive,ref,11L).id();
            service.approvePatientReview(first,archive,ref,12L);
            service.revokePatientReviewMaterial(ref,13L);
            assertThatThrownBy(()->service.executePatientLink(first,archive,ref,sha,12L)).hasMessageContaining("撤销");
            service.cancel(first,11L);
            var renewed=service.attestPatientReviewMaterial(patient,archive,java.util.UUID.randomUUID(),sha,11L);
            long second=service.proposePatientReview(patient,archive,renewed,11L).id();
            service.approvePatientReview(second,archive,renewed,12L);
            jdbc.update("UPDATE app.mr_patient SET name='Changed synthetic' WHERE id=?",patient);
            assertThatThrownBy(()->service.executePatientLink(second,archive,renewed,sha,12L)).hasMessageContaining("证据已变化");
            service.cancel(second,11L);
            var current=service.attestPatientReviewMaterial(patient,archive,java.util.UUID.randomUUID(),sha,11L);
            long third=service.proposePatientReview(patient,archive,current,11L).id();
            // Simulated expired approval, using only the isolated fixture database.
            jdbc.update("UPDATE app.mrr_data_quality_repair_order SET status='APPROVED',approved_by=12,approved_at=clock_timestamp()-interval '25 hours' WHERE id=?",third);
            assertThatThrownBy(()->service.executePatientLink(third,archive,current,sha,12L)).hasMessageContaining("过期");
            // Preserve cancellation without fabricating a historical approval event.
            service.cancel(third,11L);
            assertThat(service.events(third,0)).extracting(DataQualityRepairOrderService.Event::action)
                    .containsExactly("PROPOSED", "CANCELLED");
            long fourth=service.proposePatientReview(patient,archive,current,11L).id();
            service.approvePatientReview(fourth,archive,current,12L);
            service.executePatientLink(fourth,archive,current,sha,12L);
            jdbc.update("UPDATE app.mr_archive SET patient_name='Changed synthetic' WHERE id=?",archive);
            assertThatThrownBy(()->service.verifyPatientLink(fourth,13L)).hasMessageContaining("证据发生变化");
            assertThatThrownBy(()->service.compensatePatientLink(fourth,12L)).hasMessageContaining("证据发生变化");
            assertThat(service.get(fourth).status()).isEqualTo("APPLIED");
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_patient WHERE id=?",Long.class,patient)).isEqualTo(archive);
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(target,"patientLinkExecutionEnabled",false);
            jdbc.update("DELETE FROM app.mrr_data_quality_repair_event WHERE order_id IN (SELECT id FROM app.mrr_data_quality_repair_order WHERE entity_type='mr_patient' AND entity_id=?)",patient);
            jdbc.update("DELETE FROM app.mrr_data_quality_repair_order WHERE entity_type='mr_patient' AND entity_id=?",patient);
            jdbc.update("DELETE FROM app.mr_patient WHERE id=?",patient);
            jdbc.update("DELETE FROM app.mr_archive WHERE id=?",archive);
        }
    }

    @Autowired com.weepwood.imgapi.mapper.LogMapper logs;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    private final java.util.Set<String> requestIds = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private DataQualityRepairOrderService.Order observed(String operation, long actor,
            java.util.function.Supplier<DataQualityRepairOrderService.Order> call) {
        var request = new org.springframework.mock.web.MockHttpServletRequest("POST",
                "/api/v1/system/data-quality/repair-orders"+(operation.isEmpty() ? "" : "/"+operation));
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        var user = new com.weepwood.imgapi.common.AuthSession();
        user.setId(actor);
        user.setUsername("synthetic-repair-"+actor);
        request.setAttribute(com.weepwood.imgapi.interceptors.AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,user);
        var sink = new com.weepwood.imgapi.service.impl.AsyncLogServiceImpl(logs);
        var interceptor = new com.weepwood.imgapi.interceptors.LogInterceptor(sink, new SimpleMeterRegistry(), null);
        var context = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(request));
        DataQualityRepairOrderService.Order result = null;
        try {
            interceptor.preHandle(request,response,this);
            result = call.get();
            return result;
        } finally {
            org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(context);
            if (result == null) response.setStatus(409);
            interceptor.afterCompletion(request,response,this,null);
            sink.flushPendingLogs();
            String trace = response.getHeader("X-Request-Id");
            assertThat(trace).isNotBlank();
            assertThat(requestIds.add(trace)).isTrue();
            var log = jdbc.queryForMap("SELECT username,audit_action,audit_description FROM app.access_log WHERE request_id=?",trace);
            assertThat(log.get("username")).isEqualTo(user.getUsername());
            if (result == null) {
                assertThat(log.get("audit_description")).isNull();
            } else {
                var event = service.events(result.id(),0).getLast();
                assertThat(event.orderId()).isEqualTo(result.id());
                assertThat(event.actorId()).isEqualTo(actor);
                assertThat(event.action()).isEqualTo(result.status());
                assertThat(log.get("audit_action")).isEqualTo("REPAIR_EVENT");
                assertThat(log.get("audit_description")).isEqualTo(event.action()+" #"+event.id());
            }
        }
    }

    @Test
    void realProxyRollsBackAndIndependentConnectionRejectsContendedRows() throws Exception {
        assertThat(AopUtils.isAopProxy(service)).isTrue();
        String bah="7654319";
        int scan=jdbc.queryForObject("INSERT INTO app.mr_scan(bah,filename,uploadflag) VALUES (?,'synthetic.png',1) RETURNING id",Integer.class,bah);
        long archive=0,run=0,order=0,duplicate=0;
        var scanCache = caches.getCache(CacheConfig.SCAN_BY_ID);
        scanCache.put(scan, "unlinked");
        try {
            archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES (?) RETURNING id",Long.class,bah);
            run=jdbc.queryForObject("INSERT INTO app.mrr_data_quality_run(status,triggered_by) VALUES ('SUCCESS','test') RETURNING id",Long.class);
            long issue=jdbc.queryForObject("""
                INSERT INTO app.mrr_data_quality_issue(run_id,check_code,check_name,severity,entity_type,entity_id,bah,detail)
                VALUES (?,'SCAN_ARCHIVE_LINK_MISSING_ESTIMATED','synthetic','WARNING','mr_scan',?,?,'synthetic') RETURNING id
                """,Long.class,run,Integer.toString(scan),bah);
            long id=observed("",11,()->service.propose(issue,11)).id();
            order=id;
            assertThatThrownBy(() -> observed(id+"/approve",11,()->service.approve(id,11)))
                    .hasMessageContaining("不同");
            var transaction = new org.springframework.transaction.support.TransactionTemplate(transactions);
            assertThatThrownBy(() -> observed(id+"/approve",12,()-> transaction.execute(status -> {
                service.approve(id,12);
                throw new IllegalStateException("synthetic rollback after insert");
            }))).hasMessageContaining("synthetic rollback after insert");
            assertThat(service.get(id).status()).isEqualTo("PROPOSED");
            assertThat(service.events(id,0)).hasSize(1);
            assertThat(service.list(archive,issue,null,11).orders()).extracting(DataQualityRepairOrderService.Order::id).containsExactly(id);
            assertThat(service.list(archive,issue,id,11).orders()).isEmpty();
            assertThat(observed(id+"/approve",12,()->service.approve(id,12)).status()).isEqualTo("APPROVED");
            try (Connection lock=dataSource.getConnection()) {
                lock.setAutoCommit(false);
                try (var stmt=lock.prepareStatement("SELECT id FROM app.mr_scan WHERE id=? FOR UPDATE")) {
                    stmt.setInt(1,scan);
                    try (var rows=stmt.executeQuery()) { assertThat(rows.next()).isTrue(); }
                }
                assertThatThrownBy(()->observed(id+"/apply",12,()->service.apply(id,12))).isInstanceOf(DataAccessException.class);
                lock.rollback();
            }
            try (Connection lock=dataSource.getConnection()) {
                lock.setAutoCommit(false);
                try (var stmt=lock.createStatement()) { stmt.execute("LOCK TABLE app.mr_archive IN ROW EXCLUSIVE MODE"); }
                assertThatThrownBy(()->observed(id+"/apply",12,()->service.apply(id,12))).isInstanceOf(DataAccessException.class);
                lock.rollback();
            }
            assertThat(service.get(id).status()).isEqualTo("APPROVED");
            assertThat(service.events(id,0)).hasSize(2);
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,scan)).isNull();
            jdbc.failAudit=true;
            assertThatThrownBy(()->observed(id+"/apply",12,()->service.apply(id,12))).hasMessageContaining("synthetic audit failure");
            jdbc.failAudit=false;
            assertThat(scanCache.get(scan, String.class)).isEqualTo("unlinked");
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,scan)).isNull();
            assertThat(service.get(id).status()).isEqualTo("APPROVED");
            assertThat(service.events(id,0)).hasSize(2);
            for (String drift : java.util.List.of("event", "status", "prior", "duplicate", "proposer")) {
                jdbc.drift = drift;
                try {
                    assertThatThrownBy(() -> observed(id+"/apply",12,()->service.apply(id,12)))
                            .hasMessageContaining("工单审计");
                } finally {
                    jdbc.drift = null;
                }
                assertThat(service.get(id).status()).isEqualTo("APPROVED");
                assertThat(service.events(id,0)).extracting(DataQualityRepairOrderService.Event::actorId).containsExactly(11L, 12L);
                assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,scan)).isNull();
                assertThat(scanCache.get(scan, String.class)).isEqualTo("unlinked");
            }
            var contenders=java.util.concurrent.Executors.newFixedThreadPool(2);
            var gate=new java.util.concurrent.CountDownLatch(1);
            try {
                java.util.concurrent.Callable<Boolean> apply=()->{
                    gate.await();
                    try { return "APPLIED".equals(observed(id+"/apply",12,()->service.apply(id,12)).status()); }
                    catch (DataAccessException | com.weepwood.imgapi.exception.BusinessException conflict) { return false; }
                };
                var first=contenders.submit(apply);var second=contenders.submit(apply);
                gate.countDown();
                assertThat(first.get(8,java.util.concurrent.TimeUnit.SECONDS)
                        ^second.get(8,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                assertThat(service.get(id).status()).isEqualTo("APPLIED");
                assertThat(service.events(id,0)).extracting(DataQualityRepairOrderService.Event::action)
                        .containsExactly("PROPOSED","APPROVED","APPLIED");
            } finally { contenders.shutdownNow(); }
            assertThat(scanCache.get(scan)).isNull();
            assertThat(observed(id+"/verify",13,()->service.verify(id,13)).status()).isEqualTo("VERIFIED");
            assertThat(service.events(id,0)).extracting(DataQualityRepairOrderService.Event::action)
                .containsExactly("PROPOSED","APPROVED","APPLIED","VERIFIED");
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,scan)).isEqualTo(archive);
            scanCache.put(scan, "linked");
            assertThatThrownBy(() -> observed(id+"/compensate",12,()->service.compensate(id,12))).hasMessageContaining("重新关联");
            assertThat(scanCache.get(scan, String.class)).isEqualTo("linked");
            duplicate=LegacyArchiveRows.queryForObject(jdbc, "INSERT INTO app.mr_archive(bah) VALUES (?) RETURNING id",Long.class,bah);
            assertThat(observed(id+"/compensate",12,()->service.compensate(id,12)).status()).isEqualTo("COMPENSATED");
            assertThat(requestIds).hasSize(17);
            assertThat(scanCache.get(scan)).isNull();
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,scan)).isNull();
        } finally {
            jdbc.failAudit=false;
            for (String trace : requestIds) jdbc.update("DELETE FROM app.access_log WHERE request_id=?",trace);
            if(order!=0) {
                jdbc.update("DELETE FROM app.mrr_data_quality_repair_event WHERE order_id=?",order);
                jdbc.update("DELETE FROM app.mrr_data_quality_repair_order WHERE id=?",order);
            }
            if(run!=0) jdbc.update("DELETE FROM app.mrr_data_quality_run WHERE id=?",run);
            jdbc.update("DELETE FROM app.mr_scan WHERE id=?",scan);
            if(archive!=0) jdbc.update("DELETE FROM app.mr_archive WHERE id=?",archive);
            if(duplicate!=0) jdbc.update("DELETE FROM app.mr_archive WHERE id=?",duplicate);
            scanCache.evict(scan);
        }
    }
}
