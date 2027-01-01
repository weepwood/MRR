package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.integration.LegacyArchiveRows;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.weepwood.imgapi.audit.MedicalAuditAdmissionInterceptor;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.controller.SearchController;
import com.weepwood.imgapi.controller.ArchiveHistoryController;
import com.weepwood.imgapi.service.ArchiveHistoryService;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.interceptors.AuthorizationInterceptor;
import com.weepwood.imgapi.interceptors.LoginInterceptor;
import com.weepwood.imgapi.mapper.AuthUserMapper;
import com.weepwood.imgapi.service.DeveloperApiAccessService;
import com.weepwood.imgapi.service.DeveloperModeService;
import com.weepwood.imgapi.service.impl.SearchServiceImpl;
import com.weepwood.imgapi.utils.AuthContext;
import com.weepwood.imgapi.utils.JwtUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Synthetic fixtures only. Pending patient execution migration is explicitly excluded. */
@MybatisTest
@Import({ArchiveHistoryService.class, SearchServiceImpl.class, MedicalAuditAdmissionInterceptor.class})
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ExactPatientDisclosurePostgresqlIT extends PostgresqlIntegrationTestSupport {
    // MyBatis slices do not load JwtSecretConfiguration. Exercise real signing even in a fresh CI fork.
    @BeforeAll
    static void configureTestSigningKey() {
        JwtUtil.configure(UUID.randomUUID().toString());
    }

    private static final long MASTER=9_007_199_254_740_993L, OTHER=MASTER+1;
    private static final long ACTOR=987654320L;
    private static final String BAH="10100291", SJH="7400291", NAME="synthetic-p0-patient";
    private static final String USER="synthetic-p0-user";
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthUserMapper users;
    @Autowired SearchServiceImpl search;
    @Autowired ArchiveHistoryService history;
    @Autowired MedicalAuditAdmissionInterceptor audit;
    @Autowired PlatformTransactionManager transactions;
    private MockMvc mvc;

    @BeforeEach void setup() {
        if (Boolean.getBoolean("mrr.test.exact-patient.published-only")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.flyway_schema_history WHERE version='20261210140000'",Long.class)).isZero();
        }
        jdbc.update("INSERT INTO app.mr_archive(id,bah,sjh) VALUES (?,?,?)",MASTER,BAH,SJH);
        jdbc.update("INSERT INTO app.mr_patient(archive_id,bah,sjh,name,department) VALUES (?,?,?,?,?)",
                MASTER,BAH,SJH,NAME,"synthetic-department");
        for (String[] role : new String[][]{
                {"P0_BOTH","record:read,search:read"},{"P0_RECORD","record:read"},
                {"P0_SEARCH","search:read"},{"P0_INHERITED","record:manage,search:read"},
                {"P0_NONE","system:read"}}) {
            jdbc.update("INSERT INTO app.mr_auth_role(code,name,permissions) VALUES (?,?,?)",role[0],role[0],role[1]);
        }
        // Authentication re-reads the real database user/role on every request.
        jdbc.update("""
                INSERT INTO app.mr_auth_user(id,username,password_hash,role_code,status,must_change_password)
                VALUES (?,?,?,'ADMIN','active',false)
                """,ACTOR,USER,"!synthetic-disabled!");
        mvc=MockMvcBuilders.standaloneSetup(new SearchController(search), new ArchiveHistoryController(history))
                .addInterceptors(new LoginInterceptor(users,mock(DeveloperModeService.class),
                        mock(DeveloperApiAccessService.class)),new AuthorizationInterceptor(),audit).build();
    }

    @AfterEach void cleanup() {
        AuthContext.clear();
        jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT IF EXISTS ck_test_p0_disclosure");
        jdbc.update("DELETE FROM app.medical_audit_event WHERE actor_id=?",ACTOR);
        jdbc.update("DELETE FROM app.mr_auth_user WHERE id=?",ACTOR);
        jdbc.update("DELETE FROM app.mr_auth_role WHERE code IN ('P0_BOTH','P0_RECORD','P0_SEARCH','P0_INHERITED','P0_NONE')");
        jdbc.update("DELETE FROM app.mr_patient WHERE archive_id IN (?,?)",MASTER,OTHER);
        jdbc.update("DELETE FROM app.mr_archive WHERE id IN (?,?)",MASTER,OTHER);
    }

    private String token(String role) {
        jdbc.update("UPDATE app.mr_auth_user SET role_code=? WHERE id=?",role,ACTOR);
        var user=new AuthSession();
        user.setId(ACTOR);user.setUsername(USER);user.setRoleCode(role);
        user.setPasswordVersion(jdbc.queryForObject("SELECT password_version FROM app.mr_auth_user WHERE id=?",Integer.class,ACTOR));
        return JwtUtil.getToken(user);
    }
    private String trace() { return "synthetic-"+UUID.randomUUID(); }
    private ResultActions request(String jwt,String trace,long id,String bah,String sjh) throws Exception {
        return mvc.perform(get("/api/v1/search/archive-patient/"+id)
                .header("Authorization","Bearer "+jwt).requestAttr("requestId",trace)
                .param("bah",bah).param("sjh",sjh));
    }
    private void phases(String trace,String... expected) {
        assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=? ORDER BY phase",
                String.class,trace)).containsExactly(expected);
    }

    @ParameterizedTest(name="{0}: {1}")
    @CsvSource({"ADMIN,200","DOCTOR,200","NURSE,200","READER,403",
            "P0_BOTH,200","P0_RECORD,403","P0_SEARCH,403","P0_INHERITED,200","P0_NONE,403"})
    void realRoleMatrix(String role,int statusCode) throws Exception {
        String trace=trace();
        var result=request(token(role),trace,MASTER,BAH,SJH).andExpect(status().is(statusCode));
        if(statusCode==200) {
            result.andExpect(header().string("Cache-Control","private, no-store"))
                .andExpect(jsonPath("$.data.archiveId").value(Long.toString(MASTER)))
                .andExpect(jsonPath("$.data.state").value("LINKED"))
                .andExpect(jsonPath("$.data.patient.name").value(NAME))
                .andExpect(jsonPath("$.data.patient.idcard").doesNotExist())
                .andExpect(jsonPath("$.data.patient.chuangwei").doesNotExist())
                .andExpect(jsonPath("$.data.patient.sourceId").doesNotExist());
            phases(trace,"INTENT","OUTCOME");
        } else {
            assertThat(result.andReturn().getResponse().getContentAsString()).doesNotContain(NAME);
            phases(trace);
        }
    }

    @ParameterizedTest
    @CsvSource({"P0_SEARCH,200","P0_RECORD,403"})
    void exactSearchGetAndPostKeepSearchPermissionAndIdentity(String role, int expected) throws Exception {
        String card = "0".repeat(17) + "X";
        jdbc.update("UPDATE app.mr_patient SET idcard=? WHERE archive_id=?", card, MASTER);
        String jwt = token(role);
        String path = "/api/v1/search/getBAHByID";
        var post = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                .contentType("application/json").content("{\"idCard\":\"" + card + "\"}");
        for (var request : java.util.List.of(get(path + "/" + card), post)) {
            var result = mvc.perform(request.header("Authorization", "Bearer " + jwt).requestAttr("requestId", trace()))
                    .andExpect(status().is(expected));
            if (expected == 200) {
                result.andExpect(jsonPath("$.data.length()").value(1))
                        .andExpect(jsonPath("$.data[0].name").value(NAME))
                        .andExpect(jsonPath("$.data[0].bah").value(BAH));
            } else {
                assertThat(result.andReturn().getResponse().getContentAsString()).doesNotContain(NAME, card);
            }
        }
    }

    private static final String CARD = "00000120000202001X";

    private void anotherStay(String card, String bah, String sjh) {
        jdbc.update("UPDATE app.mr_patient SET idcard=? WHERE archive_id=?", CARD, MASTER);
        LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(id,bah,sjh) VALUES (?,?,?)", OTHER, bah, sjh);
        jdbc.update("INSERT INTO app.mr_patient(archive_id,bah,sjh,name,idcard) VALUES (?,?,?,?,?)",
                OTHER, bah, sjh, NAME, card);
    }

    @ParameterizedTest
    @CsvSource({"P0_BOTH,200","P0_RECORD,403","P0_SEARCH,403","P0_NONE,403"})
    void historyRequiresBothPermissionsAndDoesNotDiscloseCard(String role,int expected) throws Exception {
        anotherStay(CARD,"10100292","7400292");
        String trace = trace();
        var response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/v1/search/archive-history").contentType("application/json")
                        .content("{\"sjh\":\"0" + SJH + "\"}")
                        .header("Authorization","Bearer " + token(role)).requestAttr("requestId",trace))
                .andExpect(status().is(expected));
        if (expected == 200) {
            response.andExpect(header().string("Cache-Control","private, no-store"))
                    .andExpect(jsonPath("$.data.length()").value(2))
                    .andExpect(jsonPath("$.data[0].archiveId").value(String.valueOf(MASTER)))
                    .andExpect(jsonPath("$.data[1].sjh").value("7400292"));
            phases(trace,"INTENT","OUTCOME");
        } else {
            phases(trace);
        }
        assertThat(response.andReturn().getResponse().getContentAsString())
                .doesNotContain(CARD, "idCard", "patientId", "revision");
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.NullAndEmptySource
    @org.junit.jupiter.params.provider.ValueSource(strings={"00000120000202001x","00000120000202001X ",
            "000001200002020010","000001200002020","invalid","000000000000000000"})
    void sameNameAndBahDoNotJoinDifferentOrMissingDocuments(String otherCard) {
        anotherStay(otherCard,BAH,"7400292");
        assertThat(history.history(SJH,100)).extracting(row -> row.archiveId()).containsExactly(MASTER);
        jdbc.update("UPDATE app.mr_patient SET idcard=? WHERE archive_id=?",otherCard,MASTER);
        if (!com.weepwood.imgapi.dto.req.IdCardQueryRequest.validFormat(otherCard)
                || "000000000000000000".equals(otherCard)) {
            assertThat(history.history(SJH,100)).isEmpty();
        }
    }

    @ParameterizedTest
    @CsvSource({
            "2025-06-08,09:35,2025-06-08 09:35",
            "2025-06-08,' 9:35:04 ',2025-06-08 9:35:04",
            "2025-06-08,'   ',2025-06-08",
            "2025-06-08,,2025-06-08",
            "2025-06-01,2025-06-08 14:20,2025-06-08 14:20",
            ",09:35,09:35"
    })
    void patientCardAndHistoryUseDateAndTimeFromTheSameStay(String date, String time, String expected) {
        anotherStay(CARD, "10100292", "7400292");
        jdbc.update("UPDATE app.mr_patient SET ruyuan=DATE '2024-01-20' WHERE archive_id=?", MASTER);
        jdbc.update("UPDATE app.mr_patient SET ruyuan=CAST(? AS date), admissiontime=? WHERE archive_id=?",
                date, time, OTHER);
        assertThat(history.history(SJH, 100)).extracting(row -> row.admissionTime())
                .containsExactly("2024-01-20", expected);
        assertThat(search.observePatientByArchive(OTHER, "10100292", "7400292").header().admissionTime())
                .isEqualTo(expected);
    }

    // Roll back all six extra stays, even on failure. Other tests commit fixtures
    // for cross-connection checks and only remove MASTER and OTHER in cleanup().
    @Test
    @Transactional
    void historyKeepsAnchorThenOrdersFullDatesClocksAndUnknownTimesByCalendar() {
        anotherStay(CARD, BAH, "7400292");
        jdbc.update("UPDATE app.mr_patient SET ruyuan=DATE '2023-01-01' WHERE archive_id=?", MASTER);
        jdbc.update("UPDATE app.mr_patient SET ruyuan=DATE '2024-01-01', admissiontime='22:11' WHERE archive_id=?", OTHER);
        String[][] samples = {
                {"2025-01-01", "9:11:12"}, {"2026-01-01", null}, {null, "2025-01-01 11:05:01"},
                {"2025-01-01", null}, {null, "bad date"}, {"2025-01-01", "9:11:12.100"}
        };
        for (int i = 0; i < samples.length; i++) {
            String shelf = String.valueOf(7400293 + i);
            long id = OTHER + 1 + i;
            jdbc.update("INSERT INTO app.mr_archive(id,bah,sjh) VALUES (?,?,?)", id, BAH, shelf);
            jdbc.update("""
                    INSERT INTO app.mr_patient(archive_id,bah,sjh,name,idcard,ruyuan,admissiontime)
                    VALUES (?,?,?,?,?,CAST(? AS date),?)
                    """, id, BAH, shelf, NAME, CARD, samples[i][0], samples[i][1]);
        }
        assertThat(history.history(SJH, 100)).extracting(row -> row.sjh())
                .containsExactly(SJH, "7400294", "7400295", "7400298", "7400293", "7400296", "7400292", "7400297");
    }

    @Test void historyDoesNotDiscloseWhenAuditCannotBeWritten() throws Exception {
        anotherStay(CARD,BAH,"7400292");
        jdbc.execute("ALTER TABLE app.medical_audit_event ADD CONSTRAINT ck_test_p0_disclosure CHECK(actor_id<>987654320) NOT VALID");
        var response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/v1/search/archive-history").contentType("application/json")
                        .content("{\"sjh\":\"" + SJH + "\"}")
                        .header("Authorization","Bearer " + token("P0_BOTH")).requestAttr("requestId",trace()))
                .andExpect(status().isServiceUnavailable());
        assertThat(response.andReturn().getResponse().getContentAsString()).doesNotContain(NAME,CARD,SJH);
    }

    @Test void linkedOnlyAndNoFallbackToAnotherAdmission() {
        anotherStay(CARD,BAH,"7400292");
        assertThat(history.history("7400292",100)).extracting(row -> row.archiveId()).containsExactly(OTHER,MASTER);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> history.history(SJH,1))
                .isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class, error -> {
                    assertThat(error.getCode()).isEqualTo(409);
                    assertThat(error.getReasonCode()).isEqualTo("ARCHIVE_HISTORY_LIMIT");
                });
        jdbc.update("UPDATE app.mr_patient SET sjh='7400299' WHERE archive_id=?",MASTER);
        assertThat(history.history(SJH,100)).isEmpty();
        assertThat(history.history("7400292",100)).extracting(row -> row.archiveId()).containsExactly(OTHER);
    }

    @Test void ambiguousShelfHasNoHistoryEvenIfDocumentsAgree() {
        anotherStay(CARD,BAH,"0"+SJH);
        assertThat(history.history(SJH,100)).isEmpty();
    }

    @Test void wrongMasterAndWrongCodeNeverDisclose() throws Exception {
        String jwt=token("ADMIN");
        jdbc.update("INSERT INTO app.mr_archive(id,bah,sjh) VALUES (?,?,?)",OTHER,"10100292","7400292");
        for (long id : new long[]{MASTER,OTHER,OTHER+1}) {
            String trace=trace();
            request(jwt,trace,id,id==MASTER?"10100292":BAH,SJH)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.state").value("REVIEW_REQUIRED"))
                .andExpect(jsonPath("$.data.patient").isEmpty());
            phases(trace,"INTENT","OUTCOME");
        }
    }

    @Test void normalizedDuplicateMasterMustNotDisclose() throws Exception {
        LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(id,bah,sjh) VALUES (?,?,?)",OTHER,BAH,"0"+SJH);
        String trace=trace();
        request(token("ADMIN"),trace,MASTER,BAH,SJH).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("REVIEW_REQUIRED"))
                .andExpect(jsonPath("$.data.patient").isEmpty());
        phases(trace,"INTENT","OUTCOME");
    }

    @Test void concurrentCommitCannotMixIdentityAndPatientSnapshots() throws Exception {
        String jwt=token("ADMIN");
        var reader=new TransactionTemplate(transactions);
        reader.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        reader.setReadOnly(true);
        var writer=new TransactionTemplate(transactions);
        writer.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        reader.executeWithoutResult(tx -> {
            assertThat(jdbc.queryForObject("SHOW transaction_isolation",String.class)).isEqualTo("repeatable read");
            // Establish the old snapshot on connection A, then commit a competitor
            // and a new patient name together on independent connection B.
            int readerPid=jdbc.queryForObject("SELECT pg_backend_pid()",Integer.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_archive WHERE id=?",Long.class,OTHER)).isZero();
            writer.executeWithoutResult(w -> {
                assertThat(jdbc.queryForObject("SELECT pg_backend_pid()",Integer.class)).isNotEqualTo(readerPid);
                LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(id,bah,sjh) VALUES (?,?,?)",OTHER,BAH,"0"+SJH);
                jdbc.update("UPDATE app.mr_patient SET name='synthetic-new-name' WHERE archive_id=?",MASTER);
            });
            var old=search.getPatientByArchive(MASTER,BAH,SJH);
            assertThat(old.state()).isEqualTo("LINKED");
            assertThat(old.patient().name()).isEqualTo(NAME);
        });
        String trace=trace();
        request(jwt,trace,MASTER,BAH,SJH).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("REVIEW_REQUIRED"))
                .andExpect(jsonPath("$.data.patient").isEmpty());
        phases(trace,"INTENT","OUTCOME");
    }

    @Test void uncommittedCompetitorIsInvisibleButNextRequestFailsClosed() throws Exception {
        String jwt=token("ADMIN");
        var writer=new TransactionTemplate(transactions);
        var reader=new TransactionTemplate(transactions);
        reader.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        writer.executeWithoutResult(w -> {
            int writerPid=jdbc.queryForObject("SELECT pg_backend_pid()",Integer.class);
            LegacyArchiveRows.update(jdbc, "INSERT INTO app.mr_archive(id,bah,sjh) VALUES (?,?,?)",OTHER,BAH,"0"+SJH);
            jdbc.update("UPDATE app.mr_patient SET name='synthetic-new-name' WHERE archive_id=?",MASTER);
            reader.executeWithoutResult(r -> {
                assertThat(jdbc.queryForObject("SELECT pg_backend_pid()",Integer.class)).isNotEqualTo(writerPid);
                assertThat(jdbc.queryForObject("SHOW transaction_isolation",String.class)).isEqualTo("read committed");
                var old=search.getPatientByArchive(MASTER,BAH,SJH);
                assertThat(old.state()).isEqualTo("LINKED");
                assertThat(old.patient().name()).isEqualTo(NAME);
            });
        });
        String trace=trace();
        request(jwt,trace,MASTER,BAH,SJH).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("REVIEW_REQUIRED"))
                .andExpect(jsonPath("$.data.patient").isEmpty());
        phases(trace,"INTENT","OUTCOME");
    }

    @Test void committedRevocationRejectsSameJwt() throws Exception {
        String jwt=token("P0_BOTH");
        request(jwt,trace(),MASTER,BAH,SJH).andExpect(status().isOk());
        jdbc.update("UPDATE app.mr_auth_role SET permissions='record:read' WHERE code='P0_BOTH'");
        String denied=trace();
        var result=request(jwt,denied,MASTER,BAH,SJH).andExpect(status().isForbidden());
        assertThat(result.andReturn().getResponse().getContentAsString()).doesNotContain(NAME);
        phases(denied);
    }

    @Test void intentFailureReturns503WithoutDisclosure() throws Exception {
        jdbc.execute("ALTER TABLE app.medical_audit_event ADD CONSTRAINT ck_test_p0_disclosure CHECK(actor_id<>987654320) NOT VALID");
        String trace=trace();
        var result=request(token("ADMIN"),trace,MASTER,BAH,SJH)
                .andExpect(status().isServiceUnavailable()).andExpect(header().string("Cache-Control","private, no-store"));
        assertThat(result.andReturn().getResponse().getContentAsString()).doesNotContain(NAME);
        phases(trace);
    }

    @Test void outcomeFailureKeepsIntentAndReportsGap() throws Exception {
        jdbc.execute("ALTER TABLE app.medical_audit_event ADD CONSTRAINT ck_test_p0_disclosure CHECK(actor_id<>987654320 OR phase<>'OUTCOME') NOT VALID");
        Logger logger=(Logger)LoggerFactory.getLogger(MedicalAuditAdmissionInterceptor.class);
        var appender=new ListAppender<ILoggingEvent>();
        appender.start();logger.addAppender(appender);
        try {
            String trace=trace();
            request(token("ADMIN"),trace,MASTER,BAH,SJH).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.patient.name").value(NAME));
            phases(trace,"INTENT");
            assertThat(appender.list).anyMatch(e->e.getFormattedMessage().contains("Medical disclosure outcome unavailable"));
            assertThat(appender.list).noneMatch(e->e.getFormattedMessage().contains(NAME));
        } finally {
            logger.detachAppender(appender);appender.stop();
        }
    }
}
