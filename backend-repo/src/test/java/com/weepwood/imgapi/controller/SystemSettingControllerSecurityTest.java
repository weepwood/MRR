package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.config.LogRetentionProperties;
import com.weepwood.imgapi.mapper.SystemSettingMapper;
import com.weepwood.imgapi.service.DeveloperModeService;
import com.weepwood.imgapi.service.SystemSettingService;
import com.weepwood.imgapi.setting.RuntimeSettingStore;
import com.weepwood.imgapi.setting.SettingRegistry;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class SystemSettingControllerSecurityTest {

    /**
     * 构造被测控制器。注册表与运行参数读取器使用真实对象，
     * 运行参数读取器的 Mapper 为 mock（未配置即无覆盖值），
     * 因此这些用例只覆盖控制器分支，不依赖数据库。
     */
    private SystemSettingController controller(SystemSettingService service) {
        SettingRegistry registry = new SettingRegistry(new LogRetentionProperties());
        RuntimeSettingStore store = new RuntimeSettingStore(mock(SystemSettingMapper.class), registry);
        return new SystemSettingController(service, registry, store);
    }

    private static final Map<String, String> BEFORE = Map.of(
            DeveloperModeService.SETTING_KEY, "false", "developerModeApiAccessEnabled", "false",
            "developerModeAllowedSources", "127.0.0.1", "systemName", "before");

    @Test
    void oldOrMalformedRequestsCannotOverwriteNewerSettings() {
        var service = mock(SystemSettingService.class);
        var controller = controller(service);
        assertThat(controller.saveSettings(Map.of("systemName", "old")).getCode()).isEqualTo(409);
        assertThat(controller.setSetting("systemName", Map.of("value", "old")).getCode()).isEqualTo(409);
        assertThat(controller.deleteSetting("systemName", null).getCode()).isEqualTo(409);
        assertThat(controller.saveSettings(Map.of("systemName", "test", "_expected",
                Map.of("unregisteredKey", "old"))).getCode()).isEqualTo(400);
        org.mockito.Mockito.verifyNoInteractions(service);
    }

    @Test
    void readerDefaultsOnlyIncludeDisplaySettings() {
        var service = mock(SystemSettingService.class);
        org.mockito.Mockito.when(service.getAllSettings()).thenReturn(Map.of(
                "archiveThumbnailSize", "220", "archivePreviewMode", "scroll",
                "archiveLayoutMode", "wall", "archivePrintDoubleMargin", "8",
                "archivePrintSingleOrientation", "invalid", "archivePrintFooter", "never",
                "developerModeEnabled", "false", "archiveWatermarkEnabled", "true",
                "patientIdCardRevealEnabled", "false", "systemName", "example"));
        assertThat(controller(service).getArchiveSettings().getData())
                .containsOnlyKeys("archiveThumbnailSize", "archivePreviewMode", "archiveLayoutMode", "archivePrintDoubleMargin");
    }

    @Test
    void bulkSaveShouldPersistDeveloperModeWithOtherManagedSettings() {
        SystemSettingService service = mock(SystemSettingService.class);
        SystemSettingController controller = controller(service);
        Map<String, String> settings = Map.of(
                DeveloperModeService.SETTING_KEY, "true",
                "systemName", "MRR"
        );

        var body = new java.util.HashMap<String, Object>(settings);
        body.put("_expected", BEFORE);
        var result = controller.saveSettings(body);

        assertThat(result.getCode()).isEqualTo(200);
        verify(service).changeIfUnchanged(settings, null, BEFORE);
    }

    @Test
    void singleSettingMutationShouldAllowDeveloperModeKey() {
        SystemSettingService service = mock(SystemSettingService.class);
        SystemSettingController controller = controller(service);

        var result = controller.setSetting(
                DeveloperModeService.SETTING_KEY,
                Map.of("value", "true", "_expected", BEFORE)
        );

        assertThat(result.getCode()).isEqualTo(200);
        verify(service).changeIfUnchanged(Map.of(DeveloperModeService.SETTING_KEY, "true"), null, BEFORE);
    }

    @Test
    void deleteShouldDisableDeveloperModeThroughSettingService() {
        SystemSettingService service = mock(SystemSettingService.class);
        SystemSettingController controller = controller(service);

        var result = controller.deleteSetting(DeveloperModeService.SETTING_KEY, Map.of("_expected", BEFORE));

        assertThat(result.getCode()).isEqualTo(200);
        verify(service).changeIfUnchanged(Map.of(), DeveloperModeService.SETTING_KEY, BEFORE);
    }

    @Test
    void schemaCannotPresentReadFailureAsRestoredDefault() {
        var registry = new SettingRegistry(new LogRetentionProperties());
        var mapper = mock(SystemSettingMapper.class);
        org.mockito.Mockito.when(mapper.findByKey(SettingRegistry.LOGIN_MAX_ATTEMPTS))
                .thenThrow(new IllegalStateException("synthetic-private"));
        var controller = new SystemSettingController(mock(SystemSettingService.class), registry,
                new RuntimeSettingStore(mapper, registry));
        org.assertj.core.api.Assertions.assertThatThrownBy(controller::getSettingsSchema)
                .isInstanceOf(com.weepwood.imgapi.exception.BusinessException.class)
                .hasMessageNotContaining("synthetic-private");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"operationsMaintenanceEnabled", "lastSuccessfulBackupAt",
            "unregisteredKey", "spring.datasource.password"})
    void internalAndUnknownSettingsAreNotManagedByGenericEndpoints(String key) {
        var service = mock(SystemSettingService.class);
        var controller = controller(service);
        assertThat(controller.setSetting(key, Map.of("value", "synthetic")).getCode()).isEqualTo(400);
        assertThat(controller.deleteSetting(key, null).getCode()).isEqualTo(400);
        assertThat(controller.saveSettings(Map.of("systemName", "test", key, "test")).getCode()).isEqualTo(400);
        assertThat(controller.getSetting(key).getCode()).isEqualTo(404);
        org.mockito.Mockito.verifyNoInteractions(service);
        org.mockito.Mockito.when(service.getAllSettings()).thenReturn(Map.of("systemName", "test", key, "synthetic"));
        assertThat(controller.getAllSettings().getData()).containsOnlyKeys("systemName");
    }
}
