package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.service.impl.ResponseMetricServiceImpl;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@MybatisTest(properties = "mybatis.mapper-locations=classpath*:mapper/*.xml")
@Import(ResponseMetricServiceImpl.class)
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ResponseMetricAnalysisPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired ResponseMetricServiceImpl service;
    @Autowired JdbcTemplate jdbc;

    @Test void countsOnlyObservedDurationsAndExcludesFutureSamples() {
        // Transaction-local copies isolate the rolling window from other tests.
        jdbc.execute("CREATE TEMP TABLE access_log (LIKE app.access_log INCLUDING IDENTITY) ON COMMIT DROP");
        jdbc.execute("CREATE TEMP TABLE frontend_response_metric (LIKE app.frontend_response_metric INCLUDING DEFAULTS) ON COMMIT DROP");
        jdbc.update("""
                INSERT INTO access_log(request_uri, access_time, response_status, execute_time) VALUES
                  ('/synthetic', now(), '200', NULL),
                  ('/synthetic', now() - interval '1 day', '200', 0),
                  ('/future', now() + interval '1 day', '500', 900)
                """);
        jdbc.update("""
                INSERT INTO frontend_response_metric(request_id,route_pattern,method,success,client_duration_ms,server_duration_ms,occurred_at) VALUES
                  ('a','/synthetic','GET',true,0,NULL,now()),
                  ('b','/synthetic','GET',true,80,NULL,now() - interval '2 days'),
                  ('c','/future','GET',false,900,900,now() + interval '1 day')
                """);
        var analysis = service.getAnalysis(7);
        assertThat(analysis.getOverview().getTotalRequests()).isEqualTo(2);
        assertThat(analysis.getOverview().getFrontendSampleCount()).isEqualTo(2);
        assertThat(analysis.getOverview().getAvgClientDurationMs()).isEqualTo(40.0);
        assertThat(analysis.getOverview()).extracting("serverDurationSampleCount").isEqualTo(1L);
        assertThat(analysis.getTrend()).extracting("frontendSampleCount").containsExactly(1L, 0L, 1L);
        assertThat(analysis.getTrend()).extracting("serverDurationSampleCount").containsExactly(0L, 1L, 0L);
        assertThat(analysis.getSlowEndpoints()).extracting("serverDurationSampleCount").containsExactly(0L);
    }
}
