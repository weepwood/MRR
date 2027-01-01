package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.dto.resp.DataExchangeImportResult;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.StatisticsDataExchangeService;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import com.weepwood.imgapi.utils.AuthContext;
import org.junit.jupiter.api.*;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Frozen source-only candidate, transactional DDL on disposable PG only. */
@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({MedicalAccess.class,TabularImportFileReader.class,StatisticsDataExchangeService.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveStatisticsDecouplingExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager manager;
    @Autowired StatisticsDataExchangeService statistics;
    @MockitoBean CacheManager caches;
    static final List<String> TABLES=List.of("mr_statistics","mr_scan","mr_archive_box_record","mr_patient","mr_archive");
    static final List<String> MASTER_COLUMNS=List.of("id","bah","sjh","created_at","updated_at","source_statistics_id",
        "patient_id","patient_name","inpatient_department","device_id","operator_no","archive_type","archive_date","discharge_date","page_count");
    long actor;
    boolean guarded;
    String legacyTrigger;
    @BeforeEach void setup(){
        assertThat(Boolean.getBoolean("mrr.test.w4.statistics.synthetic")).isTrue();
        assertThat(db.queryForObject("SHOW data_directory",String.class)).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(db.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        for(String table:TABLES)assertThat(count(table)).as(table).isZero();
        guarded=true;
        assertThat(db.queryForList("SELECT column_name FROM information_schema.columns WHERE table_schema='app' AND table_name='mr_archive'",String.class))
            .containsExactlyInAnyOrderElementsOf(MASTER_COLUMNS);
        legacyTrigger=db.queryForObject("SELECT pg_get_triggerdef(oid) FROM pg_trigger WHERE tgrelid='app.mr_statistics'::regclass AND tgname='trg_mr_statistics_sync_archive'",String.class);
        assertThat(legacyTrigger).contains("sync_archive_from_statistics");
        actor=db.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!','ADMIN','active',false) RETURNING id",Long.class,"synthetic-w4-stat-"+UUID.randomUUID());
        var session=new AuthSession();session.setId(actor);AuthContext.setCurrentUser(session);
        assertThat(AopUtils.isAopProxy(statistics)).isTrue();
    }
    @AfterEach void cleanup(){
        AuthContext.clear();if(!guarded)return;
        assertThat(db.queryForObject("SELECT pg_get_triggerdef(oid) FROM pg_trigger WHERE tgrelid='app.mr_statistics'::regclass AND tgname='trg_mr_statistics_sync_archive'",String.class)).isEqualTo(legacyTrigger);
        assertThat(db.queryForObject("SELECT count(*) FROM pg_trigger WHERE tgname='trg_mrr_test_statistics_source_only'",Long.class)).isZero();
        for(String t:TABLES)db.update("DELETE FROM app."+t);
        db.update("DELETE FROM app.mr_auth_user WHERE id=?",actor);
    }
    long count(String table){return db.queryForObject("SELECT count(*) FROM app."+table,Long.class);}
    TransactionTemplate tx(){var t=new TransactionTemplate(manager);t.setTimeout(20);return t;}
    void activate(){
        try{db.execute(new ClassPathResource("contracts/w4-statistics-source-only.sql").getContentAsString(StandardCharsets.UTF_8));}
        catch(IOException e){throw new UncheckedIOException(e);}
    }
    void restore(){
        db.execute("DROP TRIGGER trg_mrr_test_statistics_source_only ON app.mr_statistics");
        db.execute("DROP FUNCTION app.mrr_test_statistics_source_only()");
        db.execute(legacyTrigger);
    }
    List<String> full(String table){
        return db.queryForList("SELECT to_jsonb(t)::text FROM app."+table+" t ORDER BY id",String.class);
    }
    List<String> sourceProjection(){
        return db.queryForList("SELECT (to_jsonb(t)-'id'-'archive_id')::text FROM app.mr_statistics t ORDER BY bah,sjh",String.class);
    }
    Map<String,List<String>> protectedRows(){
        var result=new TreeMap<String,List<String>>();
        for(String table:TABLES)if(!table.equals("mr_statistics"))result.put(table,full(table));
        return result;
    }
    long master(String bah,String sjh){
        return db.queryForObject("""
            INSERT INTO app.mr_archive(bah,sjh,patient_id,patient_name,inpatient_department,device_id,
              operator_no,archive_type,archive_date,discharge_date,page_count)
            VALUES (?,?,'old-id','old-name','old-dept','old-device','old-operator','old-type',
              DATE '2025-01-01',DATE '2025-01-02',5) RETURNING id
            """,Long.class,bah,sjh);
    }
    void peers(long id,String bah,String sjh){
        db.update("INSERT INTO app.mr_scan(archive_id,bah,sjh,uploadflag) VALUES (?,?,?,1)",id,bah,sjh);
        db.update("INSERT INTO app.mr_archive_box_record(archive_id,bah,sjh,box_no) VALUES (?,?,?,'synthetic-w4-stat')",id,bah,sjh);
        db.update("INSERT INTO app.mr_patient(archive_id,bah,sjh,name) VALUES (?,?,?,'synthetic-w4-stat')",id,bah,sjh);
    }
    MockMultipartFile file(String... rows){
        String csv=String.join(",",StatisticsDataExchangeService.TEMPLATE_HEADERS)+"\n"+String.join("\n",rows)+"\n";
        return new MockMultipartFile("file","synthetic.csv","text/csv",csv.getBytes(StandardCharsets.UTF_8));
    }
    String row(String bah,String sjh,String label){
        return bah+",dev-"+label+",op-"+label+",2026-01-01,type-"+label+",12,"+sjh+",name-"+label+",dept-"+label+",id-"+label+",2026-01-02";
    }
    DataExchangeImportResult actual(MockMultipartFile input,boolean dry){
        try{return statistics.importStatistics(input,dry);}
        catch(IOException e){throw new UncheckedIOException(e);}
    }
    void rejected(TransactionStatus t,String state,String sql,Object... args){
        var save=t.createSavepoint();
        try{
            assertThatThrownBy(()->db.update(sql,args)).isInstanceOfSatisfying(DataAccessException.class,e->
                assertThat(e.getMostSpecificCause()).isInstanceOfSatisfying(SQLException.class,x->assertThat(x.getSQLState()).isEqualTo(state)));
        }finally{t.rollbackToSavepoint(save);t.releaseSavepoint(save);}
    }

    @Test void actualImportOldShadowVsSourceOnlyCommit(){
        long id=master("10300001","7900001");peers(id,"10300001","7900001");
        var before=protectedRows();
        var input=file(row("10300001","7900001","new"),row("10300002","7900002","new"));
        tx().executeWithoutResult(t->{
            assertThat(actual(input,true).canImport()).isTrue();
            assertThat(protectedRows()).isEqualTo(before);
            var save=t.createSavepoint();
            var legacy=actual(input,false);
            assertThat(legacy.canImport()).isTrue();assertThat(legacy.insertedRows()).isEqualTo(2);
            assertThat(count("mr_archive")).isEqualTo(2);
            assertThat(db.queryForObject("SELECT count(*) FROM app.mr_statistics WHERE archive_id IS NOT NULL",Long.class)).isEqualTo(2);
            var legacySource=sourceProjection();
            var changed=db.queryForMap("SELECT patient_id,patient_name,inpatient_department,device_id,operator_no,archive_type,archive_date::text AS archive_date,discharge_date::text AS discharge_date,page_count FROM app.mr_archive WHERE id=?",id);
            assertThat(changed).containsExactlyInAnyOrderEntriesOf(Map.of(
                "patient_id","id-new","patient_name","name-new","inpatient_department","dept-new","device_id","dev-new",
                "operator_no","op-new","archive_type","type-new","archive_date","2026-01-01","discharge_date","2026-01-02","page_count",12));
            t.rollbackToSavepoint(save);t.releaseSavepoint(save);
            assertThat(count("mr_statistics")).isZero();
            assertThat(protectedRows()).isEqualTo(before);
            activate();
            var candidate=actual(input,false);
            assertThat(candidate).isEqualTo(legacy);
            assertThat(sourceProjection()).isEqualTo(legacySource);
            assertThat(db.queryForObject("SELECT count(*) FROM app.mr_statistics WHERE archive_id IS NULL",Long.class)).isEqualTo(2);
            assertThat(protectedRows()).isEqualTo(before);
            // M1/M2 is a review-only observation; no candidate FK assignment.
            var states=db.queryForList("SELECT resolution_state,proposal_state FROM app.archive_source_reconciliation_v1('STATISTICS',0,2147483647,10)");
            assertThat(states).containsExactlyInAnyOrder(
                Map.of("resolution_state","UNIQUE_MATCH","proposal_state","LINK_CANDIDATE"),
                Map.of("resolution_state","NO_MATCH","proposal_state","MASTER_CANDIDATE_REVIEW"));
            restore(); // restore isolated trigger before committing source-only result
        });
        assertThat(count("mr_statistics")).isEqualTo(2);
        assertThat(protectedRows()).isEqualTo(before);
        System.out.println("W4_STATS_INSERT legacy_links=2 legacy_new_master=1 legacy_projection_changes=9 candidate_source_rows=2 candidate_links=0 master_changes=0 review_candidates=2");
    }

    @Test void linkedUpdateReplayAndNullFieldsDoNotMixMasterProjection(){
        long id=master("10300003","7900003");
        db.update("INSERT INTO app.mr_statistics(archive_id,bah,sjh,patientname,inpatientdepartment,pages) VALUES (?,?,?,'old-name','old-dept',5)",id,"10300003","7900003");
        peers(id,"10300003","7900003");
        var before=protectedRows();
        var sourceId=db.queryForObject("SELECT id FROM app.mr_statistics",Integer.class);
        var input=file("10300003,dev-new,op-new,2026-01-01,type-new,12,7900003,name-new,,id-new,2026-01-02");
        tx().executeWithoutResult(t->{
            var save=t.createSavepoint();
            var legacy=actual(input,false);
            assertThat(legacy.updatedRows()).isEqualTo(1);
            assertThat(db.queryForMap("SELECT patient_name,inpatient_department FROM app.mr_archive WHERE id=?",id))
                .containsEntry("patient_name","name-new").containsEntry("inpatient_department","old-dept");
            var legacySource=sourceProjection();
            t.rollbackToSavepoint(save);t.releaseSavepoint(save);
            activate();
            for(int i=0;i<2;i++){
                assertThat(actual(input,false)).isEqualTo(legacy);
                assertThat(sourceProjection()).isEqualTo(legacySource);
                assertThat(db.queryForMap("SELECT id,archive_id,inpatientdepartment FROM app.mr_statistics"))
                    .containsEntry("id",sourceId).containsEntry("archive_id",id).containsEntry("inpatientdepartment",null);
                assertThat(protectedRows()).isEqualTo(before);
            }
            restore();
        });
        assertThat(protectedRows()).isEqualTo(before);
        assertThat(count("mr_statistics")).isEqualTo(1);
        System.out.println("W4_STATS_UPDATE update=1 replay=1 stable_id_fk=1 legacy_mixed_projection=1 candidate_master_changes=0");
    }

    @Test void oldExplicitFkOverwriteVersusCandidateRejectionAndAnchorFence(){
        tx().executeWithoutResult(t->{
            long id=master("10300004","7900004");
            long other=master("10300005","7900005");
            peers(id,"10300004","7900004");
            int source=db.queryForObject("INSERT INTO app.mr_statistics(archive_id,bah,sjh,pages) VALUES (?,?,?,5) RETURNING id",Integer.class,id,"10300004","7900004");
            // Legacy anchor even if linked source was later detached, freeze it as well.
            db.update("UPDATE app.mr_archive SET source_statistics_id=? WHERE id=?",source,id);
            var before=protectedRows();
            var beforeSource=full("mr_statistics");
            var save=t.createSavepoint();
            assertThat(db.update("UPDATE app.mr_statistics SET bah='10300006',sjh='7900006',pages=20 WHERE id=?",source)).isEqualTo(1);
            assertThat(db.queryForMap("SELECT bah,sjh,page_count FROM app.mr_archive WHERE id=?",id))
                .containsEntry("bah","10300006").containsEntry("sjh","7900006").containsEntry("page_count",20);
            assertThat(db.queryForObject("SELECT count(*) FROM app.mr_scan WHERE archive_id=? AND bah='10300004'",Long.class,id)).isEqualTo(1);
            t.rollbackToSavepoint(save);t.releaseSavepoint(save);
            activate();
            rejected(t,"23514","UPDATE app.mr_statistics SET bah='10300006' WHERE id=?",source);
            rejected(t,"23514","UPDATE app.mr_statistics SET sjh='7900006' WHERE id=?",source);
            rejected(t,"23514","UPDATE app.mr_statistics SET archive_id=? WHERE id=?",other,source);
            rejected(t,"23514","UPDATE app.mr_statistics SET archive_id=NULL WHERE id=?",source);
            rejected(t,"23514","UPDATE app.mr_statistics SET id=id+1000 WHERE id=?",source);
            rejected(t,"23514","INSERT INTO app.mr_statistics(archive_id,bah,sjh) VALUES (?,?,?)",other,"10300005","7900005");
            rejected(t,"23514","DELETE FROM app.mr_statistics WHERE id=?",source);
            assertThat(full("mr_statistics")).isEqualTo(beforeSource);
            assertThat(protectedRows()).isEqualTo(before);
            int unlinked=db.queryForObject("INSERT INTO app.mr_statistics(bah,sjh) VALUES ('00123',NULL) RETURNING id",Integer.class);
            assertThat(db.queryForMap("SELECT bah,sjh,archive_id FROM app.mr_statistics WHERE id=?",unlinked))
                .containsEntry("bah","00123").containsEntry("sjh",null).containsEntry("archive_id",null);
            rejected(t,"23514","UPDATE app.mr_statistics SET bah='123' WHERE id=?",unlinked);
            rejected(t,"23514","DELETE FROM app.mr_statistics WHERE id=?",unlinked);
            assertThat(protectedRows()).isEqualTo(before);
            t.setRollbackOnly();
        });
        System.out.println("W4_STATS_FENCE legacy_identity_overwrite=2 legacy_peer_stale=1 candidate_rejected=9 master_changes=0 raw_preserved=1");
    }

    @Test void leastPrivilegeSourceWriterCannotTouchMasterOrOtherSources(){
        tx().executeWithoutResult(t->{
            long id=master("10300006","7900006");peers(id,"10300006","7900006");
            var before=protectedRows();
            activate();
            db.execute("CREATE ROLE mrr_test_w4_stats_writer NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT");
            db.execute("GRANT USAGE ON SCHEMA app TO mrr_test_w4_stats_writer");
            db.execute("GRANT SELECT ON app.mr_statistics TO mrr_test_w4_stats_writer");
            db.execute("GRANT INSERT(bah,sjh,cid,openerno,date,type,pages,patientname,inpatientdepartment,patientid,dischargedate), UPDATE(bah,sjh,cid,openerno,date,type,pages,patientname,inpatientdepartment,patientid,dischargedate) ON app.mr_statistics TO mrr_test_w4_stats_writer");
            db.execute("SET LOCAL ROLE mrr_test_w4_stats_writer");
            assertThat(db.queryForObject("SELECT current_user",String.class)).isEqualTo("mrr_test_w4_stats_writer");
            assertThat(db.update("INSERT INTO app.mr_statistics(bah,sjh,pages) VALUES ('10300006','7900006',5)")).isEqualTo(1);
            assertThat(db.update("UPDATE app.mr_statistics SET pages=6 WHERE bah='10300006'")).isEqualTo(1);
            rejected(t,"42501","UPDATE app.mr_archive SET bah='10300007'");
            rejected(t,"42501","UPDATE app.mr_archive SET patient_name='synthetic-denied'");
            rejected(t,"42501","INSERT INTO app.mr_archive(bah,sjh) VALUES ('10300007','7900007')");
            rejected(t,"42501","DELETE FROM app.mr_archive");
            rejected(t,"42501","UPDATE app.mr_patient SET name='synthetic-denied'");
            rejected(t,"42501","UPDATE app.mr_scan SET bah='10300007'");
            rejected(t,"42501","UPDATE app.mr_archive_box_record SET box_no='synthetic-denied'");
            rejected(t,"42501","UPDATE app.mr_statistics SET archive_id=?",id);
            rejected(t,"42501","INSERT INTO app.mr_statistics(id,bah) VALUES (123,'123')");
            rejected(t,"42501","DELETE FROM app.mr_statistics");
            rejected(t,"42501","TRUNCATE app.mr_statistics");
            rejected(t,"42501","ALTER TABLE app.mr_statistics DISABLE TRIGGER trg_mrr_test_statistics_source_only");
            rejected(t,"23514","UPDATE app.mr_statistics SET sjh='7900007'");
            db.execute("RESET ROLE");
            assertThat(protectedRows()).isEqualTo(before);
            assertThat(db.queryForMap("SELECT pages,archive_id FROM app.mr_statistics")).containsEntry("pages",6).containsEntry("archive_id",null);
            t.setRollbackOnly();
        });
        System.out.println("W4_STATS_ROLE allowed_source=2 privilege_denied=12 identity_denied=1 master_changes=0");
    }

    @Test void actualImportIdentityChangeRejectsWholeBatch(){
        long id=master("10300008","7900008");
        db.update("INSERT INTO app.mr_statistics(archive_id,bah,sjh,pages) VALUES (?,?,?,5)",id,"10300008","7900008");
        var before=protectedRows();var source=full("mr_statistics");
        var input=file(row("10300009","7900008","changed"),row("10300010","7900010","new"));
        tx().executeWithoutResult(t->{
            activate();
            assertThat(actual(input,true).canImport()).isFalse();
            assertThat(actual(input,false).canImport()).isFalse();
            // Exercise the trigger independently even though the importer now rejects the file first.
            rejected(t,"23514","UPDATE app.mr_statistics SET bah='10300009' WHERE archive_id=?",id);
            restore();
        });
        assertThat(protectedRows()).isEqualTo(before);assertThat(full("mr_statistics")).isEqualTo(source);
        verifyNoInteractions(caches);
        System.out.println("W4_STATS_BATCH rejected=1 input_rows=2 residual=0");
    }
    @Test void missingShelfOldAnchorVsUnlinkedSourceOnlyReplay(){
        var input=file(row("0012345","","short"));
        tx().executeWithoutResult(t->{
            var save=t.createSavepoint();
            var legacy=actual(input,false);
            assertThat(legacy.canImport()).isTrue();assertThat(legacy.insertedRows()).isEqualTo(1);
            assertThat(db.queryForObject("""
                SELECT count(*) FROM app.mr_statistics s JOIN app.mr_archive a
                  ON a.id=s.archive_id AND a.source_statistics_id=s.id
                WHERE s.sjh IS NULL AND a.sjh IS NULL
                """,Long.class)).isEqualTo(1);
            var projection=sourceProjection();
            t.rollbackToSavepoint(save);t.releaseSavepoint(save);
            activate();
            assertThat(actual(input,false)).isEqualTo(legacy);
            assertThat(sourceProjection()).isEqualTo(projection);
            assertThat(db.queryForMap("SELECT bah,sjh,archive_id FROM app.mr_statistics"))
                .containsEntry("bah","0012345").containsEntry("sjh",null).containsEntry("archive_id",null);
            var replay=actual(input,false);
            assertThat(replay.canImport()).isTrue();assertThat(replay.insertedRows()).isZero();
            assertThat(replay.duplicateRows()).isEqualTo(1);
            assertThat(count("mr_statistics")).isEqualTo(1);
            assertThat(count("mr_archive")).isZero();
            restore();
        });
        assertThat(count("mr_statistics")).isEqualTo(1);
        assertThat(count("mr_archive")).isZero();
        System.out.println("W4_STATS_ANCHOR legacy_anchor=1 candidate_source=1 candidate_master=0 replay_duplicate=1");
    }

}
