package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.integration.LegacyArchiveRows;
import com.weepwood.imgapi.dto.req.ArchiveBoxLookupRequest;
import com.weepwood.imgapi.dto.req.ArchiveBoxRecordRequest;
import com.weepwood.imgapi.entity.ArchiveBoxRecord;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ArchiveBoxDataExchangeService;
import com.weepwood.imgapi.service.ArchiveBoxRecordService;
import com.weepwood.imgapi.service.DataExchangeExportService;
import com.weepwood.imgapi.service.DataRelationService;
import com.weepwood.imgapi.service.ImageTypeService;
import com.weepwood.imgapi.service.PatientImportService;
import com.weepwood.imgapi.service.ScanDataExchangeService;
import com.weepwood.imgapi.service.ScanService;
import com.weepwood.imgapi.service.SearchService;
import org.apache.ibatis.session.SqlSession;
import org.springframework.cache.CacheManager;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.repository.DataRelationRepository;
import com.weepwood.imgapi.service.impl.ArchiveBoxRecordServiceImpl;
import com.weepwood.imgapi.service.impl.DataRelationServiceImpl;
import com.weepwood.imgapi.service.impl.ScanServiceImpl;
import com.weepwood.imgapi.service.impl.SearchServiceImpl;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import com.weepwood.imgapi.exception.BusinessException;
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
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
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
        LegacyArchiveRows.update(db,"insert into app.mr_archive(bah,sjh) values(?,?)", "10177771","7551");
        db.update("insert into app.mr_patient(bah,idcard,archive_id) values('7551','SYN_CASE_A',?)", a);
        LegacyArchiveRows.update(db, "insert into app.mr_scan(bah,uploadflag) values('7551', 1)");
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

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "7351,7352",            // 低位病案号与上架号不一致
            "10007351,7351",        // 已存在以带零上架号建档的主档
            "10007352,7353",        // 占用其他病案的隐式上架号
            "7354,",                // 单病案号在两种编号下指向不同主档
            "10007355,7355"         // 主档的原始病案号与输入不同
    })
    void manualBoxRefusesContradictoryClaimsBeforeCreatingAMaster(String bah, String sjh) {
        master("10007351", "00007351");
        master("7353", null);
        master("7354", null);
        LegacyArchiveRows.update(db,"insert into app.mr_archive(bah,sjh) values(?,?)", "10007354", "7354");
        master("10007356", "7355");
        var form = new ArchiveBoxRecordRequest();
        form.setBah(bah);
        form.setSjh(sjh);
        form.setBoxNo("SYN");
        assertThatThrownBy(() -> boxes.create(form)).isInstanceOf(BusinessException.class);
        assertThat(db.queryForObject("select count(*) from app.mr_archive where sjh in ('7351','7352','7353')", Long.class)).isZero();
        assertThat(db.queryForObject("select count(*) from app.mr_archive_box_record where box_no='SYN'", Long.class)).isZero();
    }

    @Test
    void manualWriteRefusesConcurrentMasterChange() throws Exception {
        var form = new ArchiveBoxRecordRequest();
        form.setBah("10007385");
        form.setSjh("7385");
        form.setBoxNo("SYN");
        try (var peer = db.getDataSource().getConnection(); var statement = peer.createStatement()) {
            peer.setAutoCommit(false);
            try {
                statement.execute("select pg_advisory_xact_lock(hashtext('mrr.archive.identity.import'))");
                assertThatThrownBy(() -> boxes.create(form)).isInstanceOf(BusinessException.class)
                        .hasMessageContaining("复核");
            } finally {
                peer.rollback();
            }
        }
        assertThat(db.queryForObject("select count(*) from app.mr_archive where sjh='7385'", Long.class)).isZero();
        assertThat(boxes.create(form).getSjh()).isEqualTo("7385");
    }

    @Test
    void batchLookupDoesNotPresentAnInconsistentLinkAsABoxLocation() {
        long otherStay = master("10007386", "7387");
        db.update("insert into app.mr_archive_box_record(bah,sjh,box_no,status) values ('10007386','7386','SYN','NORMAL')");
        var request = new ArchiveBoxLookupRequest(java.util.List.of(new ArchiveBoxLookupRequest.Item(null,"7386")));
        assertThat(boxes.lookupBatch(request).getFirst().boxNo()).isEqualTo("SYN");
        LegacyArchiveRows.update(db, "update app.mr_archive_box_record set archive_id=? where sjh='7386'", otherStay);
        session.clearCache();
        var result = boxes.lookupBatch(request).getFirst();
        assertThat(result.status()).isEqualTo("MISMATCH");
        assertThat(result.bah()).isNull();
        assertThat(result.boxNo()).isNull();
        db.update("update app.mr_archive_box_record set archive_id=null where sjh='7386'");
        session.clearCache();
        assertThat(boxes.lookupBatch(request).getFirst().boxNo()).isEqualTo("SYN");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"scan", "box"})
    void ordinaryEditCannotDetachOrReassignAnExistingLink(String source) {
        long owner = master("10007389", "7389");
        master("10007389", "7390");
        boolean scan = source.equals("scan");
        String table = scan ? "app.mr_scan" : "app.mr_archive_box_record";
        long id = db.queryForObject(scan
                ? "insert into app.mr_scan(bah,sjh,uploadflag) values ('10007389','7389',1) returning id"
                : "insert into app.mr_archive_box_record(bah,sjh,box_no,status) values ('10007389','7389','SYN','NORMAL') returning id",
                Long.class);
        var nested = new org.springframework.transaction.support.TransactionTemplate(transactions);
        nested.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_NESTED);
        // A different existing stay, an unclaimed shelf that creates a master, and removal of the link.
        for (String shelf : java.util.List.of("7390", "7391", "")) {
            assertThatThrownBy(() -> nested.executeWithoutResult(status -> {
                String bah = shelf.isEmpty() ? "7392" : "10007389";
                if (scan) {
                    var patch = new Scan();
                    patch.setId(Math.toIntExact(id));
                    patch.setSjh(shelf);
                    patch.setBah(bah);
                    scans.update(patch);
                } else {
                    var form = new ArchiveBoxRecordRequest();
                    form.setBah(bah);
                    form.setSjh(shelf);
                    form.setBoxNo("OTHER");
                    boxes.update(id, form);
                }
            })).isInstanceOf(BusinessException.class).hasMessageContaining("原有归属");
            session.clearCache();
            assertThat(db.queryForMap("select bah,sjh,archive_id from " + table + " where id=?", id))
                    .containsEntry("bah", "10007389").containsEntry("sjh", "7389").containsEntry("archive_id", owner);
            assertThat(db.queryForObject("select count(*) from app.mr_archive where sjh='7391'", Long.class)).isZero();
        }
    }

    @Test
    void spellingChangeCanPreserveTheSameMaster() {
        long owner = master("10007393", "7393");
        int id = db.queryForObject("insert into app.mr_scan(bah,sjh,uploadflag) values ('10007393','7393',1) returning id", Integer.class);
        var patch = new Scan();
        patch.setBah("010007393");
        patch.setId(id);
        assertThat(scans.update(patch).getArchiveId()).isEqualTo(owner);
        assertThat(db.queryForObject("select bah from app.mr_scan where id=?", String.class, id)).isEqualTo("010007393");
    }

    @Test
    void manualScanRefusesAliasAndPartialChangeCannotMoveAnImage() {
        long owner = master("10007361", "00007361");
        var scan = new Scan();
        scan.setBah("10007361");
        scan.setSjh("7361");
        scan.setFilename("synthetic.jpg");
        scan.setUploadFlag(1);
        assertThatThrownBy(() -> scans.create(scan)).isInstanceOf(BusinessException.class);
        assertThat(db.queryForObject("select count(*) from app.mr_archive where sjh='7361'", Long.class)).isZero();
        scan.setSjh("00007361");
        var saved = scans.create(scan);
        assertThat(saved.getArchiveId()).isEqualTo(owner);
        var patch = new Scan();
        patch.setId(saved.getId());
        patch.setBah("10007362");
        assertThatThrownBy(() -> scans.update(patch)).isInstanceOf(BusinessException.class);
        assertThat(db.queryForMap("select bah,sjh,archive_id from app.mr_scan where id=?", saved.getId()))
                .containsEntry("bah","10007361").containsEntry("sjh","00007361").containsEntry("archive_id",owner);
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
    void legacyScanAndBoxCannotCreateRawShelfAliases() {
        long id = master("16100001", "710121");
        String before = snapshot(id);
        refused("insert into app.mr_scan(bah,sjh,uploadflag) values ('16100001','00710121',1)");
        refused("insert into app.mr_archive_box_record(bah,sjh,box_no) values ('16100001','0710121','SYN')");
        refused("insert into app.mr_archive(bah,sjh) values ('16100001','0710121')");
        assertThat(snapshot(id)).isEqualTo(before);
        assertThat(db.queryForObject("select count(*) from app.mr_archive where app.numeric_code_key(sjh)='710121'",
                Integer.class)).isOne();
    }

    @Test
    void legacyRegistrationCannotRewriteOrMoveAClaimEvenWithExplicitTarget() {
        long id = master("16100002", "710122");
        String before = snapshot(id);
        refused("insert into app.mr_statistics(bah,sjh) values ('16100003','710122')");
        refused("insert into app.mr_statistics(bah,sjh) values ('016100002','710122')");
        refused("insert into app.mr_statistics(bah,sjh,archive_id) values ('16100002','710123',"+id+")");
        refused("update app.mr_archive set bah='16100003' where id="+id);
        assertThat(snapshot(id)).isEqualTo(before);
        assertThat(db.queryForObject("select count(*) from app.mr_statistics where sjh='710122'",Integer.class)).isZero();
    }

    @Test
    void rawConflictRollsBackTheWholeStatementAndKeepsSeparateStays() {
        long id = master("16100004", "710124");
        refused("insert into app.mr_scan(bah,sjh,uploadflag) values "
                + "('16100004','710125',1),('16100004','00710124',1)");
        assertThat(db.queryForObject("select count(*) from app.mr_archive where sjh='710125'",Integer.class)).isZero();
        assertThat(db.queryForObject("select count(*) from app.mr_scan where sjh='710125'",Integer.class)).isZero();
        Long next = db.queryForObject("insert into app.mr_scan(bah,sjh,uploadflag) "
                + "values ('16100004','710125',1) returning archive_id", Long.class);
        assertThat(next).isNotNull().isNotEqualTo(id);
        assertThat(db.queryForObject("insert into app.mr_scan(bah,sjh,uploadflag) "
                + "values ('016100004','710124',1) returning archive_id",Long.class)).isEqualTo(id);
    }

    @Test
    void rawWriterCannotRaceAnotherTransactionAndCanRetryAfterRollback() throws Exception {
        // Connections are disposable. Only this test's transaction creates a permanent-looking key,
        // and the surrounding MyBatis test rolls it back.
        try (var peer = db.getDataSource().getConnection(); var command = peer.createStatement()) {
            peer.setAutoCommit(false);
            try {
                command.execute("insert into app.mr_archive(bah,sjh) values('16100006','710126')");
                refused("insert into app.mr_scan(bah,sjh,uploadflag) values ('16100006','0710126',1)", "23M02");
                peer.rollback();
                assertThat(master("16100006", "0710126")).isPositive();
                assertThatThrownBy(() -> command.execute("insert into app.mr_statistics(bah,sjh) "
                        + "values ('16100006','710126')"))
                        .isInstanceOfSatisfying(java.sql.SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("23M02"));
            } finally {
                peer.rollback();
            }
        }
        assertThat(db.queryForObject("select count(*) from app.mr_archive where app.numeric_code_key(sjh)='710126'",
                Integer.class)).isOne();
    }

    @Test
    void lowImplicitShelfCannotBeClaimedInEitherDirection() {
        master("00710127", null);
        refused("insert into app.mr_archive(bah,sjh) values ('16100007','710127')");
        master("16100008", "0710128");
        refused("insert into app.mr_statistics(bah) values ('710128')");
        refused("insert into app.mr_statistics(bah) values ('710127')");
    }

    @Test
    void oldAmbiguityRemainsVisibleButCannotReceiveNewSources() {
        long original = master("16100009", "710129");
        LegacyArchiveRows.update(db, "insert into app.mr_archive(bah,sjh) values ('16100009','0710129')");
        assertThat(m1("16100009", "710129")).isEqualTo("AMBIGUOUS");
        String before = snapshot(original);
        refused("insert into app.mr_scan(bah,sjh,uploadflag) values ('16100009','710129',1)");
        refused("insert into app.mr_archive_box_record(bah,sjh,box_no) values ('16100009','0710129','SYN')");
        refused("insert into app.mr_statistics(bah,sjh,pages) values ('16100009','710129',3)");
        assertThat(snapshot(original)).isEqualTo(before);
        assertThat(m1("16100009", "710129")).isEqualTo("AMBIGUOUS");
    }

    @Test
    void foreignReferencesCannotRouteAnImageOrBoxToADifferentStay() {
        long id = master("16100010", "710130");
        long other = master("16100010", "710131");
        refused("insert into app.mr_scan(bah,sjh,uploadflag,archive_id) values ('16100010','710131',1,"+id+")");
        db.update("insert into app.mr_archive_box_record(bah,sjh,box_no) values ('16100010','710130','SYN')");
        refused("update app.mr_archive_box_record set archive_id="+other+" where sjh='710130'");
        assertThat(db.queryForObject("select archive_id from app.mr_archive_box_record where sjh='710130'",
                Long.class)).isEqualTo(id);
    }

    @Test
    void changingBothNumbersMustNotTransferAnExistingRegistration() {
        long first = master("16100011", "710132");
        long other = master("16100012", "710133");
        int row = db.queryForObject("insert into app.mr_statistics(bah,sjh) values ('16100011','710132') returning id",
                Integer.class);
        String original = snapshot(first), target = snapshot(other);
        refused("update app.mr_statistics set bah='16100012',sjh='710133',archive_id="+other+" where id="+row);
        assertThat(db.queryForObject("select archive_id from app.mr_statistics where id=?", Long.class, row)).isEqualTo(first);
        assertThat(snapshot(first)).isEqualTo(original);
        assertThat(snapshot(other)).isEqualTo(target);
    }

    @Test
    void differentShelfCannotHideAnOccupiedShortRecordNumber() {
        master("16100013", "710134");
        refused("insert into app.mr_archive(bah,sjh) values ('0710134','710135')");
        db.update("insert into app.mr_archive(bah) values ('710136')");
        refused("insert into app.mr_statistics(bah,sjh) values ('710136','710137')");
    }

    @Test
    void fixedSnapshotCannotUseAnOutdatedIdentityCheck() throws Exception {
        try (var peer = db.getDataSource().getConnection(); var command = peer.createStatement()) {
            peer.setTransactionIsolation(java.sql.Connection.TRANSACTION_REPEATABLE_READ);
            peer.setAutoCommit(false);
            try {
                command.execute("select count(*) from app.mr_archive");
                assertThatThrownBy(() -> command.execute("insert into app.mr_archive(bah,sjh) values ('16100014','710138')"))
                        .isInstanceOfSatisfying(java.sql.SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("23M02"));
            } finally {
                peer.rollback();
            }
        }
    }

    @Test
    void exactShelfUpsertCannotWriteMetadataFromAnotherRecord() {
        long id = master("16100015", "710139");
        String before = snapshot(id);
        String sql = "insert into app.mr_archive(bah,sjh,page_count) values ('16100016','710139',7) "
                + "on conflict (sjh) where sjh is not null do update set page_count=excluded.page_count";
        refused(sql);
        assertThat(snapshot(id)).isEqualTo(before);
        assertThat(db.update(sql.replace("16100016", "16100015"))).isOne();
        assertThat(db.queryForObject("select page_count from app.mr_archive where id=?", Integer.class, id))
                .isEqualTo(7);
    }

    private String snapshot(long id) {
        return db.queryForObject("select to_jsonb(a)::text from app.mr_archive a where id=?", String.class,id);
    }

    // PL/pgSQL subtransactions keep the outer test usable and require the specific guard.
    private void refused(String statement) {
        refused(statement, "23M01");
    }

    private void refused(String statement, String sqlState) {
        db.execute("""
                do $test$
                declare rejected text;
                begin
                    %s;
                    raise exception 'conflict was accepted';
                exception when sqlstate '%s' then
                    get stacked diagnostics rejected = constraint_name;
                    if rejected is distinct from 'mrr_archive_write_conflict' then raise; end if;
                end $test$;
                """.formatted(statement, sqlState));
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
        LegacyArchiveRows.update(db, "insert into app.mr_statistics(bah, sjh) values('7675','7674')");
        assertThat(boxRow().getSuggestedBah()).isNull();
        assertThat(boxRow().getBah()).isNull();
    }

    private ArchiveBoxRecord boxRow() {
        session.clearCache(); // 测试直接用 JDBC 写统计行，模拟下次请求。
        return boxes.findPage(1, 10, null, null, "7674", null, null, null, null).getFirst();
    }
}
