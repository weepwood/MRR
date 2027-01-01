package com.weepwood.imgapi.integration.mapper;

import com.weepwood.imgapi.integration.LegacyArchiveRows;
import com.weepwood.imgapi.entity.ImageMigrationLog;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.OssMigrationManagementMapper;
import com.weepwood.imgapi.mapper.ScanMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "mybatis.mapper-locations=classpath*:mapper/*.xml",
        "mybatis.configuration.map-underscore-to-camel-case=true"
})
@DisplayName("OSS 迁移管理 Mapper PostgreSQL 16 集成测试")
class OssMigrationManagementMapperPostgresqlIT extends PostgresqlIntegrationTestSupport {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OssMigrationManagementMapper mapper;

    @Autowired
    private ScanMapper scanMapper;

    @Autowired private com.weepwood.imgapi.mapper.ImageMigrationLogMapper migrationLogs;
    @Autowired private com.weepwood.imgapi.mapper.MigrationJobMapper migrationJobs;
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path temporary;

    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;

    private void prepareRecoveryTables() {
        // Discard earlier fixtures' dead rows before testing deliberate NOWAIT conflicts.
        // VACUUM must run outside the test transaction, before writing any new fixture.
        var maintenance = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        maintenance.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        maintenance.executeWithoutResult(ignored -> jdbcTemplate.execute(
                "VACUUM (ANALYZE) app.migration_job, app.migration_archive_record, app.mr_scan"));
    }

