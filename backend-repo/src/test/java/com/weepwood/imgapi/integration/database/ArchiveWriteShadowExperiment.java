package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.dto.resp.DataExchangeImportResult;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.*;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import com.weepwood.imgapi.utils.AuthContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;
import static com.weepwood.imgapi.integration.database.ArchiveWriteShadowProbe.*;
import static org.mockito.Mockito.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({MedicalAccess.class,TabularImportFileReader.class,ScanDataExchangeService.class,ArchiveBoxDataExchangeService.class,StatisticsDataExchangeService.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveWriteShadowExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager manager;
    @Autowired StatisticsDataExchangeService statistics;
    @Autowired ScanDataExchangeService scans;
    @Autowired ArchiveBoxDataExchangeService boxes;
    @MockitoBean CacheManager caches;
    long actor;
    boolean guarded;
    static final List<String> TABLES=List.of("mr_scan","mr_archive_box_record","mr_statistics","mr_patient","mr_archive");
    @BeforeEach void setup(){
        assertThat(Boolean.getBoolean("mrr.test.w4.shadow.synthetic")).isTrue();
        assertThat(db.queryForObject("SHOW data_directory",String.class)).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(db.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        for(String t:TABLES)assertThat(count(t)).as(t).isZero();
        guarded=true;
        db.execute("CREATE TABLE app.mrr_test_w4_difference(batch_id uuid NOT NULL, family text NOT NULL CHECK(family IN ('SCAN','BOX')), source_row integer NOT NULL CHECK(source_row>0), reason text NOT NULL CHECK(reason IN ('TARGET_DIVERGED','CREATION_REVIEW_REQUIRED','IDENTITY_REVIEW_REQUIRED','SOURCE_MISMATCH')), PRIMARY KEY(batch_id,family,source_row,reason))");
        db.execute("CREATE TABLE app.mrr_test_w4_attempt(batch_id uuid PRIMARY KEY, family text NOT NULL, phase text NOT NULL, outcome text NOT NULL CHECK(outcome IN ('BUDGET_EXCEEDED','QUERY_OR_REGISTRATION_FAILED')))");
        actor=db.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!','ADMIN','active',false) RETURNING id",Long.class,"synthetic-w4-"+UUID.randomUUID());
        var s=new AuthSession();s.setId(actor);AuthContext.setCurrentUser(s);
        assertThat(AopUtils.isAopProxy(scans)).isTrue();assertThat(AopUtils.isAopProxy(boxes)).isTrue();
    }
    @AfterEach void cleanup(){
        AuthContext.clear();if(!guarded)return;
        db.execute("DROP TABLE IF EXISTS app.mrr_test_w4_difference,app.mrr_test_w4_attempt");
        for(String t:TABLES)db.update("DELETE FROM app."+t);
        if(actor!=0)db.update("DELETE FROM app.mr_auth_user WHERE id=?",actor);
    }
    long count(String t){return db.queryForObject("SELECT count(*) FROM app."+t,Long.class);}
    TransactionTemplate tx(){
        var t=new TransactionTemplate(manager);t.setTimeout(20);
        t.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return t;
    }
    void fixtures(){
        db.update("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10100001','7654001'),('10100002','7654002'),('10199999','7654004')");
    }
    MockMultipartFile file(Family family,boolean invalid){
        StringBuilder csv=new StringBuilder(family==Family.SCAN?"sjh,bah,brxh,folder,filename,btype,filesize":"bah,sjh,box_no,expected_box_no,status,remark").append('\n');
        for(int i=1;i<=4;i++){
            String bah=invalid?"10100000":"1010000"+i, sjh=i==2?"07654002":"765400"+i;
            if(invalid)sjh="";
            csv.append(family==Family.SCAN?sjh+","+bah+",,synthetic-w4,"+i+".jpg,0,10":bah+","+sjh+",A,A,NORMAL,synthetic-w4").append('\n');
        }
        return new MockMultipartFile("file","synthetic.csv","text/csv",csv.toString().getBytes(StandardCharsets.UTF_8));
    }
    DataExchangeImportResult actual(Family family,MockMultipartFile file,boolean dry){
        try{return family==Family.SCAN?scans.importScans(file,dry):boxes.importArchiveBoxes(file,dry);}
        catch(IOException e){throw new UncheckedIOException(e);}
    }
    // Exclude generated identifiers/timestamps only; compare source-to-master raw identity
    // separately via joined values so different sequence allocation cannot hide target changes.
    Map<String,List<String>> snapshot(){
        var result=new TreeMap<String,List<String>>();
        for(String t:TABLES){
            String expr="to_jsonb(t)-'id'-'archive_id'-'created_at'-'updated_at'-'uploaddate'";
            String sql=t.equals("mr_archive")?"SELECT ("+expr+")::text AS row FROM app."+t+" t ORDER BY row":
                "SELECT jsonb_build_array("+expr+",a.bah,a.sjh)::text AS row FROM app."+t+" t LEFT JOIN app.mr_archive a ON a.id=t.archive_id ORDER BY row";
            result.put(t,db.queryForList(sql,String.class));
        }
        return result;
    }
    // The old four-row fixture now fails preflight. Keep its original shadow plan,
    // verify rejection in both modes, then simulate a reviewed correction between
    // planning and commit. The comparison must still detect the changed target.
    void rejectedPreview(Family family, MockMultipartFile input) {
        var before=snapshot();
        for(boolean dry:List.of(true,false)){
            var result=actual(family,input,dry);
            assertThat(result.canImport()).isFalse();
            assertThat(result.errors()).extracting("rowNumber").containsExactly(3,5);
            assertThat(snapshot()).isEqualTo(before);
        }
    }
    void correctFixture(){
        assertThat(db.update("UPDATE app.mr_archive SET sjh='7654099' WHERE sjh='7654002'")).isOne();
        assertThat(db.update("UPDATE app.mr_archive SET bah='10100004' WHERE sjh='7654004'")).isOne();
    }
    // A later historical code correction still clears the FK via the real scan trigger.
    void simulateLegacyDrift(Family family) {
        if(family==Family.SCAN)
            assertThat(db.update("UPDATE app.mr_scan SET bah='10199999' WHERE filename='4.jpg'")).isOne();
    }
    record Run(DataExchangeImportResult legacy,Map<String,List<String>> state,List<Comparison> comparisons){}
    Run run(Family family,boolean shadow,boolean commit){
        return tx().execute(t->{
            fixtures();
            var probe=shadow?new ArchiveWriteShadowProbe(db,true):new ArchiveWriteShadowProbe(db);
            var input=file(family,false);
            List<Plan> plans=List.of();
            if(shadow){
                var before=snapshot();
                rejectedPreview(family,input);
                plans=probe.plan(family);
                assertThat(plans).hasSize(4);
                assertThat(snapshot()).isEqualTo(before);
            }else{
                // OFF must not touch missing staging tables or register anything.
                assertThat(probe.plan(family)).isEmpty();
            }
            correctFixture();
            var legacy=actual(family,input,false);
            assertThat(legacy.canImport()).isTrue();
            assertThat(legacy.validRows()).isEqualTo(4);
            assertThat(legacy.insertedRows()).isEqualTo(4);
            assertThat(count(family.table)).isEqualTo(4);
            assertThat(count("mr_archive")).isEqualTo(5);
            simulateLegacyDrift(family);
            var state=snapshot();
            var comparisons=probe.compare(family,plans);
            UUID batch=UUID.randomUUID();
            probe.register(batch,family,comparisons);
            assertThat(snapshot()).isEqualTo(state);
            if(shadow){
                var expected=new ArrayList<>(List.of(new Comparison(2,Reason.MATCH_REVIEW_ONLY),
                    new Comparison(3,Reason.TARGET_DIVERGED),new Comparison(4,Reason.CREATION_REVIEW_REQUIRED)));
                if(family==Family.SCAN){
                    // Existing scan trigger explicitly clears the conflicting FK; staging still holds it.
                    assertThat(db.queryForObject("SELECT archive_id FROM app.mr_scan WHERE filename='4.jpg'",Long.class)).isNull();
                    assertThat(db.queryForObject("SELECT archive_id FROM pg_temp.mrr_scan_import_stage WHERE source_row=5",Long.class)).isNotNull();
                    expected.add(new Comparison(5,Reason.SOURCE_MISMATCH));
                }else{
                    assertThat(db.queryForObject("SELECT archive_id FROM app.mr_archive_box_record WHERE sjh='7654004'",Long.class)).isNotNull();
                }
                expected.add(new Comparison(5,Reason.IDENTITY_REVIEW_REQUIRED));
                assertThat(comparisons).containsExactlyElementsOf(expected);
                assertThat(db.queryForList("SELECT reason FROM app.mrr_test_w4_difference WHERE batch_id=?",String.class,batch))
                    .containsExactlyInAnyOrderElementsOf(expected.stream().filter(c->c.reason()!=Reason.MATCH_REVIEW_ONLY).map(c->c.reason().name()).toList());
            }else assertThat(count("mrr_test_w4_difference")).isZero();
            if(!commit)t.setRollbackOnly();
            return new Run(legacy,state,comparisons);
        });
    }
    @ParameterizedTest @EnumSource(Family.class)
    void legacyOffAndShadowSameBusinessOutcomeWithDurableDifferences(Family family){
        var off=run(family,false,false);
        assertThat(count(family.table)).isZero();assertThat(count("mr_archive")).isZero();
        var shadow=run(family,true,true);
        assertThat(shadow.legacy()).isEqualTo(off.legacy());
        assertThat(shadow.state()).isEqualTo(off.state());
        assertThat(snapshot()).isEqualTo(off.state());
        assertThat(count("mrr_test_w4_difference")).isEqualTo(family==Family.SCAN?4:3);
        System.out.printf("W4_SHADOW family=%s rows=4 match=1 difference_rows=3 legacy_equal=true persisted=%d%n",family,count("mrr_test_w4_difference"));
    }
    @ParameterizedTest @EnumSource(Family.class)
    void rejectedAndRollbackDoNotInventDifferenceOrCommit(Family family){
        tx().executeWithoutResult(t->{
            var before=snapshot();
            var input=file(family,true);
            assertThat(actual(family,input,true).canImport()).isFalse();
            assertThat(actual(family,input,false).canImport()).isFalse();
            assertThat(snapshot()).isEqualTo(before);
            assertThat(count("mrr_test_w4_difference")).isZero();
        });
        run(family,true,false);
        for(String table:TABLES)assertThat(count(table)).isZero();
        assertThat(count("mrr_test_w4_difference")).isZero();
        verifyNoInteractions(caches);
        System.out.printf("W4_ROLLBACK family=%s rejected=1 rolled_back_rows=4 difference_residue=0%n",family);
    }
    @ParameterizedTest @EnumSource(Family.class)
    void comparisonMismatchAndRegistrationFailureAreIsolated(Family family){
        tx().executeWithoutResult(t->{
            fixtures();var input=file(family,false);
            rejectedPreview(family,input);
            var probe=new ArchiveWriteShadowProbe(db,true);var plans=probe.plan(family);
            correctFixture();
            assertThat(actual(family,input,false).canImport()).isTrue();
            simulateLegacyDrift(family);
            var before=snapshot();
            var save=t.createSavepoint();
            db.update("UPDATE pg_temp."+family.stage+" SET archive_id=NULL WHERE source_row=2");
            assertThat(probe.compare(family,plans).getFirst()).isEqualTo(new Comparison(2,Reason.SOURCE_MISMATCH));
            t.rollbackToSavepoint(save);t.releaseSavepoint(save);
            var diff=probe.compare(family,plans);
            UUID batch=UUID.randomUUID();probe.register(batch,family,diff);
            save=t.createSavepoint();
            assertThatThrownBy(()->probe.register(batch,family,diff)).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
            t.rollbackToSavepoint(save);t.releaseSavepoint(save);
            assertThat(snapshot()).isEqualTo(before);
            assertThat(count("mrr_test_w4_difference")).isEqualTo(family==Family.SCAN?4:3);
            t.setRollbackOnly();
        });
        assertThat(count(family.table)).isZero();assertThat(count("mrr_test_w4_difference")).isZero();
        System.out.printf("W4_FAULT family=%s mismatch_detected=1 duplicate_registration_rejected=1 residual=0%n",family);
    }
    MockMultipartFile exactFile(Family family,int rows,int base,int payload,boolean alias){
        var csv=new StringBuilder(family==Family.SCAN?"sjh,bah,brxh,folder,filename,btype,filesize":"bah,sjh,box_no,expected_box_no,status,remark").append('\n');
        for(int i=0;i<rows;i++){
            String bah=Integer.toString(10200000+base+i),sjh=(alias?"0":"")+(7800000+base+i);
            csv.append(family==Family.SCAN?sjh+","+bah+",,synthetic-w4,"+base+"-"+i+".jpg,0,"+payload:
                    bah+","+sjh+",A"+payload+",A,NORMAL,synthetic-w4").append('\n');
        }
        return new MockMultipartFile("file","synthetic.csv","text/csv",csv.toString().getBytes(StandardCharsets.UTF_8));
    }
    void recordFailure(UUID batch,Family family,String phase,Outcome outcome){
        assertThat(outcome).isNotEqualTo(Outcome.COMPLETE);
        db.update("INSERT INTO app.mrr_test_w4_attempt VALUES (?,?,?,?)",batch,family.name(),phase,outcome.name());
    }
    List<Map<String,Object>> sourceIds(Family family){
        return db.queryForList("SELECT id,archive_id FROM app."+family.table+" ORDER BY id");
    }
    @ParameterizedTest @EnumSource(Family.class)
    void updateAndReplayKeepStableSourceAndMasterIdentity(Family family){
        var initial=exactFile(family,2,100,10,false);
        var changed=exactFile(family,2,100,20,false);
        tx().executeWithoutResult(t->assertThat(actual(family,initial,false).insertedRows()).isEqualTo(2));
        var ids=sourceIds(family);
        assertThat(ids).hasSize(2).allSatisfy(r->assertThat(r.get("archive_id")).isNotNull());
        var before=snapshot();
        var off=tx().execute(t->{
            var result=actual(family,changed,false);
            assertThat(result.updatedRows()).isEqualTo(2);
            var state=snapshot();t.setRollbackOnly();
            return new Run(result,state,List.of());
        });
        assertThat(snapshot()).isEqualTo(before);
        for(int pass=0;pass<2;pass++){
            final int n=pass;
            tx().executeWithoutResult(t->{
                var probe=new ArchiveWriteShadowProbe(db,true);
                assertThat(actual(family,changed,true).canImport()).isTrue();
                var plans=probe.plan(family);
                var result=actual(family,changed,false);
                assertThat(result.canImport()).isTrue();
                assertThat(result.insertedRows()).isZero();
                if(n==0)assertThat(result).isEqualTo(off.legacy());
                else if(family==Family.SCAN){
                    assertThat(result.updatedRows()).isZero();assertThat(result.duplicateRows()).isEqualTo(2);
                }else assertThat(result.updatedRows()).isEqualTo(2); // legacy box upsert reports updates on replay
                var comparison=probe.compare(family,plans);
                assertThat(comparison).containsExactly(new Comparison(2,Reason.MATCH_REVIEW_ONLY),new Comparison(3,Reason.MATCH_REVIEW_ONLY));
                probe.register(UUID.randomUUID(),family,comparison);
                assertThat(snapshot()).isEqualTo(off.state());
            });
            assertThat(sourceIds(family)).isEqualTo(ids);
            assertThat(count("mr_archive")).isEqualTo(2);
        }
        assertThat(count("mrr_test_w4_difference")).isZero();
        System.out.printf("W4_UPDATE family=%s updated=2 replay=2 stable_ids=2 comparisons=4 differences=0%n",family);
    }
    @ParameterizedTest @EnumSource(Family.class)
    void budgetBoundaryAndOverflowDoNotStopLegacyCommit(Family family){
        var boundary=exactFile(family,LIMIT,300,10,false);
        tx().executeWithoutResult(t->{
            assertThat(actual(family,boundary,true).canImport()).isTrue();
            var probe=new ArchiveWriteShadowProbe(db,true);
            var plans=probe.plan(family);
            assertThat(plans).hasSize(LIMIT);
            assertThat(actual(family,boundary,false).insertedRows()).isEqualTo(LIMIT);
            assertThat(probe.compare(family,plans)).hasSize(LIMIT);
            // Inject one extra staging row after a complete plan; result limit must reject, not truncate.
            db.execute("INSERT INTO pg_temp."+family.stage+" SELECT * FROM pg_temp."+family.stage+" WHERE seq=1");
            assertThat(isolated(t,()->probe.compare(family,plans)).outcome()).isEqualTo(Outcome.BUDGET_EXCEEDED);
            t.setRollbackOnly();
        });
        assertThat(count(family.table)).isZero();
        var input=exactFile(family,LIMIT+1,500,10,false);
        UUID batch=UUID.randomUUID();
        tx().executeWithoutResult(t->{
            assertThat(actual(family,input,true).canImport()).isTrue();
            var probe=new ArchiveWriteShadowProbe(db,true);
            var attempt=isolated(t,()->probe.plan(family));
            assertThat(attempt.outcome()).isEqualTo(Outcome.BUDGET_EXCEEDED);
            assertThat(attempt.value()).isNull();
            recordFailure(batch,family,"PLAN",attempt.outcome());
            assertThat(actual(family,input,false).insertedRows()).isEqualTo(LIMIT+1);
        });
        assertThat(count(family.table)).isEqualTo(LIMIT+1);
        assertThat(count("mr_archive")).isEqualTo(LIMIT+1);
        assertThat(count("mrr_test_w4_difference")).isZero();
        assertThat(count("mrr_test_w4_attempt")).isEqualTo(1);
        System.out.printf("W4_BUDGET family=%s boundary=%d over=%d plan_reject=1 result_reject=1 committed=%d%n",family,LIMIT,LIMIT+1,LIMIT+1);
    }
    @ParameterizedTest @EnumSource(Family.class)
    void queryAndPartialRegistrationFailureStillCommitLegacy(Family family){
        var input=file(family,false);
        UUID query=UUID.randomUUID(),registration=UUID.randomUUID();
        var off=run(family,false,false);
        tx().executeWithoutResult(t->{
            fixtures();
            rejectedPreview(family,input);
            var probe=new ArchiveWriteShadowProbe(db,true);
            var failed=isolated(t,()->{
                db.execute("ALTER TABLE pg_temp."+family.stage+" RENAME TO hidden_w4_stage");
                return probe.plan(family);
            });
            assertThat(failed.outcome()).isEqualTo(Outcome.QUERY_OR_REGISTRATION_FAILED);
            recordFailure(query,family,"PLAN",failed.outcome());
            // No shadow retry: the ordinary writer must commit even without a plan.
            correctFixture();
            assertThat(actual(family,input,false)).isEqualTo(off.legacy());
            simulateLegacyDrift(family);
            assertThat(snapshot()).isEqualTo(off.state());
        });
        assertThat(snapshot()).isEqualTo(off.state());
        assertThat(count(family.table)).isEqualTo(4);
        assertThat(count("mrr_test_w4_difference")).isZero();
        assertThat(count("mrr_test_w4_attempt")).isEqualTo(1);
        for(String table:TABLES)db.update("DELETE FROM app."+table);
        tx().executeWithoutResult(t->{
            fixtures();
            rejectedPreview(family,input);
            var probe=new ArchiveWriteShadowProbe(db,true);
            var plans=probe.plan(family);
            assertThat(plans).hasSize(4);
            correctFixture();
            assertThat(actual(family,input,false)).isEqualTo(off.legacy());
            simulateLegacyDrift(family);
            var before=snapshot();
            var differences=probe.compare(family,plans);
            var attempt=isolated(t,()->{
                // Prove a real partial insert before a second registration hits a PG constraint.
                db.execute("ALTER TABLE app.mrr_test_w4_difference ADD CHECK (reason <> 'CREATION_REVIEW_REQUIRED')");
                var nonMatching=differences.stream().filter(c->c.reason()!=Reason.MATCH_REVIEW_ONLY).toList();
                assertThat(nonMatching.get(0).reason()).isEqualTo(Reason.TARGET_DIVERGED);
                assertThat(nonMatching.get(1).reason()).isEqualTo(Reason.CREATION_REVIEW_REQUIRED);
                probe.register(registration,family,List.of(nonMatching.get(0)));
                assertThat(count("mrr_test_w4_difference")).isEqualTo(1);
                probe.register(registration,family,nonMatching.subList(1,nonMatching.size()));
                return true;
            });
            assertThat(attempt.outcome()).isEqualTo(Outcome.QUERY_OR_REGISTRATION_FAILED);
            assertThat(count("mrr_test_w4_difference")).isZero();
            recordFailure(registration,family,"REGISTER",attempt.outcome());
            assertThat(snapshot()).isEqualTo(before).isEqualTo(off.state());
        });
        assertThat(snapshot()).isEqualTo(off.state());
        assertThat(count(family.table)).isEqualTo(4);
        assertThat(count("mrr_test_w4_difference")).isZero();
        assertThat(count("mrr_test_w4_attempt")).isEqualTo(2);
        System.out.printf("W4_COMMIT_FAULT family=%s query=1 partial_registration=1 commits=2 committed_rows=8 partial_residue=0%n",family);
    }
    static void await(CountDownLatch latch){
        try{assertThat(latch.await(10,TimeUnit.SECONDS)).isTrue();}
        catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
    }
    record ConcurrentResult(int pid,UUID batch,List<Comparison> comparisons){}
    ConcurrentResult concurrentFamily(Family family,int base,boolean alias,CountDownLatch ready,
            CountDownLatch scanWritten,CountDownLatch releaseScan,AtomicInteger boxPid){
        var session=new AuthSession();session.setId(actor);AuthContext.setCurrentUser(session);
        try{return tx().execute(t->{
            int pid=db.queryForObject("SELECT pg_backend_pid()",Integer.class);
            if(family==Family.BOX)boxPid.set(pid);
            var input=exactFile(family,1,base,10,alias);
            assertThat(actual(family,input,true).canImport()).isTrue();
            var probe=new ArchiveWriteShadowProbe(db,true);
            var plans=probe.plan(family);
            assertThat(plans).hasSize(1);
            assertThat(plans.getFirst().state()).isEqualTo("NO_MATCH");
            ready.countDown();await(ready);
            if(family==Family.BOX)await(scanWritten);
            var result = actual(family,input,false);
            if (alias) {
                assertThat(family).isEqualTo(Family.BOX);
                assertThat(result.canImport()).isFalse();
                assertThat(result.errors()).extracting("rowNumber").containsExactly(2);
                assertThat(db.queryForObject("SELECT count(*) FROM app.mr_archive WHERE bah=?",Integer.class,
                        Integer.toString(10200000+base))).isOne();
                assertThat(db.queryForObject("SELECT count(*) FROM app.mr_archive_box_record WHERE bah=?",Integer.class,
                        Integer.toString(10200000+base))).isZero();
                // Independent legacy SQL writer reproduces the old drift for reconciliation.
                db.update("INSERT INTO app.mr_archive_box_record(bah,sjh,box_no,expected_box_no,status,remark) VALUES (?,?,'A10','A','NORMAL','synthetic-w4')",
                        Integer.toString(10200000+base),"0"+(7800000+base));
            } else {
                assertThat(result.insertedRows()).isOne();
            }
            var comparison=probe.compare(family,plans);
            if (alias) {
                // The rejected stage has no link to the independently inserted box.
                assertThat(comparison).containsExactly(new Comparison(2,Reason.SOURCE_MISMATCH),
                        new Comparison(2,Reason.CREATION_REVIEW_REQUIRED));
            } else {
                assertThat(comparison).containsExactly(new Comparison(2,Reason.CREATION_REVIEW_REQUIRED));
            }
            UUID batch=UUID.randomUUID();
            probe.register(batch,family,comparison);
            if(family==Family.SCAN){scanWritten.countDown();await(releaseScan);}
            return new ConcurrentResult(pid,batch,comparison);
        });}finally{AuthContext.clear();}
    }
    @ParameterizedTest
    @EnumSource(Family.class)
    void stalePreviewCannotWriteAfterAnotherConnectionCreatesAnAlias(Family family) {
        var outer = tx();
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        var competitor = tx();
        competitor.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        competitor.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        var other = family == Family.SCAN ? Family.BOX : Family.SCAN;
        var input = exactFile(family,1,700,10,true);
        assertThatThrownBy(() -> outer.executeWithoutResult(status -> {
            int pid = db.queryForObject("SELECT pg_backend_pid()",Integer.class);
            assertThat(actual(family,input,true).canImport()).isTrue();
            competitor.executeWithoutResult(inner -> {
                assertThat(db.queryForObject("SELECT pg_backend_pid()",Integer.class)).isNotEqualTo(pid);
                assertThat(actual(other,exactFile(other,1,700,10,false),false).insertedRows()).isOne();
            });
            assertThat(count("mr_archive")).isZero();
            actual(family,input,false);
        })).isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(409))
                .hasMessageContaining("READ COMMITTED");
        assertThat(count("mr_archive")).isOne();
        assertThat(count(family.table)).isZero();
        assertThat(count(other.table)).isOne();
        assertThat(tx().execute(status -> actual(family,input,false)).canImport()).isFalse();
    }

    @Test void statisticsRejectsFixedSnapshotBeforeTriggerWrites() {
        var outer = tx();
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_SERIALIZABLE);
        var csv = "bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate\n"
                + "10000422,C01,U01,2024-02-29,合成病案,1,00008421,合成患者,,,\n";
        var input = new MockMultipartFile("file","test.csv","text/csv",csv.getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> outer.executeWithoutResult(status -> {
            try {
                assertThat(statistics.importStatistics(input,true).canImport()).isTrue();
                statistics.importStatistics(input,false);
            } catch(IOException e) { throw new UncheckedIOException(e); }
        })).isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(409))
                .hasMessageContaining("READ COMMITTED");
        assertThat(count("mr_statistics")).isZero();
        assertThat(count("mr_archive")).isZero();
    }

    @Test void defaultIsolationRechecksAliasAfterCompetingImportCommits() throws Exception {
        var pool=Executors.newSingleThreadExecutor();
        var boxPid=new AtomicInteger();
        var started=new CountDownLatch(1);
        try {
            var pending=new TransactionTemplate(manager).execute(t->{
                assertThat(db.queryForObject("SHOW transaction_isolation",String.class)).isEqualTo("read committed");
                assertThat(actual(Family.SCAN,exactFile(Family.SCAN,1,700,10,false),false).insertedRows()).isOne();
                var result=pool.submit(()->{
                    var session=new AuthSession();session.setId(actor);AuthContext.setCurrentUser(session);
                    try {
                        return new TransactionTemplate(manager).execute(status->{
                            boxPid.set(db.queryForObject("SELECT pg_backend_pid()",Integer.class));
                            var input=exactFile(Family.BOX,1,700,10,true);
                            assertThat(actual(Family.BOX,input,true).canImport()).isTrue();
                            started.countDown();
                            return actual(Family.BOX,input,false);
                        });
                    } finally {AuthContext.clear();}
                });
                await(started);
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                while(System.nanoTime()<deadline) {
                    if(Boolean.TRUE.equals(db.queryForObject("SELECT pg_backend_pid()=ANY(pg_blocking_pids(?))",Boolean.class,boxPid.get())))
                        return result;
                    java.util.concurrent.locks.LockSupport.parkNanos(10_000_000);
                }
                throw new AssertionError("Expected competing import to wait");
            });
            var rejected=pending.get(10,TimeUnit.SECONDS);
            assertThat(rejected.canImport()).isFalse();
            assertThat(rejected.errors()).extracting("rowNumber").containsExactly(2);
            assertThat(count("mr_archive")).isOne();
            assertThat(count("mr_scan")).isOne();
            assertThat(count("mr_archive_box_record")).isZero();
        } finally {pool.shutdownNow();assertThat(pool.awaitTermination(15,TimeUnit.SECONDS)).isTrue();}
    }

    @Test void concurrentCrossSourceSnapshotsAndFinalReconciliation() throws Exception {
        for(int round=0;round<4;round++){
            boolean alias=round%2==1;
            int base=900+round*10,boxBase=alias?base:base+1;
            var ready=new CountDownLatch(2);var written=new CountDownLatch(1);var release=new CountDownLatch(1);
            var boxPid=new AtomicInteger();
            var pool=Executors.newFixedThreadPool(2);
            try{
                var scan=pool.submit(()->concurrentFamily(Family.SCAN,base,false,ready,written,release,boxPid));
                var box=pool.submit(()->concurrentFamily(Family.BOX,boxBase,alias,ready,written,release,boxPid));
                await(written);
                boolean waiting=false;
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                while(System.nanoTime()<deadline){
                    var wait=db.queryForObject("SELECT wait_event_type FROM pg_stat_activity WHERE pid=?",String.class,boxPid.get());
                    if("Lock".equals(wait)){waiting=true;break;}
                    Thread.sleep(20);
                }
                assertThat(waiting).as("actual cross-source lock wait").isTrue();
                release.countDown();
                var s=scan.get(15,TimeUnit.SECONDS);var b=box.get(15,TimeUnit.SECONDS);
                assertThat(s.pid()).isNotEqualTo(b.pid());
                assertThat(count("mr_scan")).isEqualTo(round+1);
                assertThat(count("mr_archive_box_record")).isEqualTo(round+1);
                assertThat(count("mr_archive")).isEqualTo((round+1)*2);
                assertThat(count("mrr_test_w4_difference")).isEqualTo((round+1)*2+((round+1)/2)+(round/2)*2);
                var probe=new ArchiveWriteShadowProbe(db,true);
                tx().executeWithoutResult(t->{
                    var targets=new ArrayList<Long>();
                    for(var family:Family.values()){
                        int key=family==Family.SCAN?base:boxBase;
                        String bah=Integer.toString(10200000+key);
                        String sjh=(family==Family.BOX&&alias?"0":"")+(7800000+key);
                        Long fk=db.queryForObject("SELECT archive_id FROM app."+family.table+" WHERE bah=? AND sjh=?",Long.class,bah,sjh);
                        assertThat(fk).isNotNull();targets.add(fk);
                        var resolved=db.queryForMap("SELECT * FROM app.resolve_archive_identity_v1(?,?)",bah,sjh);
                        assertThat(resolved.get("resolution_state")).isEqualTo(alias?"AMBIGUOUS":"UNIQUE_MATCH");
                        var batch=family==Family.SCAN?s.batch():b.batch();
                        if(alias){
                            assertThat(resolved.get("archive_id")).isNull();
                            probe.register(batch,family,List.of(new Comparison(2,Reason.IDENTITY_REVIEW_REQUIRED)));
                        }else assertThat(resolved.get("archive_id")).isEqualTo(fk);
                    }
                    assertThat(targets).doesNotHaveDuplicates();
                });
                assertThat(count("mrr_test_w4_difference")).isEqualTo((round+1)*2+((round+1)/2)*3);
                System.out.printf("W4_CONCURRENT round=%d alias=%s lock_wait=1 imports=%d direct_sql=%d shadow_rows=%d post=%s post_diff=%d%n",round+1,alias,alias?1:2,alias?1:0,alias?3:2,alias?"AMBIGUOUS":"UNIQUE_MATCH",alias?2:0);
            }finally{release.countDown();pool.shutdownNow();assertThat(pool.awaitTermination(20,TimeUnit.SECONDS)).isTrue();}
        }
    }

}
