package com.weepwood.imgapi.integration.mapper;

import com.weepwood.imgapi.config.CacheConfig;

import com.weepwood.imgapi.security.MedicalAccess;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.ClassificationMapper;
import com.weepwood.imgapi.mapper.OcrMapper;
import com.weepwood.imgapi.ocr.*;
import com.weepwood.imgapi.service.ImageTypeService;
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
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties={"mybatis.mapper-locations=classpath*:mapper/*.xml","mybatis.configuration.map-underscore-to-camel-case=true"})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ClassificationAuditPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired ClassificationMapper mapper; @Autowired OcrMapper ocr; @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @TempDir Path temporary;
    ImageTypeService service; AuthSession actor; int scan; Long archive;
    private ConcurrentMapCacheManager caches;
    @BeforeEach void setup() {
        actor=new AuthSession();actor.setId(9999999999L);actor.setUsername("synthetic-auditor");actor.setRoleCode("ADMIN");actor.setStatus("active");
        AuthContext.setCurrentUser(actor); MedicalAccess access=mock(MedicalAccess.class);
        when(access.require(anyLong(),any(String[].class))).thenReturn(actor);
        when(access.requireWrite(anyLong(),any(String[].class))).thenReturn(actor);
        OcrInput input=mock(OcrInput.class);
        when(input.prepare(anyInt(),any())).thenAnswer(i->new OcrInput.Prepared(temporary.resolve("synthetic.ocr"),"a".repeat(64)));
        caches = new ConcurrentMapCacheManager(CacheConfig.SCAN_BY_ID);
        service=new ImageTypeService(mapper,ocr,access,input,new TransactionTemplate(transactionManager),caches);
        String code=UUID.randomUUID().toString();
        archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES(?,?) RETURNING id",Long.class,code,code);
        scan=jdbc.queryForObject("INSERT INTO app.mr_scan(archive_id,bah,sjh,filename,folder,btype,uploadflag) SELECT id,bah,sjh,'synthetic.jpg','synthetic',0,1 FROM app.mr_archive WHERE id=? RETURNING id",Integer.class,archive);
    }
    @AfterEach void clear() {
        com.weepwood.imgapi.integration.OcrTestDataCleanup.purge(jdbc,transactionManager,archive,null);
        AuthContext.clear();
    }
    @Test void classificationFailureMustNotDiscardSuccessfulOcrFact() {
        var access=mock(MedicalAccess.class);when(access.require(anyLong(),any(String[].class))).thenReturn(actor);
        when(access.requireWrite(anyLong(),any(String[].class))).thenReturn(actor);
        var input=mock(OcrInput.class);when(input.prepare(anyInt(),any())).thenAnswer(i->new OcrInput.Prepared(temporary.resolve("synthetic.ocr"),"a".repeat(64)));
        var engine=mock(OcrEngine.class);when(engine.fingerprint(anyString())).thenReturn("b".repeat(64));
        when(engine.recognize(anyString(),any(),anyInt(),anyInt(),any())).thenReturn(new OcrProtocol.Result("x",100,100,java.util.List.of(new OcrProtocol.Line("合成标题",.99,java.util.List.of(0.,0.,80.,20.))),"b".repeat(64)));
        var settings=mock(com.weepwood.imgapi.service.SystemSettingService.class);when(settings.getSetting("ocrEnabled")).thenReturn("true");when(settings.getSetting("ocrProfile")).thenReturn("local");
        var classification=mock(com.weepwood.imgapi.service.ClassificationService.class);doThrow(new OcrFailure("CLASSIFICATION_FAILED")).when(classification).classify(any(),any(),any(),anyBoolean());
        var scans=mock(com.weepwood.imgapi.mapper.ScanMapper.class);var image=new com.weepwood.imgapi.entity.Scan();image.setId(scan);image.setBtype(0);when(scans.findById(scan)).thenReturn(image);
        var jobs=new com.weepwood.imgapi.service.OcrJobService(ocr,scans,access,engine,input,settings,new TransactionTemplate(transactionManager),classification,mock(OcrLoadGuard.class));
        var job=jobs.create(actor,archive,new OcrModels.Create(UUID.randomUUID().toString(),scan));jobs.runOne();
        assertThat(ocr.fact(scan)).isNotNull();
        assertThat(ocr.fact(scan).getOcrText()).isEqualTo("合成标题");
        assertThat(ocr.items(job.id(),0,50).getFirst().getFailureCode()).isEqualTo("CLASSIFICATION_FAILED");
    }
    @Test void zeroRowAuditMustRollBackTypeAndVersion() {
        jdbc.execute("CREATE FUNCTION app.test_suppress_type_audit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END $$");
        try {
            jdbc.execute("CREATE TRIGGER test_suppress_type_audit BEFORE INSERT ON app.mr_image_type_audit FOR EACH ROW WHEN (NEW.scan_id = "+scan+") EXECUTE FUNCTION app.test_suppress_type_audit()");
            assertThatThrownBy(()->service.manual(scan,11)).isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
            assertThat(mapper.scan(scan).getBtype()).isZero();
            assertThat(mapper.scan(scan).getTypeVersion()).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app.mr_image_type_audit WHERE scan_id=?",Integer.class,scan)).isZero();
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS test_suppress_type_audit ON app.mr_image_type_audit");
            jdbc.execute("DROP FUNCTION app.test_suppress_type_audit()");
        }
    }

    @Test void persistsRealActorAndVersionAndAuditFailureRollsBackType() {
        var scanCache = caches.getCache(CacheConfig.SCAN_BY_ID);
        scanCache.put(scan, 0);
        try (var ignored = org.slf4j.MDC.putCloseable("requestId", "synthetic137")) {
            service.manual(scan,15);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app.mr_image_type_audit WHERE scan_id=? AND old_type=0 AND new_type=15 AND type_version=1 AND operation='MANUAL_EDIT' AND request_id='synthetic137' AND operator_user_id=?",Integer.class,scan,actor.getId())).isOne();
        assertThat(scanCache.get(scan)).isNull();
        assertThat(mapper.scan(scan).getTypeVersion()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT operator_user_id FROM app.mr_image_type_audit WHERE scan_id=?",Long.class,scan)).isEqualTo(actor.getId());
        jdbc.execute("ALTER TABLE app.mr_image_type_audit ADD CONSTRAINT ck_test_classification_failure CHECK(new_type<>11) NOT VALID");
        try {
            scanCache.put(scan, 15);
            assertThatThrownBy(()->service.manual(scan,11)).isInstanceOf(Exception.class);
            assertThat(scanCache.get(scan, Integer.class)).isEqualTo(15);
            assertThat(mapper.scan(scan).getBtype()).isEqualTo(15);
            assertThat(mapper.scan(scan).getTypeVersion()).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app.mr_image_type_audit WHERE scan_id=?",Integer.class,scan)).isEqualTo(1);
        } finally {jdbc.execute("ALTER TABLE app.mr_image_type_audit DROP CONSTRAINT ck_test_classification_failure");}
    }
    @Test void staleSuggestionCannotOverwriteManualChangeEvenIfTypeReturnsToZero() {
        Long suggestion=suggestion();service.manual(scan,3);service.manual(scan,0);
        assertThatThrownBy(()->service.review(actor,suggestion,"ACCEPT",null)).hasMessageContaining("已变化");
        assertThat(mapper.scan(scan).getBtype()).isZero();
        assertThat(mapper.scan(scan).getTypeVersion()).isEqualTo(2);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"stale", "hash", "archive", "missing-version", "job-archive"})
    void reviewRequiresTheCurrentFactAndItsOriginalArchive(String change) {
        Long id = suggestion();
        switch (change) {
            case "stale" -> jdbc.update("UPDATE app.mr_scan_ocr SET status='STALE' WHERE scan_id=?", scan);
            case "hash" -> jdbc.update("UPDATE app.mr_scan_ocr SET content_hash=? WHERE scan_id=?", "d".repeat(64), scan);
            case "archive" -> jdbc.update("UPDATE app.mr_scan_ocr SET archive_id=NULL WHERE scan_id=?", scan);
            case "missing-version" -> {
                jdbc.update("UPDATE app.mr_scan_ocr SET result_version=NULL WHERE scan_id=?", scan);
                jdbc.update("UPDATE app.mr_image_classification_suggestion SET ocr_result_version=NULL WHERE id=?", id);
            }
            case "job-archive" -> {
                String code = UUID.randomUUID().toString();
                Long other = jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES(?,?) RETURNING id",
                        Long.class, code, code);
                try {
                    jdbc.update("UPDATE app.mr_smart_classification_job SET archive_id=? WHERE id=?",
                            other, mapper.lockSuggestion(id).getJobId());
                    assertReviewRefused(id);
                } finally {
                    jdbc.update("UPDATE app.mr_smart_classification_job SET archive_id=? WHERE id=?",
                            archive, mapper.lockSuggestion(id).getJobId());
                    jdbc.update("DELETE FROM app.mr_archive WHERE id=? AND bah=?", other, code);
                }
                return;
            }
            default -> throw new AssertionError(change);
        }
        assertReviewRefused(id);
    }

    private void assertReviewRefused(Long id) {
        for (String action : java.util.List.of("ACCEPT", "OVERRIDE")) {
            assertThatThrownBy(() -> service.review(actor, id, action, 4))
                    .isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class,
                            failure -> assertThat(failure.getCode()).isEqualTo(409));
        }
        assertThat(mapper.scan(scan).getBtype()).isZero();
        assertThat(mapper.scan(scan).getTypeVersion()).isZero();
        assertThat(mapper.lockSuggestion(id).getReviewStatus()).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_image_type_audit WHERE scan_id=?", Integer.class, scan))
                .isZero();
        service.review(actor, id, "REJECT", null);
        assertThat(mapper.lockSuggestion(id).getReviewStatus()).isEqualTo("REJECTED");
    }

    @Test void currentLowConfidenceFactCanStillBeReviewedByAHuman() {
        Long id = suggestion();
        jdbc.update("UPDATE app.mr_scan_ocr SET status='LOW_CONFIDENCE' WHERE scan_id=?", scan);
        service.review(actor, id, "OVERRIDE", 4);
        assertThat(mapper.scan(scan).getBtype()).isEqualTo(4);
        assertThat(mapper.lockSuggestion(id).getReviewStatus()).isEqualTo("OVERRIDDEN");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_image_type_audit WHERE scan_id=?", Integer.class, scan))
                .isOne();
    }

    @Test void acceptingSuggestionAndAuditAreAtomicAndReplayIsRejected() {
        Long suggestion=suggestion();service.review(actor,suggestion,"ACCEPT",null);
        assertThat(mapper.scan(scan).getBtype()).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT review_status FROM app.mr_image_classification_suggestion WHERE id=?",String.class,suggestion)).isEqualTo("ACCEPTED");
        assertThatThrownBy(()->service.review(actor,suggestion,"ACCEPT",null)).hasMessageContaining("已被处理");
    }
    @Test void ocrVersionReplacementMustWaitForReviewCommit() throws Exception {
        Long suggestion=suggestion();
        var access=mock(MedicalAccess.class);
        var writer=java.util.concurrent.Executors.newSingleThreadExecutor();
        var pending=new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.Future<?>>();
        var started=new java.util.concurrent.CountDownLatch(1);
        when(access.require(anyLong(),any(String[].class))).thenReturn(actor);
        when(access.requireWrite(anyLong(),any(String[].class))).thenReturn(actor);
        var observedOcr=mock(OcrMapper.class,org.mockito.AdditionalAnswers.delegatesTo(ocr));
        doAnswer(call->{
            var fact=ocr.lockFact(call.getArgument(0));
            {
                var replacement=writer.submit(()->{started.countDown();jdbc.update("UPDATE app.mr_scan_ocr SET result_version=?,content_hash=? WHERE scan_id=?",UUID.randomUUID().toString(),"c".repeat(64),scan);});
                pending.set(replacement);
                assertThat(started.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(()->replacement.get(500,java.util.concurrent.TimeUnit.MILLISECONDS))
                        .as("OCR version must remain stable until the audited type transaction commits")
                        .isInstanceOf(java.util.concurrent.TimeoutException.class);
            }
            return fact;
        }).when(observedOcr).lockFact(anyInt());
        var input=mock(OcrInput.class);
        when(input.prepare(anyInt(),any())).thenAnswer(i->new OcrInput.Prepared(temporary.resolve("synthetic.ocr"),"a".repeat(64)));
        var reviewer=new ImageTypeService(mapper,observedOcr,access,input,new TransactionTemplate(transactionManager),new ConcurrentMapCacheManager());
        try {reviewer.review(actor,suggestion,"ACCEPT",null);}
        finally {try {if(pending.get()!=null) pending.get().get(5,java.util.concurrent.TimeUnit.SECONDS);}finally{writer.shutdownNow();}}
        assertThat(mapper.scan(scan).getBtype()).isEqualTo(3);
    }
    @Test void replacementCommittedBeforeReviewRejectsOldSuggestion() {
        Long suggestion=suggestion();
        jdbc.update("UPDATE app.mr_scan_ocr SET result_version=?,content_hash=? WHERE scan_id=?",UUID.randomUUID().toString(),"c".repeat(64),scan);
        assertThatThrownBy(()->service.review(actor,suggestion,"ACCEPT",null)).hasMessageContaining("已变化");
        assertThat(mapper.scan(scan).getBtype()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app.mr_image_type_audit WHERE scan_id=?",Integer.class,scan)).isZero();
    }
    @Autowired com.weepwood.imgapi.mapper.AuthUserMapper users;
    @Autowired com.weepwood.imgapi.mapper.AuthRoleMapper roles;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"manual","reject","accept"})
    void revocationBeforeMutationTransactionPreventsFormalChange(String action) {
        Long suggestion="manual".equals(action)?null:suggestion();
        String role="OCR_TEST_"+UUID.randomUUID();
        jdbc.update("INSERT INTO app.mr_auth_role(code,name,permissions) VALUES (?,?,'record:edit,classification:review')",role,role);
        Long id=jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status) VALUES (?,'synthetic',?,'active') RETURNING id",Long.class,"synthetic-"+UUID.randomUUID(),role);
        var session=new AuthSession();session.setId(id);session.setPasswordVersion(1);AuthContext.setCurrentUser(session);
        var input=mock(OcrInput.class);
        when(input.prepare(anyInt(),any())).thenAnswer(i->new OcrInput.Prepared(temporary.resolve("synthetic.ocr"),"a".repeat(64)));
        var tx=new TransactionTemplate(transactionManager) {
            int calls=0;
            @Override public <T> T execute(org.springframework.transaction.support.TransactionCallback<T> callback) {
                // Review first reads a suggestion snapshot. Revoke before the actual write transaction.
                if(++calls==("manual".equals(action)?1:2))
                    jdbc.update("UPDATE app.mr_auth_role SET permissions='record:read' WHERE code=?",role);
                return super.execute(callback);
            }
        };
        try {
            var actual=new ImageTypeService(mapper,ocr,new MedicalAccess(users,roles),input,tx,new ConcurrentMapCacheManager());
            assertThatThrownBy(()->{
                if("manual".equals(action)) actual.manual(scan,3);
                else actual.review(session,suggestion,action.toUpperCase(java.util.Locale.ROOT),null);
            }).isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
            assertThat(mapper.scan(scan).getBtype()).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app.mr_image_type_audit WHERE scan_id=?",Integer.class,scan)).isZero();
            if(suggestion!=null) assertThat(mapper.lockSuggestion(suggestion).getReviewStatus()).isEqualTo("PENDING");
        } finally {
            AuthContext.clear();
            jdbc.update("DELETE FROM app.mr_auth_user WHERE id=?",id);
            jdbc.update("DELETE FROM app.mr_auth_role WHERE code=?",role);
        }
    }

    private Long suggestion() {
        var job=new OcrModels.Job();job.setId(UUID.randomUUID().toString());job.setArchiveId(archive);job.setCreatedBy(actor.getUsername());job.setOwnerUserId(actor.getId());job.setConfigSnapshot("{}");job.setRuleSetVersion("test");job.setLexiconVersion("test");ocr.insert(job);
        var fact=new OcrModels.Fact();fact.setScanId(scan);fact.setArchiveId(archive);fact.setStatus("SUCCEEDED");fact.setOcrText("合成手术记录");fact.setLinesJson("[]");fact.setContentHash("a".repeat(64));fact.setResultVersion(UUID.randomUUID().toString());fact.setConfidence(.99);ocr.saveFact(fact);
        var s=new ClassificationMapper.Suggestion();s.setJobId(job.getId());s.setScanId(scan);s.setOriginalType(0);s.setOriginalTypeVersion(0);s.setSuggestedType(3);s.setRuleScore(1.);s.setOcrConfidence(.99);s.setRuleSetVersion("test");s.setLexiconVersion("test");s.setOcrContentHash(fact.getContentHash());s.setOcrResultVersion(fact.getResultVersion());s.setMatchedRules("[]");s.setExcludedRules("[]");mapper.suggest(s);
        return jdbc.queryForObject("SELECT id FROM app.mr_image_classification_suggestion WHERE job_id=?",Long.class,job.getId());
    }
}
