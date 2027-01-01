package com.weepwood.imgapi.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

import java.util.Set;

/** 在 Web 服务器创建前核对覆盖后的生产管理端点配置。 */
@Configuration(proxyBeanMethods = false)
@Profile("prod")
class ProductionManagementPolicy {
    private static final Set<String> ENDPOINTS = Set.of("health", "info", "prometheus");

    @Bean
    static BeanFactoryPostProcessor validateManagementHttp(Environment environment) {
        return factory -> {
            var binder = Binder.get(environment);
            int port = binder.bind("management.server.port", Integer.class).orElse(0);
            if (port == -1) return;
            int application = binder.bind("server.port", Integer.class).orElse(8080);
            String address = binder.bind("management.server.address", String.class).orElse("");
            var included = binder.bind("management.endpoints.web.exposure.include", Bindable.setOf(String.class))
                    .orElse(Set.of("health"));
            String details = binder.bind("management.endpoint.health.show-details", String.class).orElse("never");
            if (port < 1 || port > 65535 || port == application
                    || !Set.of("127.0.0.1", "::1").contains(address)
                    || !ENDPOINTS.containsAll(included) || !"never".equalsIgnoreCase(details)) {
                throw new IllegalStateException("生产管理端点须使用独立的本机回环端口，仅允许 health、info、prometheus 并关闭健康详情");
            }
        };
    }
}
