package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.config.ImageDeliveryProperties;
import com.weepwood.imgapi.config.ImageProperties;
import com.weepwood.imgapi.config.LogRetentionProperties;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.SystemSettingMapper;
import com.weepwood.imgapi.service.DeveloperApiAccessService;
import com.weepwood.imgapi.service.DeveloperModeService;
import com.weepwood.imgapi.service.SystemSettingService;
import com.weepwood.imgapi.service.impl.SystemSettingServiceImpl;
import com.weepwood.imgapi.setting.SettingRegistry;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@MybatisTest(properties = "mybatis.configuration.map-underscore-to-camel-case=true")
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({SystemSettingServiceImpl.class, DeveloperSettingTransactionPostgresqlIT.Dependencies.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class DeveloperSettingTransactionPostgresqlIT extends PostgresqlIntegrationTestSupport {
    @Autowired SystemSettingService settings;
    @Autowired DeveloperModeService mode;
    @Autowired DeveloperApiAccessService api;
    @Autowired PlatformTransactionManager manager;

    @TestConfiguration
    static class Dependencies {
        @Bean SettingRegistry registry() { return new SettingRegistry(new LogRetentionProperties()); }
        @Bean ImageProperties imageProperties() { return new ImageProperties(); }
        @Bean DeveloperModeService developerModeService(SystemSettingMapper mapper) {
            return new DeveloperModeService(mapper, true, "127.0.0.1,::1", new ImageDeliveryProperties());
        }
        @Bean DeveloperApiAccessService developerApiAccessService(SystemSettingMapper mapper, DeveloperModeService mode) {
            return new DeveloperApiAccessService(mapper, mode);
        }
    }

    @Test
    void settingsRejectAWriteFromAnExistingFixedSnapshot() {
        var tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            String key = "archiveThumbnailSize";
            settings.saveSettings(Map.of(key, "200"), "synthetic");
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    settings.changeIfUnchanged(Map.of(key, "240"), null, Map.of(key, "200")))
                    .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class).hasMessageContaining("READ COMMITTED");
            assertThat(settings.getSetting(key)).isEqualTo("200");
        });
    }

    @Test
    void twoStaleEditorsMayChangeDifferentFieldsButCannotPartiallyOverwriteAConflict() {
        var tx = new TransactionTemplate(manager);
        tx.executeWithoutResult(status -> {
            String width = "archiveThumbnailSize";
            String help = "documentationUserGuideUrl";
            settings.saveSettings(Map.of(width, "200", help, "/before"), "synthetic");
            settings.changeIfUnchanged(Map.of(width, "240"), null, Map.of(width, "200"));
            settings.changeIfUnchanged(Map.of(help, ""), null, Map.of(help, "/before"));
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> settings.changeIfUnchanged(
                    Map.of(width, "280", help, "/after"), null, Map.of(width, "200", help, "")))
                    .isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class,
                            failure -> assertThat(failure.getCode()).isEqualTo(409));
            assertThat(settings.getSetting(width)).isEqualTo("240");
            assertThat(settings.getSetting(help)).isEmpty();
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    settings.changeIfUnchanged(Map.of(), width, Map.of(width, "200")))
                    .hasMessageContaining("其他人修改");
            assertThat(settings.getSetting(width)).isEqualTo("240");
            status.setRollbackOnly();
        });
    }

    @Test
    void activatingAPrintTemplateChecksPreviewedParametersAndRejectsInvalidBatches() {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            String active = "archivePrintTemplate";
            String margin = "archivePrintDoubleMargin";
            var original = Map.of(active, "single", margin, "2", "archivePrintDoubleOrientation", "landscape",
                    "archivePrintDoubleAutoRotate", "true", "archivePrintDoublePageNumbers", "false");
            settings.saveSettings(original, "synthetic");
            settings.changeIfUnchanged(Map.of(margin, "8"), null, original);
            for (var stale : java.util.List.of(original, Map.of(active, "single"))) {
                org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        settings.changeIfUnchanged(Map.of(active, "double"), null, stale))
                        .isInstanceOfSatisfying(com.weepwood.imgapi.exception.BusinessException.class,
                                failure -> assertThat(failure.getCode()).isEqualTo(409));
            }
            assertThat(settings.getSetting(active)).isEqualTo("single");
            var updated = new java.util.HashMap<>(original);
            updated.put(margin, "8");
            settings.changeIfUnchanged(Map.of(active, "double"), null, updated);
            assertThat(settings.getSetting(active)).isEqualTo("double");
            for (String invalid : java.util.List.of("-1", "51", "NaN", "3.5", "")) {
                org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        settings.saveSettings(Map.of(margin, invalid, active, "single"), "synthetic"))
                        .hasMessageContaining("模板参数无效");
            }
            assertThat(settings.getSetting(margin)).isEqualTo("8");
            assertThat(settings.getSetting(active)).isEqualTo("double");
            status.setRollbackOnly();
        });
    }

    @Test
    void concurrentFirstWritesHaveExactlyOneWinner() throws Exception {
        String key = "archivePreviewMode";
        String before = settings.getSetting(key);
        var writers = Executors.newFixedThreadPool(2);
        var start = new java.util.concurrent.CyclicBarrier(2);
        try {
            settings.deleteSetting(key);
            var results = java.util.stream.Stream.of("scroll", "single").map(value -> writers.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                try {
                    settings.changeIfUnchanged(Map.of(key, value), null,
                            java.util.Collections.singletonMap(key, null));
                    return value;
                } catch (com.weepwood.imgapi.exception.BusinessException conflict) {
                    assertThat(conflict.getCode()).isEqualTo(409);
                    return "conflict";
                }
            })).toList();
            var first = results.get(0).get(10, TimeUnit.SECONDS);
            var second = results.get(1).get(10, TimeUnit.SECONDS);
            assertThat(settings.getSetting(key)).isIn("single", "scroll");
            assertThat(java.util.List.of(first, second))
                    .containsExactlyInAnyOrder(settings.getSetting(key), "conflict");
        } finally {
            writers.shutdownNow();
            if (before == null) settings.deleteSetting(key);
            else settings.setSetting(key, before, "synthetic");
        }
    }

    @Test
    void rollbackAndCommitDoNotPublishUncommittedSettingsToAnotherThread() throws Exception {
        assertThat(AopUtils.isAopProxy(settings)).isTrue();
        var tx = new TransactionTemplate(manager);
        var disabled = Map.of(DeveloperModeService.SETTING_KEY, "false", DeveloperApiAccessService.SETTING_KEY, "false");
        var enabled = Map.of(DeveloperModeService.SETTING_KEY, "true", DeveloperApiAccessService.SETTING_KEY, "true");
        var reader = Executors.newSingleThreadExecutor();
        try {
            settings.saveSettings(disabled, "synthetic-test");
            assertThat(reader.submit(api::isEnabled).get(5, TimeUnit.SECONDS)).isFalse();
            tx.executeWithoutResult(status -> {
                settings.saveSettings(enabled, "synthetic-test");
                try {
                    assertThat(reader.submit(api::isEnabled).get(5, TimeUnit.SECONDS)).isFalse();
                } catch (Exception e) { throw new AssertionError(e); }
                status.setRollbackOnly();
            });
            assertThat(settings.getSetting(DeveloperApiAccessService.SETTING_KEY)).isEqualTo("false");
            assertThat(reader.submit(api::isEnabled).get(5, TimeUnit.SECONDS)).isFalse();

            tx.executeWithoutResult(status -> {
                settings.saveSettings(enabled, "synthetic-test");
                try {
                    assertThat(reader.submit(api::isEnabled).get(5, TimeUnit.SECONDS)).isFalse();
                } catch (Exception e) { throw new AssertionError(e); }
            });
            assertThat(reader.submit(api::isEnabled).get(5, TimeUnit.SECONDS)).isTrue();
            tx.executeWithoutResult(status -> {
                settings.deleteSetting(DeveloperApiAccessService.SETTING_KEY);
                status.setRollbackOnly();
            });
            assertThat(reader.submit(api::isEnabled).get(5, TimeUnit.SECONDS)).isTrue();
            settings.deleteSetting(DeveloperApiAccessService.SETTING_KEY);
            assertThat(reader.submit(api::isEnabled).get(5, TimeUnit.SECONDS)).isFalse();
            settings.setSetting(DeveloperApiAccessService.SETTING_KEY, "true", "synthetic-test");
            assertThat(reader.submit(api::isEnabled).get(5, TimeUnit.SECONDS)).isTrue();
            settings.setSetting(DeveloperModeService.SETTING_KEY, "false", "synthetic-test");
            assertThat(reader.submit(api::isEnabled).get(5, TimeUnit.SECONDS)).isFalse();
        } finally {
            reader.shutdownNow();
            settings.saveSettings(disabled, "synthetic-test");
        }
    }

    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test
    void skippedSettingRollsBackTheOtherWriteInTheSameStatement() {
        var tx = new TransactionTemplate(manager);
        var before = settings.getSetting("loginMaxAttempts");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            jdbc.execute("""
                    CREATE FUNCTION pg_temp.skip_setting() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        IF NEW.setting_key = 'loginLockWindowMinutes' THEN RETURN NULL; END IF;
                        RETURN NEW;
                    END $$
                    """);
            jdbc.execute("""
                    CREATE TRIGGER synthetic_skip_setting BEFORE INSERT ON app.mr_system_settings
                    FOR EACH ROW EXECUTE FUNCTION pg_temp.skip_setting()
                    """);
            settings.saveSettings(Map.of("loginMaxAttempts", "8".equals(before) ? "9" : "8",
                    "loginLockWindowMinutes", "30"), "synthetic-test");
        })).isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class)
                .hasMessageContaining("未完整写入");
        assertThat(settings.getSetting("loginMaxAttempts")).isEqualTo(before);
    }
}
