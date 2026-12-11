package com.zjcxph.imgapi.integration.database;

import com.zjcxph.imgapi.config.CacheConfig;
import com.zjcxph.imgapi.integration.PostgresqlIntegrationTestSupport;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import com.zjcxph.imgapi.service.DataQualityRepairOrderService;
import com.zjcxph.imgapi.service.DataQualityService;
import com.zjcxph.imgapi.service.DeploymentReadinessService;
import com.zjcxph.imgapi.service.MaintenanceModeService;
import com.zjcxph.imgapi.service.impl.DataQualityServiceImpl;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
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
    @Autowired TestJdbc jdbc;
    @Autowired DataSource dataSource;
    @Autowired DataQualityRepairOrderService service;
    @Autowired CacheManager caches;

    static class TestJdbc extends JdbcTemplate {
        boolean failAudit;
        String failReviewAction;
        TestJdbc(DataSource source) { super(source); }
        @Override public int update(String sql,Object... args) {
            if (failAudit && sql.contains("INSERT INTO app.mrr_data_quality_repair_event") && "APPLIED".equals(args[2]))
                throw new IllegalStateException("synthetic audit failure");
            if (failReviewAction!=null && sql.contains("INSERT INTO app.mrr_data_quality_repair_event") && failReviewAction.equals(args[2]))
                throw new IllegalStateException("synthetic review audit failure");
            return super.update(sql,args);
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
        @Bean com.zjcxph.imgapi.security.MedicalAccess medicalAccess() { return mock(com.zjcxph.imgapi.security.MedicalAccess.class); }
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
            long id=service.propose(issue,11).id();
            order=id;
            assertThat(service.list(archive,issue,null,11).orders()).extracting(DataQualityRepairOrderService.Order::id).containsExactly(id);
            assertThat(service.list(archive,issue,id,11).orders()).isEmpty();
            assertThat(service.approve(id,12).status()).isEqualTo("APPROVED");
            try (Connection lock=dataSource.getConnection()) {
                lock.setAutoCommit(false);
                try (var stmt=lock.prepareStatement("SELECT id FROM app.mr_scan WHERE id=? FOR UPDATE")) {
                    stmt.setInt(1,scan);
                    try (var rows=stmt.executeQuery()) { assertThat(rows.next()).isTrue(); }
                }
                assertThatThrownBy(()->service.apply(id,12)).isInstanceOf(DataAccessException.class);
                lock.rollback();
            }
            try (Connection lock=dataSource.getConnection()) {
                lock.setAutoCommit(false);
                try (var stmt=lock.createStatement()) { stmt.execute("LOCK TABLE app.mr_archive IN ROW EXCLUSIVE MODE"); }
                assertThatThrownBy(()->service.apply(id,12)).isInstanceOf(DataAccessException.class);
                lock.rollback();
            }
            assertThat(service.get(id).status()).isEqualTo("APPROVED");
            assertThat(service.events(id,0)).hasSize(2);
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,scan)).isNull();
            jdbc.failAudit=true;
            assertThatThrownBy(()->service.apply(id,12)).hasMessageContaining("synthetic audit failure");
            jdbc.failAudit=false;
            assertThat(scanCache.get(scan, String.class)).isEqualTo("unlinked");
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,scan)).isNull();
            assertThat(service.get(id).status()).isEqualTo("APPROVED");
            assertThat(service.events(id,0)).hasSize(2);
            var contenders=java.util.concurrent.Executors.newFixedThreadPool(2);
            var gate=new java.util.concurrent.CountDownLatch(1);
            try {
                java.util.concurrent.Callable<Boolean> apply=()->{
                    gate.await();
                    try { return "APPLIED".equals(service.apply(id,12).status()); }
                    catch (DataAccessException | com.zjcxph.imgapi.exception.BusinessException conflict) { return false; }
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
            assertThat(service.verify(id,13).status()).isEqualTo("VERIFIED");
            assertThat(service.events(id,0)).extracting(DataQualityRepairOrderService.Event::action)
                .containsExactly("PROPOSED","APPROVED","APPLIED","VERIFIED");
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,scan)).isEqualTo(archive);
            scanCache.put(scan, "linked");
            assertThatThrownBy(() -> service.compensate(id,12)).hasMessageContaining("重新关联");
            assertThat(scanCache.get(scan, String.class)).isEqualTo("linked");
            duplicate=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES (?) RETURNING id",Long.class,bah);
            assertThat(service.compensate(id,12).status()).isEqualTo("COMPENSATED");
            assertThat(scanCache.get(scan)).isNull();
            assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan WHERE id=?",Long.class,scan)).isNull();
        } finally {
            jdbc.failAudit=false;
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
