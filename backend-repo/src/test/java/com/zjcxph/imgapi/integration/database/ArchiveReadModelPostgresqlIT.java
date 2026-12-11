package com.zjcxph.imgapi.integration.database;

import com.zjcxph.imgapi.common.AuthSession;
import com.zjcxph.imgapi.dto.resp.ArchiveReadSummaryV1;
import com.zjcxph.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.zjcxph.imgapi.repository.ArchiveIdentityObservationRepository;
import com.zjcxph.imgapi.repository.ArchiveReadObservationRepository;
import com.zjcxph.imgapi.security.MedicalAccess;
import com.zjcxph.imgapi.service.ArchiveReadAssemblyService;
import com.zjcxph.imgapi.service.ArchiveReadModel.CoverageState;
import com.zjcxph.imgapi.service.ArchiveReadModel.IdentityState;
import com.zjcxph.imgapi.service.ArchiveReadModel.LocationState;
import com.zjcxph.imgapi.service.ArchiveReadModel.PatientState;
import com.zjcxph.imgapi.service.ArchiveReadModel.RegistrationState;
import com.zjcxph.imgapi.service.impl.SearchServiceImpl;
import com.zjcxph.imgapi.utils.AuthContext;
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
    void failsClosedForConflictingMasterAndDistinguishesMissingMaster() {
        assertThat(assembler.observe(COMPETITOR_ID).identity().state()).isEqualTo(IdentityState.MASTER_NOT_FOUND);
        jdbc.update("INSERT INTO app.mr_archive(id,bah,sjh) VALUES (?,?,?)", COMPETITOR_ID, BAH, "0" + SJH);
        var conflict = assembler.observe(ARCHIVE_ID);
        assertThat(conflict.identity().state()).isEqualTo(IdentityState.REVIEW_REQUIRED);
        assertThat(conflict.patient().state()).isEqualTo(PatientState.NOT_OBSERVED);
        assertThat(conflict.registration().state()).isEqualTo(RegistrationState.NOT_OBSERVED);
        assertThat(conflict.images().state()).isEqualTo(CoverageState.NOT_OBSERVED);
        assertThat(conflict.physicalLocation().state()).isEqualTo(LocationState.NOT_OBSERVED);
    }
}
