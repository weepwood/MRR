package com.weepwood.imgapi.unit;

import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class PostgresqlAssignmentTest {
    @ParameterizedTest
    @CsvSource({"5431,2,true", "5432,2,true", "5433,2,false", "5433,3,true", "5434,3,false",
            "41234,4,true", "5435,4,false", "65544,4,false", "5431,5,false", "5431,x,false"})
    void acceptsOnlyExplicitForksOnTheirOwnLoopbackUrl(String port, String count, boolean expected) {
        String url = "jdbc:postgresql://127.0.0.1:" + port + "/imgapi";
        assertThat(PostgresqlIntegrationTestSupport.ownsDatabase(port, count, url)).isEqualTo(expected);
        assertThat(PostgresqlIntegrationTestSupport.ownsDatabase(port, count, url + "_other")).isFalse();
        assertThat(PostgresqlIntegrationTestSupport.ownsDatabase(port, count, url.replace(port, "5430"))).isFalse();
        assertThat(PostgresqlIntegrationTestSupport.ownsDatabase(port, count, url.replace("127.0.0.1", "other"))).isFalse();
    }
}
