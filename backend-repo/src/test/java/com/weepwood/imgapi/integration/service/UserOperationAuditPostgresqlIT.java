package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.service.UserOperationAuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

@MybatisTest(properties = "mybatis.mapper-locations=classpath*:mapper/*.xml")
@Import(UserOperationAuditService.class)
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class UserOperationAuditPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired UserOperationAuditService service;
    @Autowired JdbcTemplate jdbc;
    private final LocalDateTime start = LocalDateTime.parse("2026-06-01T00:00:00");
    private final LocalDateTime end = start.plusHours(1);

    @BeforeEach
    void setup() {
        jdbc.execute("SET LOCAL search_path = pg_temp, app, public");
        jdbc.execute("CREATE TEMP TABLE access_log (LIKE app.access_log INCLUDING DEFAULTS)");
        jdbc.execute("""
                INSERT INTO access_log (id, access_time, username, request_id, method, endpoint_template,
                    audit_action, response_status, audit_description, audit_target)
                VALUES
                  (1,'2026-06-01','u_1','0000000000000001','POST','/api/v1/auth/login','LOGIN','200',null,null),
                  (2,'2026-06-01','u_1','0000000000000002','PUT','/api/v1/patients/{id}',null,'403','private-data','private-target'),
                  (3,'2026-06-01','uX1','0000000000000003','PUT','/api/v1/patients/{id}',null,'400',null,null),
                  (4,'2026-06-01','u_1','0000000000000004','PUT','/api/v1/patients/{id}','INTENT','200',null,null),
                  (5,'2026-06-01','u_1','0000000000000005','GET','/api/v1/auth/me',null,'200',null,null),
                  (6,'2026-06-01','u_1','0000000000000006','GET','/api/v1/archive-exports/jobs/{id}/download','EXPORT_TRANSFER','200',
                    'INTERRUPTED offset=0 length=5 written=2 count=RECORDED',null),
                  (7,'2026-06-01 01:00:00.999999','u_1','0000000000000007','POST','/api/v1/data-exchange/scan/import',
                    'SCAN_IMPORT','200','正式导入未通过',null),
                  (8,'2026-06-01 01:00:01','u_1','0000000000000008','GET','/api/v1/patients',null,'200',null,null),
                  (9,'2026-06-01',null,'0000000000000009','POST','/api/v1/auth/login',null,'401',null,null),
                  (10,'2026-06-01','u_1','0000000000000010','POST','/api/v1/patients/{id}',null,'404',null,null)
                """);
    }

    @Test
    void historyUsesExactServerTemplateAndMethodWithoutRawTargetsOrDoubleCounting() {
        var page = service.query(start,end,"u_1",null,null,null,null);
        assertThat(page.total()).isEqualTo(4);
        assertThat(page.denied()).isOne();
        assertThat(page.failed()).isEqualTo(2);
        assertThat(page.accounts().getFirst().value()).isEqualTo("u_1");
        assertThat(page.accounts().getFirst().count()).isEqualTo(4);
        assertThat(page.rows()).extracting(r -> r.action())
                .containsExactly("SCAN_IMPORT", "EXPORT_TRANSFER", "PATIENT_EDIT", "LOGIN");
        assertThat(page.rows().get(1).note()).contains("中断");
        assertThat(page.rows().get(2).inferred()).isTrue();
        assertThat(page.toString()).doesNotContain("private-data","private-target","uX1");
        assertThat(service.query(start,end,"u_1","PATIENT_EDIT","DENIED",null,null).total()).isOne();
        assertThat(service.query(start,end,"u_1","PATIENT_EDIT","FAILED",null,null).total()).isZero();
        var all = service.query(start,end,null,null,null,null,null);
        assertThat(all.total()).isEqualTo(6);
        assertThat(all.accounts()).hasSize(2);
        assertThat(all.denied()).isEqualTo(2);
    }

    @Test
    void cursorAndSummaryUseOriginalWindowWithSameTimestampAndPreciseIds() {
        jdbc.execute("""
                INSERT INTO access_log(id,access_time,username,audit_action,response_status)
                SELECT 9007199254740992+n, TIMESTAMP '2026-06-01 00:00:12.123456','cursor','VIEW_IMAGE','200'
                FROM generate_series(1,27) n
                """);
        var first = service.query(start,end,"cursor",null,null,null,null);
        assertThat(first.total()).isEqualTo(27);
        assertThat(first.rows()).hasSize(25);
        var last = first.rows().getLast();
        assertThat(last.id()).isEqualTo("9007199254740995");
        assertThat(last.time()).endsWith("12.123456");
        assertThat(first.hasMore()).isTrue();
        var second = service.query(start,end,"cursor",null,null,LocalDateTime.parse(last.time()),Long.valueOf(last.id()));
        assertThat(second.total()).isEqualTo(27);
        assertThat(second.hasMore()).isFalse();
        assertThat(second.rows()).extracting(r -> r.id()).containsExactly("9007199254740994","9007199254740993");
    }

    @Test
    void rollingWindowsCrossClockBoundariesButNeverMixActorsOrBridgeInterveningResponses() {
        jdbc.execute("""
            INSERT INTO access_log(id,access_time,username,audit_action,response_status)
            SELECT 100+n,TIMESTAMP '2026-06-01 00:04:45'+n*interval '1 second','reader','ARCHIVE_QUERY','200'
              FROM generate_series(1,30) n;
            INSERT INTO access_log(id,access_time,username,audit_action,response_status)
            SELECT 200+n,TIMESTAMP '2026-06-01 00:04:45'+n*interval '75 seconds','reader','EXPORT_TRANSFER','200'
              FROM generate_series(1,5) n;
            INSERT INTO access_log(id,access_time,username,audit_action,response_status)
            SELECT 300+n,TIMESTAMP '2026-06-01 00:10:00'+n*interval '76 seconds','slow','DOWNLOAD','200'
              FROM generate_series(1,5) n;
            INSERT INTO access_log(id,access_time,username,audit_action,response_status)
            VALUES (401,'2026-06-01 00:41','interrupt','DOWNLOAD','403'),
                   (402,'2026-06-01 00:41','interrupt','DOWNLOAD','401'),
                   (403,'2026-06-01 00:41','interrupt','LOGIN','200'),
                   (404,'2026-06-01 00:41','interrupt','DOWNLOAD','403'),
                   (405,'2026-06-01 00:41','blocked','SCAN_QUERY','403'),
                   (406,'2026-06-01 00:41','blocked','DOWNLOAD','401'),
                   (407,'2026-06-01 00:41','blocked','DOWNLOAD','403'),
                   (408,'2026-06-01 00:41',null,'LOGIN','401'),
                   (409,'2026-06-01 00:41',null,'LOGIN','401'),
                   (410,'2026-06-01 00:41',null,'LOGIN','401');
            """);
        var all = service.query(start,end,null,null,null,null,null);
        assertThat(all.alerts().items()).extracting(a -> a.username()+":"+a.rule()+":"+a.amount())
                .containsExactlyInAnyOrder("reader:QUERY:30","reader:DOWNLOAD:5","blocked:DENIED:3");
        var profile = service.query(start,end,"reader",null,null,null,null);
        assertThat(profile.analysis().days()).hasSize(1);
        assertThat(profile.analysis().days().getFirst().amount()).isEqualTo(35);
        assertThat(profile.analysis().hours().getFirst().count()).isEqualTo(35);
        assertThat(profile.analysis().downloads()).isEqualTo(5);
        assertThat(profile.analysis().exports()).isZero();
        assertThat(profile.rows()).hasSize(25);
        assertThat(service.query(start,end,"interrupt","DOWNLOAD","DENIED",null,null).alerts().items()).isEmpty();
        assertThat(service.query(start,end,"reader","EXPORT_TRANSFER",null,null,null).analysis().downloads()).isEqualTo(5);
        assertThat(service.query(start.plusMinutes(5),end,"reader",null,null,null,null).alerts().items())
                .extracting(a -> a.rule()).containsExactly("DOWNLOAD");
    }

    @Test
    void changesAreFilterableAndFreeTextCannotEnterProjection() {
        jdbc.execute("""
            INSERT INTO access_log(id,access_time,username,audit_action,response_status,audit_description)
            VALUES (501,'2026-06-01','editor','BOX_EDIT','200','DIFF1|BOX_STATUS:MISSING:NORMAL|BOX_NO:EMPTY:SET'),
                   (502,'2026-06-01','editor','BOX_EDIT','409','private-old'),
                   (503,'2026-06-01','editor','PATIENT_EDIT','200','DIFF1|NAME:private-data:SET'),
                   (504,'2026-06-01','editor','PDF_EXPORT','200',null),
                   (505,'2026-06-01','editor','EXPORT_JOB','403',null)
            """);
        var page=service.query(start,end,"editor",null,null,null,null,true);
        assertThat(page.rows()).hasSize(1);
        assertThat(page.rows().getFirst().changes()).extracting(c -> c.field()).containsExactly("装箱状态","实际箱号");
        var all=service.query(start,end,"editor",null,null,null,null);
        assertThat(all.toString()).doesNotContain("private-data","private-old");
        assertThat(all.analysis().exports()).isEqualTo(2);
        assertThat(all.analysis().changes()).isEqualTo(1);
    }
}
