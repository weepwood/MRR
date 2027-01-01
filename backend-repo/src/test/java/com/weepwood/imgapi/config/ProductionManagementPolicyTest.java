package com.weepwood.imgapi.config;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.LinkedHashMap;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;

class ProductionManagementPolicyTest {
    private void start(String profile, String override) {
        try (var context = new AnnotationConfigApplicationContext()) {
            var properties = new LinkedHashMap<String, Object>();
            properties.put("server.port", "18045");
            properties.put("management.server.port", "18046");
            properties.put("management.server.address", "127.0.0.1");
            properties.put("management.endpoints.web.exposure.include", "health,info,prometheus");
            properties.put("management.endpoint.health.show-details", "never");
            var pair = override.split("=", 2);
            properties.put(pair[0], pair[1]);
            context.getEnvironment().setActiveProfiles(profile);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("fixture", properties));
            context.register(ProductionManagementPolicy.class);
            context.refresh();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"management.server.address=0.0.0.0", "management.server.address=::",
            "management.server.port=18045", "management.endpoints.web.exposure.include=health,env",
            "management.endpoints.web.exposure.include=*", "management.endpoint.health.show-details=always"})
    void rejectsUnsafeProductionOverrides(String value) {
        assertThatThrownBy(() -> start("prod", value)).hasStackTraceContaining("生产管理端点");
        assertThatCode(() -> start("local", value)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"management.server.address=127.0.0.1", "management.server.address=::1",
            "management.endpoints.web.exposure.include=health,info", "management.server.port=-1"})
    void acceptsLocalManagementOrDisabledHttp(String value) {
        assertThatCode(() -> start("prod", value)).doesNotThrowAnyException();
    }
}
