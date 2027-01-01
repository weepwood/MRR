package com.weepwood.imgapi.unit.config;

import com.weepwood.imgapi.config.CacheConfig;
import com.weepwood.imgapi.config.GenerationAwareScanCache;
import com.weepwood.imgapi.entity.Scan;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import static org.assertj.core.api.Assertions.*;

class ScanQueryCacheMetricsTest {
    @Test
    void realRegistryExportsOnlyFixedCacheNamesAndTracksFailureRecovery() {
        var registry=new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        try (var context=new AnnotationConfigApplicationContext(CacheConfig.class)) {
            registry.config().commonTags("application","mrr");
            context.getBean("scanQueryCacheMetrics",io.micrometer.core.instrument.binder.MeterBinder.class).bindTo(registry);
            var manager=context.getBean(CacheManager.class);
            assertThat(registry.getMeters()).hasSize(25);
            assertThat(registry.getMeters()).allSatisfy(meter -> {
                assertThat(CacheConfig.SCAN_QUERY_CACHES).contains(meter.getId().getTag("cache"));
                assertThat(meter.getId().getTags()).hasSize(2);
            });
            var cache=(GenerationAwareScanCache)manager.getCache(CacheConfig.SCAN_BY_ID);
            var row=new Scan(); row.setId(1); row.setBah("synthetic-private-code");
            cache.lookupView().get("synthetic-private-key",()->row);
            cache.lookupView().get("synthetic-private-key",()->row);
            assertThat(registry.get("mrr.scan.cache.native.hits").tag("cache",CacheConfig.SCAN_BY_ID).functionCounter().count()).isEqualTo(1);
            assertThat(registry.get("mrr.scan.cache.native.misses").tag("cache",CacheConfig.SCAN_BY_ID).functionCounter().count()).isEqualTo(1);
            assertThatThrownBy(()->cache.invalidateMatching(value->{throw new IllegalStateException("synthetic-private-detail");}))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(registry.get("mrr.scan.cache.bypassed").tag("cache",CacheConfig.SCAN_BY_ID).gauge().value()).isEqualTo(1);
            assertThat(registry.get("mrr.scan.cache.invalidation.failures").tag("cache",CacheConfig.SCAN_BY_ID).functionCounter().count()).isEqualTo(1);
            cache.lookupView().get("synthetic-private-key",()->row);
            assertThat(registry.get("mrr.scan.cache.native.hits").tag("cache",CacheConfig.SCAN_BY_ID).functionCounter().count()).isEqualTo(1);
            var scrape=registry.scrape();
            assertThat(scrape).contains("mrr_scan_cache_bypassed","mrr_scan_cache_invalidation_failures_total",
                    "mrr_scan_cache_native_hits_total","mrr_scan_cache_native_misses_total","mrr_scan_cache_entries")
                    .doesNotContain("synthetic-private","ossSignedUrl");
            cache.clear();
            assertThat(registry.get("mrr.scan.cache.bypassed").tag("cache",CacheConfig.SCAN_BY_ID).gauge().value()).isZero();
            assertThat(registry.get("mrr.scan.cache.invalidation.failures").tag("cache",CacheConfig.SCAN_BY_ID).functionCounter().count()).isEqualTo(1);
        } finally {
            registry.close();
        }
    }
}
