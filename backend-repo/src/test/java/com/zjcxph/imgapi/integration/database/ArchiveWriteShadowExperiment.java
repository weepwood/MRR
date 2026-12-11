package com.zjcxph.imgapi.integration.database;

import com.zjcxph.imgapi.common.AuthSession;
import com.zjcxph.imgapi.dto.resp.DataExchangeImportResult;
import com.zjcxph.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.zjcxph.imgapi.security.MedicalAccess;
import com.zjcxph.imgapi.service.*;
import com.zjcxph.imgapi.service.importer.TabularImportFileReader;
import com.zjcxph.imgapi.utils.AuthContext;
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
import static org.assertj.core.api.Assertions.*;
import static com.zjcxph.imgapi.integration.database.ArchiveWriteShadowProbe.*;
import static org.mockito.Mockito.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({MedicalAccess.class,TabularImportFileReader.class,ScanDataExchangeService.class,ArchiveBoxDataExchangeService.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveWriteShadowExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager manager;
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
        actor=db.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!','ADMIN','active',false) RETURNING id",Long.class,"synthetic-w4-"+UUID.randomUUID());
        var s=new AuthSession();s.setId(actor);AuthContext.setCurrentUser(s);
        assertThat(AopUtils.isAopProxy(scans)).isTrue();assertThat(AopUtils.isAopProxy(boxes)).isTrue();
    }
    @AfterEach void cleanup(){
        AuthContext.clear();if(!guarded)return;
        db.execute("DROP TABLE IF EXISTS app.mrr_test_w4_difference");
        for(String t:TABLES)db.update("DELETE FROM app."+t);
        if(actor!=0)db.update("DELETE FROM app.mr_auth_user WHERE id=?",actor);
    }
    long count(String t){return db.queryForObject("SELECT count(*) FROM app."+t,Long.class);}
    TransactionTemplate tx(){
        var t=new TransactionTemplate(manager);t.setTimeout(20);
        t.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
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
    record Run(DataExchangeImportResult legacy,Map<String,List<String>> state,List<Comparison> comparisons){}
    Run run(Family family,boolean shadow,boolean commit){
        return tx().execute(t->{
            fixtures();
            var probe=shadow?new ArchiveWriteShadowProbe(db,true):new ArchiveWriteShadowProbe(db);
            var input=file(family,false);
            List<Plan> plans=List.of();
            if(shadow){
                var before=snapshot();
                assertThat(actual(family,input,true).canImport()).isTrue();
                plans=probe.plan(family);
                assertThat(plans).hasSize(4);
                assertThat(snapshot()).isEqualTo(before);
            }else{
                // OFF must not touch missing staging tables or register anything.
                assertThat(probe.plan(family)).isEmpty();
            }
            var legacy=actual(family,input,false);
            assertThat(legacy.canImport()).isTrue();
            assertThat(legacy.validRows()).isEqualTo(4);
            assertThat(legacy.insertedRows()).isEqualTo(4);
            assertThat(count(family.table)).isEqualTo(4);
            assertThat(count("mr_archive")).isEqualTo(5);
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
            assertThat(actual(family,input,true).canImport()).isTrue();
            var probe=new ArchiveWriteShadowProbe(db,true);var plans=probe.plan(family);
            assertThat(actual(family,input,false).canImport()).isTrue();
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
}
