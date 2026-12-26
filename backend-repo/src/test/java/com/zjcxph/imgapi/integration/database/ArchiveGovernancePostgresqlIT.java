package com.zjcxph.imgapi.integration.database;

import com.zjcxph.imgapi.dto.req.ArchiveBoxRecordRequest;
import com.zjcxph.imgapi.entity.ArchiveBoxRecord;
import com.zjcxph.imgapi.entity.Scan;
import com.zjcxph.imgapi.security.MedicalAccess;
import com.zjcxph.imgapi.service.ArchiveBoxDataExchangeService;
import com.zjcxph.imgapi.service.ArchiveBoxRecordService;
import com.zjcxph.imgapi.service.DataExchangeExportService;
import com.zjcxph.imgapi.service.DataRelationService;
import com.zjcxph.imgapi.service.ImageTypeService;
import com.zjcxph.imgapi.service.PatientImportService;
import com.zjcxph.imgapi.service.ScanDataExchangeService;
import com.zjcxph.imgapi.service.ScanService;
import com.zjcxph.imgapi.service.SearchService;
import org.apache.ibatis.session.SqlSession;
import org.springframework.cache.CacheManager;
import com.zjcxph.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.zjcxph.imgapi.repository.DataRelationRepository;
import com.zjcxph.imgapi.service.impl.ArchiveBoxRecordServiceImpl;
import com.zjcxph.imgapi.service.impl.DataRelationServiceImpl;
import com.zjcxph.imgapi.service.impl.ScanServiceImpl;
import com.zjcxph.imgapi.service.impl.SearchServiceImpl;
import com.zjcxph.imgapi.service.importer.TabularImportFileReader;
import com.zjcxph.imgapi.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 仅使用合成数据验证病案身份治理边界。 */
@MybatisTest
@Import({ArchiveBoxDataExchangeService.class, ScanDataExchangeService.class, DataExchangeExportService.class,
        TabularImportFileReader.class, PatientImportService.class, ArchiveBoxRecordServiceImpl.class,
        SearchServiceImpl.class, DataRelationRepository.class, DataRelationServiceImpl.class, ScanServiceImpl.class})
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties={"mybatis.mapper-locations=classpath*:mapper/*.xml","mybatis.configuration.map-underscore-to-camel-case=true"})
class ArchiveGovernancePostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate db;
    @Autowired ScanDataExchangeService scanIn;
    @Autowired ArchiveBoxDataExchangeService boxIn;
    @Autowired DataExchangeExportService output;
    @Autowired PatientImportService patients;
    @Autowired ArchiveBoxRecordService boxes;
    @Autowired SearchService search;
    @Autowired DataRelationService workbench;
    @Autowired ScanService scans;
    @Autowired SqlSession session;
    @MockitoBean MedicalAccess access;
    @MockitoBean CacheManager cache;
    @MockitoBean ImageTypeService types;

    private Long master(String bah, String sjh) {
        return db.queryForObject("insert into app.mr_archive(bah, sjh) values(?,?) returning id", Long.class, bah, sjh);
    }

    private String m1(String b, String s) {
        return db.queryForObject("select resolution_state from app.resolve_archive_identity_v1(?,?)", String.class, b, s);
    }

    private String state(Long a) {
        return (String)((Map<?,?>)workbench.getArchiveRelation(a).get("patientRelation")).get("identityState");
    }

    @Test
    void workbenchDistinguishesCompleteAndTruncatedSamples() {
        long id = master("7512", null);
        db.update("insert into app.mr_patient(bah,archive_id) values('7512',?)", id);
        assertThat(state(id)).isEqualTo("MATCH");
        db.update("insert into app.mr_scan(bah,uploadflag,pages) select '7512', 1,n from generate_series(1, 51) n");
        var detail = workbench.getArchiveRelation(id);
        assertThat(detail.get("observedAt")).isNotNull();
        assertThat((java.util.List<?>) detail.get("scanSamples")).hasSize(50);
        assertThat(((Map<?, ?>) detail.get("sampleTruncated")).get("scanSamples")).isEqualTo(true);
    }

    @Test
    void crossKeyCollisionRequiresReview() {
        long a = master("7551", null);
        master("10177771","7551");
        db.update("insert into app.mr_patient(bah,idcard,archive_id) values('7551','SYN_CASE_A',?)", a);
        db.update("insert into app.mr_scan(bah,uploadflag) values('7551', 1)");
        assertThat(m1("7551", null)).isEqualTo("AMBIGUOUS");
        assertThat(m1("10177771","7551")).isEqualTo("AMBIGUOUS");
        assertThat(state(a)).isEqualTo("REVIEW_REQUIRED");
        assertThat(search.getPatientByArchive(a,"7551", null).state()).isEqualTo("REVIEW_REQUIRED");
    }

    @Test
    void unrelatedPatientRequiresReview() {
        long a = master("7672", null);
        db.update("insert into app.mr_patient(bah,idcard,archive_id) values('7673','000000000000073',?)", a);
        assertThat(m1("7672", null)).isEqualTo("UNIQUE_MATCH");
        assertThat(state(a)).isEqualTo("REVIEW_REQUIRED");
        assertThat(((Map<?,?>)workbench.getArchiveRelation(a).get("patientRelation")).get("patient")).isNull();
        assertThat(search.getArchiveCasesByID("000000000000073").getFirst().getRelationState()).isEqualTo("REVIEW_REQUIRED");
        assertThat(search.getPatientByArchive(a,"7672", null).state()).isEqualTo("REVIEW_REQUIRED");
    }

    private MockMultipartFile csv(String body) {
        return new MockMultipartFile("file","synthetic.csv","text/csv",body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void disabledRoundTrip() throws Exception {
        var file = new java.io.StringWriter();
        db.update("insert into app.mr_scan(bah, sjh,folder,filename,btype,uploadflag,pages,file_size) values('7901','7901','SYN','closed.jpg', 1, 0, 18, 8)");
        db.update("insert into app.mr_scan(bah, sjh,folder,filename,btype,uploadflag) values('7901','7901','SYN','unknown.jpg', 1, null),('7901','7901','SYN','open.jpg', 1, 2)");
        output.exportScan("7901", null, null,"SYN", null, null, null, file);
        assertThat(file.toString()).contains("open.jpg").doesNotContain("unknown.jpg");
        assertThat(file.toString()).doesNotContain("closed.jpg");
    }

    @Test
    void importCannotOverwriteDisabledOrUnknownScans() throws Exception {
        db.update("""
                INSERT INTO app.mr_scan(bah,sjh,folder,filename,btype,uploadflag)
                VALUES ('7902','7902','SYN','closed.jpg',1,0), ('7902','7902','SYN','unknown.jpg',1,NULL)
                """);
        var input = csv("sjh,bah,brxh,folder,filename,btype,filesize\n"
                + "7902,7902,,SYN,closed.jpg,2,20\n7902,7902,,SYN,unknown.jpg,2,20\n"
                + "7902,7902,,SYN,new.jpg,2,20\n");
        for (boolean preview : new boolean[]{true, false}) {
            var report = scanIn.importScans(input, preview);
            assertThat(report.canImport()).isFalse();
            assertThat(report.errorRows()).isEqualTo(2);
        }
        assertThat(db.queryForList("select btype from app.mr_scan where bah='7902'", Integer.class))
                .containsExactly(1, 1);
    }

    @Test
    void boxRejectsOverlongRawShelf() throws Exception {
        var a = csv("bah,sjh,box_no,expected_box_no,status,remark\n1,"+"0".repeat(64)+"1,SYN,,NORMAL,\n");
        assertThat(boxIn.importArchiveBoxes(a, true).canImport()).isFalse();
        assertThat(boxIn.importArchiveBoxes(a, false).canImport()).isFalse();
    }

    @Test
    void scanRejectsOverlongRawShelf() throws Exception {
        var a = csv("sjh,bah,brxh,folder,filename,btype,filesize\n"+"0".repeat(64)+"1,1,,SYN,wide.jpg,1,10\n");
        assertThat(scanIn.importScans(a, true).canImport()).isFalse();
        assertThat(scanIn.importScans(a, false).canImport()).isFalse();
    }

    @Test
    void boxCannotClaimConflictingMaster() {
        master("10178885","7098111");
        var form = new ArchiveBoxRecordRequest();
        form.setSjh("7098111");
        form.setBah("10178886");
        form.setBoxNo("SYN");
        assertThatThrownBy(() -> boxes.create(form)).isInstanceOf(BusinessException.class);
    }

    @Test
    void twoTargetsOneInput() throws Exception {
        long a = master("7682", null);
        var form = new ArchiveBoxRecordRequest();
        form.setBah("7682");
        form.setBoxNo("SYN-1");
        boxes.create(form);
        form.setBoxNo("SYN-2");
        boxes.create(form);
        assertThat(db.queryForObject("select count(*) from app.mr_archive_box_record where archive_id=?", Integer.class, a)).isEqualTo(2);
        var sheet = csv("bah,sjh,box_no,expected_box_no,status,remark\n7682,,SYN-3,,NORMAL,\n");
        var plan = boxIn.importArchiveBoxes(sheet, true);
        assertThat(plan.canImport()).isFalse();
        assertThat(boxIn.importArchiveBoxes(sheet, false).canImport()).isFalse();
    }

    @Test
    void remarkDoesNotCreateLink() {
        var form = new ArchiveBoxRecordRequest();
        form.setBah("7693");
        form.setBoxNo("SYN");
        long id = boxes.create(form).getId();
        String fk = "select archive_id from app.mr_archive_box_record where id=?";
        assertThat(db.queryForObject(fk, Long.class, id)).isNull();
        master("7693", null);
        form.setRemark("SYN");
        boxes.update(id, form);
        assertThat(db.queryForObject(fk, Long.class, id)).isNull();
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"box", "expected", "status", "remark"})
    void staleDetailsCannotOverwriteAnotherBoxEdit(String field) {
        var form = new ArchiveBoxRecordRequest();
        form.setBah("7614");
        form.setBoxNo("SYN");
        form.setStatus("NORMAL");
        long id = boxes.create(form).getId();
        form.setOriginalCodes(new ArchiveBoxRecordRequest.OriginalCodes("7614", null));
        form.setOriginalDetails(new ArchiveBoxRecordRequest.OriginalDetails("SYN", null, "NORMAL", null));
        var other = new ArchiveBoxRecordRequest();
        other.setBah("7614");
        other.setBoxNo("box".equals(field) ? "OTHER" : "SYN");
        other.setExpectedBoxNo("expected".equals(field) ? "NEXT" : null);
        other.setStatus("status".equals(field) ? "MISPLACED" : "NORMAL");
        other.setRemark("remark".equals(field) ? "second" : null);
        var saved = boxes.update(id, other);

        form.setRemark("stale");
        assertThatThrownBy(() -> boxes.update(id, form))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(409));
        assertThat(boxes.findById(id)).isEqualTo(saved);

        form.setOriginalDetails(new ArchiveBoxRecordRequest.OriginalDetails(
                saved.getBoxNo(), saved.getExpectedBoxNo(), saved.getStatus(), saved.getRemark()));
        form.setRemark("reviewed");
        assertThat(boxes.update(id, form).getRemark()).isEqualTo("reviewed");
    }

    @Test
    void staleBoxFormCannotRestorePreviousCodes() {
        var form = new ArchiveBoxRecordRequest();
        form.setBah("7612");
        form.setBoxNo("SYN");
        long id = boxes.create(form).getId();
        form.setOriginalCodes(new ArchiveBoxRecordRequest.OriginalCodes("7612", null));
        db.update("update app.mr_archive_box_record set bah='7613' where id=?", id);
        assertThatThrownBy(() -> boxes.update(id, form)).isInstanceOf(BusinessException.class);
        assertThat(db.queryForObject("select bah from app.mr_archive_box_record where id=?", String.class, id))
                .isEqualTo("7613");
    }

    @Test
    void pageEditDoesNotCreateLink() {
        int id = db.queryForObject("insert into app.mr_scan(bah,uploadflag,pages) values('7694', 1, 1) returning id", Integer.class);
        master("7694", null);
        var scan = new Scan();
        scan.setId(id);
        scan.setBah("7694");
        scan.setPages(2);
        scans.update(scan);
        assertThat(db.queryForObject("select archive_id from app.mr_scan where id=? and pages=2", Long.class, id)).isNull();
    }

    @Test
    void lowShelfDisagreementIsReviewOnly() throws Exception {
        var scan = csv("sjh,bah,brxh,folder,filename,btype,filesize\n774411,6412,,SYN,unequal.jpg,1,10\n");
        for (boolean preview : new boolean[]{true, false}) {
            assertThat(scanIn.importScans(scan, preview).canImport()).isFalse();
        }
        assertThat(db.queryForObject("select count(*) from app.mr_scan where bah='6412'", Integer.class)).isZero();
    }

    @Test
    void partialPatientInsertCannotBeReportedAsSuccess() throws Exception {
        var file = csv("bah,name,idcard,ruyuan,admissiontime,department,bingqu,chuangwei,sjh\n"
                + "10178882,SYNTHETIC,,,,,,,\n10178883,SYNTHETIC,,,,,,,\n");
        db.execute("CREATE FUNCTION pg_temp.skip_patient() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END $$");
        db.execute("CREATE TRIGGER skip_patient BEFORE INSERT ON app.mr_patient FOR EACH ROW "
                + "WHEN (NEW.bah='10178883') EXECUTE FUNCTION pg_temp.skip_patient()");
        assertThatThrownBy(() -> patients.importPatients(file, false))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("导入");
        org.springframework.test.context.transaction.TestTransaction.end();
        org.springframework.test.context.transaction.TestTransaction.start();
        assertThat(db.queryForObject("SELECT count(*) FROM app.mr_patient WHERE bah IN ('10178882','10178883')",
                Integer.class)).isZero();
        assertThat(patients.importPatients(file, false).insertedRows()).isEqualTo(2);
        assertThat(patients.importPatients(file, false).duplicateRows()).isEqualTo(2);
    }

    @Test
    void missingShelfNeedsReviewInBothOrders() throws Exception {
        String header = "bah,name,idcard,ruyuan,admissiontime,department,bingqu,chuangwei,sjh\n";
        String row = "10178881,SYNTHETIC,,,,,,,";
        var known = csv(header + row + "5555123\n");
        var unknown = csv(header + row + "\n");
        assertThat(patients.importPatients(csv(header + row + "\n" + row + "5555123\n"), true).canImport()).isFalse();
        assertThat(patients.importPatients(unknown, false).insertedRows()).isOne();
        assertThat(patients.importPatients(known, true).canImport()).isFalse();
        assertThat(patients.importPatients(known, false).canImport()).isFalse();
        assertThat(patients.importPatients(unknown, false).duplicateRows()).isOne();
        assertThat(db.update("delete from app.mr_patient where bah='10178881' and sjh is null")).isOne();
        assertThat(patients.importPatients(known, false).insertedRows()).isOne();
        assertThat(patients.importPatients(unknown, false).canImport()).isFalse();
        assertThat(db.queryForObject("select sjh from app.mr_patient where bah='10178881'", String.class)).isEqualTo("5555123");
    }

    @Test
    void statisticsHintIsNeverTheBoxSource() {
        var form = new ArchiveBoxRecordRequest();
        form.setSjh("7674");
        form.setBoxNo("SYN");
        boxes.create(form);
        assertThat(boxRow().getSuggestedBah()).isNull();
        db.update("insert into app.mr_statistics(bah, sjh) values('7674','7674')");
        assertThat(boxRow().getSuggestedBah()).isEqualTo("7674");
        assertThat(boxRow().getBah()).isNull();
        db.update("insert into app.mr_statistics(bah, sjh) values('7675','7674')");
        assertThat(boxRow().getSuggestedBah()).isNull();
        assertThat(boxRow().getBah()).isNull();
    }

    private ArchiveBoxRecord boxRow() {
        session.clearCache(); // 测试直接用 JDBC 写统计行，模拟下次请求。
        return boxes.findPage(1, 10, null, null, "7674", null, null, null, null).getFirst();
    }
}