    @Test
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void maintenanceConflictRollsBackAndExclusiveRecoveryUpdatesBothDomains()throws Exception{
        prepareRecoveryTables();
        int id=jdbcTemplate.queryForObject("""
            INSERT INTO app.mr_scan(bah,sjh,brxh,filename,folder,uploadflag,source_type,source_ref)
            VALUES ('8765453','12345678','8765453','synthetic.jpg','synthetic',1,'LOCAL','synthetic.jpg') RETURNING id
            """,Integer.class);
        long job=jdbcTemplate.queryForObject("INSERT INTO app.migration_job(status,mode) VALUES ('running','folder') RETURNING id",Long.class);
        var tx=new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        var recovery=new com.weepwood.imgapi.service.impl.MigrationMaintenanceRecovery(jdbcTemplate,migrationJobs,scanMapper,transactionManager);
        var locked=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{
            assertThat(scanMapper.markMigrationStarted(scanMapper.findById(id),"synthetic-maintenance")).isEqualTo(1);
            var blocker=executor.submit(()->tx.executeWithoutResult(status->{
                jdbcTemplate.execute("LOCK TABLE app.mr_scan IN ROW EXCLUSIVE MODE");
                locked.countDown();
                try{if(!release.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new IllegalStateException("fixture timeout");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
            }));
            assertThat(locked.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            try{
                org.assertj.core.api.Assertions.assertThatThrownBy(recovery::recoverExclusive).isInstanceOf(RuntimeException.class);
                assertThat(migrationJobs.findById(job).getStatus()).isEqualTo("running");
                assertThat(jdbcTemplate.queryForObject("SELECT migration_claim_id FROM app.mr_scan WHERE id=?",String.class,id)).isEqualTo("synthetic-maintenance");
            }finally{release.countDown();}
            blocker.get(10,java.util.concurrent.TimeUnit.SECONDS);
            var skipped = org.mockito.Mockito.mock(com.weepwood.imgapi.mapper.ScanMapper.class,
                    org.mockito.AdditionalAnswers.delegatesTo(scanMapper));
            org.mockito.Mockito.doReturn(0).when(skipped).recoverInterruptedMigrations();
            var incomplete = new com.weepwood.imgapi.service.impl.MigrationMaintenanceRecovery(
                    jdbcTemplate, migrationJobs, skipped, transactionManager);
            org.assertj.core.api.Assertions.assertThatThrownBy(incomplete::recoverExclusive)
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("迁移");
            assertThat(migrationJobs.findById(job).getStatus()).isEqualTo("running");
            assertThat(migrationJobs.hasUnsettledImageClaims()).isTrue();
            var recovered=recovery.recoverExclusive();
            assertThat(recovered.jobs()).isGreaterThanOrEqualTo(1);
            assertThat(recovered.scans()).isGreaterThanOrEqualTo(1);
            assertThat(migrationJobs.findById(job).getStatus()).isEqualTo("interrupted");
            assertThat(jdbcTemplate.queryForObject("SELECT migration_status FROM app.mr_scan WHERE id=?",String.class,id)).isEqualTo("retry_wait");
            System.out.println("MRR_MAINTENANCE_CONFLICT real SQL lock denied; no partial recovery; exclusive recovery committed");
        }finally{release.countDown();executor.shutdownNow();jdbcTemplate.update("DELETE FROM app.migration_job WHERE id=?",job);jdbcTemplate.update("DELETE FROM app.mr_scan WHERE id=?",id);}
    }

    @Test
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void durableExecutionFenceSurvivesSessionDeathAndRequiresExplicitRecovery(){
        prepareRecoveryTables();
        var one=new com.weepwood.imgapi.service.impl.MigrationExecutionFence(jdbcTemplate.getDataSource());
        var two=new com.weepwood.imgapi.service.impl.MigrationExecutionFence(jdbcTemplate.getDataSource());
        var recovery=new com.weepwood.imgapi.service.impl.MigrationMaintenanceRecovery(jdbcTemplate,migrationJobs,scanMapper,transactionManager);
        try(var lease=one.acquire("manual")){
            lease.check();
            org.assertj.core.api.Assertions.assertThatThrownBy(()->two.acquire("job")).isInstanceOf(IllegalStateException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(recovery::recoverExclusive).isInstanceOf(IllegalStateException.class);
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM app.migration_execution_fence",Long.class)).isEqualTo(1L);
            int pid=jdbcTemplate.queryForObject("SELECT backend_pid FROM app.migration_execution_fence WHERE singleton",Integer.class);
            assertThat(jdbcTemplate.queryForObject("SELECT pg_terminate_backend(?)",Boolean.class,pid)).isTrue();
            org.assertj.core.api.Assertions.assertThatThrownBy(lease::check).isInstanceOf(IllegalStateException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->two.acquire("job")).isInstanceOf(IllegalStateException.class);
        }
        try{
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM app.migration_execution_fence",Long.class)).isEqualTo(1L);
            recovery.recoverExclusive();
            try(var lease=two.acquire("job")){lease.check();}
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM app.migration_execution_fence",Long.class)).isZero();
        }finally{recovery.recoverExclusive();}
    }

    @Test
    void currentJobSnapshotContainsCancellationAndActiveStatus() {
        long id=jdbcTemplate.queryForObject("INSERT INTO app.migration_job(status,mode) VALUES ('running','folder') RETURNING id",Long.class);
        var running=migrationJobs.findById(id);
        assertThat(running.getStatus()).isEqualTo("running");
        assertThat(running.getCancelRequested()).isFalse();
        assertThat(migrationJobs.requestCancel(id)).isEqualTo(1);
        var cancelling=migrationJobs.findById(id);
        assertThat(cancelling.getStatus()).isEqualTo("cancelling");
        assertThat(cancelling.getCancelRequested()).isTrue();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void unclaimedWorkerCannotFinishCancellationOfStartedJob(boolean cancelBeforeRead) {
        long id=jdbcTemplate.queryForObject("INSERT INTO app.migration_job(status,mode,total_count,processed_count,failed_count) VALUES ('pending','folder',100,0,0) RETURNING id",Long.class);
        try {
            var jobs=org.mockito.Mockito.mock(com.weepwood.imgapi.mapper.MigrationJobMapper.class,org.mockito.AdditionalAnswers.delegatesTo(migrationJobs));
            Runnable startAndCancel=()->{
                assertThat(migrationJobs.markRunning(id,new java.util.Date())).isEqualTo(1);
                assertThat(migrationJobs.updateProgress(id,7,2,java.math.BigDecimal.valueOf(7))).isEqualTo(1);
                assertThat(migrationJobs.requestCancel(id)).isEqualTo(1);
            };
            if(cancelBeforeRead) startAndCancel.run();
            else org.mockito.Mockito.doAnswer(call->{startAndCancel.run();return 0;}).when(jobs).markRunning(org.mockito.ArgumentMatchers.eq(id),org.mockito.ArgumentMatchers.any());
            var source=org.mockito.Mockito.mock(com.weepwood.imgapi.service.impl.MigrationSourceResolver.class);
            var service=new com.weepwood.imgapi.service.impl.MigrationServiceImpl(
                org.mockito.Mockito.mock(com.weepwood.imgapi.service.OssService.class),scanMapper,migrationLogs,jobs,source,Runnable::run,
                org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class), isolatedFence(), transactionManager);
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,"runMigrationJob",id);
            var current=migrationJobs.findById(id);
            assertThat(current.getStatus()).isEqualTo("cancelling");
            assertThat(current.getProcessedCount()).isEqualTo(7L);
            assertThat(current.getFailedCount()).isEqualTo(2L);
            assertThat(current.getCompletedAt()).isNull();
            org.mockito.Mockito.verifyNoInteractions(source);
        } finally { jdbcTemplate.update("DELETE FROM app.migration_job WHERE id=?",id); }
    }

    @Test
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void cancellationBeforeAnyWorkerStartsCanStillSettle() {
        long id=jdbcTemplate.queryForObject("INSERT INTO app.migration_job(status,mode,total_count,processed_count,failed_count) VALUES ('pending','folder',100,0,0) RETURNING id",Long.class);
        try {
            assertThat(migrationJobs.requestCancel(id)).isEqualTo(1);
            var source=org.mockito.Mockito.mock(com.weepwood.imgapi.service.impl.MigrationSourceResolver.class);
            var service=new com.weepwood.imgapi.service.impl.MigrationServiceImpl(
                org.mockito.Mockito.mock(com.weepwood.imgapi.service.OssService.class),scanMapper,migrationLogs,migrationJobs,source,Runnable::run,
                org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class), isolatedFence(), transactionManager);
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,"runMigrationJob",id);
            var current=migrationJobs.findById(id);
            assertThat(current.getStatus()).isEqualTo("cancelled");
            assertThat(current.getTotalCount()).isEqualTo(100L);
            assertThat(current.getProcessedCount()).isZero();
            assertThat(current.getCompletedAt()).isNotNull();
            org.mockito.Mockito.verifyNoInteractions(source);
        } finally { jdbcTemplate.update("DELETE FROM app.migration_job WHERE id=?",id); }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"cancel", "interrupt", "ack-loss"})
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void terminalLogReflectsCommittedDatabaseState(String scenario) {
        long id=jdbcTemplate.queryForObject("INSERT INTO app.migration_job(status,mode,total_count,max_scan_id) VALUES ('pending','folder',1,100) RETURNING id",Long.class);
        var logger=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(com.weepwood.imgapi.service.impl.MigrationServiceImpl.class);
        var audit=new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        audit.start();logger.addAppender(audit);
        try {
            var jobs=org.mockito.Mockito.mock(com.weepwood.imgapi.mapper.MigrationJobMapper.class,org.mockito.AdditionalAnswers.delegatesTo(migrationJobs));
            var scans=org.mockito.Mockito.mock(ScanMapper.class);
            var scan=new Scan();scan.setId(1);scan.setOssUrl("synthetic-already-migrated");
            org.mockito.Mockito.when(scans.findPendingMigrationAfterId(0,100,null,1)).thenReturn(List.of(scan));
            org.mockito.Mockito.doAnswer(call->{
                if("cancel".equals(scenario)) assertThat(migrationJobs.requestCancel(id)).isEqualTo(1);
                if("interrupt".equals(scenario)) jdbcTemplate.update("UPDATE app.migration_job SET status='interrupted',processed_count=0,completed_at=NOW() WHERE id=?",id);
                int changed=migrationJobs.complete(id,call.getArgument(1),call.getArgument(2),call.getArgument(3),call.getArgument(4),call.getArgument(5),call.getArgument(6),call.getArgument(7));
                if("ack-loss".equals(scenario)) throw new org.springframework.dao.DataAccessResourceFailureException("synthetic terminal acknowledgement lost");
                return changed;
            }).when(jobs).complete(org.mockito.ArgumentMatchers.eq(id),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.nullable(String.class),org.mockito.ArgumentMatchers.any());
            var service=new com.weepwood.imgapi.service.impl.MigrationServiceImpl(org.mockito.Mockito.mock(com.weepwood.imgapi.service.OssService.class),scans,migrationLogs,jobs,org.mockito.Mockito.mock(com.weepwood.imgapi.service.impl.MigrationSourceResolver.class),Runnable::run,org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class), isolatedFence(), transactionManager);
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,"runMigrationJob",id);
            var current=migrationJobs.findById(id);
            String expected=switch(scenario){case "cancel"->"cancelled";case "interrupt"->"interrupted";default->"completed";};
            assertThat(current.getStatus()).isEqualTo(expected);
            var events=audit.list.stream().filter(e->e.getMessage().equals("Migration job {} finished: status={}, processed={}, failed={}")).toList();
            if("interrupt".equals(scenario)) assertThat(events).isEmpty();
            else {
                assertThat(events).hasSize(1);
                assertThat(events.getFirst().getArgumentArray()).containsExactly(id,expected,current.getProcessedCount(),current.getFailedCount());
            }
            org.mockito.Mockito.verify(jobs,org.mockito.Mockito.times(1)).complete(org.mockito.ArgumentMatchers.eq(id),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.nullable(String.class),org.mockito.ArgumentMatchers.any());
        } finally {logger.detachAppender(audit);audit.stop();jdbcTemplate.update("DELETE FROM app.migration_job WHERE id=?",id);}
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void uncertainInitialClaimDoesNotAuthorizeWorker(boolean committed) {
        long id=jdbcTemplate.queryForObject("INSERT INTO app.migration_job(status,mode,total_count,max_scan_id) VALUES ('pending','folder',1,100) RETURNING id",Long.class);
        try {
            var jobs=org.mockito.Mockito.mock(com.weepwood.imgapi.mapper.MigrationJobMapper.class,org.mockito.AdditionalAnswers.delegatesTo(migrationJobs));
            var scans=org.mockito.Mockito.mock(ScanMapper.class);
            var source=org.mockito.Mockito.mock(com.weepwood.imgapi.service.impl.MigrationSourceResolver.class);
            var oss=org.mockito.Mockito.mock(com.weepwood.imgapi.service.OssService.class);
            org.mockito.Mockito.doAnswer(call->{
                if(committed) assertThat(migrationJobs.markRunning(id,call.getArgument(1))).isEqualTo(1);
                throw new org.springframework.dao.DataAccessResourceFailureException("synthetic initial claim acknowledgement unknown");
            }).when(jobs).markRunning(org.mockito.ArgumentMatchers.eq(id),org.mockito.ArgumentMatchers.any());
            var service=new com.weepwood.imgapi.service.impl.MigrationServiceImpl(oss,scans,migrationLogs,jobs,source,Runnable::run,
                org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class), isolatedFence(), transactionManager);
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,"runMigrationJob",id);
            var current=migrationJobs.findById(id);
            assertThat(current.getStatus()).isEqualTo(committed?"running":"pending");
            assertThat(current.getProcessedCount()).isZero();
            assertThat(current.getCompletedAt()).isNull();
            org.mockito.Mockito.verifyNoInteractions(scans,source,oss);
            org.mockito.Mockito.verify(jobs,org.mockito.Mockito.never()).complete(org.mockito.ArgumentMatchers.eq(id),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.nullable(String.class),org.mockito.ArgumentMatchers.any());
        } finally { jdbcTemplate.update("DELETE FROM app.migration_job WHERE id=?",id); }
    }

    @Test
    void lateWorkerCannotRewriteTerminalJob(){
        long id=jdbcTemplate.queryForObject("INSERT INTO app.migration_job(status,mode) VALUES ('running','folder') RETURNING id",Long.class);
        jdbcTemplate.update("UPDATE app.migration_job SET status='interrupted',processed_count=7 WHERE id=?",id);
        assertThat(migrationJobs.updateProgress(id,100,0,java.math.BigDecimal.TEN)).isZero();
        assertThat(migrationJobs.complete(id,"completed",100,100,0,java.math.BigDecimal.valueOf(100),null,new java.util.Date())).isZero();
        assertThat(migrationJobs.findById(id).getStatus()).isEqualTo("interrupted");
        assertThat(migrationJobs.findById(id).getProcessedCount()).isEqualTo(7L);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void secondServiceStartupDoesNotReleaseLiveClaimOrJob(){
        int id=jdbcTemplate.queryForObject("""
            INSERT INTO app.mr_scan(bah,sjh,brxh,filename,folder,uploadflag,source_type,source_ref)
            VALUES ('8765452','12345678','8765452','synthetic.jpg','synthetic',1,'LOCAL','synthetic.jpg') RETURNING id
            """,Integer.class);
        long job=jdbcTemplate.queryForObject("INSERT INTO app.migration_job(status,mode) VALUES ('running','folder') RETURNING id",Long.class);
        try{
            Scan snapshot=scanMapper.findById(id);
            assertThat(scanMapper.markMigrationStarted(snapshot,"live-worker")).isEqualTo(1);
            var second=new com.weepwood.imgapi.service.impl.MigrationServiceImpl(
                org.mockito.Mockito.mock(com.weepwood.imgapi.service.OssService.class),scanMapper,migrationLogs,migrationJobs,
                org.mockito.Mockito.mock(com.weepwood.imgapi.service.impl.MigrationSourceResolver.class),Runnable::run,
                org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class), isolatedFence(), transactionManager);
            second.recoverInterruptedMigrationState();
            assertThat(jdbcTemplate.queryForObject("SELECT migration_claim_id FROM app.mr_scan WHERE id=?",String.class,id)).isEqualTo("live-worker");
            assertThat(migrationJobs.findById(job).getStatus()).isEqualTo("running");
            assertThat(scanMapper.completeClaimedMigration(snapshot,1,"live-worker","synthetic-key",3L,"md5")).isEqualTo(1);
            System.out.println("MRR_MIGRATION_STARTUP second service left active DB job/claim unchanged");
        }finally{
            jdbcTemplate.update("DELETE FROM app.migration_job WHERE id=?",job);
            jdbcTemplate.update("DELETE FROM app.mr_scan WHERE id=?",id);
        }
    }

    @Test
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void changedSourceCannotInheritOldFailureAndOnlyCurrentClaimCanRelease(){
        int id=jdbcTemplate.queryForObject("""
            INSERT INTO app.mr_scan(bah,sjh,brxh,filename,folder,uploadflag,source_type,source_ref)
            VALUES ('8765450','12345678','8765450','old.jpg','synthetic',1,'LOCAL','old.jpg') RETURNING id
            """,Integer.class);
        try{
            Scan old=scanMapper.findById(id);
            assertThat(scanMapper.markMigrationStarted(old,"claim-old")).isEqualTo(1);
            jdbcTemplate.update("UPDATE app.mr_scan SET source_ref='new.jpg',filename='new.jpg' WHERE id=?",id);
            assertThat(scanMapper.markMigrationFailed(old,"claim-old","SOURCE_ERROR")).isZero();
            assertThat(scanMapper.markMigrationRetryWait(old,"claim-old","SOURCE_ERROR",new java.util.Date())).isZero();
            assertThat(scanMapper.releaseChangedMigration(old,"wrong")).isZero();
            assertThat(scanMapper.releaseChangedMigration(old,"claim-old")).isEqualTo(1);
            Scan current=scanMapper.findById(id);
            assertThat(current.getMigrationAttempts()).isZero();
            assertThat(scanMapper.markMigrationStarted(current,"claim-new")).isEqualTo(1);
            assertThat(scanMapper.releaseChangedMigration(old,"claim-old")).isZero();
            assertThat(scanMapper.completeClaimedMigration(current,1,"claim-new","new-key",3L,"md5")).isEqualTo(1);
        }finally{jdbcTemplate.update("DELETE FROM app.mr_scan WHERE id=?",id);}
    }

    @Test
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void oldClaimCannotCompleteOrFailReusedAttemptNumber(){
        int id=jdbcTemplate.queryForObject("""
            INSERT INTO app.mr_scan(bah,sjh,brxh,filename,folder,uploadflag,source_type,source_ref)
            VALUES ('8765439','12345678','8765439','old.jpg','synthetic',1,'LOCAL','old.jpg') RETURNING id
            """,Integer.class);
        try{
            Scan first=scanMapper.findById(id);
            assertThat(scanMapper.markMigrationStarted(first,"old-claim")).isEqualTo(1);
            assertThat(scanMapper.markMigrationFailed(first,"old-claim","SYNTHETIC")).isEqualTo(1);
            assertThat(scanMapper.resetMigrationFailures(List.of(id))).isEqualTo(1);
            Scan second=scanMapper.findById(id);
            assertThat(scanMapper.markMigrationStarted(second,"new-claim")).isEqualTo(1);
            assertThat(scanMapper.completeClaimedMigration(first,1,"old-claim","old-key",3L,"md5")).isZero();
            assertThat(scanMapper.markMigrationFailed(first,"old-claim","STALE")).isZero();
            assertThat(scanMapper.markMigrationRetryWait(first,"old-claim","STALE",new java.util.Date())).isZero();
            assertThat(scanMapper.completeClaimedMigration(second,1,"new-claim","new-key",3L,"md5")).isEqualTo(1);
            assertThat(scanMapper.findById(id).getOssUrl()).isEqualTo("new-key");
        }finally{jdbcTemplate.update("DELETE FROM app.mr_scan WHERE id=?",id);}
    }

    @Test
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void objectWriteAcknowledgementLostThenIntegrityCheckedRetryReusesObject()throws Exception{
        int id=jdbcTemplate.queryForObject("""
            INSERT INTO app.mr_scan(bah,sjh,brxh,filename,folder,uploadflag,source_type,source_ref)
            VALUES ('8765440','12345678','8765440','test.jpg','synthetic',1,'LOCAL','test.jpg') RETURNING id
            """,Integer.class);
        var source=temporary.resolve("ack-source.jpg");var object=temporary.resolve("ack-object");
        byte[] content={4,3,2,1};
        java.nio.file.Files.write(source,content);
        String hash=org.apache.commons.codec.digest.DigestUtils.md5Hex(content);
        var oss=org.mockito.Mockito.mock(com.weepwood.imgapi.service.OssService.class);
        var resolver=org.mockito.Mockito.mock(com.weepwood.imgapi.service.impl.MigrationSourceResolver.class);
        org.mockito.Mockito.when(resolver.describe(org.mockito.ArgumentMatchers.any())).thenReturn("LOCAL:scan:"+id);
        org.mockito.Mockito.when(resolver.resolve(org.mockito.ArgumentMatchers.any())).thenReturn(
            new com.weepwood.imgapi.service.impl.MigrationSourceResolver.ResolvedSource(source,"LOCAL:scan:"+id,false));
        org.mockito.Mockito.when(oss.calculateMd5(source.toString())).thenReturn(hash);
        org.mockito.Mockito.when(oss.getFileSize(source.toString())).thenReturn((long)content.length);
        org.mockito.Mockito.when(oss.doesObjectExist(org.mockito.ArgumentMatchers.anyString()))
            .thenAnswer(call->java.nio.file.Files.exists(object));
        org.mockito.Mockito.when(oss.verifyUploadIntegrity(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.eq(hash)))
            .thenAnswer(call->hash.equals(org.apache.commons.codec.digest.DigestUtils.md5Hex(java.nio.file.Files.readAllBytes(object))));
        org.mockito.Mockito.when(oss.uploadMeasured(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString()))
            .thenAnswer(call->{java.nio.file.Files.copy(source,object);throw new RuntimeException("synthetic connection acknowledgement lost");});
        var service=new com.weepwood.imgapi.service.impl.MigrationServiceImpl(oss,scanMapper,migrationLogs,migrationJobs,
            resolver,Runnable::run,org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class), isolatedFence(), transactionManager);
        try{
            assertThat(service.uploadSingleScan(id).getStatus()).isEqualTo("retry_wait");
            assertThat(scanMapper.findById(id).getOssUrl()).isNull();
            assertThat(java.nio.file.Files.readAllBytes(object)).isEqualTo(content);
            jdbcTemplate.update("UPDATE app.mr_scan SET migration_next_retry_at=NOW()-interval '1 second' WHERE id=?",id);
            assertThat(service.uploadSingleScan(id).getStatus()).isEqualTo("success");
            assertThat(scanMapper.findById(id).getOssUrl()).isNotBlank();
            assertThat(scanMapper.findById(id).getChecksumMd5()).isEqualTo(hash);
            org.mockito.Mockito.verify(oss,org.mockito.Mockito.times(1)).uploadMeasured(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString());
            org.mockito.Mockito.verify(oss,org.mockito.Mockito.times(1)).verifyUploadIntegrity(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.eq(hash));
            org.mockito.Mockito.verify(oss,org.mockito.Mockito.never()).deleteObject(org.mockito.ArgumentMatchers.anyString());
            System.out.println("MRR_OBJECT_ACK_LOSS actual local write followed by injected acknowledgement failure; integrity checked retry no second upload");
        }finally{jdbcTemplate.update("DELETE FROM app.mr_scan WHERE id=?",id);}
    }

    @Test
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void realLocalObjectSideEffectAndCommittedSourceChangeDoNotPublishFalseSuccess() throws Exception {
        int id=jdbcTemplate.queryForObject("""
                INSERT INTO app.mr_scan(bah,sjh,brxh,filename,folder,uploadflag,source_type,source_ref)
                VALUES ('8765435','12345678','8765435','old.jpg','synthetic',1,'LOCAL','old.jpg') RETURNING id
                """,Integer.class);
        var source=temporary.resolve("synthetic-source.jpg");
        var object=temporary.resolve("synthetic-stored-object");
        byte[] content={1,2,3,4};
        java.nio.file.Files.write(source,content);
        var oss=org.mockito.Mockito.mock(com.weepwood.imgapi.service.OssService.class);
        var resolver=org.mockito.Mockito.mock(com.weepwood.imgapi.service.impl.MigrationSourceResolver.class);
        org.mockito.Mockito.when(resolver.describe(org.mockito.ArgumentMatchers.any())).thenReturn("LOCAL:scan:"+id);
        org.mockito.Mockito.when(resolver.resolve(org.mockito.ArgumentMatchers.any())).thenReturn(
                new com.weepwood.imgapi.service.impl.MigrationSourceResolver.ResolvedSource(source,"LOCAL:scan:"+id,false));
        org.mockito.Mockito.when(oss.calculateMd5(source.toString())).thenReturn(org.apache.commons.codec.digest.DigestUtils.md5Hex(content));
        org.mockito.Mockito.when(oss.getFileSize(source.toString())).thenReturn((long)content.length);
        org.mockito.Mockito.when(oss.uploadMeasured(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(call->{
                    java.nio.file.Files.copy(source,object); // Actual external-to-DB file side effect.
                    java.util.concurrent.CompletableFuture.runAsync(()->jdbcTemplate.update(
                            "UPDATE app.mr_scan SET bah='8765436',filename='new.jpg',source_ref='new.jpg' WHERE id=?",id))
                            .get(5,java.util.concurrent.TimeUnit.SECONDS);
                    return com.weepwood.imgapi.service.OssService.PutOutcome.WRITTEN;
                });
        var service=new com.weepwood.imgapi.service.impl.MigrationServiceImpl(oss,scanMapper,migrationLogs,migrationJobs,
                resolver,Runnable::run,org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class), isolatedFence(), transactionManager);
        try{
            var result=service.uploadSingleScan(id);
            assertThat(result.getStatus()).isEqualTo("failed");
            assertThat(result.getOssUrl()).isNull();
            assertThat(java.nio.file.Files.readAllBytes(object)).isEqualTo(content);
            assertThat(scanMapper.findById(id).getOssUrl()).isNull();
            assertThat(scanMapper.findById(id).getBah()).isEqualTo("8765436");
            assertThat(jdbcTemplate.queryForList("SELECT migration_status FROM app.image_migration_log WHERE scan_id=?",String.class,id)).containsExactly("failed");
            org.mockito.Mockito.verify(oss,org.mockito.Mockito.never()).generatePresignedUrl(org.mockito.ArgumentMatchers.anyString());
            org.mockito.Mockito.verify(oss,org.mockito.Mockito.never()).deleteObject(org.mockito.ArgumentMatchers.anyString());
            System.out.println("MRR_MIGRATION_SIDE_EFFECT local object persisted, concurrent PG source change committed, false success denied");
        } finally {jdbcTemplate.update("DELETE FROM app.mr_scan WHERE id=?",id);}
    }

    @Test
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void claimedMigrationCannotCommitAfterAnotherConnectionReassignsSource() {
        int id=jdbcTemplate.queryForObject("""
                INSERT INTO app.mr_scan(bah,sjh,brxh,filename,folder,uploadflag,source_type,source_ref)
                VALUES ('8765432','12345678','8765432','old.jpg','synthetic',1,'LOCAL','old.jpg') RETURNING id
                """,Integer.class);
        try {
            Scan snapshot=scanMapper.findById(id);
            assertThat(scanMapper.markMigrationStarted(snapshot,"claim-a")).isEqualTo(1);
            jdbcTemplate.update("UPDATE app.mr_scan SET bah='8765433',filename='new.jpg',source_ref='new.jpg' WHERE id=?",id);
            assertThat(scanMapper.completeClaimedMigration(snapshot,1,"claim-a","synthetic-old-key",3L,"md5")).isZero();
            assertThat(scanMapper.findById(id).getOssUrl()).isNull();
            // A current independently re-read claim can still commit; no stale object becomes the source.
            Scan current=scanMapper.findById(id);
            assertThat(scanMapper.completeClaimedMigration(current,1,"claim-a","synthetic-new-key",3L,"md5")).isEqualTo(1);
            assertThat(scanMapper.findById(id).getOssUrl()).isEqualTo("synthetic-new-key");
            assertThat(scanMapper.completeClaimedMigration(current,1,"claim-a","synthetic-old-key",3L,"md5")).isZero();
        } finally {jdbcTemplate.update("DELETE FROM app.mr_scan WHERE id=?",id);}
    }

    @Test
    @DisplayName("失败重置只改变当前永久失败且无OSS对象的记录，重复请求不再更新")
    void resetsOnlyCurrentPermanentFailures() {
        String[] statuses = {"failed", "retry_wait", "migrating", "waiting_sjh",
                "migrated", "not_migrated", null, "failed", "failed"};
        for (int index = 0; index < statuses.length; index++) {
            jdbcTemplate.update("""
                    INSERT INTO app.mr_scan
                        (id, brxh, bah, sjh, filename, pages, uploadflag, folder,
                         migration_status, migration_attempts, migration_error_code,
                         migration_next_retry_at, oss_url)
                    VALUES (?, ?, '00995001', '55550001', ?, 1, 1, '25.03.15', ?, 7,
                            'SYNTHETIC_ERROR', TIMESTAMP '2026-01-01 00:00:00', ?)
                    """, 9501 + index, String.valueOf(9501 + index), "retry-synthetic-" + index + ".jpg",
                    statuses[index], index == 7 ? "oss://synthetic-existing-object" : index == 8 ? "" : null);
        }
        List<Integer> ids = java.util.stream.IntStream.rangeClosed(9501, 9509).boxed().toList();

        assertThat(scanMapper.resetMigrationFailures(ids)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForList("""
                SELECT id FROM app.mr_scan
                WHERE id BETWEEN 9501 AND 9509 AND migration_status = 'not_migrated'
                  AND migration_attempts = 0 AND migration_error_code IS NULL
                  AND migration_next_retry_at IS NULL
                ORDER BY id
                """, Integer.class)).containsExactly(9501, 9509);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM app.mr_scan
                WHERE id BETWEEN 9502 AND 9508 AND migration_attempts = 7
                  AND migration_error_code = 'SYNTHETIC_ERROR'
                  AND migration_next_retry_at = TIMESTAMP '2026-01-01 00:00:00'
                """, Integer.class)).isEqualTo(7);
        assertThat(jdbcTemplate.queryForList("""
                SELECT migration_status FROM app.mr_scan
                WHERE id BETWEEN 9502 AND 9508 ORDER BY id
                """, String.class)).containsExactly("retry_wait", "migrating", "waiting_sjh",
                "migrated", "not_migrated", null, "failed");
        assertThat(scanMapper.resetMigrationFailures(ids)).isZero();
    }

    @Test
    @DisplayName("待迁移和等待上架号列表支持精确条件筛选")
    void filtersPendingAndWaitingRecords() {
        jdbcTemplate.update("""
                INSERT INTO app.mr_scan
                    (brxh, bah, sjh, filename, pages, uploadflag, folder, migration_status)
                VALUES
                    ('1', '00993001', '55550001', 'pending-management.jpg', 1, 1, '25.03.15', NULL),
                    ('2', '00993002', NULL, 'waiting-management.jpg', 1, 1, '25.03.15', 'waiting_sjh'),
                    ('3', '00993003', '66660003', 'other-folder.jpg', 1, 1, '25.03.16', NULL),
                    ('4', '00993004', '77770004', 'future-retry.jpg', 1, 1, '25.03.15', 'retry_wait')
                """);
        jdbcTemplate.update("""
                UPDATE app.mr_scan
                SET migration_next_retry_at = NOW() + INTERVAL '10 minutes'
                WHERE filename = 'future-retry.jpg'
                """);

        List<Scan> pending = mapper.findPending(
                "25.03.15",
                "00993001",
                "55550001",
                10
        );
        List<Scan> waiting = mapper.findWaitingSjh(
                "25.03.15",
                "00993002",
                null,
                10
        );

        assertThat(pending).extracting(Scan::getFilename)
                .containsExactly("pending-management.jpg");
        assertThat(waiting).extracting(Scan::getFilename)
                .containsExactly("waiting-management.jpg");
    }

    @Test
    @DisplayName("迁移日志支持状态和 Scan ID 联合筛选")
    void filtersLogsByStatusAndScanId() {
        jdbcTemplate.update("""
                INSERT INTO app.mr_scan
                    (id, brxh, bah, sjh, filename, pages, uploadflag, folder)
                VALUES
                    (88, '88', '00994088', '88880088', 'log-88.jpg', 1, 1, '25.03.15'),
                    (99, '99', '00994099', '99990099', 'log-99.jpg', 1, 1, '25.03.15')
                """);
        jdbcTemplate.update("""
                INSERT INTO app.image_migration_log
                    (scan_id, local_path, migration_status, error_message)
                VALUES
                    (88, 'NGINX:scan:88', 'failed', 'missing'),
                    (88, 'NGINX:scan:88', 'retry_wait', 'timeout'),
                    (99, 'NGINX:scan:99', 'failed', 'conflict')
                """);

        List<ImageMigrationLog> logs = mapper.findLogs("failed", 88, 0, 20);
        long total = mapper.countLogs("failed", 88);

        assertThat(logs).hasSize(1);
        assertThat(logs.getFirst().getScanId()).isEqualTo(88);
        assertThat(logs.getFirst().getMigrationStatus()).isEqualTo("failed");
        assertThat(total).isEqualTo(1L);
    }

    @Test
    void orderedArchivePlanNumericOrderSnapshotLimitAndDurableProgress() throws Exception {
        // Synthetic records only; MybatisTest rolls back each fixture.
        long high = archiveFixture("100000", "771001");
        long mid = archiveFixture("09999", "771002");
        long low = archiveFixture("1000", "771003");
        long finished = archiveFixture("999999", "771004");
        int first = archiveScan(high, "100000", "771001", "high-a.jpg", null);
        int second = archiveScan(high, "100000", "771001", "high-b.jpg", null);
        int third = archiveScan(mid, "09999", "771002", "mid-a.jpg", null);
        int blocked = archiveScan(mid, "09999", "771002", "mid-failed.jpg", null);
        jdbcTemplate.update("UPDATE app.mr_scan SET migration_status='failed' WHERE id=?", blocked);
        archiveScan(low, "1000", "771003", "low.jpg", null);
        archiveScan(finished, "999999", "771004", "done.jpg", "synthetic-existing");
        int snapshot = scanMapper.findMigrationSnapshotMaxId();
        int future = archiveScan(high, "100000", "771001", "future.jpg", null);
        assertThat(scanMapper.findArchiveMigrationPlan(snapshot, "1000", "999999", 2))
            .containsExactly(high + ":100000", mid + ":09999");
        assertThat(scanMapper.findArchiveMigrationPlan(snapshot, "09999", "09999", 100))
            .containsExactly(mid + ":09999");
        assertThat(scanMapper.findPendingMigrationInArchive(high, "100000", 0, snapshot, 1))
            .extracting(Scan::getId).containsExactly(first);
        assertThat(scanMapper.findPendingMigrationInArchive(high, "100000", first, snapshot, 100))
            .extracting(Scan::getId).containsExactly(second);
        assertThat(scanMapper.findPendingMigrationInArchive(mid, "09999", 0, snapshot, 100))
            .extracting(Scan::getId).containsExactly(third);

        var oss=org.mockito.Mockito.mock(com.weepwood.imgapi.service.OssService.class);
        var source=org.mockito.Mockito.mock(com.weepwood.imgapi.service.impl.MigrationSourceResolver.class);
        org.mockito.Mockito.when(oss.generatePresignedUrl(org.mockito.ArgumentMatchers.anyString())).thenReturn("https://synthetic.example");
        org.mockito.Mockito.when(source.canRead(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        var file=java.nio.file.Files.write(temporary.resolve("synthetic.jpg"),new byte[]{1,2,3});
        var resolvedCtor=com.weepwood.imgapi.service.impl.MigrationSourceResolver.ResolvedSource.class.getDeclaredConstructor(java.nio.file.Path.class,String.class,boolean.class);
        resolvedCtor.setAccessible(true);
        var order=new java.util.ArrayList<Integer>();
        org.mockito.Mockito.when(source.resolve(org.mockito.ArgumentMatchers.any())).thenAnswer(call->{
            Scan scan=call.getArgument(0); order.add(scan.getId());
            return resolvedCtor.newInstance(file,"synthetic-source",false);
        });
        org.mockito.Mockito.when(source.describe(org.mockito.ArgumentMatchers.any())).thenReturn("synthetic-source");
        org.mockito.Mockito.when(oss.calculateMd5(file.toString())).thenReturn("0123456789abcdef0123456789abcdef");
        org.mockito.Mockito.when(oss.getFileSize(file.toString())).thenReturn(3L);
        var service=new com.weepwood.imgapi.service.impl.MigrationServiceImpl(oss,scanMapper,migrationLogs,migrationJobs,source,Runnable::run,
            org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class), isolatedFence(), transactionManager);
        var request=new com.weepwood.imgapi.dto.req.MigrationJobRequest();
        request.setMode("batch");request.setMigrationUnit("archive");request.setLimit(2);
        request.setMinSjh("09999");request.setMaxSjh("100000");
        // The new task takes its own snapshot, so the later image now participates.
        var job=service.createMigrationJob(request);
        var result=migrationJobs.findById(job.getId());
        assertThat(result.getMigrationUnit()).isEqualTo("archive");
        assertThat(result.getArchivePlan()).isEqualTo(high+":100000,"+mid+":09999");
        assertThat(order).containsExactly(first,second,future,third);
        assertThat(result.getStatus()).isEqualTo("completed_with_errors");
        assertThat(result.getTotalCount()).isEqualTo(2L);
        assertThat(result.getProcessedCount()).isEqualTo(2L);
        assertThat(result.getFailedCount()).isEqualTo(1L);
        assertThat(result.getProcessedImages()).isEqualTo(4L);
        assertThat(result.getCurrentArchiveSjh()).isEqualTo("09999");
        assertThat(result.getCurrentArchiveTotal()).isEqualTo(2L);
        assertThat(result.getCurrentArchiveMigrated()).isEqualTo(1L);
        assertThat(scanMapper.findArchiveMigrationPlan(result.getMaxScanId(),"1000","999999",100))
            .containsExactly(low+":1000");
    }

    @Test
    void archiveCancellationThenNewBatchResumesSameBookAcrossImagePages() throws Exception {
        long high = archiveFixture("500001", "772001");
        long low = archiveFixture("500000", "772002");
        var highIds=new java.util.ArrayList<Integer>();
        for(int i=0;i<102;i++) highIds.add(archiveScan(high,"500001","772001","page-"+i+".jpg",null));
        int lower=archiveScan(low,"500000","772002","lower.jpg",null);
        var oss=org.mockito.Mockito.mock(com.weepwood.imgapi.service.OssService.class);
        var source=org.mockito.Mockito.mock(com.weepwood.imgapi.service.impl.MigrationSourceResolver.class);
        org.mockito.Mockito.when(oss.generatePresignedUrl(org.mockito.ArgumentMatchers.anyString())).thenReturn("https://synthetic.example");
        org.mockito.Mockito.when(source.canRead(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        var file=java.nio.file.Files.write(temporary.resolve("resume.jpg"),new byte[]{1,2,3});
        var ctor=com.weepwood.imgapi.service.impl.MigrationSourceResolver.ResolvedSource.class.getDeclaredConstructor(java.nio.file.Path.class,String.class,boolean.class);
        ctor.setAccessible(true);
        var order=new java.util.ArrayList<Integer>();
        org.mockito.Mockito.when(source.resolve(org.mockito.ArgumentMatchers.any())).thenAnswer(call->{
            Scan scan=call.getArgument(0);order.add(scan.getId());return ctor.newInstance(file,"synthetic-source",false);
        });
        org.mockito.Mockito.when(source.describe(org.mockito.ArgumentMatchers.any())).thenReturn("synthetic-source");
        org.mockito.Mockito.when(oss.calculateMd5(file.toString())).thenReturn("0123456789abcdef0123456789abcdef");
        org.mockito.Mockito.when(oss.getFileSize(file.toString())).thenReturn(3L);
        org.mockito.Mockito.when(oss.uploadMeasured(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString())).thenAnswer(call->{
            if(order.size()==1) assertThat(migrationJobs.requestCancel(migrationJobs.findLatestActive().getId())).isEqualTo(1);
            return com.weepwood.imgapi.service.OssService.PutOutcome.WRITTEN;
        });
        var service=new com.weepwood.imgapi.service.impl.MigrationServiceImpl(oss,scanMapper,migrationLogs,migrationJobs,source,Runnable::run,
            org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class), isolatedFence(), transactionManager);
        var request=new com.weepwood.imgapi.dto.req.MigrationJobRequest();
        request.setMode("batch");request.setMigrationUnit("archive");request.setLimit(1);
        request.setMinSjh("500000");request.setMaxSjh("500001");
        var cancelled=migrationJobs.findById(service.createMigrationJob(request).getId());
        assertThat(cancelled.getStatus()).isEqualTo("cancelled");
        assertThat(cancelled.getProcessedCount()).isZero();
        assertThat(cancelled.getCurrentArchiveMigrated()).isEqualTo(1L);
        assertThat(order).containsExactly(highIds.getFirst());
        var resumed=migrationJobs.findById(service.createMigrationJob(request).getId());
        assertThat(resumed.getStatus()).isEqualTo("completed");
        assertThat(resumed.getTotalCount()).isEqualTo(1L);
        assertThat(resumed.getProcessedCount()).isEqualTo(1L);
        assertThat(resumed.getProcessedImages()).isEqualTo(101L);
        assertThat(resumed.getCurrentArchiveMigrated()).isEqualTo(102L);
        assertThat(order).containsExactlyElementsOf(highIds);
        assertThat(scanMapper.findById(lower).getOssUrl()).isNull();
        assertThat(scanMapper.findArchiveMigrationPlan(resumed.getMaxScanId(),"500000","500001",100)).containsExactly(low+":500000");
    }

    @Test
    void automaticSessionPausesResumesAcrossInternalBatchesAndPersistsHistory() throws Exception {
        long high=archiveFixture("900000","773000");
        int first=archiveScan(high,"900000","773000","first.jpg",null);
        int second=archiveScan(high,"900000","773000","second.jpg",null);
        int blocked=archiveScan(high,"900000","773000","failed.jpg",null);
        jdbcTemplate.update("UPDATE app.mr_scan SET migration_status='failed' WHERE id=?",blocked);
        var expected=new java.util.ArrayList<Integer>();
        expected.add(first);expected.add(second);
        for(int i=1;i<=102;i++){
            String sjh=String.valueOf(900000-i),bah=String.valueOf(773000+i);
            expected.add(archiveScan(archiveFixture(sjh,bah),sjh,bah,"page.jpg",null));
        }
        var oss=org.mockito.Mockito.mock(com.weepwood.imgapi.service.OssService.class);
        var source=org.mockito.Mockito.mock(com.weepwood.imgapi.service.impl.MigrationSourceResolver.class);
        org.mockito.Mockito.when(oss.generatePresignedUrl(org.mockito.ArgumentMatchers.anyString())).thenReturn("https://synthetic.example");
        org.mockito.Mockito.when(source.canRead(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        var file=java.nio.file.Files.write(temporary.resolve("auto.jpg"),new byte[]{1,2,3});
        var ctor=com.weepwood.imgapi.service.impl.MigrationSourceResolver.ResolvedSource.class.getDeclaredConstructor(java.nio.file.Path.class,String.class,boolean.class);
        ctor.setAccessible(true);
        var order=new java.util.ArrayList<Integer>();
        org.mockito.Mockito.when(source.resolve(org.mockito.ArgumentMatchers.any())).thenAnswer(call->{
            Scan scan=call.getArgument(0);order.add(scan.getId());return ctor.newInstance(file,"synthetic-source",false);
        });
        org.mockito.Mockito.when(source.describe(org.mockito.ArgumentMatchers.any())).thenReturn("synthetic-source");
        org.mockito.Mockito.when(oss.calculateMd5(file.toString())).thenReturn("0123456789abcdef0123456789abcdef");
        org.mockito.Mockito.when(oss.getFileSize(file.toString())).thenReturn(3L);
        org.mockito.Mockito.when(oss.uploadMeasured(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString())).thenAnswer(call->{
            if(order.size()==1) assertThat(migrationJobs.requestPause(migrationJobs.findLatestActive().getId())).isEqualTo(1);
            return com.weepwood.imgapi.service.OssService.PutOutcome.WRITTEN;
        });
        var service=new com.weepwood.imgapi.service.impl.MigrationServiceImpl(oss,scanMapper,migrationLogs,migrationJobs,source,Runnable::run,
            org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class), isolatedFence(), transactionManager);
        var request=new com.weepwood.imgapi.dto.req.MigrationJobRequest();
        request.setMode("auto");request.setMigrationUnit("archive");
        var paused=migrationJobs.findById(service.createMigrationJob(request).getId());
        assertThat(paused.getStatus()).isEqualTo("paused");
        assertThat(paused.getProcessedImages()).isEqualTo(1L);
        assertThat(paused.getProcessedCount()).isZero();
        var open=migrationJobs.latestBook(paused.getId());
        assertThat(open.getStatus()).isEqualTo("paused");
        assertThat(open.getMigratedCount()).isEqualTo(1L);
        assertThat(open.getCompletedAt()).isNull();
        assertThat(service.createMigrationJob(request).getReused()).isTrue();
        assertThat(service.nextArchiveCandidates()).hasSize(5);
        assertThat(service.nextArchiveCandidates().getFirst()).containsEntry("sjh","899999");
        int future=archiveScan(high,"900000","773000","future.jpg",null);
        var resumed=service.resumeMigrationJob(paused.getId());
        assertThat(resumed.getStatus()).isEqualTo("completed_with_errors");
        assertThat(resumed.getProcessedCount()).isEqualTo(103L);
        assertThat(resumed.getFailedCount()).isEqualTo(1L);
        assertThat(resumed.getProcessedImages()).isEqualTo(104L);
        assertThat(order).containsExactlyElementsOf(expected);
        assertThat(scanMapper.findById(future).getOssUrl()).isNull();
        var history=service.listArchiveHistory(null,"900000",1,20);
        assertThat(history.getTotal()).isEqualTo(1);
        var partial=history.getList().getFirst();
        assertThat(partial.getId()).isEqualTo(open.getId());
        assertThat(partial.getStartedAt()).isEqualTo(open.getStartedAt());
        assertThat(partial.getEndedAt()).isNotNull();
        assertThat(partial.getCompletedAt()).isNull();
        assertThat(partial.getStatus()).isEqualTo("partial");
        assertThat(partial.getMigratedCount()).isEqualTo(2);
        assertThat(partial.getMigratedBytes()).isEqualTo(6);
        assertThat(service.listArchiveHistory("completed",null,1,20).getTotal()).isEqualTo(102);
        assertThat(migrationJobs.latestBook(paused.getId()).getCompletedAt()).isNotNull();
        assertThat(service.archiveHistorySummary()).containsEntry("completed",102L).containsEntry("incomplete",1L);
        assertThat((List<?>)service.archiveHistorySummary().get("daily")).hasSize(7);
        var issues=service.archiveUnmigratedImages(partial.getId(),0,20);
        assertThat((List<?>)issues.get("list")).hasSize(1);
        assertThat(issues.get("nextAfterId")).isEqualTo(blocked);
        assertThat(issues.get("hasMore")).isEqualTo(false);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={403,503,501,422})
    void automaticGlobalFaultPausesAndStopPreservesHistory(int httpStatus) throws Exception {
        long high=archiveFixture("910000","774000");
        for(int i=0;i<8;i++) archiveScan(high,"910000","774000","fault-"+i+".jpg",null);
        int lower=archiveScan(archiveFixture("909999","774001"),"909999","774001","lower.jpg",null);
        var oss=org.mockito.Mockito.mock(com.weepwood.imgapi.service.OssService.class);
        var source=org.mockito.Mockito.mock(com.weepwood.imgapi.service.impl.MigrationSourceResolver.class);
        org.mockito.Mockito.when(oss.generatePresignedUrl(org.mockito.ArgumentMatchers.anyString())).thenReturn("https://synthetic.example");
        org.mockito.Mockito.when(source.canRead(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        var file=java.nio.file.Files.write(temporary.resolve("fault.jpg"),new byte[]{1,2,3});
        org.mockito.Mockito.when(source.resolve(org.mockito.ArgumentMatchers.any())).thenReturn(
            new com.weepwood.imgapi.service.impl.MigrationSourceResolver.ResolvedSource(file,"synthetic-source",false));
        org.mockito.Mockito.when(source.describe(org.mockito.ArgumentMatchers.any())).thenReturn("synthetic-source");
        org.mockito.Mockito.when(oss.calculateMd5(file.toString())).thenReturn("0123456789abcdef0123456789abcdef");
        org.mockito.Mockito.when(oss.getFileSize(file.toString())).thenReturn(3L);
        var providerFailure=software.amazon.awssdk.services.s3.model.S3Exception.builder().statusCode(httpStatus).build();
        Throwable cause=httpStatus==501?new com.weepwood.imgapi.service.impl.OssServiceImpl.ConditionalWriteRejectedException(providerFailure):httpStatus==422?new com.weepwood.imgapi.service.impl.OssServiceImpl.StoredIntegrityException():providerFailure;
        org.mockito.Mockito.when(oss.uploadMeasured(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString()))
            .thenThrow(new RuntimeException("opaque upload failure",cause));
        var service=new com.weepwood.imgapi.service.impl.MigrationServiceImpl(oss,scanMapper,migrationLogs,migrationJobs,source,Runnable::run,
            org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class), isolatedFence(), transactionManager);
        var request=new com.weepwood.imgapi.dto.req.MigrationJobRequest();request.setMode("auto");request.setMigrationUnit("archive");
        var paused=migrationJobs.findById(service.createMigrationJob(request).getId());
        assertThat(paused.getStatus()).isEqualTo("paused");
        assertThat(paused.getPauseReason()).isEqualTo(httpStatus==403?"PERMISSION":httpStatus==501?"CONDITIONAL_WRITE_REJECTED":httpStatus==422?"STORED_INTEGRITY":"REPEATED_IO");
        assertThat(paused.getProcessedImages()).isEqualTo(httpStatus==503?5L:1L);
        if(httpStatus==422){
            assertThat(paused.getPutConfirmedBytes()).isZero();
            assertThat(paused.getProcessedBytes()).isZero();
            assertThat(java.nio.file.Files.readAllBytes(file)).containsExactly(1,2,3);
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM app.mr_scan WHERE archive_id=? AND migration_error_code='OSS_STORED_INTEGRITY' AND migration_status='failed' AND oss_url IS NULL",Long.class,high)).isEqualTo(1L);
            org.mockito.Mockito.verify(oss,org.mockito.Mockito.never()).deleteObject(org.mockito.ArgumentMatchers.anyString());
        }
        assertThat(scanMapper.findById(lower).getOssUrl()).isNull();
        var book=migrationJobs.latestBook(paused.getId());
        assertThat(book.getStatus()).isEqualTo("paused");assertThat(book.getCompletedAt()).isNull();
        var stopped=service.cancelMigrationJob(paused.getId());
        assertThat(stopped.getStatus()).isEqualTo("cancelled");
        assertThat(migrationJobs.latestBook(paused.getId()).getStatus()).isEqualTo("cancelled");
        assertThat(migrationJobs.latestBook(paused.getId()).getEndedAt()).isNotNull();
    }

    @Test
    void automaticDelayedRetryCompletesOriginalSessionWithoutDoubleCounting() throws Exception {
        long high=archiveFixture("920000","775000");
        long low=archiveFixture("919999","775001");
        int transientId=archiveScan(high,"920000","775000","retry.jpg",null);
        int already=archiveScan(high,"920000","775000","confirmed.jpg","synthetic-existing");
        int lower=archiveScan(low,"919999","775001","lower.jpg",null);
        var oss=org.mockito.Mockito.mock(com.weepwood.imgapi.service.OssService.class);
        var source=org.mockito.Mockito.mock(com.weepwood.imgapi.service.impl.MigrationSourceResolver.class);
        org.mockito.Mockito.when(oss.generatePresignedUrl(org.mockito.ArgumentMatchers.anyString())).thenReturn("https://synthetic.example");
        org.mockito.Mockito.when(source.canRead(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        var file=java.nio.file.Files.write(temporary.resolve("retry.jpg"),new byte[]{1,2,3});
        var order=new java.util.ArrayList<Integer>();
        var starts=new java.util.ArrayList<Long>();
        org.mockito.Mockito.when(source.resolve(org.mockito.ArgumentMatchers.any())).thenAnswer(call->{
            Scan scan=call.getArgument(0);order.add(scan.getId());starts.add(System.nanoTime());
            if(scan.getId()==lower){
                // Simulate a short remaining cooldown, not a production retry delay.
                jdbcTemplate.update("UPDATE app.mr_scan SET migration_next_retry_at=statement_timestamp()+interval '750 milliseconds' WHERE id=?",transientId);
            }
            return new com.weepwood.imgapi.service.impl.MigrationSourceResolver.ResolvedSource(file,"synthetic-source",false);
        });
        org.mockito.Mockito.when(source.describe(org.mockito.ArgumentMatchers.any())).thenReturn("synthetic-source");
        org.mockito.Mockito.when(oss.calculateMd5(file.toString())).thenReturn("0123456789abcdef0123456789abcdef");
        org.mockito.Mockito.when(oss.getFileSize(file.toString())).thenReturn(3L);
        org.mockito.Mockito.when(oss.uploadMeasured(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString())).thenAnswer(call->{
            if(order.size()==1)throw new java.net.SocketTimeoutException("synthetic timeout");
            return com.weepwood.imgapi.service.OssService.PutOutcome.WRITTEN;
        });
        var service=new com.weepwood.imgapi.service.impl.MigrationServiceImpl(oss,scanMapper,migrationLogs,migrationJobs,source,Runnable::run,
            org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class), isolatedFence(), transactionManager);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"automaticMaxImagesPerSecond",5);
        var request=new com.weepwood.imgapi.dto.req.MigrationJobRequest();request.setMode("auto");request.setMigrationUnit("archive");
        var result=migrationJobs.findById(service.createMigrationJob(request).getId());
        assertThat(result.getStatus()).isEqualTo("completed");
        assertThat(result.getRetryRound()).isEqualTo(1);
        assertThat(result.getNextRetryAt()).isNull();
        assertThat(result.getProcessedCount()).isEqualTo(2L);
        assertThat(result.getFailedCount()).isZero();
        assertThat(result.getProcessedImages()).isEqualTo(3L);
        assertThat(result.getFailedImages()).isEqualTo(1L);
        assertThat(result.getProcessedBytes()).isEqualTo(6L);
        assertThat(result.getObservedAttempts()).isEqualTo(3L);
        assertThat(result.getSourceBytes()).isEqualTo(9L);
        assertThat(result.getPutRequestedBytes()).isEqualTo(9L);
        assertThat(result.getPutConfirmedBytes()).isEqualTo(6L);
        assertThat(result.getReusedBytes()).isZero();
        assertThat(result.getSourceReadNanos()).isPositive();
        assertThat(result.getObjectCheckNanos()).isPositive();
        assertThat(result.getPutNanos()).isPositive();
        assertThat(result.getDatabaseNanos()).isPositive();
        assertThat(result.getRateWaitNanos()).isPositive();
        assertThat(result.getActiveProcessingMs()).isPositive();
        assertThat(result.getMaxImagesPerSecond()).isEqualTo(5);
        assertThat(order).containsExactly(transientId,lower,transientId).doesNotContain(already);
        assertThat(starts.get(1)-starts.get(0)).isGreaterThanOrEqualTo(170_000_000L);
        assertThat(starts.get(2)-starts.get(1)).isGreaterThanOrEqualTo(700_000_000L);
        var history=service.listArchiveHistory(null,"920000",1,20).getList();
        assertThat(history).hasSize(2);
        assertThat(history.get(0).getRetryRound()).isEqualTo(1);
        assertThat(history.get(0).getStatus()).isEqualTo("completed");
        assertThat(history.get(1).getStatus()).isEqualTo("partial");
        assertThat(history.get(1).getCompletedAt()).isNull();
        assertThat(history.get(0).getCompletedAt()).isNotNull();
    }

    @Test
    void explicitOfflineRecoveryPreservesAutomaticJobAndReconcilesAlreadyWrittenObject() throws Exception {
        prepareRecoveryTables();
        long archive=archiveFixture("930000","776000");
        int first=archiveScan(archive,"930000","776000","already.jpg","synthetic-completed");
        int second=archiveScan(archive,"930000","776000","uncertain.jpg",null);
        long id=jdbcTemplate.queryForObject("""
            INSERT INTO app.migration_job(status,mode,migration_unit,max_scan_id,total_count,processed_count,failed_count,processed_images,failed_images,started_at)
            VALUES ('running','auto','archive',?,0,0,0,0,0,statement_timestamp()) RETURNING id
            """,Long.class,second);
        assertThat(migrationJobs.beginBook(id,archive,"930000",2,0)).isEqualTo(1);
        var before=migrationJobs.latestBook(id);
        assertThat(scanMapper.markMigrationStarted(scanMapper.findById(second),"synthetic-interrupted")).isEqualTo(1);
        var recovery=new com.weepwood.imgapi.service.impl.MigrationMaintenanceRecovery(jdbcTemplate,migrationJobs,scanMapper,transactionManager);
        var recovered=recovery.recoverExclusive();
        assertThat(recovered.jobs()).isGreaterThanOrEqualTo(1);
        assertThat(migrationJobs.findById(id).getStatus()).isEqualTo("paused");
        assertThat(migrationJobs.findById(id).getPauseReason()).isEqualTo("OFFLINE_RECOVERY");
        assertThat(migrationJobs.latestBook(id).getId()).isEqualTo(before.getId());
        assertThat(migrationJobs.latestBook(id).getStatus()).isEqualTo("paused");
        assertThat(scanMapper.findById(second).getMigrationStatus()).isEqualTo("retry_wait");
        var oss=org.mockito.Mockito.mock(com.weepwood.imgapi.service.OssService.class);
        var source=org.mockito.Mockito.mock(com.weepwood.imgapi.service.impl.MigrationSourceResolver.class);
        var file=java.nio.file.Files.write(temporary.resolve("recovered.jpg"),new byte[]{1,2,3});
        org.mockito.Mockito.when(oss.generatePresignedUrl(org.mockito.ArgumentMatchers.anyString())).thenReturn("https://synthetic.example");
        org.mockito.Mockito.when(source.resolve(org.mockito.ArgumentMatchers.any())).thenReturn(new com.weepwood.imgapi.service.impl.MigrationSourceResolver.ResolvedSource(file,"synthetic",false,"0123456789abcdef0123456789abcdef",3L));
        org.mockito.Mockito.when(source.describe(org.mockito.ArgumentMatchers.any())).thenReturn("synthetic");
        org.mockito.Mockito.when(oss.doesObjectExist(org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        org.mockito.Mockito.when(oss.verifyUploadIntegrity(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        var service=new com.weepwood.imgapi.service.impl.MigrationServiceImpl(oss,scanMapper,migrationLogs,migrationJobs,source,Runnable::run,org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class), isolatedFence(), transactionManager);
        var result=service.resumeMigrationJob(id);
        assertThat(result.getStatus()).isEqualTo("completed");
        assertThat(result.getProcessedCount()).isEqualTo(1L);
        assertThat(result.getObservedAttempts()).isEqualTo(1L);
        assertThat(result.getSourceBytes()).isEqualTo(3L);
        assertThat(result.getReusedBytes()).isEqualTo(3L);
        assertThat(result.getPutRequestedBytes()).isZero();
        assertThat(result.getPutConfirmedBytes()).isZero();
        var book=migrationJobs.latestBook(id);
        assertThat(book.getId()).isEqualTo(before.getId());
        assertThat(book.getStartedAt()).isEqualTo(before.getStartedAt());
        assertThat(book.getMigratedCount()).isEqualTo(2);
        assertThat(book.getCompletedAt()).isNotNull();
        assertThat(scanMapper.findById(first).getOssUrl()).isEqualTo("synthetic-completed");
        assertThat(scanMapper.findById(second).getOssUrl()).isNotBlank();
        org.mockito.Mockito.verify(oss,org.mockito.Mockito.never()).uploadMeasured(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"pause","stop","permission","lost","interrupt-reject"})
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void parallelWaveDrainsBeforeTerminalControlAndNeverCrossesArchive(String action)throws Exception{
        prepareRecoveryTables();
        long high=archiveFixture("940001","777001"),low=archiveFixture("940000","777000");
        int first=archiveScan(high,"940001","777001","first.jpg",null);
        int second=archiveScan(high,"940001","777001","second.jpg",null);
        int third=archiveScan(high,"940001","777001","third.jpg",null);
        int lower=archiveScan(low,"940000","777000","lower.jpg",null);
        var entered=new java.util.concurrent.CountDownLatch(2);
        var release=new java.util.concurrent.CountDownLatch(1);
        var firstDone=new java.util.concurrent.CountDownLatch(1);
        // Advance the warning deadline without sleeping through the production interval.
        var scheduler=new org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler(){
            @Override public java.util.concurrent.ScheduledFuture<?> schedule(Runnable task, java.time.Instant when){
                long seconds=java.time.Duration.between(getClock().instant(),when).toSeconds();
                assertThat(seconds).isBetween(28L,30L);
                return super.schedule(task,getClock().instant().plusMillis(100));
            }
        };
        var putEntered=new java.util.concurrent.CountDownLatch(1);
        var warned=new java.util.concurrent.CountDownLatch(1);
        var log=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(com.weepwood.imgapi.service.impl.MigrationServiceImpl.class);
        var listener=new ch.qos.logback.core.AppenderBase<ch.qos.logback.classic.spi.ILoggingEvent>(){
            protected void append(ch.qos.logback.classic.spi.ILoggingEvent event){
                if(event.getLevel()==ch.qos.logback.classic.Level.WARN &&
                    event.getFormattedMessage().equals("Migration PUT still pending; retaining execution lease: scanId="+second))warned.countDown();
            }
        };
        var order=new java.util.concurrent.CopyOnWriteArrayList<Integer>();
        var file=java.nio.file.Files.write(temporary.resolve("parallel.jpg"),new byte[]{1,2,3});
        var oss=org.mockito.Mockito.mock(com.weepwood.imgapi.service.OssService.class);
        var source=org.mockito.Mockito.mock(com.weepwood.imgapi.service.impl.MigrationSourceResolver.class);
        var probe=org.mockito.Mockito.mock(com.weepwood.imgapi.service.OssCapabilityProbe.class);
        org.mockito.Mockito.when(probe.settings()).thenReturn(new com.weepwood.imgapi.service.OssCapabilityProbe.Settings(true,false,0,true,true));
        org.mockito.Mockito.when(probe.readinessCheck()).thenReturn(new com.weepwood.imgapi.service.OssCapabilityProbe.ReadCheck("passed","synthetic",null,0));
        org.mockito.Mockito.when(oss.generatePresignedUrl(org.mockito.ArgumentMatchers.anyString())).thenReturn("https://synthetic.example");
        org.mockito.Mockito.when(source.canRead(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        org.mockito.Mockito.when(source.describe(org.mockito.ArgumentMatchers.any())).thenReturn("synthetic");
        org.mockito.Mockito.when(source.resolve(org.mockito.ArgumentMatchers.any())).thenAnswer(call->{
            Scan scan=call.getArgument(0);order.add(scan.getId());
            if(scan.getId()==first||scan.getId()==second){
                entered.countDown();
                if(!entered.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new IllegalStateException("worker overlap not observed");
                if(scan.getId()==second&&!"stop".equals(action)&&!release.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new IllegalStateException("fixture timeout");
            }
            if(scan.getId()==lower){
                assertThat(scanMapper.findById(first).getOssUrl()).isNotBlank();
                assertThat(scanMapper.findById(second).getOssUrl()).isNotBlank();
                assertThat(scanMapper.findById(third).getOssUrl()).isNotBlank();
            }
            return new com.weepwood.imgapi.service.impl.MigrationSourceResolver.ResolvedSource(file,"synthetic",false,"0123456789abcdef0123456789abcdef",3L);
        });
        org.mockito.Mockito.when(oss.uploadMeasured(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString())).thenAnswer(call->{
            String key=call.getArgument(1);
            if(key.endsWith("second.jpg")&&"stop".equals(action)){
                putEntered.countDown();
                if(!release.await(15,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("PUT not released");
            }
            if(key.endsWith("first.jpg")){
                firstDone.countDown();
                if("permission".equals(action))throw software.amazon.awssdk.services.s3.model.S3Exception.builder().statusCode(403).build();
            }
            return com.weepwood.imgapi.service.OssService.PutOutcome.WRITTEN;
        });
        var fence=new com.weepwood.imgapi.service.impl.MigrationExecutionFence(jdbcTemplate.getDataSource());
        boolean interruptAndReject = "interrupt-reject".equals(action);
        var coordinator = new java.util.concurrent.atomic.AtomicReference<Thread>();
        var interruptRestored = new java.util.concurrent.atomic.AtomicBoolean();
        var workerJobs = migrationJobs;
        if (interruptAndReject) {
            workerJobs = org.mockito.Mockito.mock(com.weepwood.imgapi.mapper.MigrationJobMapper.class,
                    org.mockito.AdditionalAnswers.delegatesTo(migrationJobs));
            org.mockito.Mockito.doReturn(0).when(workerJobs).updateAutoBook(
                    org.mockito.ArgumentMatchers.argThat(progress -> progress.jobImages() > 0));
        }
        java.util.concurrent.Executor dispatcher = interruptAndReject ? task -> {
            coordinator.set(Thread.currentThread());
            try { task.run(); }
            finally { interruptRestored.set(Thread.interrupted()); }
        } : Runnable::run;
        var service=new com.weepwood.imgapi.service.impl.MigrationServiceImpl(oss,scanMapper,migrationLogs,workerJobs,source,dispatcher,
            org.mockito.Mockito.mock(org.springframework.cache.CacheManager.class), fence, transactionManager);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"capabilityProbe",probe);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"automaticImageConcurrency",2);
        assertThat((Integer)org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,"effectiveImageConcurrency")).isEqualTo(1);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"conditionalWriteVerified",true);
        assertThat((Integer)org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,"effectiveImageConcurrency")).isEqualTo(1);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"verifiedTarget","synthetic");
        org.springframework.test.util.ReflectionTestUtils.setField(service,"verifiedGeneration",0L);
        org.mockito.Mockito.when(probe.matchesVerifiedTarget("synthetic",0L)).thenReturn(true);
        assertThat((Integer)org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,"effectiveImageConcurrency")).isEqualTo(2);
        var request=new com.weepwood.imgapi.dto.req.MigrationJobRequest();request.setMode("auto");request.setMigrationUnit("archive");
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        Long jobId=null;
        try{
            scheduler.initialize();
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,"configureUploadWarnings",scheduler);
            listener.start();
            log.addAppender(listener);
            var running=executor.submit(()->service.createMigrationJob(request));
            assertThat(entered.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            var active=migrationJobs.findLatestActive();jobId=active.getId();
            assertThat(active.getImageConcurrency()).isEqualTo(2);
            var other=new com.weepwood.imgapi.service.impl.MigrationExecutionFence(jdbcTemplate.getDataSource());
            org.assertj.core.api.Assertions.assertThatThrownBy(()->other.acquire("manual")).isInstanceOf(IllegalStateException.class);
            var recovery=new com.weepwood.imgapi.service.impl.MigrationMaintenanceRecovery(jdbcTemplate,migrationJobs,scanMapper,transactionManager);
            org.assertj.core.api.Assertions.assertThatThrownBy(recovery::recoverExclusive).isInstanceOf(IllegalStateException.class);
            assertThat(firstDone.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            if("lost".equals(action)){
                int pid=jdbcTemplate.queryForObject("SELECT backend_pid FROM app.migration_execution_fence WHERE singleton",Integer.class);
                assertThat(jdbcTemplate.queryForObject("SELECT pg_terminate_backend(?)",Boolean.class,pid)).isTrue();
                release.countDown();
                running.get(15,java.util.concurrent.TimeUnit.SECONDS);
                assertThat(migrationJobs.findById(jobId).getStatus()).isEqualTo("running");
                assertThat(scanMapper.findById(second).getOssUrl()).isNull();
                assertThat(scanMapper.findById(second).getMigrationStatus()).isEqualTo("migrating");
                assertThat(scanMapper.findById(third).getOssUrl()).isNull();
                assertThat(scanMapper.findById(lower).getOssUrl()).isNull();
                org.mockito.Mockito.verify(oss,org.mockito.Mockito.never()).uploadMeasured(
                    org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.endsWith("second.jpg"),org.mockito.ArgumentMatchers.anyString());
                assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM app.migration_execution_fence",Long.class)).isEqualTo(1L);
                org.assertj.core.api.Assertions.assertThatThrownBy(()->other.acquire("job")).isInstanceOf(IllegalStateException.class);
                recovery.recoverExclusive();
                assertThat(migrationJobs.findById(jobId).getStatus()).isEqualTo("paused");
                assertThat(scanMapper.findById(second).getMigrationStatus()).isEqualTo("retry_wait");
                assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM app.migration_execution_fence",Long.class)).isZero();
                return;
            }
            if (interruptAndReject) {
                // 第二张仍在等待放行。让协调线程收到中断并重新等待排空，再释放工作线程。
                Thread thread = coordinator.get();
                org.awaitility.Awaitility.await().atMost(3, java.util.concurrent.TimeUnit.SECONDS)
                        .until(() -> thread.getState() == Thread.State.WAITING);
                thread.interrupt();
                org.awaitility.Awaitility.await().atMost(3, java.util.concurrent.TimeUnit.SECONDS)
                        .until(() -> !thread.isInterrupted() && thread.getState() == Thread.State.WAITING);
            }
            if("pause".equals(action))service.pauseMigrationJob(jobId);
            if("stop".equals(action)){
                assertThat(putEntered.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                assertThat(service.cancelMigrationJob(jobId).getStatus()).isEqualTo("cancelling");
                assertThat(warned.await(3,java.util.concurrent.TimeUnit.SECONDS)).as("pending PUT warning").isTrue();
                assertThat(migrationJobs.findById(jobId).getStatus()).isEqualTo("cancelling");
                assertThat(scanMapper.findById(second).getOssUrl()).isNull();
                org.assertj.core.api.Assertions.assertThatThrownBy(()->other.acquire("manual")).isInstanceOf(IllegalStateException.class);
                org.assertj.core.api.Assertions.assertThatThrownBy(recovery::recoverExclusive).isInstanceOf(IllegalStateException.class);
            }
            assertThat(migrationJobs.findById(jobId).getStatus()).isIn("running","cancelling");
            assertThat(running.isDone()).isFalse();
            assertThat(order).containsExactlyInAnyOrder(first,second);
            release.countDown();
            running.get(15,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM app.migration_execution_fence",Long.class)).isZero();
            var settled=migrationJobs.findById(jobId);
            assertThat(settled.getStatus()).isEqualTo("stop".equals(action)?"cancelled":"paused");
            if (interruptAndReject) {
                assertThat(settled.getPauseReason()).isEqualTo("UNCERTAIN_WRITE");
                assertThat(settled.getProcessedImages()).isZero();
                assertThat(migrationJobs.latestBook(jobId).getProcessedImages()).isZero();
                assertThat(scanMapper.findById(first).getOssUrl()).isNotBlank();
                assertThat(scanMapper.findById(second).getOssUrl()).isNotBlank();
                assertThat(scanMapper.findById(third).getOssUrl()).isNull();
                assertThat(scanMapper.findById(lower).getOssUrl()).isNull();
                org.mockito.Mockito.verify(workerJobs).updateAutoBook(
                        org.mockito.ArgumentMatchers.argThat(progress -> progress.jobImages() == 2));
                assertThat(interruptRestored.get()).isTrue();
                return;
            }
            assertThat(settled.getProcessedImages()).isEqualTo(2L);
            assertThat(settled.getObservedAttempts()).isEqualTo(2L);
            assertThat(settled.getSourceBytes()).isEqualTo(6L);
            assertThat(settled.getPutConfirmedBytes()).isEqualTo("permission".equals(action)?3L:6L);
            assertThat(scanMapper.findById(second).getOssUrl()).isNotBlank();
            assertThat(scanMapper.findById(third).getOssUrl()).isNull();
            assertThat(scanMapper.findById(lower).getOssUrl()).isNull();
            if("permission".equals(action))assertThat(settled.getPauseReason()).isEqualTo("PERMISSION");
            if("pause".equals(action)){
                long bookId=migrationJobs.latestBook(jobId).getId();
                var resumed=service.resumeMigrationJob(jobId);
                assertThat(resumed.getStatus()).isEqualTo("completed");
                assertThat(resumed.getProcessedCount()).isEqualTo(2L);
                assertThat(resumed.getObservedAttempts()).isEqualTo(4L);
                assertThat(resumed.getPutConfirmedBytes()).isEqualTo(12L);
                assertThat(migrationJobs.findBook(bookId).getStatus()).isEqualTo("completed");
                assertThat(order.subList(2,4)).containsExactly(third,lower);
            }
        }finally{
            log.detachAppender(listener);
            listener.stop();
            scheduler.shutdown();
            release.countDown();executor.shutdown();
            executor.awaitTermination(20,java.util.concurrent.TimeUnit.SECONDS);
            if(jobId!=null){
                jdbcTemplate.update("DELETE FROM app.migration_archive_record WHERE job_id=?",jobId);
                jdbcTemplate.update("DELETE FROM app.migration_job WHERE id=?",jobId);
            }
            jdbcTemplate.update("DELETE FROM app.image_migration_log WHERE scan_id IN (?,?,?,?)",first,second,third,lower);
            jdbcTemplate.update("DELETE FROM app.mr_scan WHERE id IN (?,?,?,?)",first,second,third,lower);
            jdbcTemplate.update("DELETE FROM app.mr_archive WHERE id IN (?,?)",high,low);
            jdbcTemplate.update("DELETE FROM app.migration_execution_fence WHERE singleton");
        }
    }

    @Test
    void manualWholeArchiveScopeIsUniqueAndActiveBeforeLimit() {
        long a = archiveFixture("77002341", "10000234");
        long b = archiveFixture("77002342", "10000234");
        int inactive = archiveScan(a, "77002341", "10000234", "inactive.jpg", null);
        jdbcTemplate.update("UPDATE app.mr_scan SET uploadflag=0 WHERE id=?", inactive);
        int active = archiveScan(a, "77002341", "10000234", "active.jpg", null);
        archiveScan(b, "77002342", "10000234", "other.jpg", null);
        assertThat(scanMapper.resolveManualMigrationArchive("10000234", "")).isNull();
        assertThat(scanMapper.resolveManualMigrationArchive("10000235", "77002341")).isNull();
        assertThat(scanMapper.resolveManualMigrationArchive("10000234", "077002341")).isEqualTo(a);
        assertThat(scanMapper.findManualMigrationPages(a, 1)).extracting(Scan::getId).containsExactly(active);
        Scan page = scanMapper.findById(active);
        assertThat(scanMapper.claimManualArchivePage(page, "manual-scope")).isOne();
        assertThat(scanMapper.completeManualArchivePage(page, 1, "manual-scope", "synthetic-key", 17L, "synthetic-md5")).isOne();
    }

    @Test
    void manualArchiveRechecksIdentityAtClaimAndPublication() {
        long id = archiveFixture("00731542", "731542");
        int first = archiveScan(id, "00731542", "731542", "a.jpg", null);
        int second = archiveScan(id, "00731542", "731542", "b.jpg", null);
        assertThat(scanMapper.resolveManualMigrationArchive("731542", "")).isEqualTo(id);
        Scan claimed = scanMapper.findById(first);
        Scan pending = scanMapper.findById(second);
        assertThat(scanMapper.claimManualArchivePage(claimed, "manual-drift")).isOne();
        LegacyArchiveRows.update(jdbcTemplate, "UPDATE app.mr_archive SET sjh='00731543' WHERE id=?", id);
        assertThat(scanMapper.resolveManualMigrationArchive("731542", "")).isNull();
        assertThat(scanMapper.claimManualArchivePage(pending, "manual-stale")).isZero();
        assertThat(scanMapper.completeManualArchivePage(claimed, 1, "manual-drift", "synthetic-key", 17L, "synthetic-md5")).isZero();
        assertThat(scanMapper.findById(first).getOssUrl()).isNull();
    }

    private long archiveFixture(String sjh, String bah) {
        return jdbcTemplate.queryForObject("INSERT INTO app.mr_archive(sjh,bah) VALUES (?,?) RETURNING id",Long.class,sjh,bah);
    }

    private int archiveScan(long archiveId,String sjh,String bah,String filename,String ossUrl) {
        return jdbcTemplate.queryForObject("""
            INSERT INTO app.mr_scan(archive_id,sjh,bah,brxh,filename,folder,uploadflag,source_type,source_ref,oss_url)
            VALUES (?,?,?,?,?,'synthetic',1,'LOCAL',?,?) RETURNING id
            """,Integer.class,archiveId,sjh,bah,bah,filename,filename,ossUrl);
    }
    // Mapper-focused tests isolate lease ownership; dedicated contention and disconnect tests use the real fence.
    private static com.weepwood.imgapi.service.impl.MigrationExecutionFence isolatedFence() {
        var fence=org.mockito.Mockito.mock(com.weepwood.imgapi.service.impl.MigrationExecutionFence.class);
        org.mockito.Mockito.when(fence.acquire(org.mockito.ArgumentMatchers.anyString())).thenAnswer(call ->
                org.mockito.Mockito.mock(com.weepwood.imgapi.service.impl.MigrationExecutionFence.Lease.class));
        return fence;
    }
}
