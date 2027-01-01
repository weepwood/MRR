package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.integration.LegacyArchiveRows;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.repository.DataRelationRepository;
import com.weepwood.imgapi.service.DataExchangeExportService;
import com.weepwood.imgapi.service.DataRelationService;
import com.weepwood.imgapi.service.impl.DataRelationServiceImpl;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import java.io.StringWriter;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({DataRelationRepository.class,DataRelationServiceImpl.class})
class DataRelationOverviewPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired DataRelationRepository repository;
    @Autowired DataRelationServiceImpl service;

    @Test void lowArchiveWithExplicitShelfFindsUnlinkedBahOnlyRowsWithoutWriting() {
        jdbc.execute("SET LOCAL session_replication_role = replica");
        long id=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('07000321','7000321') RETURNING id",Long.class);
        jdbc.update("INSERT INTO app.mr_statistics(bah,patientname) VALUES ('7000321','Other stay')");
        jdbc.update("INSERT INTO app.mr_archive_box_record(bah,status) VALUES ('07000321','MISSING')");
        jdbc.update("INSERT INTO app.mr_scan(bah,uploadflag,pages) VALUES ('07000321',1,1),('07000321',0,2)");
        jdbc.execute("SET LOCAL session_replication_role = origin");
        var detail=service.getArchiveRelation(id);
        for (String table : List.of("statistics","boxes")) {
            assertThat((List<Map<String,Object>>)detail.get(table)).singleElement().satisfies(row ->
                    assertThat(row).containsEntry("identityState","UNLINKED_CANDIDATE").doesNotContainKey("patientName"));
        }
        assertThat(((Number)((Map<?,?>)detail.get("scanSummary")).get("unlinkedCandidateCount")).longValue()).isOne();
        assertThat((List<?>)detail.get("scanSamples")).isEmpty();
        for (String table : List.of("mr_scan","mr_statistics","mr_archive_box_record")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app."+table+" WHERE archive_id=?",Long.class,id)).isZero();
        }
    }

    @Test void highArchiveNeverExpandsCandidatesByBahWhenShelfIsKnown() {
        jdbc.execute("SET LOCAL session_replication_role = replica");
        long id=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000321','7000321') RETURNING id",Long.class);
        jdbc.update("INSERT INTO app.mr_statistics(bah) VALUES ('10000321')");
        jdbc.update("INSERT INTO app.mr_archive_box_record(bah,status) VALUES ('10000321','MISSING')");
        jdbc.update("INSERT INTO app.mr_scan(bah,uploadflag,pages) VALUES ('10000321',1,1)");
        jdbc.execute("SET LOCAL session_replication_role = origin");
        var detail=service.getArchiveRelation(id);
        assertThat((List<?>)detail.get("statistics")).isEmpty();
        assertThat((List<?>)detail.get("boxes")).isEmpty();
        assertThat(((Number)((Map<?,?>)detail.get("scanSummary")).get("unlinkedCandidateCount")).longValue()).isZero();
    }

    @Test void allSourceSamplesExposeHistoricalConflictsWithoutPublishingStoragePaths() {
        jdbc.execute("SET LOCAL session_replication_role = replica");
        long id=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000777','7000777') RETURNING id",Long.class);
        jdbc.update("""
                INSERT INTO app.mr_statistics(archive_id,bah,sjh,patientname) VALUES
                (?,'10000777','7000778','Other'),(?,'010000777','07000777','Matched'),(NULL,'10000777','7000777','Candidate')
                """,id,id);
        jdbc.update("INSERT INTO app.mr_archive_box_record(archive_id,bah,sjh,status) VALUES (?,'10000777',NULL,'MISSING')",id);
        jdbc.update("""
                INSERT INTO app.mr_scan(archive_id,bah,sjh,uploadflag,pages,folder) VALUES
                (?,'10000777','7000777',1,1,'synthetic-private'),(?,'10000778','7000777',1,2,'synthetic-private')
                """,id,id);
        jdbc.execute("SET LOCAL session_replication_role = origin");
        var detail=service.getArchiveRelation(id);
        var stats=(List<Map<String,Object>>)detail.get("statistics");
        assertThat(stats).extracting(r->r.get("identityState")).containsExactly("MATCH","CODE_CONFLICT","UNLINKED_CANDIDATE");
        assertThat(stats.getFirst()).containsEntry("bah","010000777").containsEntry("sjh","07000777").containsEntry("patientName","Matched");
        assertThat(stats.subList(1,3)).allSatisfy(row -> assertThat(row).doesNotContainKeys("patientName","patientId","department","dischargeDate"));
        assertThat((List<Map<String,Object>>)detail.get("boxes")).extracting(r->r.get("identityState")).containsExactly("REVIEW_REQUIRED");
        assertThat((List<Map<String,Object>>)detail.get("scanSamples"))
                .allSatisfy(r->assertThat(r).doesNotContainKeys("folder","ossUrl","oss_url"))
                .extracting(r->r.get("identityState")).containsExactly("MATCH","CODE_CONFLICT");
        assertThat((List<String>)detail.get("warnings")).anyMatch(w->w.contains("统计") && w.contains("编号冲突"))
                .anyMatch(w->w.contains("扫描") && w.contains("编号冲突")).anyMatch(w->w.contains("装箱") && w.contains("待核实"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_statistics WHERE archive_id IS NULL AND sjh='7000777'",Integer.class)).isOne();
    }

    @Test void allSourcesFindPaddedAndExplicitCandidatesForAnImplicitShelf() {
        jdbc.execute("SET LOCAL session_replication_role = replica");
        long id=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('00007221') RETURNING id",Long.class);
        jdbc.update("INSERT INTO app.mr_statistics(bah,sjh) VALUES ('7221',NULL),('10007221','7221')");
        jdbc.update("INSERT INTO app.mr_archive_box_record(bah,sjh,status,box_no,expected_box_no) VALUES ('7221',NULL,'NORMAL','A','A'),('10007221','7221','NORMAL','B','B')");
        jdbc.update("INSERT INTO app.mr_scan(bah,sjh,uploadflag) VALUES ('7221',NULL,1),('10007221','7221',1),('7221',NULL,0)");
        jdbc.execute("SET LOCAL session_replication_role = origin");
        var detail=service.getArchiveRelation(id);
        for (String key : java.util.List.of("statistics","boxes")) {
            assertThat((List<Map<String,Object>>)detail.get(key)).extracting(r->r.get("identityState"))
                    .containsExactlyInAnyOrder("UNLINKED_CANDIDATE","CODE_CONFLICT");
        }
        assertThat((List<Map<String,Object>>)detail.get("boxes"))
                .allSatisfy(row -> assertThat(row).doesNotContainKeys("boxNo", "expectedBoxNo"));
        assertThat(((Map<?,?>)detail.get("scanSummary")).get("unlinkedCandidateCount")).isEqualTo(2L);
    }

    @Test void ambiguousMasterCannotConfirmIdenticalSourceCodes() {
        jdbc.execute("SET LOCAL session_replication_role = replica");
        long id=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('07000771') RETURNING id",Long.class);
        jdbc.update("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10000771','7000771')");
        jdbc.update("INSERT INTO app.mr_scan(archive_id,bah,uploadflag) VALUES (?,'07000771',1)",id);
        jdbc.execute("SET LOCAL session_replication_role = origin");
        var detail=service.getArchiveRelation(id);
        assertThat((List<Map<String,Object>>)detail.get("scanSamples")).extracting(r->r.get("identityState")).containsExactly("REVIEW_REQUIRED");
        assertThat((List<String>)detail.get("warnings")).anyMatch(w->w.contains("主档") && w.contains("唯一"));
    }

    @Test void zeroBahCannotCountAsPresentEvenWithValidShelf() {
        jdbc.execute("SET LOCAL session_replication_role = replica");
        jdbc.update("INSERT INTO app.mr_archive(bah,sjh) VALUES ('0000','7000772')");
        jdbc.execute("SET LOCAL session_replication_role = origin");
        assertThat(service.reconcileShelves(7000772,7000772).getFirst()).containsEntry("master_state","CONFLICT");
    }

    @Test
    void emptyScanWindowCannotClaimFullCoverage() {
        // An inactive high ID places the sample window past the synthetic seed rows.
        jdbc.update("INSERT INTO app.mr_scan(id,uploadflag,bah) VALUES (2147483646,0,'synthetic')");
        var diagnostics = new com.weepwood.imgapi.service.IntegrityDiagnosticsService(jdbc,10);
        try {
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(diagnostics,"refreshSnapshot");
            var snapshot=diagnostics.getSnapshot();
            assertThat(snapshot).containsEntry("status","READY").containsEntry("totalActiveScans",0L)
                    .containsEntry("archiveCoverage",null).containsEntry("ossCoverage",null);
            assertThat(((List<?>)snapshot.get("tables")).getFirst()).isInstanceOfSatisfying(Map.class,
                    row -> assertThat(row.get("coverage")).isNull());
            Long archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('synthetic') RETURNING id",Long.class);
            jdbc.update("""
                    INSERT INTO app.mr_scan(id,uploadflag,bah,archive_id,oss_url)
                    VALUES (2147483645,1,'synthetic',?,' '),(2147483644,1,'10001234',NULL,'synthetic')
                    """,archive);
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(diagnostics,"refreshSnapshot");
            assertThat(diagnostics.getSnapshot()).containsEntry("status","READY").containsEntry("totalActiveScans",2L)
                    .containsEntry("archiveCoverage",0.5d).containsEntry("ossCoverage",0.5d).containsEntry("brokenLinks",0L);
        } finally { diagnostics.shutdown(); }
    }

    @Test
    void historicalMasterFieldsAndSampleScopeStayDistinctFromSourceRows() throws Exception {
        long archive = jdbc.queryForObject(
                "INSERT INTO app.mr_archive(bah,sjh) VALUES ('30100001','7310001') RETURNING id", Long.class);
        jdbc.update("""
                INSERT INTO app.mr_statistics(archive_id,bah,sjh,patientname,pages)
                VALUES (?,'30100001','7310001','synthetic-earlier',5),
                       (?,'30100001','7310001','synthetic-master',6)
                """, archive, archive);
        jdbc.update("""
                UPDATE app.mr_archive SET patient_name='synthetic-master', page_count=6 WHERE id=?
                """, archive);
        jdbc.update("""
                INSERT INTO app.mr_scan(archive_id,bah,sjh,pages,uploadflag)
                VALUES (?,'30100001','7310001',19,1)
                """, archive);

        var detail = service.getArchiveRelation(archive);
        assertThat((List<?>) detail.get("statistics"))
                .extracting(row -> (String) ((Map<?, ?>) row).get("patientName"))
                .containsExactly("synthetic-master", "synthetic-earlier");
        assertThat(((Map<?, ?>) detail.get("archive")).get("patientName")).isEqualTo("synthetic-master");
        assertThat(detail).containsKey("attributeSemantics");
        assertThat(((Map<?, ?>) detail.get("attributeSemantics")).get("attributeSource"))
                .isEqualTo("LEGACY_MASTER_PROJECTION");
        assertThat((List<?>) detail.get("comparisons"))
                .extracting(row -> ((Map<?, ?>) row).get("field"), row -> ((Map<?, ?>) row).get("status"),
                        row -> ((Map<?, ?>) row).get("comparisonScope"))
                .contains(tuple("患者姓名", "EXACT", "FIRST_RETURNED_SAMPLE"),
                        tuple("页数", "CONFLICT", "CROSS_METRIC_REFERENCE"));

        var csv = new StringWriter();
        var columns = List.of("id", "sjh", "bah", "patient_id", "patient_name", "inpatient_department",
                "device_id", "operator_no", "archive_date", "discharge_date", "archive_type", "page_count",
                "source_statistics_id");
        new DataExchangeExportService(jdbc).exportArchives(null, "30100001", null, null,
                null, null, null, columns, csv);
        assertThat(csv.toString().lines().toList()).containsExactly(
                "\uFEFF" + String.join(",", columns),
                archive + ",7310001,30100001,,synthetic-master,,,,,,,6,");
    }

    @Test
    void codeSearchPreservesMatchRankIdOrderAndActiveCounts() {
        long oldestExact = jdbc.queryForObject(
                "INSERT INTO app.mr_archive(bah,sjh) VALUES ('30000001','7300001') RETURNING id", Long.class);
        long latestExact = jdbc.queryForObject(
                "INSERT INTO app.mr_archive(bah,sjh) VALUES ('30000001','7300002') RETURNING id", Long.class);
        long formatOnly = jdbc.queryForObject(
                "INSERT INTO app.mr_archive(bah,sjh) VALUES ('030000001','7300003') RETURNING id", Long.class);
        jdbc.update("""
                INSERT INTO app.mr_scan(archive_id,bah,sjh,pages,uploadflag)
                VALUES (?,'30000001','7300002',NULL,1),
                       (?,'30000001','7300002',5,0),
                       (?,'30000001','7300002',6,NULL),
                       (?,'030000001','7300003',1,1)
                """, latestExact, latestExact, latestExact, formatOnly);

        var limited = service.searchArchives("BAH", "30000001", 2);
        assertThat(limited).extracting(row -> row.get("id")).containsExactly(latestExact, oldestExact);
        assertThat(limited.get(0)).containsEntry("scanCount", 1L).containsEntry("matchType", "EXACT");
        assertThat(limited.get(1)).containsEntry("scanCount", 0L).containsEntry("matchType", "EXACT");
        var expanded = service.searchArchives("BAH", "30000001", 3);
        assertThat(expanded.get(2)).containsEntry("id", formatOnly)
                .containsEntry("scanCount", 1L).containsEntry("matchType", "FORMAT_ONLY");
        assertThat(service.searchArchives("BAH", "99999001", 3)).isEmpty();
    }

    @Test
    void shelfSearchKeepsImplicitCompetitorAfterExplicitMatch() {
        long explicit = jdbc.queryForObject(
                "INSERT INTO app.mr_archive(bah,sjh) VALUES ('30000002','7234567') RETURNING id", Long.class);
        long implicit = LegacyArchiveRows.queryForObject(jdbc,
                "INSERT INTO app.mr_archive(bah,sjh) VALUES ('7234567',NULL) RETURNING id", Long.class);

        var rows = service.searchArchives("SJH", "7234567", 2);
        assertThat(rows).extracting(row -> row.get("id")).containsExactly(explicit, implicit);
        assertThat(rows.get(0)).containsEntry("matchType", "EXACT");
        assertThat(rows.get(1)).containsEntry("matchType", "IMPLICIT_SHELF").containsEntry("scanCount", 0L);
    }

    @Test
    void historicalForeignKeysValidateAndRollbackWithLinkedSourceRows() {
        long archive = jdbc.queryForObject("""
                INSERT INTO app.mr_archive(bah,sjh) VALUES ('30100009','7310009') RETURNING id
                """, Long.class);
        jdbc.update("INSERT INTO app.mr_scan(archive_id,bah,sjh,pages,uploadflag) VALUES (?,'30100009','7310009',1,1)", archive);
        jdbc.update("INSERT INTO app.mr_statistics(archive_id,bah,sjh,pages) VALUES (?,'30100009','7310009',1)", archive);
        jdbc.update("INSERT INTO app.mr_archive_box_record(archive_id,bah,sjh,box_no) VALUES (?,'30100009','7310009','synthetic')", archive);

        String constraints = """
                SELECT conname::text AS name, convalidated AS validated
                FROM pg_catalog.pg_constraint
                WHERE confrelid = 'app.mr_archive'::regclass AND contype='f'
                  AND conname IN ('fk_mr_scan_archive','fk_mr_statistics_archive','fk_archive_box_record_archive')
                ORDER BY conname
                """;
        var before = jdbc.queryForList(constraints);
        assertThat(before).hasSize(3);
        // Spring owns the surrounding test transaction. Roll back only the rehearsal DDL here.
        jdbc.execute("SAVEPOINT before_validation");
        jdbc.execute("ALTER TABLE app.mr_scan VALIDATE CONSTRAINT fk_mr_scan_archive");
        jdbc.execute("ALTER TABLE app.mr_statistics VALIDATE CONSTRAINT fk_mr_statistics_archive");
        jdbc.execute("ALTER TABLE app.mr_archive_box_record VALIDATE CONSTRAINT fk_archive_box_record_archive");
        assertThat(jdbc.queryForList(constraints)).hasSize(3).allSatisfy(row -> assertThat(row.get("validated")).isEqualTo(true));
        jdbc.execute("ROLLBACK TO SAVEPOINT before_validation");
        assertThat(jdbc.queryForList(constraints)).isEqualTo(before);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM (
                    SELECT archive_id FROM app.mr_scan WHERE archive_id=?
                    UNION ALL SELECT archive_id FROM app.mr_statistics WHERE archive_id=?
                    UNION ALL SELECT archive_id FROM app.mr_archive_box_record WHERE archive_id=?
                ) sources
                """, Long.class, archive, archive, archive)).isEqualTo(3L);
    }

    @Test
    void absentLookupKeysDoNotQueryTheMillionIdCandidateWindow() {
        var calls = new java.util.ArrayList<String>();
        var observed = new JdbcTemplate(java.util.Objects.requireNonNull(jdbc.getDataSource())) {
            @Override public <T> T queryForObject(String sql, Class<T> type, Object... args) {
                calls.add(sql);
                return super.queryForObject(sql, type, args);
            }
        };
        var reader = new DataRelationRepository(observed);
        assertThat(reader.scanSummary(1L, null, null)).containsEntry("unlinked_candidate_count", 0L);
        assertThat(calls).isEmpty();
        reader.scanSummary(1L, "654333", null);
        assertThat(calls).hasSize(1);
    }

    @Test
    void inventoryIncludesEachApplicationTableOnceAndCountsPhysicalKeys() throws Exception {
        var sql = java.nio.file.Files.readString(java.nio.file.Path.of("..", "mrr-db", "diagnostics", "relation-inventory.sql"));
        var rows = jdbc.queryForList(sql);
        var expected = jdbc.queryForList("""
                SELECT tablename::text FROM pg_catalog.pg_tables WHERE schemaname='app'
                """, String.class);
        assertThat(rows).extracting(row -> (String) row.get("table_name"))
                .doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(expected);
        assertThat(rows).filteredOn(row -> "mr_scan".equals(row.get("table_name"))).singleElement()
                .satisfies(row -> {
                    assertThat(row.get("has_primary_key")).isEqualTo(true);
                    assertThat((String) row.get("references_tables")).contains("mr_archive");
                    assertThat((Long) row.get("index_count")).isPositive();
                });
    }

    @Test
    void overviewKeepsTheSelectedRunWhenAnotherRunStarts() {
        long first = jdbc.queryForObject("""
                INSERT INTO app.mrr_data_quality_run(status,triggered_by)
                VALUES ('SUCCESS','synthetic') RETURNING id
                """, Long.class);
        jdbc.update("""
                INSERT INTO app.mrr_data_quality_check_result(run_id,check_code,check_name,severity,issue_count)
                VALUES (?,'ARCHIVE_TEST','synthetic','WARNING',7)
                """, first);
        var interleaved = new DataRelationRepository(jdbc) {
            @Override public Map<String,Object> latestQualityRun() {
                var selected = super.latestQualityRun();
                jdbc.update("INSERT INTO app.mrr_data_quality_run(status,triggered_by) VALUES ('RUNNING','synthetic')");
                return selected;
            }
        };
        var overview = new DataRelationServiceImpl(interleaved).getOverview();
        assertThat(((Map<?,?>) overview.get("latestQualityRun")).get("id")).isEqualTo(first);
        assertThat((List<?>) overview.get("relationChecks"))
                .extracting(row -> (Long) ((Map<?,?>) row).get("issueCount")).containsExactly(7L);
        assertThat((List<?>) service.getOverview().get("relationChecks")).isEmpty();
    }

    @Test
    void scanPageObservationsSeparateMissingAndRepeatedValuesWithoutChangingLegacyMetric() {
        long id = jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('654333') RETURNING id", Long.class);
        jdbc.update("""
                INSERT INTO app.mr_scan(archive_id,bah,pages,uploadflag)
                SELECT ?,'654333',p,flag FROM (VALUES (NULL,1),(NULL,1),(3,1),(3,1),(3,1),(0,1),(3,0)) v(p,flag)
                """, id);
        var summary = (Map<String,Object>) service.getArchiveRelation(id).get("scanSummary");
        assertThat(summary).containsEntry("activeCount",6L).containsEntry("deletedCount",1L)
                .containsEntry("distinctPageCount",2L).containsEntry("duplicatePageCount",4L)
                .containsEntry("missingPageValueCount",2L).containsEntry("repeatedPageValueExcess",2L);
    }

    @Test void activeScanCursorTraversesDuplicateAndNullPagesWithoutOtherArchives() {
        long archive=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('654321') RETURNING id",Long.class);
        long other=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('654322') RETURNING id",Long.class);
        jdbc.update("""
                INSERT INTO app.mr_scan(archive_id,bah,pages,uploadflag,filename)
                SELECT ?,'654321',CASE WHEN n>53 THEN NULL ELSE n/2 END,1,'synthetic.jpg'
                FROM generate_series(1,56) n
                """,archive);
        jdbc.update("INSERT INTO app.mr_scan(archive_id,bah,pages,uploadflag,filename) VALUES (?,'654321',0,0,'inactive.jpg'),(?,'654322',0,1,'other.jpg')",archive,other);
        var ids=new java.util.ArrayList<Integer>();
        DataRelationService.ScanCursor cursor=null;
        do {
            var page=service.activeScanPage(archive,cursor==null?null:cursor.pages(),cursor==null?null:cursor.id(),7);
            assertThat(page.rows()).hasSizeLessThanOrEqualTo(7).allSatisfy(row-> {
                assertThat(((Number)row.get("archiveId")).longValue()).isEqualTo(archive);
                assertThat(row).doesNotContainKeys("filename","folder","oss_url","bah","sjh");
                ids.add(((Number)row.get("id")).intValue());
            });
            cursor=page.nextCursor();
        } while(cursor!=null && ids.size()<=56);
        assertThat(ids).containsExactlyElementsOf(jdbc.queryForList("SELECT id FROM app.mr_scan WHERE archive_id=? AND uploadflag<>0 ORDER BY pages,id",Integer.class,archive)).hasSize(56).doesNotHaveDuplicates();
        assertThatThrownBy(()->service.activeScanPage(archive,1,null,7)).isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
        assertThatThrownBy(()->service.activeScanPage(archive,null,null,101)).isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
    }

    @Test void shelfReconciliationSeparatesMissingMasterUnlinkedAndPatientLevelEvidence() {
        // Reproduce legacy dirty rows without invoking repair triggers, only in the rollback-only test transaction.
        jdbc.execute("SET LOCAL session_replication_role = replica");
        long first=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('7000123',NULL) RETURNING id",Long.class);
        long high=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10001234','7000124') RETURNING id",Long.class);
        jdbc.update("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10001234','7000125')");
        jdbc.update("INSERT INTO app.mr_statistics(bah,sjh,archive_id) VALUES ('07000123',NULL,NULL),('10001234','7000124',?),('10001234',NULL,NULL),('7000126',NULL,NULL)",high);
        jdbc.update("INSERT INTO app.mr_patient(bah,name) VALUES ('10001234','synthetic')");
        jdbc.update("INSERT INTO app.mr_archive_box_record(bah,sjh,archive_id,status) VALUES ('7000123','7000123',?,'MISSING')",first);
        jdbc.update("INSERT INTO app.mr_scan(bah,archive_id,uploadflag) VALUES ('7000123',?,1),('10001234',NULL,1)",first);
        jdbc.execute("SET LOCAL session_replication_role = origin");
        jdbc.update("""
                INSERT INTO app.mrr_shelf_evidence(evidence_ref,shelf_number,source_key,revision,state,artifact_ref,artifact_sha256,attested_by)
                VALUES ('00000000-0000-4000-8000-000000000009',7000127,'synthetic',1,'VACANT',
                        '00000000-0000-4000-8000-000000000001',repeat('a',64),42)
                """);
        jdbc.update("""
                INSERT INTO app.mrr_shelf_registration_event(shelf_number,source_key,revision,state,evidence_ref,actor_id)
                VALUES (7000127,'synthetic',1,'VACANT','00000000-0000-4000-8000-000000000009',42)
                """);
        var rows=service.reconcileShelves(7000123,7000127);
        assertThat(rows).hasSize(5);
        assertThat(rows.get(0)).containsEntry("master_state","PRESENT").containsEntry("statistics_state","UNLINKED_CANDIDATE")
            .containsEntry("box_state","LINKED_MATCH").containsEntry("box_exception_observed",true)
            .containsEntry("scan_state","LINKED_ACTIVE_OBSERVED");
        assertThat(rows.get(1)).containsEntry("statistics_state","LINKED_MATCH").containsEntry("patient_state","BAH_MATCH_OBSERVED")
            .containsEntry("scan_state","NO_LINKED_ACTIVE_OBSERVED");
        assertThat(rows.get(2)).containsEntry("statistics_state","NO_MATCH_OBSERVED").containsEntry("patient_state","BAH_MATCH_OBSERVED");
        assertThat(rows.get(3)).containsEntry("master_state","ABSENT").containsEntry("statistics_state","MASTER_UNRESOLVED")
            .containsEntry("scan_state","NOT_CHECKED").containsEntry("patient_state","NOT_CHECKED");
        assertThat(rows.get(4)).containsEntry("master_state","ABSENT").containsEntry("statistics_state","NO_MATCH_OBSERVED")
            .containsEntry("allocation_state","VACANT");
        assertThatThrownBy(()->service.reconcileShelves(1,51)).isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
        assertThatThrownBy(()->service.reconcileShelves(2,1)).isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class);
    }

    @Test void shelfReconciliationPreservesConflictsAndExplicitlyMarksSaturation() {
        jdbc.execute("SET LOCAL session_replication_role = replica");
        long first=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('7000200') RETURNING id",Long.class);
        long other=jdbc.queryForObject("INSERT INTO app.mr_archive(bah) VALUES ('7000201') RETURNING id",Long.class);
        jdbc.update("INSERT INTO app.mr_archive(bah,sjh) VALUES ('7000202',NULL),('10002222','7000202'),('7000203',NULL),('7000204',NULL)");
        jdbc.update("INSERT INTO app.mr_statistics(bah,archive_id) VALUES ('7000200',?),('7000201',?)",other,other);
        jdbc.update("INSERT INTO app.mr_statistics(bah,sjh) VALUES ('7000202','7000202'),('7000203','9999999')");
        jdbc.update("INSERT INTO app.mr_statistics(bah) SELECT '7000204' FROM generate_series(1,51)");
        jdbc.execute("SET LOCAL session_replication_role = origin");
        var rows=service.reconcileShelves(7000200,7000204);
        assertThat(rows.get(0)).containsEntry("statistics_state","LINK_TARGET_CONFLICT");
        assertThat(rows.get(1)).containsEntry("statistics_state","CODE_CONFLICT");
        assertThat(rows.get(2)).containsEntry("master_state","CONFLICT").containsEntry("statistics_state","MASTER_UNRESOLVED").containsEntry("patient_state","NOT_CHECKED");
        assertThat(rows.get(3)).containsEntry("statistics_state","CODE_CONFLICT");
        assertThat(rows.get(4)).containsEntry("statistics_state","LIMIT_REACHED");
        assertThat(rows).allSatisfy(row->assertThat(row).doesNotContainKeys("bah","archive_id","patient_name","filename","evidence_ref"));
        assertThat(service.reconcileShelves(Long.MAX_VALUE,Long.MAX_VALUE)).hasSize(1);
        assertThat(first).isNotEqualTo(other);
    }

    @Test void shelfSearchIncludesImplicitLowNumbersWithoutHidingConflicts() {
        jdbc.execute("SET LOCAL session_replication_role = replica");
        long low=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('07000300',NULL) RETURNING id",Long.class);
        long high=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10003000','7000301') RETURNING id",Long.class);
        long other=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10003000','7000302') RETURNING id",Long.class);
        jdbc.execute("SET LOCAL session_replication_role = origin");
        assertThat(service.searchArchives("SJH","7000300",20)).singleElement().satisfies(r->{
            assertThat(((Number)r.get("id")).longValue()).isEqualTo(low);
            assertThat(r.get("matchType")).isEqualTo("IMPLICIT_SHELF");
        });
        assertThat(service.searchArchives("SJH","7000301",20)).extracting(r->((Number)r.get("id")).longValue()).containsExactly(high);
        assertThat(service.searchArchives("SJH","7000302",20)).extracting(r->((Number)r.get("id")).longValue()).containsExactly(other);
        jdbc.execute("SET LOCAL session_replication_role = replica");
        long collision=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10003001','7000300') RETURNING id",Long.class);
        jdbc.execute("SET LOCAL session_replication_role = origin");
        assertThat(service.searchArchives("SJH","7000300",20)).extracting(r->((Number)r.get("id")).longValue()).containsExactlyInAnyOrder(low,collision);
    }

    @Test void exactPatientLinkAndUnlinkedSamplesAreDisjointEvenWithSameBah() {
        long first=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10004321','7043211') RETURNING id",Long.class);
        long other=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES ('10004321','7043212') RETURNING id",Long.class);
        int exact=jdbc.queryForObject("INSERT INTO app.mr_patient(bah,sjh,name,archive_id) VALUES ('10004321','7043211','Synthetic exact',?) RETURNING id",Integer.class,first);
        int unrelated=jdbc.queryForObject("INSERT INTO app.mr_patient(bah,sjh,name,archive_id) VALUES ('10004321','7043212','Synthetic other',?) RETURNING id",Integer.class,other);
        jdbc.update("INSERT INTO app.mr_patient(bah,name) SELECT '010004321','Synthetic candidate' FROM generate_series(1,51)");
        var rows=repository.patientRelationRows(first);
        assertThat(rows).hasSize(52).noneMatch(row->Objects.equals(row.get("id"),unrelated));
        assertThat(rows.stream().filter(row->"ARCHIVE_ID".equals(row.get("relationMode"))))
                .singleElement().satisfies(row->assertThat(row).containsEntry("id",exact).containsEntry("archiveId",Long.toString(first)));
        var detail=service.getArchiveRelation(first);
        assertThat((Map<String,Object>)detail.get("patientRelation")).containsEntry("state","LINKED").containsEntry("candidateTruncated",true);
        assertThat((List<Map<String,Object>>)detail.get("patients")).hasSize(50).allSatisfy(row->
                assertThat(row).containsEntry("bah","010004321").containsOnlyKeys("id","bah","sjh","relationMode"));
        assertThat((Map<String,Object>)service.getArchiveRelation(other).get("patientRelation")).containsEntry("state","LINKED");
    }

    @Test void overviewUsesPostgresStatisticsAndMarksEveryRelationEstimate() {
        jdbc.update("INSERT INTO app.mr_scan(bah,filename,folder,uploadflag) VALUES ('321','synthetic-overview.jpg','synthetic',1)");
        jdbc.execute("ANALYZE app.mr_scan");
        jdbc.execute("ANALYZE app.mr_archive");
        jdbc.execute("ANALYZE app.mr_statistics");
        jdbc.execute("ANALYZE app.mr_archive_box_record");
        var relations=(List<Map<String,Object>>)service.getOverview().get("relations");
        assertThat(relations).allSatisfy(row->assertThat(row.get("estimated")).isEqualTo(true));
        var scans=relations.stream().filter(row->"mr_scan".equals(row.get("tableName"))).findFirst().orElseThrow();
        assertThat(scans).containsKey("analyzedAt");
        assertThat(scans.get("estimatedMissingCount")).isEqualTo(scans.get("missingCount"));
        assertThat(scans.get("source")).isEqualTo("POSTGRES_STATISTICS");
        assertThat(repository.archiveCoverage("mr_statistics")).containsKeys("statistics_available","analyzed_at");
        assertThatThrownBy(()->repository.archiveCoverage("mr_scan; DELETE FROM app.mr_scan")).isInstanceOf(IllegalArgumentException.class);
    }
}
