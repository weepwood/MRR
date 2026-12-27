package com.zjcxph.imgapi.integration.service;

import com.zjcxph.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.zjcxph.imgapi.service.UserOperationAuditService;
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
}
