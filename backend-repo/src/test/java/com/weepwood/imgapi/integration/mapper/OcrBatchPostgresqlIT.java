package com.weepwood.imgapi.integration.mapper;

import com.weepwood.imgapi.security.MedicalAccess;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.*;
import com.weepwood.imgapi.ocr.*;
import com.weepwood.imgapi.service.*;
import org.junit.jupiter.api.*;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@MybatisTest @ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties={"mybatis.mapper-locations=classpath*:mapper/*.xml","mybatis.configuration.map-underscore-to-camel-case=true"})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class OcrBatchPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired OcrBatchMapper batches;@Autowired OcrMapper queue;@Autowired JdbcTemplate jdbc;@Autowired PlatformTransactionManager manager;
    OcrBatchService service;OcrLoadGuard guard;AuthSession actor;int first;int last;String batchId;Long archive;
    MedicalAccess access;
    OcrQualityGate quality;
    @BeforeEach void setup() {
        actor=new AuthSession();actor.setId(888L);actor.setUsername("synthetic-batch-operator");actor.setRoleCode("ADMIN");
        access=mock(MedicalAccess.class);when(access.require(anyLong(),any(String[].class))).thenReturn(actor);
        when(access.requireWrite(anyLong(),any(String[].class))).thenReturn(actor);
        var jobs=mock(OcrJobService.class);when(jobs.enabled()).thenReturn(true);
        when(jobs.configuration()).thenReturn(new OcrModels.Config("test","b".repeat(64),30,4194304,.7));
        guard=mock(OcrLoadGuard.class);when(guard.allowed()).thenReturn(true);
        quality=mock(OcrQualityGate.class);
        service=new OcrBatchService(batches,queue,access,jobs,guard,new TransactionTemplate(manager),quality);
        String code=UUID.randomUUID().toString();archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES(?,?) RETURNING id",Long.class,code,code);
        var ids=jdbc.queryForList("INSERT INTO app.mr_scan(archive_id,bah,sjh,filename,folder,btype,uploadflag) SELECT a.id,a.bah,a.sjh,'synthetic-'||g||'.jpg','synthetic',0,1 FROM app.mr_archive a CROSS JOIN generate_series(1,205) g WHERE a.id=? RETURNING id",Integer.class,archive);
        first=ids.getFirst();last=ids.getLast();batchId=null;
    }
    @AfterEach void cleanup() {
        com.weepwood.imgapi.integration.OcrTestDataCleanup.purge(jdbc,manager,archive,batchId);
    }
    @Test void automaticReplayCannotAcknowledgeDifferentApproval() {
        String key=UUID.randomUUID().toString();
        String original="a".repeat(64),replacement="c".repeat(64);
        when(quality.checksum()).thenReturn(original);
        when(quality.types(anyString(),anyString())).thenReturn(java.util.List.of(3));
        var request=new OcrBatchService.Request(first-1,last,2,key,true,original);
        batchId=service.create(actor,request).id();
        assertThat(service.create(actor,request).id()).isEqualTo(batchId);
        when(quality.checksum()).thenReturn(replacement);
        var changed=new OcrBatchService.Request(first-1,last,2,key,true,replacement);
        assertThatThrownBy(()->service.create(actor,changed))
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class)
                .hasMessageContaining("幂等键");
        assertThat(batches.idempotent(actor.getId(),key).getPolicyChecksum()).isEqualTo(original);
    }

    @Test void revokedWriteCannotPauseOrCreateBatch() {
        var request=new OcrBatchService.Request(first-1,last,2,UUID.randomUUID().toString(),false);
        batchId=service.create(actor,request).id();
        when(access.requireWrite(actor.getId(),"record:read","ocr:run","ocr:batch-run"))
                .thenThrow(new com.weepwood.imgapi.exception.BusinessException(403,"synthetic revoked"));
        assertThatThrownBy(()->service.action(actor,batchId,"pause")).hasMessage("synthetic revoked");
        assertThat(batches.batch(batchId).getStatus()).isEqualTo("RUNNING");
        assertThatThrownBy(()->service.create(actor,request)).hasMessage("synthetic revoked");
    }

    @Test void staleSuccessWithMissingProgressFailsBatch() {
        batchId=service.create(actor,new OcrBatchService.Request(first-1,last,2,UUID.randomUUID().toString(),false)).id();
        service.dispatch();
        jdbc.update("UPDATE app.mr_smart_classification_job SET status='SUCCESS',processed_count=1,ocr_success_count=1 WHERE batch_id=?",batchId);
        service.dispatch();
        assertThat(batches.batch(batchId).getStatus()).isEqualTo("FAILED");
    }

    @Test void rejectedBatchCancellationMustNotCancelChildren() {
        batchId=service.create(actor,new OcrBatchService.Request(first-1,last,2,UUID.randomUUID().toString(),false)).id();
        service.dispatch();
        String child=batches.jobs(batchId,"").getFirst();
        jdbc.execute("CREATE FUNCTION app.test_skip_batch_status() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END $$");
        try {
            jdbc.execute("CREATE TRIGGER test_skip_batch_status BEFORE UPDATE OF status ON app.mr_ocr_batch FOR EACH ROW EXECUTE FUNCTION app.test_skip_batch_status()");
            assertThatThrownBy(()->service.action(actor,batchId,"cancel")).isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
            assertThat(batches.batch(batchId).getStatus()).isEqualTo("RUNNING");
            assertThat(queue.job(child).isCancelRequested()).isFalse();
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS test_skip_batch_status ON app.mr_ocr_batch");
            jdbc.execute("DROP FUNCTION app.test_skip_batch_status()");
        }
    }

    @Test void missingChildCancellationRollsBackParent() {
        batchId=service.create(actor,new OcrBatchService.Request(first-1,last,2,UUID.randomUUID().toString(),false)).id();
        service.dispatch();
        String child=batches.jobs(batchId,"").getFirst();
        jdbc.execute("CREATE FUNCTION app.test_skip_child_cancel() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END $$");
        try {
            jdbc.execute("CREATE TRIGGER test_skip_child_cancel BEFORE UPDATE OF cancel_requested ON app.mr_smart_classification_job FOR EACH ROW EXECUTE FUNCTION app.test_skip_child_cancel()");
            assertThatThrownBy(()->service.action(actor,batchId,"cancel")).isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
            assertThat(batches.batch(batchId).getStatus()).isEqualTo("RUNNING");
            assertThat(queue.job(child).isCancelRequested()).isFalse();
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS test_skip_child_cancel ON app.mr_smart_classification_job");
            jdbc.execute("DROP FUNCTION app.test_skip_child_cancel()");
        }
    }

    @Test void dispatchRepairsMissingCancellationFlagWithoutReopeningBatch() {
        batchId=service.create(actor,new OcrBatchService.Request(first-1,last,2,UUID.randomUUID().toString(),false)).id();
        service.dispatch();
        String child=batches.jobs(batchId,"").getFirst();
        service.action(actor,batchId,"cancel");
        jdbc.update("UPDATE app.mr_smart_classification_job SET cancel_requested=false WHERE id=?",child);
        service.dispatch();
        assertThat(queue.job(child).isCancelRequested()).isTrue();
        assertThat(batches.batch(batchId).getStatus()).isEqualTo("CANCEL_REQUESTED");
        assertThat(service.action(actor,batchId,"cancel").status()).isEqualTo("CANCEL_REQUESTED");
    }

    @Test void mismatchedPlanCannotPublishSuccessfulBatch() {
        batchId=service.create(actor,new OcrBatchService.Request(first-1,last,2,UUID.randomUUID().toString(),false)).id();
        service.dispatch();
        completeChildren();
        jdbc.update("UPDATE app.mr_ocr_batch SET dispatched_count=1 WHERE id=?",batchId);
        service.dispatch();
        assertThat(batches.batch(batchId).getStatus()).isEqualTo("FAILED");
    }

    @Test void lostCursorWriteMustAlsoRollBackChildRegistration() {
        batchId=service.create(actor,new OcrBatchService.Request(first-1,last,10,UUID.randomUUID().toString(),false)).id();
        jdbc.execute("CREATE FUNCTION app.test_skip_ocr_cursor() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END $$");
        try {
            jdbc.execute("CREATE TRIGGER test_skip_ocr_cursor BEFORE UPDATE OF cursor_id ON app.mr_ocr_batch FOR EACH ROW EXECUTE FUNCTION app.test_skip_ocr_cursor()");
            assertThatThrownBy(service::dispatch).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(batches.batch(batchId).getReasonCode()).isEqualTo("REGISTRATION_FAILED");
            assertThat(batches.batch(batchId).getDispatchedCount()).isZero();
            assertThat(batches.jobs(batchId,"")).isEmpty();
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS test_skip_ocr_cursor ON app.mr_ocr_batch");
            jdbc.execute("DROP FUNCTION app.test_skip_ocr_cursor()");
        }
    }

    @Test void partialChildRetainsSuccessfulPageCounts() {
        batchId=service.create(actor,new OcrBatchService.Request(first-1,last,2,UUID.randomUUID().toString(),false)).id();
        service.dispatch();
        jdbc.update("UPDATE app.mr_smart_classification_job SET status='PARTIAL_SUCCESS',processed_count=2,ocr_success_count=1,failed_count=1 WHERE batch_id=?",batchId);
        service.dispatch();
        var completed=batches.batch(batchId);
        assertThat(completed.getStatus()).isEqualTo("PARTIAL_SUCCESS");
        assertThat(completed.getFailedCount()).isOne();
        assertThat(completed.getSuccessCount()).isOne();
        assertThat(completed.getProcessedCount()).isEqualTo(2);
    }

    @Test void silentlySkippedRegistrationCannotAdvanceAndResumeIsExact() {
        batchId=service.create(actor,new OcrBatchService.Request(first-1,last,10,UUID.randomUUID().toString(),false)).id();
        jdbc.execute("CREATE FUNCTION app.test_skip_ocr_item() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END $$");
        try {
            jdbc.execute("CREATE TRIGGER test_skip_ocr_item BEFORE INSERT ON app.mr_smart_classification_job_item FOR EACH ROW WHEN (NEW.scan_id="+first+") EXECUTE FUNCTION app.test_skip_ocr_item()");
            assertThatThrownBy(service::dispatch).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(batches.batch(batchId).getReasonCode()).isEqualTo("REGISTRATION_FAILED");
            assertThat(batches.batch(batchId).getCursorId()).isEqualTo(first-1);
            assertThat(batches.batch(batchId).getDispatchedCount()).isZero();
            assertThat(batches.jobs(batchId,"")).isEmpty();
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS test_skip_ocr_item ON app.mr_smart_classification_job_item");
            jdbc.execute("DROP FUNCTION app.test_skip_ocr_item()");
        }
        service.action(actor,batchId,"resume");
        service.dispatch();
        assertThat(batches.jobs(batchId,"")).hasSize(1);
        assertThat(queue.items(batches.jobs(batchId,"").getFirst(),0,50)).hasSize(10);
    }

    @Test void interruptedChildCannotProduceSuccessfulBatch() {
        batchId=service.create(actor,new OcrBatchService.Request(first-1,last,1,UUID.randomUUID().toString(),false)).id();
        service.dispatch();
        jdbc.update("UPDATE app.mr_smart_classification_job SET status='INTERRUPTED' WHERE batch_id=?",batchId);
        service.dispatch();
        assertThat(batches.batch(batchId).getStatus()).isEqualTo("FAILED");
    }

    @Test void boundedCursorAndChildrenResumeWithoutDuplicates() {
        batchId=service.create(actor,new OcrBatchService.Request(first-1,last,201,UUID.randomUUID().toString(),false)).id();
        service.dispatch();assertThat(batches.batch(batchId).getDispatchedCount()).isEqualTo(200);
        service.dispatch();assertThat(batches.batch(batchId).getDispatchedCount()).isEqualTo(200);
        completeChildren();service.dispatch();assertThat(batches.batch(batchId).getDispatchedCount()).isEqualTo(201);
        assertThat(batches.batch(batchId).getCursorId()).isLessThan(last);
        completeChildren();service.dispatch();assertThat(batches.batch(batchId).getStatus()).isEqualTo("SUCCESS");
        assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT i.scan_id) FROM app.mr_smart_classification_job_item i JOIN app.mr_smart_classification_job j ON j.id=i.job_id WHERE j.batch_id=?",Integer.class,batchId)).isEqualTo(201);
    }
    @Test void pausedHistoryCannotBeClaimedAndCancellationBypassesResourceGate() {
        batchId=service.create(actor,new OcrBatchService.Request(first-1,last,10,UUID.randomUUID().toString(),false)).id();service.dispatch();
        service.action(actor,batchId,"pause");assertThat(queue.claimEligible("paused",true)).isNull();
        service.action(actor,batchId,"cancel");var cancelled=queue.claimEligible("cancel",false);
        assertThat(cancelled).isNotNull();assertThat(cancelled.isCancelRequested()).isTrue();
    }
    @Test void failedChildRegistrationRollsBackDiscoveryCursor() {
        batchId=service.create(actor,new OcrBatchService.Request(first-1,last,10,UUID.randomUUID().toString(),false)).id();
        jdbc.execute("ALTER TABLE app.mr_smart_classification_job_item ADD CONSTRAINT ck_test_batch_registration CHECK(scan_id<>"+first+")");
        try {
            assertThatThrownBy(service::dispatch).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(batches.batch(batchId).getCursorId()).isEqualTo(first-1);
            assertThat(batches.jobs(batchId,"")).isEmpty();
        } finally {jdbc.execute("ALTER TABLE app.mr_smart_classification_job_item DROP CONSTRAINT ck_test_batch_registration");}
    }
    @Test void registrationFailurePausesOnlyBrokenBatchAndResumesFromCommittedCursor() {
        batchId=service.create(actor,new OcrBatchService.Request(first-1,last,10,UUID.randomUUID().toString(),false)).id();
        String other=service.create(actor,new OcrBatchService.Request(last,last,1,UUID.randomUUID().toString(),false)).id();
        jdbc.update("UPDATE app.mr_ocr_batch SET created_at=NOW()-interval '1 hour' WHERE id=?",batchId);
        try {
            jdbc.execute("ALTER TABLE app.mr_smart_classification_job_item ADD CONSTRAINT ck_test_batch_isolation CHECK(scan_id<>"+first+")");
            try {
                assertThatThrownBy(service::dispatch).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
                assertThat(batches.batch(batchId).getStatus()).isEqualTo("PAUSED");
                assertThat(batches.batch(batchId).getReasonCode()).isEqualTo("REGISTRATION_FAILED");
                assertThat(batches.batch(batchId).getCursorId()).isEqualTo(first-1);
                assertThat(batches.batch(other).isDiscoveryDone()).isTrue();
            } finally {
                jdbc.execute("ALTER TABLE app.mr_smart_classification_job_item DROP CONSTRAINT ck_test_batch_isolation");
            }
            service.action(actor,batchId,"resume");
            service.dispatch();
            assertThat(batches.batch(batchId).getDispatchedCount()).isEqualTo(10);
            assertThat(batches.jobs(batchId,"")).hasSize(1);
        } finally {
            jdbc.update("DELETE FROM app.mr_ocr_batch WHERE id=?",other);
        }
    }

    @Test void dispatchFailureAfterRollbackCannotOverwriteCommittedCancellation() throws Exception {
        batchId=service.create(actor,new OcrBatchService.Request(first-1,last,10,UUID.randomUUID().toString(),false)).id();
        var rolledBack=new java.util.concurrent.CountDownLatch(1);
        var allowCatch=new java.util.concurrent.CountDownLatch(1);
        var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
        var blockedAccess=mock(MedicalAccess.class);
        when(blockedAccess.require(anyLong(),any(String[].class))).thenThrow(new com.weepwood.imgapi.exception.BusinessException(403,"synthetic revoked"));
        var jobs=mock(OcrJobService.class);when(jobs.enabled()).thenReturn(true);
        var hooked=new TransactionTemplate(manager) {
            @Override public <T> T execute(org.springframework.transaction.support.TransactionCallback<T> callback) {
                try {return super.execute(callback);}
                catch(com.weepwood.imgapi.exception.BusinessException failure) {
                    rolledBack.countDown();
                    try {if(!allowCatch.await(5,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("catch gate timeout");}
                    catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);}
                    throw failure;
                }
            }
        };
        var failing=new OcrBatchService(batches,queue,blockedAccess,jobs,guard,hooked,mock(OcrQualityGate.class));
        try {
            var future=pool.submit(failing::dispatch);
            assertThat(rolledBack.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            service.action(actor,batchId,"cancel");
            assertThat(batches.batch(batchId).getStatus()).isEqualTo("CANCEL_REQUESTED");
            allowCatch.countDown();future.get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(batches.batch(batchId).getStatus()).isEqualTo("CANCEL_REQUESTED");
            assertThat(batches.jobs(batchId,"")).isEmpty();
            service.dispatch();
            assertThat(batches.batch(batchId).getStatus()).isEqualTo("CANCELLED");
        } finally {allowCatch.countDown();pool.shutdownNow();}
    }

    @Autowired AuthUserMapper users;
    @Autowired AuthRoleMapper roles;
    @Autowired ScanMapper scans;

    @Test void revokedBatchPermissionPreventsAlreadyDispatchedChildFromReadingImage() {
        String role="OCR_BATCH_TEST_"+UUID.randomUUID();
        jdbc.update("INSERT INTO app.mr_auth_role(code,name,permissions) VALUES (?,?,'record:read,ocr:run,ocr:batch-run')",role,role);
        Long id=jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status) VALUES (?,'synthetic',?,'active') RETURNING id",Long.class,"synthetic-"+UUID.randomUUID(),role);
        try {
            actor.setId(id);
            batchId=service.create(actor,new OcrBatchService.Request(first-1,first,1,UUID.randomUUID().toString(),false)).id();
            service.dispatch();
            String child=batches.jobs(batchId,"").getFirst();
            jdbc.update("UPDATE app.mr_auth_role SET permissions='record:read,ocr:run' WHERE code=?",role);
            var settings=mock(SystemSettingService.class);when(settings.getSetting("ocrEnabled")).thenReturn("true");
            var engine=mock(OcrEngine.class);when(engine.fingerprint("test")).thenReturn("b".repeat(64));
            var input=mock(OcrInput.class);when(input.prepare(anyInt(),any())).thenThrow(new OcrFailure("SYNTHETIC_UNAUTHORIZED_READ"));
            var worker=new OcrJobService(queue,scans,new MedicalAccess(users,roles),engine,input,settings,new TransactionTemplate(manager),mock(ClassificationService.class),guard);
            worker.runOne();
            verifyNoInteractions(input);
            assertThat(queue.job(child).getStatus()).isEqualTo("CANCELLED");
            assertThat(queue.fact(first)).isNull();
        } finally {
            jdbc.update("DELETE FROM app.mr_auth_user WHERE id=?",id);
            jdbc.update("DELETE FROM app.mr_auth_role WHERE code=?",role);
        }
    }

    private void completeChildren() {jdbc.update("UPDATE app.mr_smart_classification_job SET status='SUCCESS',processed_count=planned_count,ocr_success_count=planned_count WHERE batch_id=?",batchId);}
}
