package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.integration.LegacyArchiveRows;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.dto.resp.ArchiveReadSummaryV1;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository;
import com.weepwood.imgapi.repository.ArchiveReadObservationRepository;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ArchiveReadAssemblyService;
import com.weepwood.imgapi.service.ArchiveReadModel.CoverageState;
import com.weepwood.imgapi.service.ArchiveReadModel.IdentityState;
import com.weepwood.imgapi.service.ArchiveReadModel.LocationState;
import com.weepwood.imgapi.service.ArchiveReadModel.PatientState;
import com.weepwood.imgapi.service.ArchiveReadModel.RegistrationState;
import com.weepwood.imgapi.service.impl.SearchServiceImpl;
import com.weepwood.imgapi.utils.AuthContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({ArchiveReadAssemblyService.class, ArchiveIdentityObservationRepository.class,
        ArchiveReadObservationRepository.class, SearchServiceImpl.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ArchiveReadModelPostgresqlIT extends PostgresqlIntegrationTestSupport {
    private static final long ARCHIVE_ID = 9_007_199_254_740_993L;
    private static final long COMPETITOR_ID = ARCHIVE_ID + 1;
    private static final String BAH = "10100201";
    private static final String SJH = "7400201";

    @Autowired JdbcTemplate jdbc;
    @Autowired ArchiveReadAssemblyService assembler;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean MedicalAccess access;

    @BeforeEach
    void createFixture() {
        jdbc.update("INSERT INTO app.mr_archive(id,bah,sjh) VALUES (?,?,?)", ARCHIVE_ID, BAH, SJH);
        var actor = new AuthSession();
        actor.setId(7L);
        AuthContext.setCurrentUser(actor);
    }

    @AfterEach
    void removeFixture() {
        AuthContext.clear();
        jdbc.update("DELETE FROM app.mr_archive_box_record WHERE archive_id=?", ARCHIVE_ID);
        jdbc.update("DELETE FROM app.mr_scan WHERE archive_id=?", ARCHIVE_ID);
        jdbc.update("DELETE FROM app.mr_statistics WHERE archive_id=?", ARCHIVE_ID);
        jdbc.update("DELETE FROM app.mr_patient WHERE archive_id=?", ARCHIVE_ID);
        jdbc.update("DELETE FROM app.mr_archive WHERE id IN (?,?)", ARCHIVE_ID, COMPETITOR_ID);
        jdbc.update("DELETE FROM app.mr_archive WHERE bah=? AND (sjh='7400202' OR sjh BETWEEN '7500001' AND '7500052')",BAH);
    }

    @Test
    void composesRealSourceRowsAndSerializesOnlyTheSelectedScope() {
        int patient = jdbc.queryForObject("""
                INSERT INTO app.mr_patient(archive_id,bah,sjh,name)
                VALUES (?,?,?,'synthetic-patient') RETURNING id
                """, Integer.class, ARCHIVE_ID, BAH, SJH);
        int statistics = jdbc.queryForObject("""
                INSERT INTO app.mr_statistics(archive_id,bah,sjh,patientname,inpatientdepartment,pages,date)
                VALUES (?,?,?,'synthetic-statistics','synthetic-department',6,'2026-01-01') RETURNING id
                """, Integer.class, ARCHIVE_ID, BAH, SJH);
        jdbc.update("""
                INSERT INTO app.mr_archive_box_record(archive_id,bah,sjh,box_no)
                VALUES (?,?,?,'synthetic-box')
                """, ARCHIVE_ID, BAH, SJH);
        jdbc.update("""
                INSERT INTO app.mr_scan(archive_id,bah,sjh,uploadflag)
                SELECT ?,?,?,flag FROM (VALUES (1),(0),(NULL)) AS flags(flag)
                """, ARCHIVE_ID, BAH, SJH);

        var view = assembler.observe(ARCHIVE_ID);
        assertThat(view.identity().state()).isEqualTo(IdentityState.UNIQUE_OBSERVED);
        assertThat(view.patient().state()).isEqualTo(PatientState.LINKED);
        assertThat(view.patient().sourceId()).isEqualTo(Integer.toString(patient));
        assertThat(view.registration().state()).isEqualTo(RegistrationState.SINGLE_SOURCE_CANDIDATE);
        assertThat(view.registration().candidateStatisticsId()).isEqualTo(Integer.toString(statistics));
        assertThat(view.images().activeLinkedRowCount()).isEqualTo(1L);
        assertThat(view.physicalLocation().state()).isEqualTo(LocationState.LINKED_ROWS_OBSERVED);
        assertThat(view.physicalLocation().linkedCountLowerBound()).isEqualTo(1);

        var json = JsonMapper.builder().build();
        var relations = json.valueToTree(ArchiveReadSummaryV1.project(view, ArchiveReadSummaryV1.Scope.RELATION_STATUS));
        assertThat(relations.at("/identity/archiveId").isString()).isTrue();
        assertThat(relations.at("/identity/archiveId").asString()).isEqualTo(Long.toString(ARCHIVE_ID));
        assertThat(relations.at("/relations/registrationState").asString()).isEqualTo("SINGLE_SOURCE_CANDIDATE");
        assertThat(relations.toString()).doesNotContain("synthetic", "sourceId", "candidateStatisticsId", "boxNo");
        var identity = json.valueToTree(ArchiveReadSummaryV1.project(view, ArchiveReadSummaryV1.Scope.IDENTITY_ONLY));
        assertThat(identity.path("relations").isNull()).isTrue();
        assertThat(json.writeValueAsString(view)).isEqualTo("{}");
    }

    @Test
    void isolatesUncommittedChangesAndAppliesTheReadOnlySnapshotBudget() {
        when(access.require(7L, "system:manage", "record:manage", "system:read", "record:read", "search:read"))
                .thenAnswer(call -> {
                    assertThat(jdbc.queryForObject("SHOW transaction_read_only", String.class)).isEqualTo("on");
                    assertThat(jdbc.queryForObject("SHOW transaction_isolation", String.class)).isEqualTo("repeatable read");
                    assertThat(jdbc.queryForObject("SHOW statement_timeout", String.class)).isEqualTo("4s");
                    assertThat(jdbc.queryForObject("SHOW lock_timeout", String.class)).isEqualTo("1s");
                    return AuthContext.getCurrentUser();
                });

        new TransactionTemplate(transactions).executeWithoutResult(outer -> {
            int changed = jdbc.update("""
                    INSERT INTO app.mr_scan(archive_id,bah,sjh,uploadflag)
                    SELECT ?,?,?,1 FROM generate_series(1,1002)
                    """, ARCHIVE_ID, BAH, SJH);
            assertThat(changed).isEqualTo(1002);
            var beforeCommit = assembler.observe(ARCHIVE_ID);
            assertThat(beforeCommit.identity().state()).isEqualTo(IdentityState.UNIQUE_OBSERVED);
            assertThat(beforeCommit.patient().state()).isEqualTo(PatientState.UNLINKED);
            assertThat(beforeCommit.registration().state()).isEqualTo(RegistrationState.NO_LINKED_STATISTICS);
            assertThat(beforeCommit.images().activeLinkedRowCount()).isZero();
            assertThat(jdbc.queryForObject("SHOW transaction_read_only", String.class)).isEqualTo("off");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_scan WHERE archive_id=?", Long.class, ARCHIVE_ID))
                    .isEqualTo(1002L);
        });
        var afterCommit = assembler.observe(ARCHIVE_ID);
        assertThat(afterCommit.images().state()).isEqualTo(CoverageState.LIMIT_REACHED);
        assertThat(afterCommit.images().activeLinkedRowCount()).isNull();
        assertThat(afterCommit.images().activeLinkedRowCountLowerBound()).isEqualTo(1001L);
    }

    @Test
    void jdbcAndMybatisSeeOneSnapshotAcrossAConcurrentCommit() {
        var writer = new TransactionTemplate(transactions);
        writer.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        when(access.require(7L, "system:manage", "record:manage", "system:read", "record:read", "search:read"))
                .thenAnswer(call -> {
                    assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_patient WHERE archive_id=?",
                            Long.class, ARCHIVE_ID)).isZero();
                    writer.executeWithoutResult(status -> {
                        jdbc.update("INSERT INTO app.mr_patient(archive_id,bah,sjh) VALUES (?,?,?)",
                                ARCHIVE_ID, BAH, SJH);
                        jdbc.update("INSERT INTO app.mr_scan(archive_id,bah,sjh,uploadflag) VALUES (?,?,?,1)",
                                ARCHIVE_ID, BAH, SJH);
                    });
                    return AuthContext.getCurrentUser();
                })
                .thenReturn(AuthContext.getCurrentUser());

        var oldSnapshot = assembler.observe(ARCHIVE_ID);
        assertThat(oldSnapshot.patient().state()).isEqualTo(PatientState.UNLINKED);
        assertThat(oldSnapshot.images().activeLinkedRowCount()).isZero();
        var nextSnapshot = assembler.observe(ARCHIVE_ID);
        assertThat(nextSnapshot.patient().state()).isEqualTo(PatientState.LINKED);
        assertThat(nextSnapshot.images().activeLinkedRowCount()).isEqualTo(1L);
    }

    @Test
    void wrongSourceCodesNeverCountAsConsistentRelations() {
        jdbc.update("INSERT INTO app.mr_patient(archive_id,bah,sjh,name) VALUES (?,?,?,'synthetic-wrong')",ARCHIVE_ID,BAH,"7400202");
        LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_scan(archive_id,bah,sjh,uploadflag) VALUES (?,?,?,1)",ARCHIVE_ID,BAH,"7400202");
        jdbc.update("INSERT INTO app.mr_archive_box_record(archive_id,bah,sjh,box_no) VALUES (?,?,?,'synthetic-wrong')",ARCHIVE_ID,BAH,"7400202");
        // INSERT resolves by codes even with an explicit FK. A subsequent FK-only
        // change is accepted by the old trigger; reproduce historical wrong links.
        Long boxTarget=jdbc.queryForObject("SELECT archive_id FROM app.mr_archive_box_record WHERE box_no='synthetic-wrong'",Long.class);
        assertThat(boxTarget).isNotNull().isNotEqualTo(ARCHIVE_ID);
        assertThat(LegacyArchiveRows.update(jdbc, "UPDATE app.mr_archive_box_record SET archive_id=? WHERE box_no='synthetic-wrong'",ARCHIVE_ID)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT archive_id FROM app.mr_archive_box_record WHERE box_no='synthetic-wrong'",Long.class)).isEqualTo(ARCHIVE_ID);
        // Legacy registration trigger also projects codes into master; restore the
        // synthetic master to reproduce historical mismatched source evidence.
        LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_statistics(archive_id,bah,sjh,pages) VALUES (?,?,?,1)",ARCHIVE_ID,BAH,"7400299");
        LegacyArchiveRows.update(jdbc, "UPDATE app.mr_archive SET bah=?,sjh=? WHERE id=?",BAH,SJH,ARCHIVE_ID);
        var view=assembler.observe(ARCHIVE_ID);
        assertThat(view.identity().state()).isEqualTo(IdentityState.UNIQUE_OBSERVED);
        assertThat(view.patient().state()).isEqualTo(PatientState.REVIEW_REQUIRED);
        assertThat(view.patient().header()).isNull();
        assertThat(view.registration().state()).isEqualTo(RegistrationState.IDENTITY_REVIEW_REQUIRED);
        assertThat(view.registration().candidateStatisticsId()).isNull();
        assertThat(view.images().state()).isEqualTo(CoverageState.REVIEW_REQUIRED);
        assertThat(view.images().activeLinkedRowCount()).isNull();
        assertThat(view.physicalLocation().state()).isEqualTo(LocationState.REVIEW_REQUIRED);
        assertThat(view.physicalLocation().linkedCountLowerBound()).isNull();
        var projection=JsonMapper.builder().build().valueToTree(ArchiveReadSummaryV1.project(view,ArchiveReadSummaryV1.Scope.RELATION_STATUS));
        assertThat(projection.toString()).doesNotContain("synthetic-wrong","7400202","sourceId","candidateStatisticsId");
    }

    @Test
    void emptyInactiveAndBoundedSourcesRemainObservations() {
        var empty=assembler.observe(ARCHIVE_ID);
        assertThat(empty.patient().state()).isEqualTo(PatientState.UNLINKED);
        assertThat(empty.registration().state()).isEqualTo(RegistrationState.NO_LINKED_STATISTICS);
        assertThat(empty.images().activeLinkedRowCount()).isZero();
        assertThat(empty.physicalLocation().state()).isEqualTo(LocationState.NO_LINKED_ROWS);
        LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_scan(archive_id,bah,sjh,uploadflag) VALUES (?,?,?,0),(?,?,?,NULL)",
            ARCHIVE_ID,BAH,"7400202",ARCHIVE_ID,BAH,"7400202");
        assertThat(assembler.observe(ARCHIVE_ID).images().activeLinkedRowCount()).isZero();
        jdbc.update("INSERT INTO app.mr_statistics(archive_id,bah,sjh,pages) SELECT ?,?,?,1 FROM generate_series(1,2)",ARCHIVE_ID,BAH,SJH);
        assertThat(assembler.observe(ARCHIVE_ID).registration().state()).isEqualTo(RegistrationState.MULTIPLE_LINKED_SOURCES);
        jdbc.update("INSERT INTO app.mr_statistics(archive_id,bah,sjh,pages) SELECT ?,?,?,1 FROM generate_series(1,49)",ARCHIVE_ID,BAH,SJH);
        jdbc.update("INSERT INTO app.mr_archive_box_record(archive_id,bah,sjh,box_no) SELECT ?,?,(7500000+n)::text,'synthetic-'||n FROM generate_series(1,52) n",ARCHIVE_ID,BAH);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_archive_box_record WHERE archive_id=? AND sjh BETWEEN '7500001' AND '7500052'",Long.class,ARCHIVE_ID)).isZero();
        assertThat(LegacyArchiveRows.update(jdbc, "UPDATE app.mr_archive_box_record SET archive_id=? WHERE sjh BETWEEN '7500001' AND '7500052'",ARCHIVE_ID)).isEqualTo(52);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_archive_box_record WHERE archive_id=?",Long.class,ARCHIVE_ID)).isEqualTo(52L);
        var limit=assembler.observe(ARCHIVE_ID);
        assertThat(limit.registration().state()).isEqualTo(RegistrationState.LIMIT_REACHED);
        assertThat(limit.registration().linkedCountLowerBound()).isEqualTo(51);
        assertThat(limit.physicalLocation().state()).isEqualTo(LocationState.LIMIT_REACHED);
        assertThat(limit.physicalLocation().linkedCountLowerBound()).isEqualTo(51);
    }

    @Test
    void failsClosedForConflictingMasterAndDistinguishesMissingMaster() {
        assertThat(assembler.observe(COMPETITOR_ID).identity().state()).isEqualTo(IdentityState.MASTER_NOT_FOUND);
        LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(id,bah,sjh) VALUES (?,?,?)", COMPETITOR_ID, BAH, "0" + SJH);
        var conflict = assembler.observe(ARCHIVE_ID);
        assertThat(conflict.identity().state()).isEqualTo(IdentityState.REVIEW_REQUIRED);
        assertThat(conflict.patient().state()).isEqualTo(PatientState.NOT_OBSERVED);
        assertThat(conflict.registration().state()).isEqualTo(RegistrationState.NOT_OBSERVED);
        assertThat(conflict.images().state()).isEqualTo(CoverageState.NOT_OBSERVED);
        assertThat(conflict.physicalLocation().state()).isEqualTo(LocationState.NOT_OBSERVED);
    }
}
