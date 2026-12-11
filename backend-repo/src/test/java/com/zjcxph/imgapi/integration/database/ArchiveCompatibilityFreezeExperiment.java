package com.zjcxph.imgapi.integration.database;

import com.zjcxph.imgapi.common.AuthSession;
import com.zjcxph.imgapi.dto.resp.ArchiveReadSummaryV1;
import com.zjcxph.imgapi.entity.ArchiveRecord;
import com.zjcxph.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.zjcxph.imgapi.repository.*;
import com.zjcxph.imgapi.security.MedicalAccess;
import com.zjcxph.imgapi.service.*;
import com.zjcxph.imgapi.service.impl.ArchiveRecordServiceImpl;
import com.zjcxph.imgapi.service.impl.SearchServiceImpl;
import com.zjcxph.imgapi.utils.AuthContext;
import org.junit.jupiter.api.*;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.json.JsonMapper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@MybatisTest(properties="mybatis.configuration.map-underscore-to-camel-case=true")
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({MedicalAccess.class,ArchiveRecordServiceImpl.class,DataRelationRepository.class,
    ArchiveReadAssemblyService.class,ArchiveIdentityObservationRepository.class,ArchiveReadObservationRepository.class,
    SearchServiceImpl.class,ArchiveReconciliationService.class,DataExchangeExportService.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveCompatibilityFreezeExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate db;
    @Autowired ArchiveRecordServiceImpl legacy;
    @Autowired DataRelationRepository relations;
    @Autowired ArchiveReadAssemblyService assembler;
    @Autowired ArchiveReconciliationService reconciliation;
    @Autowired DataExchangeExportService exports;
    static final List<String> TABLES=List.of("mr_statistics","mr_scan","mr_archive_box_record","mr_patient","mr_archive");
    static final List<String> HEADERS=List.of("id","sjh","bah","patient_id","patient_name","inpatient_department","device_id","operator_no","archive_date","discharge_date","archive_type","page_count","source_statistics_id");
    static final String BAH="10350001",SJH="7950001";
    long actor,master;int source;boolean guarded,activated;
    String trigger;
    @BeforeEach void setup(){
        assertThat(Boolean.getBoolean("mrr.test.w6.compatibility.synthetic")).isTrue();
        assertThat(db.queryForObject("SHOW data_directory",String.class)).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(db.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        for(String table:TABLES)assertThat(count(table)).isZero();
        guarded=true;
        trigger=db.queryForObject("SELECT pg_get_triggerdef(oid) FROM pg_trigger WHERE tgrelid='app.mr_statistics'::regclass AND tgname='trg_mr_statistics_sync_archive'",String.class);
        actor=db.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!','ADMIN','active',false) RETURNING id",Long.class,"synthetic-w6-"+UUID.randomUUID());
        var a=new AuthSession();a.setId(actor);AuthContext.setCurrentUser(a);
        master=db.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES (?,?) RETURNING id",Long.class,BAH,SJH);
        source=db.queryForObject("""
            INSERT INTO app.mr_statistics(archive_id,bah,sjh,patientid,patientname,inpatientdepartment,cid,openerno,type,date,dischargedate,pages)
            VALUES (?,?,?,'old-id','old-name','old-dept','old-device','old-op','old-type','2025-01-01','2025-01-02',5) RETURNING id
            """,Integer.class,master,BAH,SJH);
        db.update("UPDATE app.mr_archive SET source_statistics_id=? WHERE id=?",source,master);
        db.update("INSERT INTO app.mr_scan(archive_id,bah,sjh,uploadflag,pages) SELECT ?,?,?,f,p FROM (VALUES (1,1),(1,2),(0,9)) AS v(f,p)",master,BAH,SJH);
        db.update("INSERT INTO app.mr_patient(archive_id,bah,sjh,name,department) VALUES (?,?,?,'patient-fact','patient-dept')",master,BAH,SJH);
        db.update("INSERT INTO app.mr_archive_box_record(archive_id,bah,sjh,box_no) VALUES (?,?,?,'synthetic')",master,BAH,SJH);
    }
    @AfterEach void cleanup(){
        AuthContext.clear();if(!guarded)return;
        if(activated){
            db.execute("DROP TRIGGER trg_mrr_test_statistics_source_only ON app.mr_statistics");
            db.execute("DROP FUNCTION app.mrr_test_statistics_source_only()");
            db.execute(trigger);
        }
        assertThat(db.queryForObject("SELECT pg_get_triggerdef(oid) FROM pg_trigger WHERE tgrelid='app.mr_statistics'::regclass AND tgname='trg_mr_statistics_sync_archive'",String.class)).isEqualTo(trigger);
        for(String t:TABLES)db.update("DELETE FROM app."+t);
        if(actor>0)db.update("DELETE FROM app.mr_auth_user WHERE id=?",actor);
    }
    long count(String t){return db.queryForObject("SELECT count(*) FROM app."+t,Long.class);}
    void freeze() throws IOException{
        db.execute(new ClassPathResource("contracts/w4-statistics-source-only.sql").getContentAsString(StandardCharsets.UTF_8));
        activated=true;
        assertThat(db.queryForObject("SELECT count(*) FROM pg_trigger WHERE tgrelid='app.mr_statistics'::regclass AND tgname='trg_mr_statistics_sync_archive'",Long.class)).isZero();
    }
    String csv(String keyword,String patientId,String type,String start,String end) throws IOException{
        var out=new StringWriter();exports.exportArchives(keyword,BAH,SJH,patientId,type,start,end,HEADERS,out);return out.toString();
    }
    String sourceCsv() throws IOException{
        var out=new StringWriter();exports.exportStatistics(null,BAH,SJH,null,null,null,out);return out.toString();
    }
    Map<String,List<String>> protectedFacts(){
        var m=new TreeMap<String,List<String>>();
        for(String table:TABLES)if(!table.equals("mr_statistics"))m.put(table,db.queryForList("SELECT to_jsonb(s)::text FROM app."+table+" s ORDER BY id",String.class));
        return m;
    }
    record OldReads(ArchiveRecord byId,ArchiveRecord byCode,Map<String,Object> detail,List<Map<String,Object>> byArchive,List<Map<String,Object>> byBah,List<Map<String,Object>> bySjh,String csv){}
    OldReads old() throws IOException{
        return new OldReads(legacy.findById(master),legacy.findByCode(BAH,SJH),relations.findArchive(master),relations.searchByArchiveId(master),
            relations.searchByCode("bah",BAH,50),relations.searchByCode("sjh",SJH,50),csv(null,null,null,null,null));
    }
    String candidate(long id){
        return db.queryForObject("SELECT selection_state FROM app.archive_statistics_candidate_v1(?)",String.class,id);
    }
    Map<String,String> differences(int id){
        var rows=db.queryForList("""
            SELECT key,value FROM app.archive_source_reconciliation_v1('STATISTICS',0,2147483647,100) r
            CROSS JOIN LATERAL jsonb_each_text(r.candidate_field_states) f WHERE r.source_id=?
            """,id);
        var m=new TreeMap<String,String>();for(var r:rows)m.put((String)r.get("key"),(String)r.get("value"));return m;
    }
    @Test void nineFrozenColumnsRemainLegacyWhileSourcesAndFiltersDiverge() throws Exception{
        var before=old();var protectedBefore=protectedFacts();
        var scansBefore=legacy.findScans(master);assertThat(scansBefore).hasSize(2);
        assertThat(before.byId()).isEqualTo(before.byCode());
        assertThat(before.byId().getPageCount()).isEqualTo(5);
        assertThat(before.byId().getScanCount()).isEqualTo(2);
        assertThat(before.byId().getScanPageCount()).isEqualTo(3);
        assertThat(before.byId().getSourceStatisticsId()).isEqualTo(source);
        assertThat(differences(source).values()).hasSize(9).containsOnly("MATCH");
        assertThat(candidate(master)).isEqualTo("SINGLE_SOURCE_CANDIDATE");
        String summaryBefore=JsonMapper.builder().build().writeValueAsString(ArchiveReadSummaryV1.project(assembler.observe(master),ArchiveReadSummaryV1.Scope.RELATION_STATUS));
        freeze();
        assertThat(db.update("""
            UPDATE app.mr_statistics SET patientid='new-id',patientname='new-name',inpatientdepartment='new-dept',
            cid='new-device',openerno='new-op',type='new-type',date='2026-01-01',dischargedate='2026-01-02',pages=12 WHERE id=?
            """,source)).isEqualTo(1);
        assertThat(old()).isEqualTo(before);assertThat(protectedFacts()).isEqualTo(protectedBefore);
        assertThat(legacy.findScans(master)).isEqualTo(scansBefore);
        assertThat(differences(source).values()).hasSize(9).containsOnly("DIFFERENT");
        var actual=relations.relatedStatistics(master,BAH,SJH);
        assertThat(actual).hasSize(1);
        assertThat(actual.getFirst()).containsEntry("relationMode","ARCHIVE_ID").containsEntry("patientName","new-name").containsEntry("department","new-dept").containsEntry("pages",12);
        assertThat(sourceCsv()).contains("new-name","new-dept","new-device","new-op","new-type","2026-01-01","2026-01-02","new-id",",12,").doesNotContain("old-name");
        assertThat(reconciliation.support(master)).containsEntry("support_state","NO_SINGLE_SOURCE_SUPPORT_OBSERVED");
        assertThat(candidate(master)).isEqualTo("SINGLE_SOURCE_CANDIDATE");
        String summaryAfter=JsonMapper.builder().build().writeValueAsString(ArchiveReadSummaryV1.project(assembler.observe(master),ArchiveReadSummaryV1.Scope.RELATION_STATUS));
        assertThat(summaryAfter).isEqualTo(summaryBefore).doesNotContain("old-name","new-name","patient-fact");
        assertThat(csv("old-name",null,null,null,null)).isEqualTo(before.csv());
        assertThat(csv(null,"old-id",null,null,null)).isEqualTo(before.csv());
        assertThat(csv(null,null,"old-type",null,null)).isEqualTo(before.csv());
        assertThat(csv(null,null,null,"2025-01-01","2025-01-01")).isEqualTo(before.csv());
        for(String noMatch:List.of(csv("new-name",null,null,null,null),csv(null,"new-id",null,null,null),
                csv(null,null,"new-type",null,null),csv(null,null,null,"2026-01-01","2026-01-01")))
            assertThat(noMatch.lines().count()).isEqualTo(1);
        System.out.println("W6_COMPAT frozen_columns=9 field_diff=9 legacy_reads=7 old_filter_hit=4 new_filter_miss=4 source_csv=1 summary_unchanged=1 master_changes=0");
    }
    @Test void nullInvalidUnlinkedAndMultipleSourcesNeverBecomeAuthoritative() throws Exception{
        var before=old();var protectedBefore=protectedFacts();
        long empty=db.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10350002','7950002') RETURNING id",Long.class);
        freeze();
        db.update("UPDATE app.mr_statistics SET patientname=NULL,inpatientdepartment=NULL,date='invalid-date' WHERE id=?",source);
        assertThat(differences(source)).containsEntry("patient_name","SOURCE_EMPTY").containsEntry("inpatient_department","SOURCE_EMPTY").containsEntry("archive_date","INVALID_SOURCE");
        assertThat(candidate(master)).isEqualTo("INVALID_STATISTICS");
        assertThat(assembler.observe(master).registration().candidateStatisticsId()).isNull();
        assertThat(old()).isEqualTo(before);
        assertThat(relations.relatedStatistics(master,BAH,SJH).getFirst()).containsEntry("patientName",null).containsEntry("department",null).containsEntry("date","invalid-date");
        db.update("INSERT INTO app.mr_statistics(bah,sjh,patientname,pages) VALUES ('10350002','7950002','unlinked-fact',8)");
        assertThat(candidate(empty)).isEqualTo("NO_LINKED_STATISTICS");
        assertThat(assembler.observe(empty).registration().candidateStatisticsId()).isNull();
        assertThat(relations.relatedStatistics(empty,"10350002","7950002")).singleElement().satisfies(r->assertThat(r).containsEntry("relationMode","LEGACY_CODE").containsEntry("patientName","unlinked-fact"));
        assertThat(legacy.findById(empty).getPatientName()).isNull();
        db.update("INSERT INTO app.mr_statistics(bah,sjh,patientname,pages) VALUES ('10350003','7950003','no-master',8)");
        assertThat(legacy.findByCode("10350003","7950003")).isNull();
        assertThat(count("mr_archive")).isEqualTo(2);
        // An unlinked peer is sufficient to make the whole-row candidate non-unique.
        db.update("UPDATE app.mr_statistics SET date='2025-01-01' WHERE id=?",source);
        db.update("INSERT INTO app.mr_statistics(bah,sjh,patientname) VALUES (?,?, 'peer-fact')",BAH,SJH);
        assertThat(candidate(master)).isEqualTo("MULTIPLE_OBSERVED_SOURCES");
        assertThat(assembler.observe(master).registration().candidateStatisticsId()).isNull();
        assertThat(relations.relatedStatistics(master,BAH,SJH)).hasSize(2);
        assertThat(old()).isEqualTo(before);
        for(String t:List.of("mr_scan","mr_patient","mr_archive_box_record"))assertThat(protectedFacts().get(t)).isEqualTo(protectedBefore.get(t));
        assertThat(count("mr_statistics")).isEqualTo(4);
        System.out.println("W6_COMPAT_EDGE source_empty=2 invalid=1 unlinked_existing=1 unlinked_missing=1 multiple_observed=1 candidate_suppressed=3 auto_master=0");
    }
}
