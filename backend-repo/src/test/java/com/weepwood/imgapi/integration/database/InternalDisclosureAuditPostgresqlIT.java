package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.audit.MedicalAuditAdmissionInterceptor;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.controller.*;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.interceptors.AuthorizationInterceptor;
import com.weepwood.imgapi.service.*;
import com.weepwood.imgapi.mapper.SearchMapper;
import com.weepwood.imgapi.service.PatientService;
import com.weepwood.imgapi.security.MedicalAccess;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.http.MediaType;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@MybatisTest
@Import(MedicalAuditAdmissionInterceptor.class)
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class InternalDisclosureAuditPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired MedicalAuditAdmissionInterceptor gate;
    static final long ACTOR=987654321L;
    final ImageContentService images=mock(ImageContentService.class);
    final ArchiveExportService archiveExports=mock(ArchiveExportService.class);
    final DataExchangeExportService exports=mock(DataExchangeExportService.class);
    final SearchMapper patients=mock(SearchMapper.class);

    @ParameterizedTest
    @ValueSource(strings = {"getBAHByEncryptID", "getBAHByEncryptIDLegacy"})
    void encryptedSearchRequiresPermissionAndCommittedAuditBeforeLookup(String method) throws Exception {
        String trace = "synthetic-" + UUID.randomUUID();
        String path = "/api/v1/search/" + method;
        String now = Long.toString(java.time.Instant.now().getEpochSecond());
        var search = mock(SearchService.class);
        var controller = new SearchController(search);
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "secretKey", "synthetic");
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "legacyEncryptIdEnabled", true);
        var mvc = MockMvcBuilders.standaloneSetup(controller)
                .addFilters(new com.weepwood.imgapi.config.FilterConfig().externalArchivePrivacyFilter().getFilter())
                .addInterceptors(new AuthorizationInterceptor(), gate).build();
        var actor = new AuthSession();
        actor.setId(ACTOR);
        actor.setRoleCode("OPERATOR");
        actor.setPermissions(java.util.List.of("record:read"));
        java.util.function.Supplier<MockHttpServletRequestBuilder> request = () -> get(path)
                .queryParam("EncryptID", "synthetic-input").queryParam("userId", "synthetic-caller")
                .queryParam("iv", "synthetic-iv").queryParam("timestamp", now);
        String session = AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE;
        String phases = "SELECT phase FROM app.medical_audit_event WHERE request_id=? AND actor_id=? AND route=?";
        String identity = "0".repeat(15);
        try (var aes = mockStatic(com.weepwood.imgapi.utils.AESUtil.class)) {
            mvc.perform(request.get()).andExpect(status().isUnauthorized())
                    .andExpect(header().string("Cache-Control", "private, no-store"));
            mvc.perform(request.get().requestAttr(session, actor)).andExpect(status().isForbidden())
                    .andExpect(header().string("Referrer-Policy", "no-referrer"));
            actor.setPermissions(java.util.List.of("search:read"));
            mvc.perform(request.get().requestAttr(session, actor)).andExpect(status().isServiceUnavailable());
            aes.verifyNoInteractions();
            verifyNoInteractions(search);

            if (method.endsWith("Legacy")) {
                aes.when(() -> com.weepwood.imgapi.utils.AESUtil.decryptIdCard(
                        "synthetic-input", "synthetic-iv", "synthetic-caller", "synthetic")).thenReturn(identity);
            } else {
                aes.when(() -> com.weepwood.imgapi.utils.AESUtil.decryptIdCardWithTimestamp(
                        "synthetic-input", "synthetic-iv", "synthetic-caller", now, "synthetic")).thenReturn(identity);
            }
            when(search.getBAHByID(identity)).thenAnswer(call -> {
                assertThat(jdbc.queryForList(phases, String.class, trace, ACTOR, path)).containsExactly("INTENT");
                return java.util.List.of();
            });
            mvc.perform(request.get().requestAttr(session, actor).requestAttr("requestId", trace))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                    .andExpect(header().string("Cache-Control", "private, no-store"));
            verify(search).getBAHByID(identity);
            assertThat(jdbc.queryForList(phases, String.class, trace, ACTOR, path))
                    .containsExactlyInAnyOrder("INTENT", "OUTCOME");
            assertThat(jdbc.queryForList("SELECT target FROM app.medical_audit_event WHERE request_id=?", String.class, trace))
                    .hasSize(2).allSatisfy(target -> assertThat(target).isNotBlank()
                            .doesNotContain("synthetic-input", "synthetic-caller", "synthetic-iv", identity));
        } finally {
            jdbc.update("DELETE FROM app.medical_audit_event WHERE request_id=?", trace);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/batch-lookup", "/batch-lookup/export"})
    void boxListRequiresReadAndCommittedAuditBeforeReturningLocations(String suffix) throws Exception {
        String path = "/api/v1/archive-box-records" + suffix;
        String trace = "synthetic-" + UUID.randomUUID();
        String body = """
                {"items":[{"sjh":"synthetic-shelf-0001"}]}
                """;
        var boxes = mock(ArchiveBoxRecordService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new ArchiveBoxRecordController(boxes))
                .addFilters(new com.weepwood.imgapi.config.FilterConfig().externalArchivePrivacyFilter().getFilter())
                .addInterceptors(new AuthorizationInterceptor(), gate).build();
        var actor = new AuthSession();
        actor.setId(ACTOR);
        actor.setPermissions(java.util.List.of());
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)
                        .requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, actor).requestAttr("requestId", trace))
                .andExpect(status().isForbidden())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"));
        actor.setPermissions(java.util.List.of("record:read"));
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)
                        .requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, actor))
                .andExpect(status().isServiceUnavailable());
        verifyNoInteractions(boxes);
        try {
            when(boxes.lookupBatch(any())).thenAnswer(call -> {
                assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=?",
                        String.class, trace)).containsExactly("INTENT");
                return java.util.List.of();
            });
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)
                            .requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, actor).requestAttr("requestId", trace))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "private, no-store"))
                    .andExpect(header().string("Referrer-Policy", "no-referrer"));
            verify(boxes).lookupBatch(any());
            assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=? AND route=? "
                    + "AND target NOT LIKE '%synthetic-shelf%' ORDER BY phase", String.class, trace, path))
                    .containsExactly("INTENT", "OUTCOME");
        } finally {
            jdbc.update("DELETE FROM app.medical_audit_event WHERE request_id=?", trace);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/batch-query", "/batch-query/export/csv"})
    void statisticsBatchNeedsStatisticsReadAndAuditBeforeDisclosure(String suffix) throws Exception {
        var statistics = mock(StatisticsService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new StatisticsController(statistics))
                .addFilters(new com.weepwood.imgapi.config.FilterConfig().externalArchivePrivacyFilter().getFilter())
                .addInterceptors(new AuthorizationInterceptor(), gate).build();
        String path = "/api/v1/statistics" + suffix;
        String trace = "synthetic-" + UUID.randomUUID();
        var actor = new AuthSession();
        actor.setId(ACTOR);
        actor.setPermissions(java.util.List.of("record:read"));
        java.util.function.Supplier<MockHttpServletRequestBuilder> request = () -> post(path)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"batch":[{"sjh":"synthetic-shelf-0001"}]}
                        """).requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, actor);
        mvc.perform(request.get().requestAttr("requestId", trace)).andExpect(status().isForbidden())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"));
        actor.setPermissions(java.util.List.of("statistics:read"));
        mvc.perform(request.get()).andExpect(status().isServiceUnavailable());
        verifyNoInteractions(statistics);
        String phases = "SELECT phase FROM app.medical_audit_event WHERE request_id=? AND route=? "
                + "AND target NOT LIKE '%synthetic-shelf%' ORDER BY phase";
        try {
            when(statistics.getBatchExportCount(any())).thenReturn(0L);
            org.mockito.stubbing.Answer<Object> admitted = call -> {
                assertThat(jdbc.queryForList(phases, String.class, trace, path)).containsExactly("INTENT");
                return suffix.endsWith("csv") ? java.util.List.of() : null;
            };
            doAnswer(admitted).when(statistics).getBatchPage(any(), any(), any());
            doAnswer(admitted).when(statistics).findBatchForExport(any());
            mvc.perform(request.get().requestAttr("requestId", trace)).andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "private, no-store"))
                    .andExpect(header().string("Referrer-Policy", "no-referrer"));
            if (suffix.endsWith("csv")) { verify(statistics).findBatchForExport(any()); }
            else { verify(statistics).getBatchPage(any(), any(), any()); }
            assertThat(jdbc.queryForList(phases, String.class, trace, path)).containsExactly("INTENT", "OUTCOME");
        } finally {
            jdbc.update("DELETE FROM app.medical_audit_event WHERE request_id=?", trace);
        }
    }

    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new ImageContentController(images),
                new ArchiveExportController(archiveExports),
                new DataExchangeController(mock(PatientImportService.class),mock(StatisticsDataExchangeService.class),
                        mock(ArchiveBoxDataExchangeService.class),mock(ScanDataExchangeService.class),exports),
                new PatientController(new PatientService(patients, mock(MedicalAccess.class)),mock(PatientImportService.class),mock(PatientAnalyticsService.class)))
                .addInterceptors(gate).build();
    }

    private MockHttpServletRequestBuilder admitted(MockHttpServletRequestBuilder request,String trace) {
        var actor=new AuthSession();actor.setId(ACTOR);actor.setRoleCode("ADMIN");
        return request.requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,actor).requestAttr("requestId",trace);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void exportOutcomeIsRecordedOnceWithOrWithoutMvcRedispatch(boolean redispatch) throws Exception {
        var request = new org.springframework.mock.web.MockHttpServletRequest("GET", "/api/v1/archive-exports/jobs/synthetic/download");
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        var actor = new AuthSession();
        actor.setId(ACTOR);
        String trace = "synthetic-" + UUID.randomUUID();
        request.setAttribute(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE, actor);
        request.setAttribute("requestId", trace);
        request.setAttribute(org.springframework.web.servlet.HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,
                "/api/v1/archive-exports/jobs/{id}/download");
        request.setAsyncSupported(true);
        var handler = new org.springframework.web.method.HandlerMethod(
                new ArchiveExportJobController(mock(ArchiveExportJobService.class), mock(DeploymentReadinessService.class)),
                "download", String.class, String.class, jakarta.servlet.http.HttpServletRequest.class);
        try {
            assertThat(gate.preHandle(request, response, handler)).isTrue();
            var transfer = new com.weepwood.imgapi.audit.ExportTransferAudit(request, "synthetic", 0, 8,
                    com.weepwood.imgapi.audit.ExportTransferAudit.Count.RECORDED);
            var async = request.startAsync(request, response);
            gate.afterConcurrentHandlingStarted(request, response, handler);
            transfer.start();
            transfer.wrote(redispatch ? 8 : 3);
            if (redispatch) {
                transfer.finish();
                gate.afterCompletion(request, response, handler, null);
            }
            async.complete();
            assertThat(jdbc.queryForList("SELECT observation FROM app.medical_audit_event WHERE request_id=? ORDER BY phase",
                    String.class, trace)).containsExactly("ADMITTED", redispatch ? "HTTP_COMPLETED" : "HTTP_EXCEPTION");
        } finally {
            jdbc.update("DELETE FROM app.medical_audit_event WHERE request_id=?", trace);
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"image","zip","csv","csv-post","idcard"})
    void dedicatedLedgerFailurePreventsActualMvcDisclosure(String action) throws Exception {
        String trace="synthetic-"+UUID.randomUUID();
        when(images.open(42)).thenReturn(new ImageContentService.ImageContent(
                new java.io.ByteArrayInputStream(new byte[]{1,2,3}),"synthetic.jpg",MediaType.IMAGE_JPEG,3L));
        when(archiveExports.prepareArchive(anyString(),anyString())).thenReturn(new ArchiveExportService.BatchZipExport(java.util.List.of(new com.weepwood.imgapi.entity.PathDO())));
        var request=switch(action) {
            case "image"->get("/api/v1/img/content/42");
            case "zip"->get("/api/v1/archive-exports/zip").param("bah","7654316");
            case "csv"->get("/api/v1/data-exchange/patients/export/csv").param("keyword","synthetic-private");
            case "csv-post"->post("/api/v1/data-exchange/patients/export/csv").contentType(MediaType.APPLICATION_JSON).content("{\"keyword\":\"synthetic-private\"}");
            case "idcard"->get("/api/v1/patients/idcard/990000200001010001");
            default->throw new AssertionError(action);
        };
        try {
            jdbc.execute("ALTER TABLE app.medical_audit_event ADD CONSTRAINT ck_test_internal_audit_reject CHECK(actor_id<>987654321) NOT VALID");
            mvc().perform(admitted(request,trace)).andExpect(status().isServiceUnavailable());
            verifyNoInteractions(images,archiveExports,exports,patients);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.medical_audit_event WHERE request_id=?",Long.class,trace)).isZero();
            // Template download is not disclosure and must remain available.
            mvc().perform(admitted(get("/api/v1/data-exchange/patients/template"),trace)).andExpect(status().isOk());
        } finally {
            jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT IF EXISTS ck_test_internal_audit_reject");
            jdbc.update("DELETE FROM app.medical_audit_event WHERE request_id=?",trace);
        }
    }

    @Test void censusDisclosureRequiresBothPermissionsAndDurableAdmission() throws Exception {
        String trace="synthetic-"+UUID.randomUUID();
        var query=mock(CensusQueryService.class);
        var mvc=MockMvcBuilders.standaloneSetup(new CensusQueryController(query))
            .addInterceptors(new AuthorizationInterceptor(),gate).build();
        String path="/api/v1/system/data-relations/census/shelf/42/matrix";
        var actor=new AuthSession(); actor.setId(ACTOR); actor.setPermissions(java.util.List.of("system:manage"));
        mvc.perform(get(path).requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,actor).requestAttr("requestId",trace))
            .andExpect(status().isForbidden());
        verifyNoInteractions(query);
        try {
            jdbc.execute("ALTER TABLE app.medical_audit_event ADD CONSTRAINT ck_test_census_audit_reject CHECK(actor_id<>987654321) NOT VALID");
            mvc.perform(admitted(get(path),trace)).andExpect(status().isServiceUnavailable());
            verifyNoInteractions(query);
            jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT ck_test_census_audit_reject");
            when(query.shelfMatrix(42,0,"ALL",50)).thenAnswer(call->{
                assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=?",String.class,trace)).containsExactly("INTENT");
                return new CensusQueryService.Page(java.util.List.of(),null);
            });
            mvc.perform(admitted(get(path),trace)).andExpect(status().isOk()).andExpect(header().string("Cache-Control","private, no-store"));
            assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=? ORDER BY phase",String.class,trace))
                .containsExactly("INTENT","OUTCOME");
        } finally {
            jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT IF EXISTS ck_test_census_audit_reject");
            jdbc.update("DELETE FROM app.medical_audit_event WHERE request_id=?",trace);
        }
    }

    @Test void censusShelfGroupDisclosureIsAuditedBeforeQuery() throws Exception {
        var query=mock(CensusQueryService.class);
        var mvc=MockMvcBuilders.standaloneSetup(new CensusQueryController(query))
            .addInterceptors(new AuthorizationInterceptor(),gate).build();
        var paths=java.util.List.of("/api/v1/system/data-relations/census/scan/42/shelf-groups",
            "/api/v1/system/data-relations/census/scan/42/shelf-groups/123/issues");
        for(String path:paths) {
            String trace="synthetic-"+UUID.randomUUID();
            var actor=new AuthSession(); actor.setId(ACTOR); actor.setPermissions(java.util.List.of("system:manage"));
            mvc.perform(get(path).requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,actor).requestAttr("requestId",trace))
                .andExpect(status().isForbidden());
            verifyNoInteractions(query);
            try {
                jdbc.execute("ALTER TABLE app.medical_audit_event ADD CONSTRAINT ck_test_census_group_reject CHECK(actor_id<>987654321) NOT VALID");
                mvc.perform(admitted(get(path),trace)).andExpect(status().isServiceUnavailable());
                verifyNoInteractions(query);
                jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT ck_test_census_group_reject");
                when(query.scanShelfGroups(42,-1,50)).thenAnswer(call->{
                    assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=?",String.class,trace)).containsExactly("INTENT");
                    return new CensusQueryService.ShelfGroups(new CensusQueryService.Page(java.util.List.of(),null),0,0,0,0,true);
                });
                when(query.scanShelfIssues(42,123,null,50)).thenAnswer(call->{
                    assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=?",String.class,trace)).containsExactly("INTENT");
                    return new CensusQueryService.Page(java.util.List.of(),null);
                });
                mvc.perform(admitted(get(path),trace)).andExpect(status().isOk()).andExpect(header().string("Cache-Control","private, no-store"));
                assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=? ORDER BY phase",String.class,trace)).containsExactly("INTENT","OUTCOME");
            } finally {
                jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT IF EXISTS ck_test_census_group_reject");
                jdbc.update("DELETE FROM app.medical_audit_event WHERE request_id=?",trace);
                reset(query);
            }
        }
    }

    @Test void archiveReconciliationRequiresAudit() throws Exception {
        var service=mock(ArchiveReconciliationService.class);
        var mvc=MockMvcBuilders.standaloneSetup(new ArchiveReconciliationController(service))
            .addInterceptors(new AuthorizationInterceptor(),gate).build();
        String base="/api/v1/system/data-relations/reconciliation";
        for(String path:java.util.List.of(base+"/rows?kind=MASTER",base+"/rows?kind=PATIENT",base+"/master/42/support",base+"/sources/STATISTICS/42/fusion-preview")) {
            String trace="synthetic-"+UUID.randomUUID();
            var actor=new AuthSession();actor.setId(ACTOR);actor.setPermissions(java.util.List.of("system:manage"));
            mvc.perform(get(path).requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,actor).requestAttr("requestId",trace))
                .andExpect(status().isForbidden());
            verifyNoInteractions(service);
            try {
                jdbc.execute("ALTER TABLE app.medical_audit_event ADD CONSTRAINT ck_test_reconcile_reject CHECK(actor_id<>987654321) NOT VALID");
                mvc.perform(admitted(get(path),trace)).andExpect(status().isServiceUnavailable());
                verifyNoInteractions(service);
                jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT ck_test_reconcile_reject");
                when(service.page("MASTER",null,null,50)).thenAnswer(call->{
                    assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=?",String.class,trace)).containsExactly("INTENT");
                    return new ArchiveReconciliationService.Page(java.util.List.of(),"42",null);
                });
                when(service.page("PATIENT",null,null,50)).thenAnswer(call->{
                    assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=?",String.class,trace)).containsExactly("INTENT");
                    return new ArchiveReconciliationService.Page(java.util.List.of(),"42",null);
                });
                when(service.support(42)).thenAnswer(call->{
                    assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=?",String.class,trace)).containsExactly("INTENT");
                    return java.util.Map.of("master_id","42");
                });
                when(service.fusionPreview("STATISTICS",42)).thenAnswer(call->{
                    assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=?",String.class,trace)).containsExactly("INTENT");
                    return new ArchiveReconciliationService.FusionPreview(java.util.Map.of("source_id","42"),java.util.List.of());
                });
                mvc.perform(admitted(get(path),trace)).andExpect(status().isOk()).andExpect(header().string("Cache-Control","private, no-store"));
                assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=? ORDER BY phase",String.class,trace)).containsExactly("INTENT","OUTCOME");
            } finally {
                jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT IF EXISTS ck_test_reconcile_reject");
                jdbc.update("DELETE FROM app.medical_audit_event WHERE request_id=?",trace);
                reset(service);
            }
        }
    }

    @Test void censusRepairAdmissionRequiresPermissionsAndAudit() throws Exception {
        String trace="synthetic-"+UUID.randomUUID();
        var repair=mock(DataQualityRepairOrderService.class);
        var mvc=MockMvcBuilders.standaloneSetup(new CensusRepairController(repair))
            .addInterceptors(new AuthorizationInterceptor(),gate).build();
        String path="/api/v1/system/data-relations/census/scan/42/issues/123/repair";
        String token="a".repeat(64);
        String body="{\"confirmationToken\":\""+token+"\"}";
        var actor=new AuthSession();actor.setId(ACTOR);actor.setPermissions(java.util.List.of("system:manage"));
        mvc.perform(get(path).requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,actor).requestAttr("requestId",trace))
            .andExpect(status().isForbidden());
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)
            .requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,actor).requestAttr("requestId",trace))
            .andExpect(status().isForbidden());
        verifyNoInteractions(repair);
        try {
            jdbc.execute("ALTER TABLE app.medical_audit_event ADD CONSTRAINT ck_test_census_repair_reject CHECK(actor_id<>987654321) NOT VALID");
            mvc.perform(admitted(get(path),trace)).andExpect(status().isServiceUnavailable());
            mvc.perform(admitted(post(path).contentType(MediaType.APPLICATION_JSON).content(body),trace))
                .andExpect(status().isServiceUnavailable());
            verifyNoInteractions(repair);
            jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT ck_test_census_repair_reject");
            when(repair.previewCensus(42,123)).thenAnswer(call->{
                assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=?",String.class,trace+"-get")).containsExactly("INTENT");
                return new DataQualityRepairOrderService.CensusPreview("42","123","456","789",1,token);
            });
            when(repair.proposeCensus(42,123,token,ACTOR)).thenAnswer(call->{
                assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=?",String.class,trace+"-post")).containsExactly("INTENT");
                return new DataQualityRepairOrderService.Order(1L,null,123,789L,"PROPOSED",ACTOR,null,null,"mr_scan","123","42","1");
            });
            mvc.perform(admitted(get(path),trace+"-get")).andExpect(status().isOk()).andExpect(header().string("Cache-Control","private, no-store"));
            com.weepwood.imgapi.utils.AuthContext.setCurrentUser(actor);
            try {
                mvc.perform(admitted(post(path).contentType(MediaType.APPLICATION_JSON).content(body),trace+"-post"))
                    .andExpect(status().isOk()).andExpect(header().string("Cache-Control","private, no-store"));
            } finally {
                com.weepwood.imgapi.utils.AuthContext.clear();
            }
            for(String suffix:java.util.List.of("-get","-post"))
                assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=? ORDER BY phase",String.class,trace+suffix))
                    .containsExactly("INTENT","OUTCOME");
        } finally {
            jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT IF EXISTS ck_test_census_repair_reject");
            jdbc.update("DELETE FROM app.medical_audit_event WHERE request_id IN (?,?,?)",trace,trace+"-get",trace+"-post");
        }
    }

    @Test void censusRecheckDisclosureRequiresAudit() throws Exception {
        String trace="synthetic-"+UUID.randomUUID();
        var service=mock(CensusRecheckService.class);
        var mvc=MockMvcBuilders.standaloneSetup(new CensusRecheckController(service))
            .addInterceptors(new AuthorizationInterceptor(),gate).build();
        String path="/api/v1/system/data-relations/census/rechecks/SCAN/42/123";
        var actor=new AuthSession();actor.setId(ACTOR);actor.setPermissions(java.util.List.of("system:manage"));
        mvc.perform(get(path).requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,actor).requestAttr("requestId",trace))
            .andExpect(status().isForbidden());
        verifyNoInteractions(service);
        try {
            jdbc.execute("ALTER TABLE app.medical_audit_event ADD CONSTRAINT ck_test_census_recheck_reject CHECK(actor_id<>987654321) NOT VALID");
            mvc.perform(admitted(get(path),trace)).andExpect(status().isServiceUnavailable());
            verifyNoInteractions(service);
            jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT ck_test_census_recheck_reject");
            when(service.recheck("SCAN",42,123)).thenAnswer(call->{
                assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=?",String.class,trace)).containsExactly("INTENT");
                return new CensusRecheckService.Recheck("CURRENT_LINK_MATCH","SAME_SHELF_OBSERVED","old","now",java.util.List.of());
            });
            mvc.perform(admitted(get(path),trace)).andExpect(status().isOk()).andExpect(header().string("Cache-Control","private, no-store"));
            assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=? ORDER BY phase",String.class,trace))
                .containsExactly("INTENT","OUTCOME");
        } finally {
            jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT IF EXISTS ck_test_census_recheck_reject");
            jdbc.update("DELETE FROM app.medical_audit_event WHERE request_id=?",trace);
        }
    }

    @Test void censusReviewRequiresAuditAndExplicitRevision() throws Exception {
        String trace="synthetic-"+UUID.randomUUID();
        var review=mock(CensusReviewService.class);
        var mvc=MockMvcBuilders.standaloneSetup(new CensusReviewController(review))
            .setControllerAdvice(new com.weepwood.imgapi.handler.GlobalExceptionHandler())
            .addInterceptors(new AuthorizationInterceptor(),gate).build();
        String path="/api/v1/system/data-relations/census/reviews/SCAN/42/123";
        String body="{\"expectedRevision\":0,\"action\":\"CONFIRM\"}";
        var actor=new AuthSession();actor.setId(ACTOR);actor.setPermissions(java.util.List.of("system:manage"));
        mvc.perform(get(path).requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,actor).requestAttr("requestId",trace))
            .andExpect(status().isForbidden());
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)
            .requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,actor).requestAttr("requestId",trace))
            .andExpect(status().isForbidden());
        verifyNoInteractions(review);
        try {
            jdbc.execute("ALTER TABLE app.medical_audit_event ADD CONSTRAINT ck_test_census_review_reject CHECK(actor_id<>987654321) NOT VALID");
            mvc.perform(admitted(get(path),trace)).andExpect(status().isServiceUnavailable());
            mvc.perform(admitted(post(path).contentType(MediaType.APPLICATION_JSON).content(body),trace))
                .andExpect(status().isServiceUnavailable());
            verifyNoInteractions(review);
            jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT ck_test_census_review_reject");
            when(review.context("SCAN",42,123,0)).thenAnswer(call->{
                assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=?",String.class,trace+"-get")).containsExactly("INTENT");
                return new CensusReviewService.Context(true,true,"OPEN",0,java.util.List.of(),null);
            });
            when(review.decide("SCAN",42,123,0,"CONFIRM")).thenAnswer(call->{
                assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=?",String.class,trace+"-post")).containsExactly("INTENT");
                return new CensusReviewService.Event(1,"CONFIRMED","42","synthetic");
            });
            mvc.perform(admitted(get(path),trace+"-get")).andExpect(status().isOk()).andExpect(header().string("Cache-Control","private, no-store"));
            mvc.perform(admitted(post(path).contentType(MediaType.APPLICATION_JSON).content(body),trace+"-post"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","private, no-store"));
            for(String suffix:java.util.List.of("-get","-post"))
                assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=? ORDER BY phase",String.class,trace+suffix))
                    .containsExactly("INTENT","OUTCOME");
            mvc.perform(admitted(post(path).contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"CONFIRM\"}"),trace+"-invalid"))
                .andExpect(status().isBadRequest());
            verify(review).context("SCAN",42,123,0);
            verify(review).decide("SCAN",42,123,0,"CONFIRM");
            verifyNoMoreInteractions(review);
        } finally {
            jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT IF EXISTS ck_test_census_review_reject");
            jdbc.update("DELETE FROM app.medical_audit_event WHERE request_id IN (?,?,?,?)",trace,trace+"-get",trace+"-post",trace+"-invalid");
        }
    }

    @Test void censusCommandRequiresAuditAndVersionedBody() throws Exception {
        String trace="synthetic-"+UUID.randomUUID();
        var scan=mock(ScanCensusService.class);
        var shelf=mock(ShelfCensusService.class);
        var mvc=MockMvcBuilders.standaloneSetup(new CensusCommandController(scan,shelf))
            .setControllerAdvice(new com.weepwood.imgapi.handler.GlobalExceptionHandler())
            .addInterceptors(new AuthorizationInterceptor(),gate).build();
        String path="/api/v1/system/data-relations/census/scan/42/transition/PAUSE";
        var actor=new AuthSession();actor.setId(ACTOR);actor.setPermissions(java.util.List.of("system:manage"));
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{\"revision\":\"0\"}")
            .requestAttr(AuthorizationInterceptor.AUTH_SESSION_ATTRIBUTE,actor).requestAttr("requestId",trace))
            .andExpect(status().isForbidden());
        verifyNoInteractions(scan,shelf);
        try {
            jdbc.execute("ALTER TABLE app.medical_audit_event ADD CONSTRAINT ck_test_census_cmd_reject CHECK(actor_id<>987654321) NOT VALID");
            mvc.perform(admitted(post(path).contentType(MediaType.APPLICATION_JSON).content("{\"revision\":\"0\"}"),trace))
                .andExpect(status().isServiceUnavailable());
            verifyNoInteractions(scan,shelf);
            jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT ck_test_census_cmd_reject");
            when(scan.transition(42,0,"PAUSE")).thenAnswer(call->{
                assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=?",String.class,trace)).containsExactly("INTENT");
                return null;
            });
            mvc.perform(admitted(post(path).contentType(MediaType.APPLICATION_JSON).content("{\"revision\":\"0\"}"),trace))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","private, no-store"));
            verify(scan).transition(42,0,"PAUSE");
            assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=? ORDER BY phase",String.class,trace))
                .containsExactly("INTENT","OUTCOME");
            mvc.perform(admitted(post(path).contentType(MediaType.APPLICATION_JSON).content("{\"revision\":\"-1\"}"),trace+"-invalid"))
                .andExpect(status().isBadRequest());
            verifyNoMoreInteractions(scan,shelf);
        } finally {
            jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT IF EXISTS ck_test_census_cmd_reject");
            jdbc.update("DELETE FROM app.medical_audit_event WHERE request_id IN (?,?)",trace,trace+"-invalid");
        }
    }

    @Test void terminalLedgerFailureDoesNotEraseConfirmedAdmission() throws Exception {
        String trace="synthetic-"+UUID.randomUUID();
        try {
            doAnswer(call->{
                assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=?",String.class,trace)).containsExactly("INTENT");
                call.<java.util.function.Consumer<DataExchangeExportService.Volume>>getArgument(3)
                        .accept(new DataExchangeExportService.Volume(1, null));
                call.<java.io.Writer>getArgument(2).write("synthetic");
                return null;
            }).when(exports).exportPatients(any(),any(),any(),any());
            jdbc.execute("ALTER TABLE app.medical_audit_event ADD CONSTRAINT ck_test_internal_outcome_reject CHECK(actor_id<>987654321 OR phase='INTENT') NOT VALID");
            mvc().perform(admitted(get("/api/v1/data-exchange/patients/export/csv"),trace)).andExpect(status().isOk());
            assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=?",String.class,trace)).containsExactly("INTENT");
        } finally {
            jdbc.execute("ALTER TABLE app.medical_audit_event DROP CONSTRAINT IF EXISTS ck_test_internal_outcome_reject");
            jdbc.update("DELETE FROM app.medical_audit_event WHERE request_id=?",trace);
        }
    }

    @Test void confirmedIntentPrecedesSourceOpenAndAsyncOutcomeIsNotDuplicate() throws Exception {
        String trace="synthetic-"+UUID.randomUUID();
        try {
            when(images.open(42)).thenAnswer(call->{
                assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=?",String.class,trace)).containsExactly("INTENT");
                return new ImageContentService.ImageContent(new java.io.ByteArrayInputStream(new byte[]{1,2,3}),"synthetic.jpg",MediaType.IMAGE_JPEG,3L);
            });
            var mvc=mvc();
            var pending=mvc.perform(admitted(get("/api/v1/img/content/42").param("secret","synthetic-private"),trace))
                    .andExpect(request().asyncStarted()).andReturn();
            mvc.perform(asyncDispatch(pending)).andExpect(status().isOk()).andExpect(content().bytes(new byte[]{1,2,3}));
            assertThat(jdbc.queryForList("SELECT phase FROM app.medical_audit_event WHERE request_id=? ORDER BY phase",String.class,trace)).containsExactly("INTENT","OUTCOME");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.medical_audit_event WHERE request_id=? AND actor_id=? AND route='/api/v1/img/content/{id}' AND target NOT LIKE '%synthetic-private%'",Long.class,trace,ACTOR)).isEqualTo(2L);
            assertThat(jdbc.queryForObject("SELECT observation FROM app.medical_audit_event WHERE request_id=? AND phase='OUTCOME'",String.class,trace)).isEqualTo("HTTP_COMPLETED");
        } finally {
            jdbc.update("DELETE FROM app.medical_audit_event WHERE request_id=?",trace);
        }
    }
}
