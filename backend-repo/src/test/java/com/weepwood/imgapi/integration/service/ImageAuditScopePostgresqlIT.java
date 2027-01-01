package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.controller.ImageAuditExportController;
import com.weepwood.imgapi.dto.req.ImageAuditExportQuery;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.LogMapper;
import com.weepwood.imgapi.service.impl.LogServiceImpl;
import com.weepwood.imgapi.service.LogPageService;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

@MybatisTest(properties = "mybatis.mapper-locations=classpath*:mapper/*.xml")
@Import({LogServiceImpl.class, LogPageService.class})
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ImageAuditScopePostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired LogServiceImpl service;
    @Autowired LogPageService pages;
    @Autowired JdbcTemplate jdbc;
    @Autowired LogMapper mapper;
    private static final String TARGET = "hmac:v1:" + "a".repeat(64);

    private String export(String scope, String value, String keyword) throws Exception {
        var response = new ImageAuditExportController(service).export(
                scope, value, keyword, "fixture", null, null, null, null, null);
        var out = new ByteArrayOutputStream();
        response.getBody().writeTo(out);
        return out.toString(StandardCharsets.UTF_8);
    }

    @Test
    void exportUsesExactUserAndIntersectionWithTarget() throws Exception {
        jdbc.update("""
                insert into app.access_log(request_id,username,audit_action,audit_target,access_time,client_ip)
                values ('scope-a','fixture_1','LIST',?,now(),'test%1'),
                       ('scope-b','fixture_10','DOWNLOAD',?,now(),'testB1'),
                       ('scope-c','fixtureX1','VIEW_IMAGE',?,now(),'testC1')
                """, TARGET, TARGET, TARGET);
        assertThat(export("user", "fixture_1", null)).contains("scope-a").doesNotContain("scope-b", "scope-c");
        assertThat(export("target", TARGET, "test%1")).contains("scope-a").doesNotContain("scope-b", "scope-c");
    }

    @Test
    void specialCharactersAreLiteralInListCountAndAnalytics() {
        jdbc.update("""
                insert into app.access_log(request_id,username,audit_action,audit_target,access_time,client_ip)
                values ('scope-d','fixture_1','LIST',?,now(),'test%1'),
                       ('scope-e','fixtureX1','LIST',?,now(),'testX1')
                """, TARGET, TARGET);
        assertThat(mapper.countImageAudit("test%1", "fixture", null, null, null, null, null)).isOne();
        assertThat(mapper.searchImageAudit(null, "fixture_1", null, null, null, null, null, 20, 0)).hasSize(1);
        assertThat(mapper.getImageAuditOverview(null, "fixture", "test%1", null, null, null, null)
                .getTotalAccesses()).isOne();
    }

    @Test
    void protectedTargetIsMatchedInFullAndDoesNotReconstructIdentifiers() throws Exception {
        jdbc.update("""
                insert into app.access_log(request_id,username,audit_action,audit_target,access_time,query_string,request_body)
                values ('scope-hit','fixture','LIST',?,now(),'bah=synthetic-query','{"idCard":"synthetic-body"}'),
                       ('scope-miss','fixture','LIST',?,now(),null,null)
                """, TARGET, TARGET.substring(0, TARGET.length() - 1) + "b");
        assertThat(export("target", TARGET, null)).contains("scope-hit")
                .doesNotContain("scope-miss", "synthetic-query", "synthetic-body", TARGET);
    }

    @Test
    void exportCrossesBatchBoundaryWithNoRepeatedOrMissingRows() throws Exception {
        jdbc.update("""
                insert into app.access_log(request_id,username,audit_action,audit_target,access_time)
                select 'scope-' || n, 'fixture-batch', 'LIST', ?, now() from generate_series(1,401) n
                """, TARGET);
        var filters = new ImageAuditExportQuery(null, null, null, null, null, null, null, "fixture-batch", null);
        var ids = new java.util.ArrayList<String>();
        service.streamImageAuditLogs(filters, row -> {
            ids.add(row.getRequestId());
            if (ids.size() == 200) {
                jdbc.update("""
                        insert into app.access_log(request_id,username,audit_action,audit_target,access_time)
                        values ('scope-later', 'fixture-batch', 'LIST', ?, now())
                        """, TARGET);
            }
        });
        assertThat(ids).hasSize(401).doesNotHaveDuplicates().doesNotContain("scope-later");
        String csv = export("user", "fixture-batch", null);
        assertThat(csv.lines().skip(1)).hasSize(402).doesNotHaveDuplicates();
    }

    @Test
    void detailRequiresOnePhysicalRowAcrossPartitions() {
        jdbc.execute("SET LOCAL search_path = pg_temp, app, public");
        jdbc.execute("CREATE TEMP TABLE access_log (LIKE app.access_log INCLUDING DEFAULTS) PARTITION BY RANGE(access_time)");
        jdbc.execute("CREATE TEMP TABLE older_detail_logs PARTITION OF access_log FOR VALUES FROM (MINVALUE) TO ('2026-01-01')");
        jdbc.execute("CREATE TEMP TABLE newer_detail_logs PARTITION OF access_log DEFAULT");
        jdbc.execute("INSERT INTO access_log(id,request_id,access_time) VALUES (7,'first','2025-01-01'),(7,'second','2026-01-01'),(8,'unique','2026-01-02')");
        assertThat(service.getLogById(7L)).isNull();
        assertThat(service.getLogById(8L).getRequestId()).isEqualTo("unique");
        assertThat(service.getLogById(9L)).isNull();
    }

    @Test
    void deletionTargetsOnlyTheSelectedPhysicalRowsAcrossMonths() {
        jdbc.execute("SET LOCAL search_path = pg_temp, app, public");
        jdbc.execute("CREATE TEMP TABLE access_log(id bigint,access_time timestamp) PARTITION BY RANGE(access_time)");
        jdbc.execute("CREATE TEMP TABLE expired_logs PARTITION OF access_log FOR VALUES FROM (MINVALUE) TO ('2026-01-01')");
        jdbc.execute("CREATE TEMP TABLE retained_logs PARTITION OF access_log DEFAULT");
        jdbc.execute("INSERT INTO access_log VALUES(7,'2025-01-01'),(7,'2025-01-01'),(7,'2026-01-01'),(7,NULL)");
        var cutoff = java.time.LocalDateTime.of(2026,1,1,0,0);
        assertThat(mapper.deleteOlderThan(cutoff, 1)).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM expired_logs", Integer.class)).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM retained_logs", Integer.class)).isEqualTo(2);
    }

    @Test
    void overviewIncludesAllFiveActionsInOneRead() {
        jdbc.update("""
            INSERT INTO app.access_log(request_id,username,audit_action,access_time)
            VALUES ('cap-a','cap167','TYPE_CHANGE',now()),('cap-b','cap167','LIST',now()),
                   ('cap-c','cap167','OTHER',now())
            """);
        var summary = mapper.getImageAuditOverview(null,"cap167",null,null,null,null,null);
        assertThat(summary.getTotalAccesses()).isEqualTo(2);
        assertThat(summary.getActionDistribution()).extracting(row -> row.getLabel())
                .containsExactly("LIST","TYPE_CHANGE","DOWNLOAD","VIEW_IMAGE","VIEW_OSS_IMAGE");
        assertThat(summary.getActionDistribution()).extracting(row -> row.getCount()).containsExactly(1L,1L,0L,0L,0L);
    }

    @Test
    void retentionExportKeepsOneSnapshotIfCleanupDeletesEarlierRowsDuringOutput() throws Exception {
        jdbc.execute("""
            INSERT INTO app.access_log(request_id,username,access_time,method,request_uri)
            SELECT 'ret167-'||i, 'synthetic167-'||i, timestamp '2001-01-01'+i*interval '1 second',
                   'GET', repeat('x', 128) FROM generate_series(1,600) i
            """);
        var settings = org.mockito.Mockito.mock(com.weepwood.imgapi.setting.RuntimeSettingStore.class);
        org.mockito.Mockito.when(settings.retentionLimit(org.mockito.ArgumentMatchers.anyString())).thenReturn(50);
        var controller = new com.weepwood.imgapi.controller.LogController(service, pages, null, settings);
        var output = new ByteArrayOutputStream() {
            boolean deleted;
            @Override public synchronized void write(byte[] bytes, int offset, int length) {
                if (!deleted) {
                    deleted = true;
                    assertThat(jdbc.update("DELETE FROM app.access_log WHERE request_id LIKE 'ret167-%' AND access_time <= timestamp '2001-01-01 00:00:20'")).isEqualTo(20);
                }
                super.write(bytes, offset, length);
            }
        };
        controller.exportRetentionLogs().getBody().writeTo(output);
        assertThat(output.deleted).isTrue();
        assertThat(output.toString(StandardCharsets.UTF_8).lines().filter(line -> line.contains("synthetic167-")).distinct().count()).isEqualTo(600);
    }

    @Test
    void exactRequestAndLiteralFiltersAgreeAcrossPages() {
        jdbc.update("""
                INSERT INTO app.access_log(request_id,username,access_time,client_ip,request_uri,referer) VALUES
                ('a123456789abcdef','op_167',timestamp '2001-02-01','ip%167','/a_167','ref%167'),
                ('b123456789abcdef','opX167',timestamp '2001-02-02','ipX167','/aX167','refX167 a123456789abcdef')
                """);
        for (String term : java.util.List.of("request-id:a123456789abcdef","ref%167","op_167")) {
            assertThat(mapper.countSearch(term,null,null,null,null,null,null,null)).isOne();
            assertThat(mapper.search(term,null,null,null,null,null,null,null,10,0)).singleElement()
                    .satisfies(row -> assertThat(row.getRequestId()).isEqualTo("a123456789abcdef"));
            assertThat(mapper.searchAfter(term,null,null,null,null,null,null,null,
                    java.time.LocalDateTime.of(2002,1,1,0,0),1L,10)).hasSize(1);
        }
        assertThat(mapper.countSearch(null,"op_167","ip%167","/a_167",null,null,null,null)).isOne();
    }

    @Test
    void retentionExportKeepsOnlyStructuredRepairEvidence() throws Exception {
        jdbc.update("""
                INSERT INTO app.access_log(request_id,username,access_time,audit_action,audit_description) VALUES
                ('d0123456789abcde','repair167',timestamp '2001-01-01','REPAIR_EVENT','SUPERSEDED #123, PROPOSED #124'),
                ('synthetic-private','invalid167',timestamp '2001-01-01','REPAIR_EVENT','VERIFIED #125, synthetic-private'),
                ('e0123456789abcde','other167',timestamp '2001-01-01','OTHER','synthetic-private')
                """);
        var settings = org.mockito.Mockito.mock(com.weepwood.imgapi.setting.RuntimeSettingStore.class);
        org.mockito.Mockito.when(settings.retentionLimit(org.mockito.ArgumentMatchers.anyString())).thenReturn(50);
        var output = new ByteArrayOutputStream();
        new com.weepwood.imgapi.controller.LogController(service, pages, null, settings).exportRetentionLogs().getBody().writeTo(output);
        assertThat(output.toString(StandardCharsets.UTF_8)).contains("request_id,repair_events","d0123456789abcde",
                "SUPERSEDED #123, PROPOSED #124").doesNotContain("synthetic-private","VERIFIED #125");
    }

    @Test
    void imageAuditRequestLookupDoesNotMatchAnotherRequestsBody() throws Exception {
        jdbc.update("""
                INSERT INTO app.access_log(request_id,username,audit_action,access_time,request_body) VALUES
                ('a123456789abcdef','trace167','TYPE_CHANGE',now(),null),
                ('b123456789abcdef','trace167','DOWNLOAD',now(),'request-id:a123456789abcdef')
                """);
        String term = "request-id:a123456789abcdef";
        assertThat(mapper.searchImageAudit(term,"trace167",null,null,null,null,null,20,0))
                .extracting(row -> row.getRequestId()).containsExactly("a123456789abcdef");
        assertThat(mapper.countImageAudit(term,"trace167",null,null,null,null,null)).isOne();
        assertThat(mapper.getImageAuditOverview(term,"trace167",null,null,null,null,null).getTotalAccesses()).isOne();
        var exported = new java.util.ArrayList<String>();
        service.streamImageAuditLogs(new ImageAuditExportQuery(term,null,null,null,null,null,null,"trace167",null),
                row -> exported.add(row.getRequestId()));
        assertThat(exported).containsExactly("a123456789abcdef");
        assertThat(mapper.countImageAudit(term,"trace167",null,"DOWNLOAD",null,null,null)).isZero();
        assertThat(mapper.countImageAudit("a123456789abcdef","trace167",null,null,null,null,null)).isEqualTo(2);
    }
}
