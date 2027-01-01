package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.dto.resp.ArchiveReadSummaryV1;
import com.weepwood.imgapi.entity.ArchiveRecord;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.repository.*;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.*;
import com.weepwood.imgapi.service.impl.ArchiveRecordServiceImpl;
import com.weepwood.imgapi.service.impl.SearchServiceImpl;
import com.weepwood.imgapi.utils.AuthContext;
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
    @Autowired MedicalAccess access;
    @Autowired org.springframework.transaction.PlatformTransactionManager manager;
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
    ArchiveRegistrationReadV2Candidate v2(){
        return new ArchiveRegistrationReadV2Candidate(db,access,manager,true);
    }
    @Test void versionedNineFieldReadFilterAndExportAgreeAfterFreeze() throws Exception{
        var v=v2();var all=ArchiveRegistrationReadV2Candidate.Filter.all();
        var old=v.detail(master);
        var oldReads=old();
        var before=protectedFacts();
        assertThat(old.values().cells()).containsExactly("old-id","old-name","old-dept","old-device","old-op","old-type","2025-01-01","2025-01-02","5");
        freeze();
        db.update("""
            UPDATE app.mr_statistics SET patientid='new-id',patientname='new-name',inpatientdepartment='new-dept',
              cid='new-device',openerno='new-op',type='new-type',date='2026/1/1',dischargedate='2026-01-02',pages=12 WHERE id=?
            """,source);
        var next=v.detail(master);
        var expected=List.of("new-id","new-name","new-dept","new-device","new-op","new-type","2026-01-01","2026-01-02","12");
        assertThat(next.values().cells()).isEqualTo(expected);
        assertThat(next.archiveId()).isEqualTo(Long.toString(master));
        assertThat(next.sourceId()).isEqualTo(Integer.toString(source));
        assertThat(next.state()).isEqualTo("SINGLE_SOURCE_CANDIDATE");
        var page=v.page(0,null,50,all);
        assertThat(page.rows()).containsExactly(next);
        var exported=v.export(0,null,50,all);
        assertThat(exported.page()).isEqualTo(page);
        assertThat(exported.csv()).isEqualTo(String.join(",",ArchiveRegistrationReadV2Candidate.HEADERS)+"\n"+
            String.join(",",List.of("2","STATISTICS_SOURCE_CANDIDATE",Long.toString(master),BAH,SJH,"SINGLE_SOURCE_CANDIDATE",Integer.toString(source)))+
            ","+String.join(",",expected)+"\n");
        for(var field:ArchiveRegistrationReadV2Candidate.Field.values()){
            var yes=new ArchiveRegistrationReadV2Candidate.Filter(Map.of(field,expected.get(field.ordinal())),null,null,null);
            var no=new ArchiveRegistrationReadV2Candidate.Filter(Map.of(field,old.values().cells().get(field.ordinal())),null,null,null);
            assertThat(v.page(0,null,50,yes).rows()).containsExactly(next);
            assertThat(v.export(0,null,50,yes)).isEqualTo(exported);
            assertThat(v.page(0,null,50,no).rows()).isEmpty();
            assertThat(v.export(0,null,50,no).csv()).isEqualTo(String.join(",",ArchiveRegistrationReadV2Candidate.HEADERS)+"\n");
        }
        for(int i:List.of(1,2,3,4)){
            var yes=new ArchiveRegistrationReadV2Candidate.Filter(Map.of(),expected.get(i).toUpperCase(Locale.ROOT),null,null);
            var no=new ArchiveRegistrationReadV2Candidate.Filter(Map.of(),old.values().cells().get(i),null,null);
            assertThat(v.page(0,null,50,yes).rows()).containsExactly(next);
            assertThat(v.export(0,null,50,yes)).isEqualTo(exported);
            assertThat(v.page(0,null,50,no).rows()).isEmpty();
            assertThat(v.export(0,null,50,no).page().rows()).isEmpty();
        }
        var yes=new ArchiveRegistrationReadV2Candidate.Filter(Map.of(),null,java.time.LocalDate.parse("2026-01-01"),java.time.LocalDate.parse("2026-01-01"));
        var no=new ArchiveRegistrationReadV2Candidate.Filter(Map.of(),null,java.time.LocalDate.parse("2025-01-01"),java.time.LocalDate.parse("2025-01-01"));
        assertThat(v.page(0,null,50,yes).rows()).containsExactly(next);
        assertThat(v.export(0,null,50,yes)).isEqualTo(exported);
        assertThat(v.page(0,null,50,no).rows()).isEmpty();
        assertThat(v.export(0,null,50,no).page().rows()).isEmpty();
        assertThat(old()).isEqualTo(oldReads);assertThat(protectedFacts()).isEqualTo(before);
        assertThat(count("mr_statistics")).isEqualTo(1);
        System.out.println("W6_V2 nine_fields=9 exact_new=9 exact_old_miss=9 keyword_new=4 keyword_old_miss=4 date_new=1 date_old_miss=1 read_export_pairs=28 legacy_changed=0");
    }
    @Test void versionedNullAmbiguityAndSparseCursorRemainHonest() throws Exception{
        var v=v2();var all=ArchiveRegistrationReadV2Candidate.Filter.all();
        long empty=db.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10350002','7950002') RETURNING id",Long.class);
        long third=db.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10350003','7950003') RETURNING id",Long.class);
        int thirdSource=db.queryForObject("INSERT INTO app.mr_statistics(archive_id,bah,sjh,patientname,pages) VALUES (?,'10350003','7950003','third-fact',7) RETURNING id",Integer.class,third);
        freeze();
        db.update("UPDATE app.mr_statistics SET patientname=NULL,inpatientdepartment=' ',date=NULL,pages=NULL WHERE id=?",source);
        var row=v.detail(master);
        assertThat(row.state()).isEqualTo("SINGLE_SOURCE_CANDIDATE");
        assertThat(row.values().patientName()).isNull();assertThat(row.values().department()).isNull();
        assertThat(row.values().archiveDate()).isNull();assertThat(row.values().pages()).isNull();
        assertThat(v.export(0,null,50,all).csv()).doesNotContain("old-name","old-dept","2025-01-01");
        var oldName=new ArchiveRegistrationReadV2Candidate.Filter(Map.of(ArchiveRegistrationReadV2Candidate.Field.PATIENT_NAME,"old-name"),null,null,null);
        assertThat(v.page(0,null,50,oldName).rows()).isEmpty();
        db.update("UPDATE app.mr_statistics SET date='invalid' WHERE id=?",source);
        assertThat(v.detail(master).state()).isEqualTo("INVALID_STATISTICS");
        assertThat(v.detail(master).sourceId()).isNull();assertThat(v.detail(master).values()).isNull();
        db.update("INSERT INTO app.mr_statistics(bah,sjh,patientname) VALUES ('10350002','7950002','unlinked')");
        assertThat(v.detail(empty).state()).isEqualTo("NO_LINKED_STATISTICS");
        assertThat(v.detail(empty).values()).isNull();
        var target=new ArchiveRegistrationReadV2Candidate.Filter(Map.of(ArchiveRegistrationReadV2Candidate.Field.PATIENT_NAME,"third-fact"),null,null,null);
        var first=v.page(0,null,1,target);
        assertThat(first.rows()).isEmpty();assertThat(first.examined()).isEqualTo(1);
        assertThat(first.nextCursor()).isEqualTo(Long.toString(master));
        var second=v.page(Long.parseLong(first.nextCursor()),Long.valueOf(first.upperId()),1,target);
        assertThat(second.rows()).isEmpty();assertThat(second.nextCursor()).isEqualTo(Long.toString(empty));
        var last=v.page(Long.parseLong(second.nextCursor()),Long.valueOf(second.upperId()),1,target);
        assertThat(last.rows()).singleElement().satisfies(r->assertThat(r.sourceId()).isEqualTo(Integer.toString(thirdSource)));
        assertThat(last.nextCursor()).isNull();
        assertThat(v.export(Long.parseLong(second.nextCursor()),Long.valueOf(second.upperId()),1,target).page()).isEqualTo(last);
        db.update("INSERT INTO app.mr_statistics(bah,sjh,patientname) VALUES ('10350003','7950003','unmatched-peer')");
        assertThat(v.detail(third).state()).isEqualTo("MULTIPLE_OBSERVED_SOURCES");
        assertThat(v.detail(third).values()).isNull();assertThat(v.detail(third).sourceId()).isNull();
        assertThat(v.page(0,null,50,target).rows()).isEmpty();
        assertThat(v.export(0,null,50,target).page().rows()).isEmpty();
        var unavailable=v.page(0,null,50,all);
        assertThat(unavailable.rows()).hasSize(3).allSatisfy(r->{assertThat(r.values()).isNull();assertThat(r.sourceId()).isNull();});
        assertThat(v.export(0,null,50,all).csv()).doesNotContain("old-name","third-fact","unmatched-peer","unlinked");
        assertThat(count("mr_archive")).isEqualTo(3);
        System.out.println("W6_V2_EDGE null_fields=4 unavailable=3 sparse_pages=3 empty_pages=2 ambiguous_filtered_out=1 auto_master=0");
    }
    @Test void versionedDefaultOffAuthorizationAndCsvEscaping() throws Exception{
        var disabled=new ArchiveRegistrationReadV2Candidate(db,access,manager);
        assertThatThrownBy(()->disabled.detail(master)).isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class,e->assertThat(e.getCode()).isEqualTo(503));
        var v=v2();var all=ArchiveRegistrationReadV2Candidate.Filter.all();
        AuthContext.clear();
        assertThatThrownBy(()->v.detail(master)).isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class,e->assertThat(e.getCode()).isEqualTo(401));
        var a=new AuthSession();a.setId(actor);AuthContext.setCurrentUser(a);
        db.update("UPDATE app.mr_auth_user SET role_code='NURSE' WHERE id=?",actor);
        assertThatThrownBy(()->v.export(0,null,50,all)).isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class,e->assertThat(e.getCode()).isEqualTo(403));
        db.update("UPDATE app.mr_auth_user SET role_code='ADMIN' WHERE id=?",actor);
        freeze();
        db.update("UPDATE app.mr_statistics SET patientname=?,cid=? WHERE id=?","=1+1","a,\"b\"",source);
        var result=v.export(0,null,50,all);
        assertThat(result.page().rows().getFirst().values().patientName()).isEqualTo("=1+1");
        assertThat(result.csv()).contains("'=1+1","\"a,\"\"b\"\"\"");
        assertThatThrownBy(()->v.page(1,null,1,all)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->v.page(0,null,51,all)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new ArchiveRegistrationReadV2Candidate.Filter(Map.of(),null,java.time.LocalDate.parse("2026-02-01"),java.time.LocalDate.parse("2026-01-01"))).isInstanceOf(IllegalArgumentException.class);
        System.out.println("W6_V2_GUARD default_off=1 anonymous=1 role_denied=1 csv_safety=2 invalid_input=3");
    }

}
