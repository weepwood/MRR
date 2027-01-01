package com.weepwood.imgapi.unit.controller;

import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.config.LogRetentionProperties;
import com.weepwood.imgapi.controller.SystemSettingController;
import com.weepwood.imgapi.mapper.SystemSettingMapper;
import com.weepwood.imgapi.service.SystemSettingService;
import com.weepwood.imgapi.setting.RuntimeSettingStore;
import com.weepwood.imgapi.setting.SettingRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("SystemSettingController 控制器测试")
class SystemSettingControllerTest {

    @Mock
    private SystemSettingService systemSettingService;

    @Mock
    private SystemSettingMapper systemSettingMapper;

    private SystemSettingController systemSettingController;

    @BeforeEach
    void setUp() {
        SettingRegistry registry = new SettingRegistry(new LogRetentionProperties());
        systemSettingController = new SystemSettingController(
                systemSettingService,
                registry,
                new RuntimeSettingStore(systemSettingMapper, registry));
    }

    @Test
    @DisplayName("GET /api/v1/settings — 只返回允许管理的设置")
    void getAllSettings() {
        Map<String, String> settings = new LinkedHashMap<>();
        settings.put("systemName", "MRR");
        settings.put("logLevel", "info");
        when(systemSettingService.getAllSettings()).thenReturn(settings);

        Result<Map<String, String>> result = systemSettingController.getAllSettings();

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).containsEntry("systemName", "MRR").doesNotContainKey("logLevel");
    }

    @Test
    @DisplayName("PUT /api/v1/settings — 批量保存成功")
    void saveSettings() {
        var expected = Map.of("systemName", "MRR");
        var body = Map.of("systemName", "MRR-Prod", "_expected", expected);

        Result<Void> result = systemSettingController.saveSettings(body);
        verify(systemSettingService).changeIfUnchanged(Map.of("systemName", "MRR-Prod"), null, expected);

        assertThat(result.getCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("PUT /api/v1/settings — 空 body 返回 400")
    void saveSettings_emptyBody() {
        Map<String, String> emptyBody = new LinkedHashMap<>();

        Result<Void> result = systemSettingController.saveSettings(emptyBody);

        assertThat(result.getCode()).isEqualTo(400);
    }

    @Test
    @DisplayName("GET /api/v1/settings/{key} — 存在时返回 200")
    void getSetting_found() {
        when(systemSettingService.getSetting("systemDescription")).thenReturn("info");

        Result<String> result = systemSettingController.getSetting("systemDescription");

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).isEqualTo("info");
    }

    @Test
    @DisplayName("GET /api/v1/settings/{key} — 不存在返回 404")
    void getSetting_notFound() {
        when(systemSettingService.getSetting("loginMaxAttempts")).thenReturn(null);

        Result<String> result = systemSettingController.getSetting("loginMaxAttempts");

        assertThat(result.getCode()).isEqualTo(404);
    }

    @Test
    @DisplayName("DELETE /api/v1/settings/{key} — 删除成功")
    void deleteSetting() {
        var expected = Map.of("loginMaxAttempts", "6");

        Result<Void> result = systemSettingController.deleteSetting("loginMaxAttempts", Map.of("_expected", expected));
        verify(systemSettingService).changeIfUnchanged(Map.of(), "loginMaxAttempts", expected);

        assertThat(result.getCode()).isEqualTo(200);
    }
}
