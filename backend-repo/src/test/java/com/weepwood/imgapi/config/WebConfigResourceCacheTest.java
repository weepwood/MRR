package com.weepwood.imgapi.config;

import com.weepwood.imgapi.interceptors.AuthorizationInterceptor;
import com.weepwood.imgapi.interceptors.DocumentationAccessInterceptor;
import com.weepwood.imgapi.interceptors.DocumentationSessionCleanupInterceptor;
import com.weepwood.imgapi.interceptors.LogInterceptor;
import com.weepwood.imgapi.interceptors.LoginInterceptor;
import com.weepwood.imgapi.interceptors.PasswordChangeRequiredInterceptor;
import com.weepwood.imgapi.interceptors.RateLimitInterceptor;
import com.weepwood.imgapi.interceptors.ReadOnlyDegradationInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 自定义 {@code /**} 资源处理器会覆盖 Spring Boot 自动配置的静态资源处理器，
 * 缓存策略必须在 {@link WebConfig} 中显式声明，不能依赖全局 properties。
 */
class WebConfigResourceCacheTest {

    @Test
    void hashedAssetsAreImmutableAndEntryRoutesRevalidate() throws Exception {
        ResourceHandlerRegistry registry = new ResourceHandlerRegistry(new GenericApplicationContext(), null);

        newWebConfig().addResourceHandlers(registry);

        Map<String, String> headers = new LinkedHashMap<>();
        Map<String, List<String>> locations = new LinkedHashMap<>();
        for (Object registration : registrations(registry)) {
            CacheControl cacheControl = (CacheControl) readField(registration, "cacheControl");
            assertThat(cacheControl)
                    .as("每个静态资源处理器都必须显式声明缓存策略")
                    .isNotNull();
            for (String pattern : (String[]) readField(registration, "pathPatterns")) {
                headers.put(pattern, cacheControl.getHeaderValue());
                locations.put(pattern, ((List<String>) readField(registration, "locationValues")).stream()
                        .map(String::valueOf)
                        .toList());
            }
        }

        assertThat(headers).containsOnlyKeys("/assets/**", "/browser_upgrade/**", "/**");
        assertThat(headers.get("/assets/**")).contains("max-age=31536000", "public", "immutable");
        assertThat(headers.get("/browser_upgrade/**")).contains("max-age=31536000", "public", "immutable");
        assertThat(headers.get("/**")).isEqualTo("no-cache");
        // 处理器收到的是去掉前缀后的相对路径，位置必须指向对应子目录，否则生产静态资源全部 404/500。
        assertThat(locations.get("/assets/**")).containsExactly("classpath:/static/assets/");
        assertThat(locations.get("/browser_upgrade/**")).containsExactly("classpath:/static/browser_upgrade/");
        assertThat(locations.get("/**")).containsExactly("classpath:/static/");
    }

    private List<?> registrations(ResourceHandlerRegistry registry) throws Exception {
        return (List<?>) readField(registry, "registrations");
    }

    private Object readField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private WebConfig newWebConfig() {
        return new WebConfig(
                mock(LoginInterceptor.class),
                mock(PasswordChangeRequiredInterceptor.class),
                mock(AuthorizationInterceptor.class),
                mock(DocumentationAccessInterceptor.class),
                mock(DocumentationSessionCleanupInterceptor.class),
                mock(LogInterceptor.class),
                mock(RateLimitInterceptor.class),
                mock(ReadOnlyDegradationInterceptor.class)
        );
    }
}
