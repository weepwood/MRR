package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.entity.PathDO;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.ClassificationMapper;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ArchiveExportService;
import com.weepwood.imgapi.service.ImageTypeService;
import com.weepwood.imgapi.service.ScanDataExchangeService;
import com.weepwood.imgapi.service.impl.ArchiveExportServiceImpl;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import com.weepwood.imgapi.storage.ImageStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@MybatisTest
@Import({TabularImportFileReader.class, ScanDataExchangeService.class})
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ScanImportProtectionPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate db;
    @Autowired ScanDataExchangeService scans;
    @Autowired ClassificationMapper types;
    @MockitoBean MedicalAccess access;
    @MockitoBean CacheManager caches;

    private MockMultipartFile image(String type, String bytes, String... extra) {
        String text = "sjh,bah,brxh,folder,filename,btype,filesize\n732194,732194,,protected,page.jpg,"
                + type + "," + bytes + "\n" + String.join("\n", extra);
        return new MockMultipartFile("file", "synthetic.csv", "text/csv", text.getBytes(StandardCharsets.UTF_8));
    }

    private int seed() throws Exception {
        assertThat(scans.importScans(image("", "10"), false).insertedRows()).isOne();
        return db.queryForObject("select id from mr_scan where folder='protected' and btype=0", Integer.class);
    }

    private void classify(int id) {
        var actor = new AuthSession();
        actor.setId(99L);
        actor.setUsername("synthetic");
        new ImageTypeService(types, null, access, null, null, caches)
                .apply(types.lockScan(id), 5, "MANUAL_EDIT", null, actor);
    }

    @Test
    void blankReplayRetainsManualTypeVersionAndHistory() throws Exception {
        int id = seed();
        var replay = image("", "10");
        assertThat(scans.importScans(replay, true).canImport()).isTrue();
        classify(id);
        for (boolean preview : List.of(true, false)) {
            var result = scans.importScans(replay, preview);
            assertThat(result.canImport()).isTrue();
            assertThat(result.duplicateRows()).isOne();
            assertThat(result.updatedRows()).isZero();
        }
        assertThat(scans.importScans(image("5", "11"), false).updatedRows()).isOne();
        assertThat(db.queryForObject("select count(*) from mr_scan where id=? and btype=5 and type_version=1 and file_size=11",
                Integer.class, id)).isOne();
        assertThat(db.queryForList("select new_type from mr_image_type_audit where scan_id=?", Integer.class, id))
                .containsExactly(5);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "6"})
    void conflictingTypeRejectsNewRowsAndMasterCreation(String type) throws Exception {
        int id = seed();
        classify(id);
        assertRejected(image(type, "10", "732195,732195,,protected,new.jpg,1,23"), "btype");
        assertThat(db.queryForObject("select btype from mr_scan where id=?", Integer.class, id)).isEqualTo(5);
    }

    private void assertRejected(MockMultipartFile file, String field) throws Exception {
        for (boolean preview : List.of(true, false)) {
            var result = scans.importScans(file, preview);
            assertThat(result.canImport()).isFalse();
            assertThat(result.errors()).extracting("field").contains(field);
            assertThat(result.insertedRows()).isZero();
            assertThat(result.updatedRows()).isZero();
        }
        assertThat(db.queryForObject("select count(*) from mr_archive where sjh='732195'", Integer.class)).isZero();
        assertThat(db.queryForObject("select count(*) from mr_scan where folder='protected'", Integer.class)).isOne();
    }

    @Test
    void blankAndExplicitZeroAreNotInterchangeableForExistingRows() throws Exception {
        int id = seed();
        assertRejected(image("5", "10"), "btype");
        classify(id);
        assertRejected(image("", "10", "732194,732194,,protected,page.jpg,0,10"), "folder/filename");
    }

    @Test
    void missingSizeRemainsUnknownUntilVerifiedEvenWhenAnotherFieldChanges() throws Exception {
        int id = seed();
        db.update("update mr_scan set migration_status='migrated', file_size=null where id=?", id);
        assertRejected(image("0", "10"), "filesize");
        assertThat(scans.importScans(image("", ""), false).duplicateRows()).isOne();
        db.update("update mr_scan set brxh='old', file_size=10 where id=?", id);
        assertThat(scans.importScans(image("", ""), false).updatedRows()).isOne();
        assertThat(db.queryForObject("select file_size from mr_scan where id=? and brxh is null",
                Long.class, id)).isEqualTo(10L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"migration_status='migrating'", "migration_status='migrated'", "migration_status='verified'",
            "migration_claim_id='synthetic-attempt'", "checksum_md5=md5('synthetic')", "oss_url='synthetic/key'", "migrated_at=now()"})
    void migratedAndInFlightRowsKeepLengthIncludingBlankAndZero(String state) throws Exception {
        int id = seed();
        db.update("update mr_scan set " + state + " where id=?", id);
        assertRejected(image("0", "11", "732195,732195,,protected,new.jpg,1,23"), "filesize");
        assertRejected(image("0", "0"), "filesize");
        assertThat(scans.importScans(image("0", ""), false).duplicateRows()).isOne();
        assertThat(scans.importScans(image("0", "10"), false).duplicateRows()).isOne();
        assertThat(db.queryForObject("select file_size from mr_scan where id=?", Long.class, id)).isEqualTo(10L);
    }

    @Test
    void migrationAfterPreviewCannotBreakVerifiedZip() throws Exception {
        int id = seed();
        var file = image("0", "11");
        assertThat(scans.importScans(file, true).updatedRows()).isOne();
        db.update("""
                update mr_scan set migration_status='migrated', migrated_at=now(), oss_url='fixture/page.jpg',
                    checksum_md5=md5(decode(repeat('00',10),'hex')) where id=?
                """, id);
        assertThat(scans.importScans(file, false).canImport()).isFalse();
        var item = new PathDO("protected", "page.jpg", null, "732194");
        item.setScanId(id);
        item.setFileSize(db.queryForObject("""
                select file_size from mr_scan where id=? and migration_status='migrated'
                and checksum_md5=md5(decode(repeat('00',10),'hex')) and oss_url='fixture/page.jpg'
                """, Long.class, id));
        assertThat(item.getFileSize()).isEqualTo(10L);
        ImageStorage source = mock(ImageStorage.class);
        when(source.open(any())).thenAnswer(call -> new ByteArrayInputStream(new byte[10]));
        var bytes = new ByteArrayOutputStream();
        new ArchiveExportServiceImpl(null, source)
                .writeBatchZip(new ArchiveExportService.BatchZipExport(List.of(item)), bytes);
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            assertThat(zip.getNextEntry()).isNotNull();
            assertThat(zip.readAllBytes()).containsExactly(new byte[10]);
        }
    }
}
