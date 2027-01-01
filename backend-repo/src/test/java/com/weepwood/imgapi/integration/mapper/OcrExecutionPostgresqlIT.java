package com.weepwood.imgapi.integration.mapper;

import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.OcrMapper;
import com.weepwood.imgapi.ocr.OcrEngine;
import com.weepwood.imgapi.ocr.OcrFailure;
import com.weepwood.imgapi.ocr.OcrInput;
import com.weepwood.imgapi.ocr.OcrModels.*;
import com.weepwood.imgapi.service.OcrJobService;
import com.weepwood.imgapi.service.SystemSettingService;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties={"mybatis.mapper-locations=classpath*:mapper/*.xml", "mybatis.configuration.map-underscore-to-camel-case=true"})
class OcrExecutionPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired OcrMapper mapper;
    @Autowired com.weepwood.imgapi.mapper.ClassificationMapper suggestions;
    @Autowired JdbcTemplate jdbc;

    @Test void cancellationRequiresCurrentActorAndConfirmedWrite() {
        Job job=job();
        mapper.insert(job);
        var actor=new com.weepwood.imgapi.common.AuthSession();
        actor.setId(job.getOwnerUserId());
        var access=org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class);
        org.mockito.Mockito.when(access.require(actor.getId(),"record:read","ocr:run")).thenReturn(actor);
        org.mockito.Mockito.when(access.requireWrite(actor.getId(),"record:read","ocr:run"))
                .thenThrow(new com.weepwood.imgapi.exception.BusinessException(403,"synthetic revoked")).thenReturn(actor);
        var tx=new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_NESTED);
        var worker=new com.weepwood.imgapi.service.OcrJobService(mapper,scans,access,null,null,null,tx,null,null);
        assertThatThrownBy(()->worker.cancel(actor,job.getId())).hasMessage("synthetic revoked");
        jdbc.execute("CREATE RULE skip_cancel AS ON UPDATE TO app.mr_smart_classification_job WHERE NEW.cancel_requested DO INSTEAD NOTHING");
        assertThatThrownBy(()->worker.cancel(actor,job.getId())).hasMessageContaining("取消");
        assertThat(mapper.job(job.getId()).isCancelRequested()).isFalse();
        jdbc.execute("DROP RULE skip_cancel ON app.mr_smart_classification_job");
        assertThat(worker.cancel(actor,job.getId()).status()).isEqualTo("CANCEL_REQUESTED");
        assertThat(worker.cancel(actor,job.getId()).cancelRequested()).isTrue();
    }

    @Test void cancellationRemainsClaimableUntilPendingPagesAreSettled() {
        Job job=job();
        String id=job.getId();
        mapper.insert(job);
        mapper.insertItem(id,scan(job.getArchiveId()));
        mapper.planned(id,1);
        mapper.claim("first");
        mapper.cancel(id);
        mapper.release(id,"first");
        assertThat(mapper.job(id).getStatus()).isEqualTo("CANCEL_REQUESTED");
        assertThat(jdbc.queryForObject("SELECT finished_at IS NULL FROM app.mr_smart_classification_job WHERE id=?",Boolean.class,id)).isTrue();
        assertThat(mapper.claimEligible("recovery",false).getId()).isEqualTo(id);
        mapper.cancelItems(id);
        mapper.release(id,"recovery");
        assertThat(mapper.job(id).getStatus()).isEqualTo("CANCELLED");
    }

    @Test void longTimeoutHasRoomForSourceReadAndInference() {
        Job current=job();
        current.setConfigSnapshot("{\"timeout\":300}");
        mapper.insert(current);
        mapper.insertItem(current.getId(),scan(current.getArchiveId()));
        mapper.planned(current.getId(),1);
        mapper.claim("slow-worker");
        assertThat(jdbc.queryForObject("SELECT lease_until>NOW()+interval '330 seconds' FROM app.mr_smart_classification_job WHERE id=?",Boolean.class,current.getId())).isTrue();
    }

    @Test void interruptedWorkerPreservesPageUnlessOwnerCancelled() {
        Job current=job();
        int page=scan(current.getArchiveId());
        current.setConfigSnapshot("{\"profile\":\"test\",\"fingerprint\":\"synthetic\",\"timeout\":30,\"maxOutput\":65536,\"lowConfidence\":0.7}");
        mapper.insert(current);
        mapper.insertItem(current.getId(),page);
        mapper.planned(current.getId(),1);
        var input = org.mockito.Mockito.mock(OcrInput.class);
        org.mockito.Mockito.when(input.prepare(org.mockito.ArgumentMatchers.eq(page), org.mockito.ArgumentMatchers.any()))
                .thenThrow(new OcrFailure("CANCELLED"));
        var service = workerWithInput(input);
        var before = jdbc.queryForObject("SELECT clock_timestamp()::timestamp", java.time.LocalDateTime.class);
        service.runOne();
        assertRetryDelay(current.getId(), page, before);
        assertThat(mapper.items(current.getId(),0,10).getFirst().getAttempts()).isZero();
        assertThat(mapper.job(current.getId()).getStatus()).isEqualTo("RUNNING");
        assertThat(mapper.job(current.getId()).getLeaseToken()).isNull();
        assertThat(mapper.job(current.getId()).isCancelRequested()).isFalse();
        assertThat(mapper.items(current.getId(),0,10).getFirst().getStatus()).isEqualTo("PENDING");
        mapper.cancel(current.getId());
        service.runOne();
        assertThat(mapper.job(current.getId()).getStatus()).isEqualTo("CANCELLED");
        assertThat(mapper.items(current.getId(),0,10).getFirst().getStatus()).isEqualTo("CANCELLED");
    }

    @Test void unconfirmedPageStartReleasesTheClaimAndRechecksEligibilityBeforeReading() {
        Job current = job();
        int page = scan(current.getArchiveId());
        current.setConfigSnapshot("{\"profile\":\"test\",\"fingerprint\":\"synthetic\",\"timeout\":30,\"maxOutput\":65536,\"lowConfidence\":0.7}");
        mapper.insert(current);
        mapper.insertItem(current.getId(), page);
        mapper.planned(current.getId(), 1);
        var input = org.mockito.Mockito.mock(OcrInput.class);
        var worker = workerWithInput(input);
        jdbc.execute("CREATE FUNCTION pg_temp.skip_page_start() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END $$");
        jdbc.execute("""
                CREATE TRIGGER skip_page_start BEFORE UPDATE ON app.mr_smart_classification_job_item
                FOR EACH ROW WHEN (NEW.status='PROCESSING') EXECUTE FUNCTION pg_temp.skip_page_start()
                """);

        worker.runOne();
        var pending = mapper.items(current.getId(), 0, 1).getFirst();
        assertThat(pending.getStatus()).isEqualTo("PENDING");
        assertThat(pending.getAttempts()).isZero();
        assertThat(mapper.job(current.getId()).getLeaseToken()).isNull();
        assertThat(mapper.job(current.getId()).getProcessedCount()).isZero();

        jdbc.execute("DROP TRIGGER skip_page_start ON app.mr_smart_classification_job_item");
        assertThat(jdbc.update("UPDATE app.mr_scan SET btype=1 WHERE id=?", page)).isOne();
        worker.runOne();
        var skipped = mapper.items(current.getId(), 0, 1).getFirst();
        assertThat(skipped.getStatus()).isEqualTo("SKIPPED");
        assertThat(skipped.getAttempts()).isOne();
        assertThat(skipped.getOcrResultVersion()).isNull();
        assertThat(mapper.job(current.getId()).getProcessedCount()).isOne();
        assertThat(mapper.job(current.getId()).getOcrSuccessCount()).isZero();
        assertThat(mapper.job(current.getId()).getLeaseToken()).isNull();
        assertThat(mapper.fact(page)).isNull();
        org.mockito.Mockito.verifyNoInteractions(input);
    }

    @Test void expiredLeaseCannotStartAPageInsideAnOlderTransaction() {
        Job current = job();
        String id = current.getId();
        int page = scan(current.getArchiveId());
        mapper.insert(current);
        mapper.insertItem(id, page);
        mapper.planned(id, 1);
        mapper.claim("first");
        assertThat(mapper.alive(id, "first")).isTrue();

        // 不用睡眠。让租约在事务开始后、当前时间之前到期，模拟锁等待跨过到期点。
        jdbc.update("""
                UPDATE app.mr_smart_classification_job
                SET lease_until = now() + (clock_timestamp() - now()) / 2
                WHERE id = ?
                """, id);
        assertThat(jdbc.queryForObject("""
                SELECT lease_until > now() AND lease_until < clock_timestamp()
                FROM app.mr_smart_classification_job WHERE id = ?
                """, Boolean.class, id)).isTrue();

        assertThat(mapper.alive(id, "first")).isFalse();
        assertThat(mapper.processing(id, page, "first")).isZero();
        assertThat(mapper.items(id, 0, 1).getFirst().getAttempts()).isZero();
        assertThat(mapper.claim("replacement").getId()).isEqualTo(id);
        assertThat(mapper.processing(id, page, "replacement")).isOne();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void retryUsesDatabaseLeaseRegardlessOfJvmTimeZone(boolean expired) {
        jdbc.execute(expired ? "SET LOCAL TIME ZONE INTERVAL '+14:00' HOUR TO MINUTE"
                : "SET LOCAL TIME ZONE INTERVAL '-14:00' HOUR TO MINUTE");
        Job current = job();
        String id = current.getId();
        int page = scan(current.getArchiveId());
        current.setConfigSnapshot("""
                {"profile":"test","fingerprint":"synthetic","timeout":30,"maxOutput":65536,"lowConfidence":0.7}
                """);
        mapper.insert(current);
        mapper.insertItem(id, page);
        mapper.planned(id, 1);
        var input = org.mockito.Mockito.mock(OcrInput.class);
        org.mockito.Mockito.when(input.prepare(org.mockito.ArgumentMatchers.eq(page), org.mockito.ArgumentMatchers.any()))
                .thenAnswer(invocation -> {
                    if (expired) {
                        jdbc.update("UPDATE app.mr_smart_classification_job SET lease_until = now() - interval '1 second' WHERE id = ?", id);
                    }
                    throw new OcrFailure("SOURCE_UNAVAILABLE");
                });
        var before = jdbc.queryForObject("SELECT clock_timestamp()::timestamp", java.time.LocalDateTime.class);
        workerWithInput(input).runOne();
        Item item = mapper.items(id, 0, 1).getFirst();
        assertThat(item.getAttempts()).isOne();
        assertThat(mapper.job(id).getProcessedCount()).isZero();
        assertThat(mapper.fact(page)).isNull();
        if (expired) {
            assertThat(item.getStatus()).isEqualTo("PROCESSING");
            assertThat(item.getFailureCode()).isNull();
            assertThat(mapper.claim("replacement").getId()).isEqualTo(id);
        } else {
            assertThat(item.getStatus()).isEqualTo("PENDING");
            assertThat(item.getFailureCode()).isEqualTo("SOURCE_UNAVAILABLE");
            assertThat(mapper.job(id).getLeaseToken()).isNull();
            assertRetryDelay(id, page, before);
            assertThat(mapper.claim("too-early")).isNull();
        }
    }

    private void assertRetryDelay(String id, int page, java.time.LocalDateTime before) {
        assertThat(jdbc.queryForObject("""
                SELECT next_attempt_at FROM app.mr_smart_classification_job_item
                WHERE job_id = ? AND scan_id = ?
                """, java.time.LocalDateTime.class, id, page)).isAfterOrEqualTo(before.plusSeconds(10));
    }

    private OcrJobService workerWithInput(OcrInput input) {
        var engine = org.mockito.Mockito.mock(OcrEngine.class);
        var settings = org.mockito.Mockito.mock(SystemSettingService.class);
        org.mockito.Mockito.when(settings.getSetting("ocrEnabled")).thenReturn("true");
        org.mockito.Mockito.when(engine.fingerprint("test")).thenReturn("synthetic");
        return new OcrJobService(mapper, scans,
                org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class), engine, input, settings,
                new org.springframework.transaction.support.TransactionTemplate(transactionManager),
                org.mockito.Mockito.mock(com.weepwood.imgapi.service.ClassificationService.class),
                org.mockito.Mockito.mock(com.weepwood.imgapi.ocr.OcrLoadGuard.class));
    }

    @Test void deferredRetryYieldsToReadyJobAndCancellationStillWins() {
        Job delayed=job(), ready=job();
        int page=scan(delayed.getArchiveId());
        mapper.insert(delayed);
        mapper.insertItem(delayed.getId(),page);
        mapper.planned(delayed.getId(),1);
        mapper.claim("first");
        mapper.processing(delayed.getId(),page,"first");
        mapper.retry(delayed.getId(),page,"TIMEOUT");
        mapper.release(delayed.getId(),"first");
        jdbc.update("UPDATE app.mr_smart_classification_job SET created_at=NOW()-interval '1 hour' WHERE id=?",delayed.getId());
        mapper.insert(ready);
        mapper.insertItem(ready.getId(),scan(ready.getArchiveId()));
        mapper.planned(ready.getId(),1);
        assertThat(mapper.claim("second").getId()).isEqualTo(ready.getId());
        assertThat(mapper.claim("idle")).isNull();
        mapper.cancel(delayed.getId());
        assertThat(mapper.claim("cancel").getId()).isEqualTo(delayed.getId());
    }

    @Test void missingPageCannotProduceSuccessfulJob() {
        Job current=job();
        mapper.insert(current);
        mapper.planned(current.getId(),1);
        mapper.claim("worker");
        mapper.release(current.getId(),"worker");
        assertThat(mapper.job(current.getId()).getStatus()).isEqualTo("FAILED");
    }

    @Test void currentFactRequiresMatchingArchiveAndValidImage(){
        Job current=job(), historical=job();int scan=scan(current.getArchiveId());
        Fact original=fact(scan,current.getArchiveId());mapper.saveFact(original);
        assertThat(mapper.factForCurrentArchive(scan,current.getArchiveId()).getOcrText()).isEqualTo(original.getOcrText());
        jdbc.update("UPDATE app.mr_scan_ocr SET archive_id=? WHERE scan_id=?",historical.getArchiveId(),scan);
        assertThat(mapper.factForCurrentArchive(scan,current.getArchiveId())).isNull();
        assertThat(mapper.factForCurrentArchive(scan,historical.getArchiveId())).isNull();
        assertThat(mapper.fact(scan).getOcrText()).isEqualTo(original.getOcrText());
        jdbc.update("UPDATE app.mr_scan_ocr SET archive_id=? WHERE scan_id=?",current.getArchiveId(),scan);
        jdbc.update("UPDATE app.mr_scan SET uploadflag=0 WHERE id=?",scan);
        assertThat(mapper.factForCurrentArchive(scan,current.getArchiveId())).isNull();
    }

    @Autowired com.weepwood.imgapi.mapper.ScanMapper scans;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"reuse","replace","history","fact","complete","release",
            "suggest","classified","stricter","at-threshold","previously-low","no-version","no-confidence"})
    void workerPreservesVersionsAndRecoversMissedWrites(String scenario,
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path temp)throws Exception{
        boolean qualityCase = java.util.Set.of("stricter", "at-threshold", "previously-low").contains(scenario);
        boolean sameArchive="reuse".equals(scenario) || qualityCase;
        Job current=job(), historical=job();
        int scan=scan(current.getArchiveId());
        String hash="a".repeat(64),fingerprint="b".repeat(64);
        boolean incomplete = scenario.equals("no-version") || scenario.equals("no-confidence");
        Fact old=fact(scan,sameArchive || incomplete ? current.getArchiveId() : historical.getArchiveId());
        if (scenario.equals("no-version")) old.setResultVersion(null);
        if (scenario.equals("no-confidence")) old.setConfidence(null);
        old.setModelChecksum(fingerprint);old.setPreprocessingVersion("rgb-exif-v1");
        if (qualityCase) {
            old.setImageWidth(100);
            old.setImageHeight(100);
            old.setLinesJson("""
                    [{"text":"合成标题","confidence":0.99,"box":[0,0,80,20]}]
                    """);
            if (scenario.equals("previously-low")) old.setStatus("LOW_CONFIDENCE");
        }
        mapper.saveFact(old);
        double threshold = scenario.equals("stricter") ? 1.0 : scenario.equals("at-threshold") ? 0.99 : 0.7;
        current.setConfigSnapshot(com.weepwood.imgapi.ocr.OcrProtocol.JSON.writeValueAsString(
                new Config("synthetic",fingerprint,30,65536,threshold)));
        mapper.insert(current);mapper.insertItem(current.getId(),scan);mapper.planned(current.getId(),1);
        var access=org.mockito.Mockito.mock(com.weepwood.imgapi.security.MedicalAccess.class);
        var engine=org.mockito.Mockito.mock(com.weepwood.imgapi.ocr.OcrEngine.class);
        var input=org.mockito.Mockito.mock(com.weepwood.imgapi.ocr.OcrInput.class);
        var settings=org.mockito.Mockito.mock(com.weepwood.imgapi.service.SystemSettingService.class);
        boolean matching = qualityCase || scenario.equals("suggest") || scenario.equals("classified");
        var catalog = org.mockito.Mockito.mock(com.weepwood.imgapi.mapper.ClassificationMapper.class,
                org.mockito.AdditionalAnswers.delegatesTo(suggestions));
        org.mockito.Mockito.doReturn(java.util.List.of(new com.weepwood.imgapi.ocr.ClassificationEngine.Rule(
                1L, 1, "合成标题", "TITLE", "EXACT", 1, false, false, 100, true))).when(catalog).rules("none");
        var classification = matching
                ? org.mockito.Mockito.spy(new com.weepwood.imgapi.service.ClassificationService(catalog, mapper))
                : org.mockito.Mockito.mock(com.weepwood.imgapi.service.ClassificationService.class);
        var guard=org.mockito.Mockito.mock(com.weepwood.imgapi.ocr.OcrLoadGuard.class);
        var path=java.nio.file.Files.createFile(temp.resolve("synthetic.ocr"));
        org.mockito.Mockito.when(settings.getSetting("ocrEnabled")).thenReturn("true");
        org.mockito.Mockito.when(engine.fingerprint("synthetic")).thenReturn(fingerprint);
        org.mockito.Mockito.when(input.prepare(org.mockito.ArgumentMatchers.eq(scan),org.mockito.ArgumentMatchers.any()))
                .thenReturn(new com.weepwood.imgapi.ocr.OcrInput.Prepared(path,hash));
        org.mockito.Mockito.when(engine.recognize(org.mockito.ArgumentMatchers.eq("synthetic"),org.mockito.ArgumentMatchers.eq(path),
                org.mockito.ArgumentMatchers.eq(30),org.mockito.ArgumentMatchers.eq(65536),org.mockito.ArgumentMatchers.any()))
                .thenReturn(new com.weepwood.imgapi.ocr.OcrProtocol.Result("synthetic",100,100,java.util.List.of(
                        new com.weepwood.imgapi.ocr.OcrProtocol.Line("合成标题",.99,java.util.List.of(0.,0.,80.,20.))),"synthetic"));
        var tx=new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_NESTED);
        var service=new com.weepwood.imgapi.service.OcrJobService(mapper,scans,access,engine,input,settings,tx,classification,guard);
        String table=switch(scenario) {
            case "history" -> "mr_scan_ocr_history";
            case "fact" -> "mr_scan_ocr";
            case "suggest" -> "mr_image_classification_suggestion";
            case "complete", "classified" -> "mr_smart_classification_job_item";
            case "release" -> "mr_smart_classification_job";
            default -> null;
        };
        if(table!=null) {
            String operation=scenario.equals("history") || scenario.equals("suggest") ? "INSERT" : "UPDATE";
            String condition=switch(scenario) {
                case "classified" -> " WHEN (NEW.suggested_type IS NOT NULL)";
                case "complete" -> " WHEN (NEW.status NOT IN ('PENDING','PROCESSING'))";
                case "release" -> " WHEN (NEW.lease_token IS NULL)";
                default -> "";
            };
            jdbc.execute("CREATE FUNCTION pg_temp.skip_write() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END $$");
            jdbc.execute("CREATE TRIGGER skip_write BEFORE "+operation+" ON app."+table
                    +" FOR EACH ROW"+condition+" EXECUTE FUNCTION pg_temp.skip_write()");
            assertThatThrownBy(service::runOne).isInstanceOf(IllegalStateException.class).hasMessageContaining("OCR");
            assertThat(mapper.items(current.getId(),0,50).getFirst().getStatus()).isEqualTo("PROCESSING");
            if(scenario.equals("history") || scenario.equals("fact"))
                assertThat(mapper.fact(scan).getResultVersion()).isEqualTo(old.getResultVersion());
            if (matching) assertThat(suggestions.suggestions(current.getId(),0)).isEmpty();
            else if(!scenario.equals("release")) org.mockito.Mockito.verifyNoInteractions(classification);
            jdbc.execute("DROP TRIGGER skip_write ON app."+table);
            jdbc.update("UPDATE app.mr_smart_classification_job SET lease_until=NOW()-INTERVAL '1 second' WHERE id=?",current.getId());
            org.mockito.Mockito.clearInvocations(classification);
            if(scenario.equals("history") || scenario.equals("fact")) org.mockito.Mockito.clearInvocations(engine);
        }
        service.runOne();
        Fact actual=mapper.fact(scan);
        assertThat(actual.getArchiveId()).isEqualTo(current.getArchiveId());
        if(sameArchive){
            assertThat(actual.getResultVersion()).isEqualTo(old.getResultVersion());
            org.mockito.Mockito.verify(engine,org.mockito.Mockito.never()).recognize(org.mockito.ArgumentMatchers.anyString(),
                    org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyInt(),org.mockito.ArgumentMatchers.anyInt(),org.mockito.ArgumentMatchers.any());
        }else{
            assertThat(actual.getResultVersion()).isNotEqualTo(old.getResultVersion());
            if (incomplete) {
                assertThat(jdbc.queryForObject("""
                        SELECT count(*) FROM app.mr_scan_ocr_history
                        WHERE scan_id=? AND archive_id=? AND result_version IS NOT NULL
                        """, Integer.class, scan, current.getArchiveId())).isOne();
            } else {
                assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_scan_ocr_history WHERE result_version=?",Long.class,old.getResultVersion()))
                        .isEqualTo(historical.getArchiveId());
            }
            org.mockito.Mockito.verify(engine).recognize(org.mockito.ArgumentMatchers.eq("synthetic"),
                    org.mockito.ArgumentMatchers.eq(path),org.mockito.ArgumentMatchers.eq(30),org.mockito.ArgumentMatchers.eq(65536),org.mockito.ArgumentMatchers.any());
        }
        var item=mapper.items(current.getId(),0,50).getFirst();
        if (matching) {
            assertThat(item.getStatus()).isIn("SUGGESTED", "LOW_CONFIDENCE");
            assertThat(suggestions.suggestions(current.getId(),0)).singleElement()
                    .satisfies(row -> assertThat(row.getOcrResultVersion()).isEqualTo(actual.getResultVersion()));
        }
        if (qualityCase) {
            boolean eligible = scenario.equals("at-threshold");
            assertThat(actual.getStatus()).isEqualTo(old.getStatus());
            assertThat(item.getStatus()).isEqualTo(eligible ? "SUGGESTED" : "LOW_CONFIDENCE");
            assertThat(jdbc.queryForObject("""
                    SELECT ocr_status FROM app.mr_smart_classification_job_item WHERE job_id=? AND scan_id=?
                    """, String.class, current.getId(), scan)).isEqualTo(eligible ? "SUCCEEDED" : "LOW_CONFIDENCE");
            var suggestion = suggestions.suggestions(current.getId(), 0).getFirst();
            assertThat(suggestion.isAutoEligible()).isEqualTo(eligible);
            assertThat(suggestion.getReasonCode()).isEqualTo(eligible ? "EXACT_TITLE" : "LOW_CONFIDENCE");
        }
        assertThat(item.getOcrResultVersion()).isEqualTo(actual.getResultVersion());
        org.mockito.Mockito.verify(classification).classify(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.argThat(f->current.getArchiveId().equals(f.getArchiveId())),
                org.mockito.ArgumentMatchers.anyBoolean());
        assertThat(mapper.job(current.getId()).getStatus()).isEqualTo("SUCCESS");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"revoke", "source", "version", "cancel", "fallback-revoke",
            "fallback-version", "fallback-cancel", "reused-before-save", "new-before-save"})
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void committedOcrFactDoesNotAuthorizeStaleClassification(String change,
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        Job current=job(); int scan=scan(current.getArchiveId());
        long actor=jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status) VALUES (?,'synthetic','ADMIN','active') RETURNING id",Long.class,"synthetic-ocr-actor-"+UUID.randomUUID());
        current.setOwnerUserId(actor);
        String hash="a".repeat(64),fingerprint="b".repeat(64);
        current.setConfigSnapshot(com.weepwood.imgapi.ocr.OcrProtocol.JSON.writeValueAsString(new Config("synthetic",fingerprint,30,65536,.7)));
        String replacement=UUID.randomUUID().toString();
        try {
            mapper.insert(current);mapper.insertItem(current.getId(),scan);mapper.planned(current.getId(),1);
            var engine=org.mockito.Mockito.mock(com.weepwood.imgapi.ocr.OcrEngine.class);
            var input=org.mockito.Mockito.mock(com.weepwood.imgapi.ocr.OcrInput.class);
            var settings=org.mockito.Mockito.mock(com.weepwood.imgapi.service.SystemSettingService.class);
            var classification=org.mockito.Mockito.mock(com.weepwood.imgapi.service.ClassificationService.class);
            var guard=org.mockito.Mockito.mock(com.weepwood.imgapi.ocr.OcrLoadGuard.class);
            var path=java.nio.file.Files.createFile(temp.resolve("synthetic.ocr"));
            org.mockito.Mockito.when(settings.getSetting("ocrEnabled")).thenReturn("true");
            org.mockito.Mockito.when(engine.fingerprint("synthetic")).thenReturn(fingerprint);
            org.mockito.Mockito.when(input.prepare(org.mockito.ArgumentMatchers.eq(scan),org.mockito.ArgumentMatchers.any())).thenReturn(new com.weepwood.imgapi.ocr.OcrInput.Prepared(path,hash));
            org.mockito.Mockito.when(engine.recognize(org.mockito.ArgumentMatchers.eq("synthetic"),org.mockito.ArgumentMatchers.eq(path),org.mockito.ArgumentMatchers.eq(30),org.mockito.ArgumentMatchers.eq(65536),org.mockito.ArgumentMatchers.any()))
                    .thenReturn(new com.weepwood.imgapi.ocr.OcrProtocol.Result("synthetic",1,1,java.util.List.of(),"synthetic"));
            boolean beforeSave = change.endsWith("-before-save");
            if ("reused-before-save".equals(change)) {
                var previous = fact(scan, current.getArchiveId());
                previous.setPreprocessingVersion("rgb-exif-v1");
                previous.setModelChecksum(fingerprint);
                mapper.saveFact(previous);
            }
            boolean fallback=change.startsWith("fallback-");
            String mutation=fallback?change.substring("fallback-".length()):change;
            if(fallback) org.mockito.Mockito.doThrow(new com.weepwood.imgapi.ocr.OcrFailure("CLASSIFICATION_FAILED"))
                    .when(classification).classify(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                    org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyBoolean());
            var tx=new org.springframework.transaction.support.TransactionTemplate(transactionManager) {
                private boolean changed;
                @Override public <T> T execute(org.springframework.transaction.support.TransactionCallback<T> callback) {
                    if (beforeSave && !changed) {
                        // 已读取当前结果或完成推理，保存事务尚未开始。另一个事务提交同图的新版本。
                        changed = true;
                        var newer = fact(scan, current.getArchiveId());
                        newer.setResultVersion(replacement);
                        newer.setModelChecksum(fingerprint);
                        newer.setPreprocessingVersion("rgb-exif-v1");
                        mapper.saveFact(newer);
                    }
                    T result;
                    try { result=super.execute(callback); }
                    catch(com.weepwood.imgapi.ocr.OcrFailure failure) {
                        if(fallback && !changed && "CLASSIFICATION_FAILED".equals(failure.code())) mutate();
                        throw failure;
                    }
                    if (!fallback && !changed && Boolean.TRUE.equals(result)) mutate();
                    return result;
                }
                private void mutate() {
                        changed=true;
                        assertThat(mapper.fact(scan)).isNotNull();
                        // Actual independent committed database mutation between the two service transactions.
                        switch(mutation) {
                            case "revoke" -> jdbc.update("UPDATE app.mr_auth_user SET status='disabled' WHERE id=?",actor);
                            case "source" -> jdbc.update("UPDATE app.mr_scan SET uploadflag=0 WHERE id=?",scan);
                            case "version" -> jdbc.update("UPDATE app.mr_scan_ocr SET result_version=? WHERE scan_id=?",replacement,scan);
                            case "cancel" -> mapper.cancel(current.getId());
                            default -> throw new AssertionError(change);
                        }
                }
            };
            var service=new com.weepwood.imgapi.service.OcrJobService(mapper,scans,new com.weepwood.imgapi.security.MedicalAccess(users,roles),engine,input,settings,tx,classification,guard);
            service.runOne();
            if(fallback) org.mockito.Mockito.verify(classification).classify(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),
                    org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyBoolean());
            else org.mockito.Mockito.verifyNoInteractions(classification);
            var item=mapper.items(current.getId(),0,50).getFirst();
            assertThat(item.getOcrResultVersion()).isNull();
            if("cancel".equals(mutation)) {
                assertThat(item.getStatus()).isEqualTo("CANCELLED");
                assertThat(mapper.job(current.getId()).getStatus()).isEqualTo("CANCELLED");
            } else {
                assertThat(item.getStatus()).isEqualTo("FAILED");
                assertThat(item.getFailureCode()).isEqualTo("revoke".equals(mutation)?"AUTH_REVOKED":"SOURCE_CHANGED");
                assertThat(mapper.job(current.getId()).getStatus()).isEqualTo("FAILED");
            }
            assertThat(mapper.job(current.getId()).getLeaseToken()).isNull();
            assertThat(mapper.fact(scan)).isNotNull();
            if ("version".equals(mutation) || beforeSave) {
                assertThat(mapper.fact(scan).getResultVersion()).isEqualTo(replacement);
            }
            if (beforeSave) {
                assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_scan_ocr_history WHERE result_version=?",
                        Integer.class, replacement)).isZero();
            }
        } finally {
            com.weepwood.imgapi.integration.OcrTestDataCleanup.purge(jdbc,transactionManager,current.getArchiveId(),null);
            jdbc.update("DELETE FROM app.mr_auth_user WHERE id=?",actor);
        }
    }

    @Autowired com.weepwood.imgapi.mapper.AuthUserMapper users;
    @Autowired com.weepwood.imgapi.mapper.AuthRoleMapper roles;

    @Test void claimsWithFencingAndRecoversExpiredPageWithoutLosingProgress() {
        Job job=job(); int scan=scan(job.getArchiveId()); mapper.insert(job); mapper.insertItem(job.getId(),scan); mapper.planned(job.getId(),1);
        Job claimed=mapper.claim("token-one"); assertThat(claimed.getId()).isEqualTo(job.getId());
        assertThat(mapper.claim("token-two")).isNull();
        assertThat(mapper.processing(job.getId(),scan,"token-one")).isEqualTo(1);
        jdbc.update("UPDATE app.mr_smart_classification_job SET lease_until=NOW()-INTERVAL '1 second' WHERE id=?",job.getId());
        assertThat(mapper.claim("token-two").getLeaseToken()).isEqualTo("token-two");
        assertThat(mapper.alive(job.getId(),"token-one")).isFalse();
        assertThat(mapper.next(job.getId()).getScanId()).isEqualTo(scan);
        mapper.complete(job.getId(),scan,"NO_MATCH","SUCCEEDED","result",null);
        mapper.release(job.getId(),"token-one"); assertThat(mapper.job(job.getId()).getStatus()).isEqualTo("RUNNING");
        mapper.release(job.getId(),"token-two"); assertThat(mapper.job(job.getId()).getStatus()).isEqualTo("SUCCESS");
        assertThat(mapper.job(job.getId()).getProcessedCount()).isEqualTo(1);
    }

    @Test void preservesPreviousOcrTextWhenReplacingCurrentVersion() {
        Job job=job(); int scan=scan(job.getArchiveId());
        Fact first=fact(scan,job.getArchiveId()); mapper.saveFact(first);
        mapper.archiveFact(scan,UUID.randomUUID().toString());
        Fact second=fact(scan,job.getArchiveId()); second.setOcrText("合成第二版本"); mapper.saveFact(second);
        assertThat(mapper.fact(scan).getOcrText()).isEqualTo("合成第二版本");
        assertThat(jdbc.queryForObject("SELECT ocr_text FROM app.mr_scan_ocr_history WHERE result_version=?",String.class,first.getResultVersion())).isEqualTo("合成测试文字");
    }
    @Test void lateWorkerCannotReopenCompletedPageAfterLeaseTakeover() {
        Job job=job();int scan=scan(job.getArchiveId());mapper.insert(job);mapper.insertItem(job.getId(),scan);mapper.planned(job.getId(),1);
        mapper.claim("old-worker");assertThat(mapper.next(job.getId()).getScanId()).isEqualTo(scan);
        jdbc.update("UPDATE app.mr_smart_classification_job SET lease_until=NOW()-INTERVAL '1 second' WHERE id=?",job.getId());
        mapper.claim("new-worker");mapper.complete(job.getId(),scan,"NO_MATCH","SUCCEEDED","result",null);mapper.release(job.getId(),"new-worker");
        assertThat(mapper.processing(job.getId(),scan,"old-worker")).isZero();
        assertThat(mapper.items(job.getId(),0,50).getFirst().getStatus()).isEqualTo("NO_MATCH");
        assertThat(mapper.job(job.getId()).getStatus()).isEqualTo("SUCCESS");
        assertThat(mapper.job(job.getId()).getProcessedCount()).isEqualTo(1);
    }
    @Test void pageStartRequiresCurrentUnexpiredUncancelledLease() {
        Job job=job();int scan=scan(job.getArchiveId());mapper.insert(job);mapper.insertItem(job.getId(),scan);mapper.planned(job.getId(),1);
        mapper.claim("old-worker");
        jdbc.update("UPDATE app.mr_smart_classification_job SET lease_until=NOW()-INTERVAL '1 second' WHERE id=?",job.getId());
        assertThat(mapper.processing(job.getId(),scan,"old-worker")).isZero();
        mapper.claim("new-worker");
        assertThat(mapper.processing(job.getId(),scan,"old-worker")).isZero();
        assertThat(mapper.items(job.getId(),0,50).getFirst().getAttempts()).isZero();
        assertThat(mapper.processing(job.getId(),scan,"new-worker")).isEqualTo(1);
        mapper.cancel(job.getId());
        assertThat(mapper.processing(job.getId(),scan,"new-worker")).isZero();
        assertThat(mapper.items(job.getId(),0,50).getFirst().getAttempts()).isEqualTo(1);
    }

    @Test void rejectsConcurrentActiveJobsForSameArchiveAtDatabaseBoundary() {
        Job first=job(); mapper.insert(first);
        Job second=job(); second.setArchiveId(first.getArchiveId());
        assertThatThrownBy(()->mapper.insert(second)).isInstanceOf(DuplicateKeyException.class);
    }

    @Test void candidatesExcludeDeletedClassifiedAndWrongArchiveLinks() {
        Job job=job(); int valid=scan(job.getArchiveId()); int classified=scan(job.getArchiveId()); int deleted=scan(job.getArchiveId());
        jdbc.update("UPDATE app.mr_scan SET btype=1 WHERE id=?",classified);
        jdbc.update("UPDATE app.mr_scan SET uploadflag=0 WHERE id=?",deleted);
        assertThat(mapper.candidates(job.getArchiveId(),null)).containsExactly(valid);
        assertThat(mapper.belongs(valid,job.getArchiveId()+9999)).isFalse();
    }

    @Test void insertItemsWritesWholeBatchAndCopiesOriginalTypeVersion() {
        Job job=job();
        int first=scan(job.getArchiveId()), second=scan(job.getArchiveId()), third=scan(job.getArchiveId());
        // 修改 btype 会由触发器递增 type_version，用于验证批量写入复制的是最新版本。
        jdbc.update("UPDATE app.mr_scan SET btype=3 WHERE id=?",second);
        mapper.insert(job);
        mapper.insertItems(job.getId(),java.util.List.of(first,second,third,third+999999));
        mapper.planned(job.getId(),3);
        var items=mapper.items(job.getId(),0,50);
        assertThat(items).extracting(Item::getScanId).containsExactly(first,second,third);
        assertThat(items).extracting(Item::getOriginalType).containsExactly(0,3,0);
        assertThat(items).extracting(Item::getOriginalTypeVersion).containsExactly(0L,1L,0L);
        assertThat(mapper.job(job.getId()).getPlannedCount()).isEqualTo(3);
    }

    private Job job() {
        String code=UUID.randomUUID().toString();
        Long archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES(?,?) RETURNING id",Long.class,code,code);
        Job job=new Job();job.setId(UUID.randomUUID().toString());job.setArchiveId(archive);job.setOwnerUserId(999L);
        job.setCreatedBy("synthetic-operator");job.setConfigSnapshot("{}");job.setRuleSetVersion("none");job.setLexiconVersion("none");return job;
    }
    private int scan(Long archive) {
        return jdbc.queryForObject("INSERT INTO app.mr_scan(archive_id,bah,sjh,filename,folder,btype,uploadflag) SELECT id,bah,sjh,'synthetic.jpg','synthetic',0,1 FROM app.mr_archive WHERE id=? RETURNING id",Integer.class,archive);
    }
    private Fact fact(int scan,Long archive) {
        Fact fact=new Fact();fact.setScanId(scan);fact.setArchiveId(archive);fact.setStatus("SUCCEEDED");
        fact.setResultVersion(UUID.randomUUID().toString());fact.setOcrText("合成测试文字");fact.setLinesJson("[]");
        fact.setContentHash("a".repeat(64));fact.setConfidence(0.99);return fact;
    }
}
