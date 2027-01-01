package com.weepwood.imgapi.config;

import com.weepwood.imgapi.filter.RequestCachingFilter;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Filter 配置类
 * 确保 RequestCachingFilter 在其他 Filter 之前执行
 */
@Configuration
public class FilterConfig {

    @Bean
    public FilterRegistrationBean<RequestCachingFilter> requestCachingFilter() {
        FilterRegistrationBean<RequestCachingFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new RequestCachingFilter());
        registration.addUrlPatterns("/*");
        // 设置较高的优先级,确保在其他 Filter 之前执行
        registration.setOrder(1);
        registration.setName("requestCachingFilter");
        return registration;
    }
    @Bean
    public FilterRegistrationBean<com.weepwood.imgapi.filter.ExternalArchivePrivacyFilter> externalArchivePrivacyFilter() {
        var registration = new FilterRegistrationBean<com.weepwood.imgapi.filter.ExternalArchivePrivacyFilter>();
        registration.setFilter(new com.weepwood.imgapi.filter.ExternalArchivePrivacyFilter());
        registration.addUrlPatterns("/api/v1/external/archive/*", "/api/v1/integration/archive/tickets",
                "/api/v1/img/*", "/api/v1/classification/*", "/api/v1/search/*", "/api/v1/archive-search-history/*", "/api/v1/auth/*",
                "/api/v1/statistics", "/api/v1/statistics/*", "/api/v1/archive-box-records", "/api/v1/archive-box-records/*",
                "/api/v1/patients", "/api/v1/patients/*", "/api/v1/data-exchange/patients/*", "/api/v1/oss/*", "/api/v1/operations/*",
                "/api/v1/logs", "/api/v1/logs/*", "/api/v1/system-errors", "/api/v1/system-errors/*",
                "/api/v1/ocr/*", "/api/v1/system/data-quality/*",
                "/api/v1/system/data-relations/census/scan/*");
        registration.setOrder(0);
        registration.setAsyncSupported(true);
        registration.setName("externalArchivePrivacyFilter");
        return registration;
    }
}
