package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.common.AuthSession;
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
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Actual legacy import beans, only in an isolated native PG. The batch envelope
 * is test-only; it is not W3 candidate registration or approved patient linking. */
@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({MedicalAccess.class,TabularImportFileReader.class,ScanDataExchangeService.class,
    ArchiveBoxDataExchangeService.class,StatisticsDataExchangeService.class,PatientImportService.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveImportAtomicityExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate db;
    @Autowired DataSource ds;
    @Autowired PlatformTransactionManager manager;
    @Autowired MedicalAccess access;
    @Autowired ScanDataExchangeService scans;
    @Autowired ArchiveBoxDataExchangeService boxes;
    @Autowired StatisticsDataExchangeService statistics;
    @Autowired PatientImportService patients;
    @MockitoBean CacheManager caches;
    enum Source {
        SCAN("mr_scan"),BOX("mr_archive_box_record"),STATISTICS("mr_statistics"),PATIENT("mr_patient");
        final String table;
        Source(String table){this.table=table;}
    }
    static final List<String> TABLES=List.of("mr_scan","mr_archive_box_record","mr_statistics","mr_patient","mr_archive");
    static final int FIRST=7654100, SECOND=7654200;
    boolean guarded;
    long actor;
    final AtomicInteger invocations=new AtomicInteger();
    enum Fault { NONE, SOURCE, AUDIT }
    record Result(String state,boolean replay){}
    record ImportResult(boolean valid,int rows){}
    @BeforeEach void setup(){
        assertThat(Boolean.getBoolean("mrr.test.w3.import.atomic.synthetic")).isTrue();
        assertThat(db.queryForObject("SHOW data_directory",String.class)).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(db.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        for(String t:TABLES)assertThat(count(t)).as(t).isZero();
        guarded=true;
        new ResourceDatabasePopulator(new ClassPathResource("contracts/w3-isolated-import-atomic.sql")).execute(ds);
        actor=db.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!','ADMIN','active',false) RETURNING id",Long.class,"synthetic-atomic-"+UUID.randomUUID());
        var s=new AuthSession();s.setId(actor);AuthContext.setCurrentUser(s);
        for(Object bean:List.of(scans,boxes,statistics,patients))assertThat(AopUtils.isAopProxy(bean)).isTrue();
    }
    @AfterEach void cleanup(){
        AuthContext.clear();
        if(!guarded)return;
        for(Source s:Source.values())db.execute("DROP TRIGGER IF EXISTS zz_test_import_partial ON app."+s.table);
        db.execute("DROP TRIGGER IF EXISTS zz_test_import_partial ON app.mr_archive");
        db.execute("DROP FUNCTION IF EXISTS app.mrr_test_import_partial()");
        db.execute("DROP TABLE IF EXISTS app.mrr_test_import_event,app.mrr_test_import_batch");
        for(String table:TABLES)db.update("DELETE FROM app."+table);
        if(actor!=0)db.update("DELETE FROM app.mr_auth_user WHERE id=?",actor);
    }
    long count(String table){return db.queryForObject("SELECT count(*) FROM app."+table,Long.class);}
    TransactionTemplate tx(){
        var t=new TransactionTemplate(manager);
        t.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        t.setTimeout(15);return t;
    }
    Map<String,List<String>> snapshot(){
        Map<String,List<String>> result=new LinkedHashMap<>();
        for(String table:TABLES)result.put(table,db.queryForList("SELECT to_jsonb(t)::text FROM app."+table+" t ORDER BY id",String.class));
        return result;
    }
    MockMultipartFile file(Source s,int base,String label){
        String header=switch(s){
            case SCAN -> "sjh,bah,brxh,folder,filename,btype,filesize";
            case BOX -> "bah,sjh,box_no,expected_box_no,status,remark";
            case STATISTICS -> "bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate";
            case PATIENT -> "bah,name,idcard,ruyuan,admissiontime,department,bingqu,chuangwei,sjh";
        };
        StringBuilder csv=new StringBuilder(header).append('\n');
        for(int k=base;k<base+2;k++){
            String row=switch(s){
                case SCAN -> k+","+k+",,synthetic-atomic,"+k+"-"+label+".jpg,0,10";
                case BOX -> k+","+k+",A,A,NORMAL,"+label;
                case STATISTICS -> k+",C01,U01,2026-01-02,synthetic,12,"+k+","+label+",,,";
                case PATIENT -> k+","+label+",,,,,,,"+k;
            };
            csv.append(row).append('\n');
        }
        return new MockMultipartFile("file","synthetic.csv","text/csv",csv.toString().getBytes(StandardCharsets.UTF_8));
    }
    ImportResult actual(Source s,MockMultipartFile file,boolean dry){
        try{
            if(!dry)invocations.incrementAndGet();
            if(s==Source.PATIENT){var r=patients.importPatients(file,dry);return new ImportResult(r.canImport(),r.validRows());}
            var r=switch(s){
                case SCAN -> scans.importScans(file,dry);
                case BOX -> boxes.importArchiveBoxes(file,dry);
                case STATISTICS -> statistics.importStatistics(file,dry);
                default -> throw new AssertionError(s);
            };
            return new ImportResult(r.canImport(),r.validRows());
        }catch(IOException e){throw new UncheckedIOException(e);}
    }
    String digest(Source source,MockMultipartFile file){
        try{
            var md=MessageDigest.getInstance("SHA-256");
            md.update(("IMPORT_ATOMIC_V1:"+source.name()+":").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(md.digest(file.getBytes()));
        }catch(Exception e){throw new IllegalStateException(e);}
    }
    void finish(UUID id,String state){
        assertThat(db.update("UPDATE app.mrr_test_import_batch SET state=? WHERE operation_id=? AND state='IN_PROGRESS'",state,id)).isEqualTo(1);
        assertThat(db.update("INSERT INTO app.mrr_test_import_event VALUES (?,'OUTCOME',?)",id,state)).isEqualTo(1);
    }
    void paired(UUID id,String state){
        assertThat(db.queryForObject("SELECT state FROM app.mrr_test_import_batch WHERE operation_id=?",String.class,id)).isEqualTo(state);
        assertThat(db.queryForList("SELECT phase,observation FROM app.mrr_test_import_event WHERE operation_id=? ORDER BY phase",id))
            .containsExactly(Map.of("phase","INTENT","observation","ADMITTED"),Map.of("phase","OUTCOME","observation",state));
    }
    void assertInvisible(UUID id,Map<String,List<String>> before){
        tx().executeWithoutResult(t->{
            assertThat(snapshot()).isEqualTo(before);
            assertThat(db.queryForObject("SELECT state FROM app.mrr_test_import_batch WHERE operation_id=?",String.class,id)).isEqualTo("IN_PROGRESS");
            assertThat(db.queryForObject("SELECT count(*) FROM app.mrr_test_import_event WHERE operation_id=? AND phase='OUTCOME'",Long.class,id)).isZero();
        });
    }
    void assertNewRows(Source source,int base){
        assertThat(db.queryForObject("SELECT count(*) FROM app."+source.table+" WHERE app.numeric_code_key(bah) IN (?,?)",Long.class,Integer.toString(base),Integer.toString(base+1))).isEqualTo(2);
        assertThat(db.queryForObject("SELECT count(*) FROM app.mr_archive WHERE app.numeric_code_key(bah) IN (?,?)",Long.class,Integer.toString(base),Integer.toString(base+1))).isEqualTo(2);
        for(int i=base;i<base+2;i++){
            String key=Integer.toString(i);
            assertThat(db.queryForMap("SELECT resolution_state,archive_id FROM app.resolve_archive_identity_v1(?,?)",key,key)).containsEntry("resolution_state","UNIQUE_MATCH");
        }
        String predicate=source==Source.PATIENT?"s.archive_id IS NULL":"s.archive_id=a.id";
        assertThat(db.queryForObject("SELECT count(*) FROM app."+source.table+" s JOIN app.mr_archive a ON app.numeric_code_key(s.bah)=app.numeric_code_key(a.bah) AND app.numeric_code_key(s.sjh)=app.numeric_code_key(a.sjh) WHERE "+predicate+" AND app.numeric_code_key(s.bah) IN (?,?)",Long.class,Integer.toString(base),Integer.toString(base+1))).isEqualTo(2);
    }
    // Test batch boundary: durable admission, actual source and master mutations +
    // terminal success in one transaction. Never mix with the W3 command candidate.
    Result run(Source source,int base,MockMultipartFile file,UUID id,Fault fault,Map<String,List<String>> before){
        String digest=digest(source,file);
        Result prior=tx().execute(t->{
            access.requireCurrentWrite("record:edit");
            int n=db.update("INSERT INTO app.mrr_test_import_batch VALUES (?,?,?,?,'IN_PROGRESS') ON CONFLICT DO NOTHING",id,actor,source.name(),digest);
            if(n==1){
                db.update("INSERT INTO app.mrr_test_import_event VALUES (?,'INTENT','ADMITTED')",id);
                return null;
            }
            var row=db.queryForMap("SELECT actor_id,source,digest,state FROM app.mrr_test_import_batch WHERE operation_id=?",id);
            if(!Objects.equals(row.get("actor_id"),actor)||!source.name().equals(row.get("source"))||!digest.equals(row.get("digest")))
                return new Result("IDEMPOTENCY_CONFLICT",true);
            return new Result((String)row.get("state"),true);
        });
        if(prior!=null)return prior;
        try{
            return tx().execute(t->{
                assertThat(db.queryForObject("SELECT state FROM app.mrr_test_import_batch WHERE operation_id=? FOR NO KEY UPDATE",String.class,id)).isEqualTo("IN_PROGRESS");
                if(source==Source.PATIENT){
                    // Independent synthetic authority fixture, not inference from patient import.
                    // Patient's formal archive_id remains NULL as required by the production contract.
                    access.requireCurrentWrite("record:edit");
                    for(int i=base;i<base+2;i++){
                        String key=Integer.toString(i);
                        db.update("INSERT INTO app.mr_archive(bah,sjh) VALUES (?,?)",key,key);
                    }
                }
                assertThat(actual(source,file,false)).isEqualTo(new ImportResult(true,2));
                assertNewRows(source,base);
                assertInvisible(id,before);
                finish(id,"COMMITTED");
                assertInvisible(id,before);
                return new Result("COMMITTED",false);
            });
        }catch(DataAccessException ex){
            // Only a known, injected SQL failure with a completed rollback may be finalized here.
            assertThat(fault).isNotEqualTo(Fault.NONE);
            assertThat(ex.getMostSpecificCause()).isInstanceOfSatisfying(SQLException.class,e->{
                assertThat(e.getSQLState()).isEqualTo(fault==Fault.SOURCE?"P0001":"23514");
                assertThat(e.getMessage()).contains(fault==Fault.SOURCE?"synthetic_second_row_after_first":"ck_test_import_outcome");
            });
            assertThat(snapshot()).isEqualTo(before);
            assertThat(db.queryForList("SELECT phase FROM app.mrr_test_import_event WHERE operation_id=?",String.class,id)).containsExactly("INTENT");
            tx().executeWithoutResult(t->finish(id,"REJECTED"));
            return new Result("REJECTED",false);
        }
    }
    void sourceFault(Source source,int base){
        // AFTER INSERT sees the first actual source row before injecting a second-row failure.
        db.execute("""
            CREATE FUNCTION app.mrr_test_import_partial() RETURNS trigger LANGUAGE plpgsql AS $f$
            BEGIN
              IF app.numeric_code_key(NEW.bah)='%d' THEN
                IF NOT EXISTS(SELECT 1 FROM app.%s WHERE app.numeric_code_key(bah)='%d') THEN
                  RAISE EXCEPTION 'fixture_first_row_missing';
                END IF;
                RAISE EXCEPTION 'synthetic_second_row_after_first' USING ERRCODE='P0001';
              END IF;
              RETURN NEW;
            END $f$
            """.formatted(base+1,source.table,base));
        db.execute("CREATE TRIGGER zz_test_import_partial AFTER INSERT ON app."+source.table+" FOR EACH ROW EXECUTE FUNCTION app.mrr_test_import_partial()");
    }
    @ParameterizedTest
    @EnumSource(value=Source.class, names={"SCAN","BOX"})
    void changedMasterIdentityAbortsBeforeSourceWrites(Source source) {
        var input=file(source,FIRST,"drift");
        assertThat(actual(source,input,true).valid()).isTrue();
        db.execute("""
                CREATE FUNCTION app.mrr_test_import_partial() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.bah='7654101' THEN NEW.bah := '7654999'; END IF;
                    RETURN NEW;
                END $$;
                """);
        db.execute("CREATE TRIGGER zz_test_import_partial BEFORE INSERT ON app.mr_archive " +
                "FOR EACH ROW EXECUTE FUNCTION app.mrr_test_import_partial()");
        var before=snapshot();
        assertThatThrownBy(() -> actual(source,input,false))
                .isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class,
                        error -> assertThat(error.getCode()).isEqualTo(409))
                .hasMessageContaining("主档编号或归属已变化");
        assertThat(snapshot()).isEqualTo(before);
        db.execute("DROP TRIGGER zz_test_import_partial ON app.mr_archive");
        assertThat(actual(source,input,false).valid()).isTrue();
        assertThat(count(source.table)).isEqualTo(2);
        assertThat(count("mr_archive")).isEqualTo(2);
    }

    @ParameterizedTest
    @EnumSource(value=Source.class, names={"SCAN","BOX","STATISTICS"})
    void silentPartialWriteRollsBackAndCanBeRetried(Source source) {
        var input=file(source,FIRST,"skipped");
        assertThat(actual(source,input,true).valid()).isTrue();
        db.execute("""
                CREATE FUNCTION app.mrr_test_import_partial() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.bah='7654101' THEN RETURN NULL; END IF;
                    RETURN NEW;
                END $$;
                """);
        db.execute("CREATE TRIGGER zz_test_import_partial BEFORE INSERT ON app."+source.table+
                " FOR EACH ROW EXECUTE FUNCTION app.mrr_test_import_partial()");
        var before=snapshot();
        assertThatThrownBy(() -> actual(source,input,false))
                .isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class,
                        error -> assertThat(error.getCode()).isEqualTo(409));
        assertThat(snapshot()).isEqualTo(before);
        db.execute("DROP TRIGGER zz_test_import_partial ON app."+source.table);
        assertThat(actual(source,input,false).valid()).isTrue();
        assertThat(actual(source,input,false).valid()).isTrue();
        assertThat(count(source.table)).isEqualTo(2);
        assertThat(count("mr_archive")).isEqualTo(2);
    }

    @ParameterizedTest
    @EnumSource(Source.class)
    void realImportBatchAtomicity(Source source){
        var empty=snapshot();
        var first=file(source,FIRST,"synthetic-A");
        assertThat(actual(source,first,true)).isEqualTo(new ImportResult(true,2));
        assertThat(snapshot()).isEqualTo(empty);
        if(source==Source.PATIENT){
            tx().executeWithoutResult(t->{
                assertThat(actual(source,first,false)).isEqualTo(new ImportResult(true,2));
                assertThat(count("mr_patient")).isEqualTo(2);
                assertThat(count("mr_archive")).isZero();
                assertThat(db.queryForObject("SELECT count(*) FROM app.mr_patient WHERE archive_id IS NOT NULL",Long.class)).isZero();
                t.setRollbackOnly();
            });
            assertThat(snapshot()).isEqualTo(empty);
            invocations.set(0);
        }
        UUID success=UUID.randomUUID();
        assertThat(run(source,FIRST,first,success,Fault.NONE,empty)).isEqualTo(new Result("COMMITTED",false));
        paired(success,"COMMITTED");assertNewRows(source,FIRST);
        var committed=snapshot();
        for(String table:TABLES)assertThat(committed.get(table)).hasSize(table.equals(source.table)||table.equals("mr_archive")?2:0);
        clearInvocations(caches);
        assertThat(run(source,FIRST,first,success,Fault.NONE,committed)).isEqualTo(new Result("COMMITTED",true));
        assertThat(run(source,FIRST,file(source,FIRST,"synthetic-changed"),success,Fault.NONE,committed)).isEqualTo(new Result("IDEMPOTENCY_CONFLICT",true));
        assertThat(snapshot()).isEqualTo(committed);
        assertThat(invocations.get()).isEqualTo(1);
        var second=file(source,SECOND,"synthetic-B");
        UUID partial=UUID.randomUUID();
        sourceFault(source,SECOND);
        try{assertThat(run(source,SECOND,second,partial,Fault.SOURCE,committed)).isEqualTo(new Result("REJECTED",false));}
        finally{
            db.execute("DROP TRIGGER zz_test_import_partial ON app."+source.table);
            db.execute("DROP FUNCTION app.mrr_test_import_partial()");
        }
        paired(partial,"REJECTED");
        assertThat(snapshot()).isEqualTo(committed);
        assertThat(run(source,SECOND,second,partial,Fault.NONE,committed)).isEqualTo(new Result("REJECTED",true));
        UUID audit=UUID.randomUUID();
        db.execute("ALTER TABLE app.mrr_test_import_event ADD CONSTRAINT ck_test_import_outcome CHECK(observation<>'COMMITTED') NOT VALID");
        try{assertThat(run(source,SECOND,second,audit,Fault.AUDIT,committed)).isEqualTo(new Result("REJECTED",false));}
        finally{db.execute("ALTER TABLE app.mrr_test_import_event DROP CONSTRAINT ck_test_import_outcome");}
        paired(audit,"REJECTED");
        assertThat(run(source,SECOND,second,audit,Fault.NONE,committed)).isEqualTo(new Result("REJECTED",true));
        assertThat(snapshot()).isEqualTo(committed);
        assertThat(invocations.get()).isEqualTo(3);
        verifyNoInteractions(caches);
        assertThat(count("mrr_test_import_batch")).isEqualTo(3);
        assertThat(count("mrr_test_import_event")).isEqualTo(6);
        System.out.printf("W3_IMPORT_ATOMIC source=%s commit=1 source_rows=2 masters=2 rollback_partial=1 rollback_audit=1 replay=3 conflict=1 pairs=3 events=6 actual_calls=3 cache_rollback=0 patient_native_no_master=%d%n",source,source==Source.PATIENT?1:0);
    }
}
