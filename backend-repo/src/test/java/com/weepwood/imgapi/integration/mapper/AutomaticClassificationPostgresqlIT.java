package com.weepwood.imgapi.integration.mapper;

import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.service.impl.ScanServiceImpl;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.*;
import com.weepwood.imgapi.ocr.*;
import com.weepwood.imgapi.service.*;
import com.weepwood.imgapi.utils.AuthContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.file.Path;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@MybatisTest @ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties={"mybatis.mapper-locations=classpath*:mapper/*.xml","mybatis.configuration.map-underscore-to-camel-case=true"})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class AutomaticClassificationPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired AutomaticClassificationMapper mapper;@Autowired ClassificationMapper classifications;
    @Autowired OcrBatchMapper batches;@Autowired OcrMapper ocr;@Autowired JdbcTemplate jdbc;@Autowired PlatformTransactionManager manager;
    @TempDir Path temporary;
    AutomaticClassificationService service;ImageTypeService types;OcrQualityGate quality;MedicalAccess access;OcrInput input;
    OcrJobService jobs;
    AuthSession actor;String batchId;String jobId;Long archive;String sourceHash;List<Integer> scans;
    @BeforeEach void setup() throws Exception {
        actor=new AuthSession();actor.setId(876L);actor.setUsername("synthetic-authorizer");actor.setRoleCode("ADMIN");AuthContext.setCurrentUser(actor);
        access=mock(MedicalAccess.class);when(access.require(anyLong(),any(String[].class))).thenReturn(actor);
        when(access.requireWrite(anyLong(),any(String[].class))).thenReturn(actor);
        when(access.requireExecutionWrite(anyLong(),any(String[].class))).thenReturn(actor);
        sourceHash="a".repeat(64);input=mock(OcrInput.class);when(input.prepare(anyInt(),any())).thenAnswer(i->new OcrInput.Prepared(temporary.resolve("synthetic.ocr"),sourceHash));
        quality=mock(OcrQualityGate.class);when(quality.enabled()).thenReturn(true);when(quality.checksum()).thenReturn("c".repeat(64));when(quality.permits(anyString(),anyString(),anyInt())).thenReturn(true);
        var guard=mock(OcrLoadGuard.class);when(guard.allowed()).thenReturn(true);jobs=mock(OcrJobService.class);when(jobs.enabled()).thenReturn(true);
        var batchService=mock(OcrBatchService.class);when(batchService.owned(any(),anyString())).thenAnswer(i->batches.batch(i.getArgument(1)));
        var tx=new TransactionTemplate(manager);types=new ImageTypeService(classifications,ocr,access,input,tx,new ConcurrentMapCacheManager());
        service=new AutomaticClassificationService(mapper,classifications,batches,ocr,input,access,types,quality,guard,jobs,batchService,tx);
        String code=UUID.randomUUID().toString();archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES(?,?) RETURNING id",Long.class,code,code);
        scans=jdbc.queryForList("INSERT INTO app.mr_scan(archive_id,bah,sjh,filename,folder,btype,uploadflag) SELECT a.id,a.bah,a.sjh,'synthetic-'||g||'.jpg','synthetic',0,1 FROM app.mr_archive a CROSS JOIN generate_series(1,2) g WHERE a.id=? RETURNING id",Integer.class,archive);
        var batch=new OcrBatchMapper.Batch();batchId=UUID.randomUUID().toString();batch.setId(batchId);batch.setOwnerUserId(actor.getId());batch.setCreatedBy(actor.getUsername());batch.setIdempotencyKey(batchId);batch.setAfterId(0);batch.setUpperId(scans.getLast());batch.setMaxPages(10);batch.setAutoApply(true);batch.setPolicyChecksum("c".repeat(64));batch.setRuleSetVersion("rules");batch.setLexiconVersion("lexicon");
        batch.setConfigSnapshot(OcrProtocol.JSON.writeValueAsString(new OcrModels.Config("test","b".repeat(64),30,4194304,.7)));batches.insert(batch);
        var job=new OcrModels.Job();jobId=UUID.randomUUID().toString();job.setId(jobId);job.setArchiveId(archive);job.setBatchId(batchId);job.setCreatedBy(actor.getUsername());job.setOwnerUserId(actor.getId());job.setConfigSnapshot(batch.getConfigSnapshot());job.setRuleSetVersion("rules");job.setLexiconVersion("lexicon");ocr.insert(job);
        for(Integer scan:scans) {
            var fact=new OcrModels.Fact();fact.setScanId(scan);fact.setArchiveId(archive);fact.setStatus("SUCCEEDED");fact.setOcrText("合成手术记录");fact.setLinesJson("[]");fact.setContentHash(sourceHash);fact.setResultVersion(UUID.randomUUID().toString());fact.setModelChecksum("b".repeat(64));fact.setConfidence(.99);ocr.saveFact(fact);
            var s=new ClassificationMapper.Suggestion();s.setJobId(jobId);s.setScanId(scan);s.setOriginalType(0);s.setOriginalTypeVersion(0);s.setSuggestedType(3);s.setRuleScore(1.);s.setOcrConfidence(.99);s.setRuleSetVersion("rules");s.setLexiconVersion("lexicon");s.setOcrContentHash(sourceHash);s.setOcrResultVersion(fact.getResultVersion());s.setMatchedRules("[]");s.setExcludedRules("[]");s.setAutoEligible(true);s.setReasonCode("EXACT_TITLE");classifications.suggest(s);
        }
    }
    @Autowired ScanMapper scanMapper;

    @Test void genericTypeOnlyUpdateUsesOneVersionedWrite() {
        var scanService = new ScanServiceImpl(scanMapper, types, access, new ConcurrentMapCacheManager());
        var patch = new Scan();
        patch.setId(scans.getFirst());
        patch.setBtype(3);
        var before = classifications.scan(patch.getId());
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            jdbc.execute("CREATE FUNCTION pg_temp.guard_type() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'duplicate type write'; END $$");
            jdbc.execute("CREATE TRIGGER guard_type BEFORE UPDATE OF btype ON app.mr_scan FOR EACH ROW WHEN (NEW.type_version = OLD.type_version) EXECUTE FUNCTION pg_temp.guard_type()");
            assertThat(scanService.update(patch).getBtype()).isEqualTo(3);
            jdbc.execute("DROP TRIGGER guard_type ON app.mr_scan");
        });
        assertThat(classifications.scan(patch.getId()).getTypeVersion()).isEqualTo(before.getTypeVersion() + 1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_image_type_audit WHERE scan_id=? AND operation='MANUAL_EDIT'",
                Integer.class, patch.getId())).isOne();
    }

    @Test void suppressedMetadataWriteRollsBackManualTypeAndAudit() {
        var scanService = new ScanServiceImpl(scanMapper, types, access, new ConcurrentMapCacheManager());
        var patch = new Scan();
        patch.setId(scans.getFirst());
        patch.setBtype(3);
        patch.setFilename("suppressed.jpg");
        var before = classifications.scan(patch.getId());
        var tx = new TransactionTemplate(manager);
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            jdbc.execute("CREATE FUNCTION pg_temp.skip_metadata() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END $$");
            jdbc.execute("CREATE TRIGGER skip_metadata BEFORE UPDATE OF filename ON app.mr_scan FOR EACH ROW EXECUTE FUNCTION pg_temp.skip_metadata()");
            scanService.update(patch);
            jdbc.execute("DROP TRIGGER skip_metadata ON app.mr_scan");
        })).isInstanceOf(BusinessException.class).hasMessageContaining("扫描记录");
        var after = classifications.scan(patch.getId());
        assertThat(after.getBtype()).isEqualTo(before.getBtype());
        assertThat(after.getTypeVersion()).isEqualTo(before.getTypeVersion());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_image_type_audit WHERE scan_id=?",
                Integer.class, patch.getId())).isZero();
    }

    @AfterEach void cleanup() {service.close();com.weepwood.imgapi.integration.OcrTestDataCleanup.purge(jdbc,manager,archive,batchId);AuthContext.clear();}
    @Test void automaticApplyIsAuditedAndReplayDoesNotWriteTwice() {
        service.runOne();service.runOne();service.runOne();
        assertThat(classifications.scan(scans.getFirst()).getBtype()).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app.mr_image_type_audit WHERE batch_id=?",Integer.class,batchId)).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT execution_mode FROM app.mr_image_type_audit WHERE batch_id=?",String.class,batchId)).containsOnly("BACKGROUND");
        assertThat(jdbc.queryForList("SELECT operator_user_id FROM app.mr_image_type_audit WHERE batch_id=?",Long.class,batchId)).containsOnly(actor.getId());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "stricter", "missing-score", "missing-suggestion-score", "low",
            "newer-version", "different-model", "different-archive"
    })
    void queuedSuggestionCannotChangeTypeOrInvalidateAnUnchangedSource(String scenario) {
        int scan = scans.getFirst();
        switch (scenario) {
            case "stricter" -> jdbc.update("""
                    UPDATE app.mr_smart_classification_job
                    SET config_snapshot=jsonb_set(config_snapshot,'{lowConfidence}','1.0') WHERE id=?
                    """, jobId);
            case "missing-score" -> jdbc.update("UPDATE app.mr_scan_ocr SET confidence=NULL WHERE scan_id=?", scan);
            case "missing-suggestion-score" -> jdbc.update("""
                    UPDATE app.mr_image_classification_suggestion SET ocr_confidence=NULL WHERE job_id=? AND scan_id=?
                    """, jobId, scan);
            case "low" -> jdbc.update("UPDATE app.mr_scan_ocr SET status='LOW_CONFIDENCE' WHERE scan_id=?", scan);
            case "newer-version" -> jdbc.update("UPDATE app.mr_scan_ocr SET result_version=? WHERE scan_id=?",
                    UUID.randomUUID().toString(), scan);
            case "different-model" -> jdbc.update("UPDATE app.mr_scan_ocr SET model_checksum=? WHERE scan_id=?",
                    "e".repeat(64), scan);
            case "different-archive" -> jdbc.update("UPDATE app.mr_scan_ocr SET archive_id=NULL WHERE scan_id=?", scan);
            default -> throw new AssertionError(scenario);
        }
        var before = ocr.fact(scan);
        service.runOne();
        assertThat(classifications.scan(scan).getBtype()).isZero();
        assertThat(classifications.scan(scan).getTypeVersion()).isZero();
        assertThat(ocr.fact(scan)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_image_type_audit WHERE scan_id=?", Integer.class, scan))
                .isZero();
        var reason = Set.of("stricter", "missing-score", "missing-suggestion-score", "low").contains(scenario)
                ? "LOW_CONFIDENCE" : "SOURCE_CHANGED";
        assertThat(jdbc.queryForMap("""
                SELECT review_status,auto_status,reason_code FROM app.mr_image_classification_suggestion
                WHERE job_id=? AND scan_id=?
                """, jobId, scan)).containsEntry("review_status", "PENDING")
                .containsEntry("auto_status", "REVIEW_REQUIRED").containsEntry("reason_code", reason);
        // 当前建议退出自动队列，不阻塞后续任务。
        assertThat(mapper.target(mapper.candidate()).getScanId()).isEqualTo(scans.getLast());
    }

    @Test void disablingOcrDuringSourceReadPreventsAutomaticTypeCommit() {
        when(input.prepare(anyInt(),any())).thenAnswer(i->{
            when(jobs.enabled()).thenReturn(false);
            return new OcrInput.Prepared(temporary.resolve("synthetic.ocr"),sourceHash);
        });
        service.runOne();
        assertThat(classifications.scan(scans.getFirst()).getBtype()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app.mr_image_type_audit WHERE batch_id=?",Integer.class,batchId)).isZero();
    }
    @Test void stalePreviewCannotRollbackWhenAnotherRowJoinedTheVisiblePage() {
        service.runOne();
        var visible=service.preview(actor,batchId,0,50);
        assertThat(visible).hasSize(1);
        service.runOne();
        batches.status(batchId,"PAUSED","USER_PAUSED");
        when(quality.enabled()).thenReturn(false);
        assertThatThrownBy(()->service.rollback(actor,batchId,new AutomaticClassificationService.RollbackRequest(0L,50,visible)))
                .isInstanceOf(BusinessException.class).hasMessageContaining("预览");
        assertThat(classifications.scan(scans.getFirst()).getBtype()).isEqualTo(3);
        assertThat(classifications.scan(scans.getLast()).getBtype()).isEqualTo(3);
    }

    @Test void noWriteWithoutPreviewOrIfKillSwitchChangesBeforeFirstRow() {
        service.runOne();
        batches.status(batchId,"PAUSED","USER_PAUSED");
        when(quality.enabled()).thenReturn(false);
        var rows=service.preview(actor,batchId,0,50);
        assertThat(rows).hasSize(1);
        assertThatThrownBy(()->service.rollback(actor,batchId,new AutomaticClassificationService.RollbackRequest(0L,50,null)))
                .hasMessageContaining("预览");
        when(quality.enabled()).thenReturn(false,true);
        assertThatThrownBy(()->service.rollback(actor,batchId,new AutomaticClassificationService.RollbackRequest(0L,50,rows)))
                .hasMessageContaining("自动应用");
        assertThat(classifications.scan(scans.getFirst()).getBtype()).isEqualTo(3);
    }

    @Test void rejectChangedEligibilityOrOrderBeforeFirstWrite() {
        service.runOne();service.runOne();
        batches.status(batchId,"PAUSED","USER_PAUSED");
        when(quality.enabled()).thenReturn(false);
        var page=service.preview(actor,batchId,0,50);
        assertThat(page).hasSize(2).allMatch(AutomaticClassificationService.RollbackPreview::eligible);
        var second=page.getLast();
        var wrongVersion=new AutomaticClassificationService.RollbackPreview(second.auditId(),second.scanId(),
                second.newType(),second.typeVersion()+1,second.eligible());
        for(var stale:List.of(page.reversed(),page.subList(0,1),List.of(page.getFirst(),wrongVersion))) {
            assertThatThrownBy(()->service.rollback(actor,batchId,new AutomaticClassificationService.RollbackRequest(0L,50,stale)))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("预览");
        }
        types.manual(scans.getLast(),3);
        assertThatThrownBy(()->service.rollback(actor,batchId,new AutomaticClassificationService.RollbackRequest(0L,50,page)))
                .isInstanceOf(BusinessException.class).hasMessageContaining("预览");
        assertThat(classifications.scan(scans.getFirst()).getBtype()).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_image_type_audit WHERE batch_id=? AND operation='ROLLBACK_AUTO'",Integer.class,batchId)).isZero();
    }

    @Test void partialProgressRequiresFreshPreviewNeverReplaysPreviousWrite() {
        service.runOne();service.runOne();
        batches.status(batchId,"PAUSED","USER_PAUSED");
        when(quality.enabled()).thenReturn(false);
        var request=new AutomaticClassificationService.RollbackRequest(0L,50,service.preview(actor,batchId,0,50));
        when(access.requireWrite(anyLong(),any(String[].class))).thenReturn(actor).thenThrow(new BusinessException(403,"revoked"));
        assertThatThrownBy(()->service.rollback(actor,batchId,request)).hasMessage("revoked");
        assertThat(classifications.scan(scans.getFirst()).getBtype()).isZero();
        assertThat(classifications.scan(scans.getLast()).getBtype()).isEqualTo(3);
        doReturn(actor).when(access).requireWrite(anyLong(),any(String[].class));
        assertThatThrownBy(()->service.rollback(actor,batchId,request)).hasMessageContaining("预览");
        var refreshed=new AutomaticClassificationService.RollbackRequest(0L,50,service.preview(actor,batchId,0,50));
        var result=service.rollback(actor,batchId,refreshed);
        assertThat(result.reverted()).isOne();
        assertThat(result.skipped()).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_image_type_audit WHERE batch_id=? AND operation='ROLLBACK_AUTO'",Integer.class,batchId)).isEqualTo(2);
    }

    @Test void rollbackSkipsLaterHumanConfirmationEvenIfTypeIsUnchanged() {
        service.runOne();service.runOne();types.manual(scans.getLast(),3);
        batches.status(batchId,"PAUSED","USER_PAUSED");when(quality.enabled()).thenReturn(false);
        var first=service.rollback(actor,batchId,new AutomaticClassificationService.RollbackRequest(0L,100,service.preview(actor,batchId,0,100)));
        assertThat(first.reverted()).isEqualTo(1);assertThat(first.skipped()).isEqualTo(1);
        assertThat(classifications.scan(scans.getFirst()).getBtype()).isZero();
        assertThat(classifications.scan(scans.getLast()).getBtype()).isEqualTo(3);
        assertThat(service.rollback(actor,batchId,new AutomaticClassificationService.RollbackRequest(0L,100,service.preview(actor,batchId,0,100))).reverted()).isZero();
    }
    @Test void changedSourceAndChangedTypeCannotBeAutomaticallyOverwritten() {
        types.manual(scans.getFirst(),15);sourceHash="d".repeat(64);service.runOne();service.runOne();
        assertThat(classifications.scan(scans.getFirst()).getBtype()).isEqualTo(15);
        assertThat(classifications.scan(scans.getLast()).getBtype()).isZero();
        assertThat(ocr.fact(scans.getLast()).getStatus()).isEqualTo("STALE");
    }
    @Test void missedStaleWriteCannotClaimThatTheSourceWasInvalidated() {
        int scan = scans.getFirst();
        sourceHash = "d".repeat(64);
        jdbc.execute("""
                CREATE RULE skip_stale AS ON UPDATE TO app.mr_scan_ocr
                WHERE NEW.status='STALE' DO INSTEAD NOTHING
                """);
        try {
            service.runOne();
            assertThat(ocr.fact(scan).getStatus()).isEqualTo("SUCCEEDED");
            assertThat(classifications.scan(scan).getBtype()).isZero();
            assertThat(jdbc.queryForMap("""
                    SELECT auto_status,reason_code FROM app.mr_image_classification_suggestion
                    WHERE job_id=? AND scan_id=?
                    """, jobId, scan)).containsEntry("auto_status", "REVIEW_REQUIRED")
                    .containsEntry("reason_code", "AUTO_APPLY_FAILED");
        } finally {
            jdbc.execute("DROP RULE skip_stale ON app.mr_scan_ocr");
        }
    }

    @Test void missingAppliedStatusRollsBackTypeAuditAndAcceptance() {
        jdbc.execute("""
            CREATE RULE skip_applied AS ON UPDATE TO app.mr_image_classification_suggestion
            WHERE NEW.auto_status='APPLIED' DO INSTEAD NOTHING
            """);
        try {
            service.runOne();
            assertThat(classifications.scan(scans.getFirst()).getBtype()).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app.mr_image_type_audit WHERE batch_id=?",Integer.class,batchId)).isZero();
            assertThat(jdbc.queryForObject("""
                SELECT auto_status || '/' || review_status FROM app.mr_image_classification_suggestion
                WHERE scan_id=?
                """,String.class,scans.getFirst())).isEqualTo("REVIEW_REQUIRED/PENDING");
        } finally {
            jdbc.execute("DROP RULE skip_applied ON app.mr_image_classification_suggestion");
        }
    }
    @Test void failedAuditRollsBackAutomaticTypeAndFallsBackToReview() {
        jdbc.execute("ALTER TABLE app.mr_image_type_audit ADD CONSTRAINT ck_test_auto_failure CHECK(operation<>'AUTO_APPLY_UNCLASSIFIED') NOT VALID");
        try {
            service.runOne();assertThat(classifications.scan(scans.getFirst()).getBtype()).isZero();
            assertThat(jdbc.queryForObject("SELECT auto_status FROM app.mr_image_classification_suggestion WHERE scan_id=?",String.class,scans.getFirst())).isEqualTo("REVIEW_REQUIRED");
        } finally {jdbc.execute("ALTER TABLE app.mr_image_type_audit DROP CONSTRAINT ck_test_auto_failure");}
    }
    @Test void lateAuthorizationFailureCannotOverwriteCommittedCancellation() {
        when(access.require(anyLong(),any(String[].class))).thenAnswer(call->{
            // Independent committed cancellation before the worker's exception handler.
            batches.status(batchId,"CANCEL_REQUESTED",null);
            throw new BusinessException(403,"revoked");
        });
        service.runOne();
        assertThat(batches.batch(batchId).getStatus()).isEqualTo("CANCEL_REQUESTED");
        verifyNoInteractions(input);
        assertThat(classifications.scan(scans.getFirst()).getBtype()).isZero();
    }

    @Autowired AuthUserMapper users;
    @Autowired AuthRoleMapper roles;
    @Test void committedRevocationWhileWaitingOnAuthorizationLockPreventsAutoApply() throws Exception {
        String role="AUTO_TEST_"+UUID.randomUUID();
        jdbc.update("INSERT INTO app.mr_auth_role(code,name,permissions) VALUES (?,?,'record:read,ocr:run,ocr:batch-run,classification:auto-apply,classification:review')",role,role);
        long id=jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status) VALUES (?,'synthetic',?,'active') RETURNING id",Long.class,"synthetic-"+UUID.randomUUID(),role);
        jdbc.update("UPDATE app.mr_ocr_batch SET owner_user_id=? WHERE id=?",id,batchId);
        jdbc.update("UPDATE app.mr_smart_classification_job SET owner_user_id=? WHERE id=?",id,jobId);
        var ready=new java.util.concurrent.CountDownLatch(1);
        var gate=new java.util.concurrent.CountDownLatch(1);
        when(input.prepare(anyInt(),any())).thenAnswer(call->{
            ready.countDown();
            if(!gate.await(5,java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("source gate");
            return new OcrInput.Prepared(temporary.resolve("synthetic.ocr"),sourceHash);
        });
        var guard=mock(OcrLoadGuard.class);when(guard.allowed()).thenReturn(true);
        var actual=new AutomaticClassificationService(mapper,classifications,batches,ocr,input,new MedicalAccess(users,roles),types,quality,guard,jobs,mock(OcrBatchService.class),new TransactionTemplate(manager));
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var pending=executor.submit(actual::runOne);
            assertThat(ready.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            new TransactionTemplate(manager).executeWithoutResult(tx->{
                roles.lockAdminRole();
                jdbc.update("UPDATE app.mr_auth_role SET permissions='record:read' WHERE code=?",role);
                gate.countDown();
                // Before the fix the worker reads old committed permissions and finishes.
                assertThatThrownBy(()->pending.get(500,java.util.concurrent.TimeUnit.MILLISECONDS)).isInstanceOf(java.util.concurrent.TimeoutException.class);
            });
            pending.get(5,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(classifications.scan(scans.getFirst()).getBtype()).isZero();
            assertThat(batches.batch(batchId).getStatus()).isEqualTo("PAUSED");
        } finally {
            gate.countDown();executor.shutdownNow();actual.close();
            jdbc.update("DELETE FROM app.mr_auth_user WHERE id=?",id);
            jdbc.update("DELETE FROM app.mr_auth_role WHERE code=?",role);
        }
    }

    @Test void revokedAuthorizationPausesWithoutReadingOrChangingImage() {
        when(access.require(anyLong(),any(String[].class))).thenThrow(new BusinessException(403,"revoked"));service.runOne();
        assertThat(batches.batch(batchId).getStatus()).isEqualTo("PAUSED");verify(input,never()).prepare(anyInt(),any());
        assertThat(classifications.scan(scans.getFirst()).getBtype()).isZero();
    }
}
