package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.AuthenticatedOnly;
import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.service.SystemSettingService;
import com.weepwood.imgapi.setting.RuntimeSettingStore;
import com.weepwood.imgapi.setting.SettingDefinition;
import com.weepwood.imgapi.setting.ArchiveDefaults;
import com.weepwood.imgapi.setting.SettingRegistry;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 系统设置 REST 控制器。
 * <p>
 * 提供系统级配置的读写能力，替代前端 localStorage 草稿模式。
 * 大部分端点需 {@code system:read} 权限（读）或 {@code system:manage} 权限（写）。
 * </p>
 * <p>
 * 例外：{@code GET /api/v1/settings/ui} 只承载界面外观与导航外链这类
 * 需要被全体登录用户同步的展示型配置，因此仅要求登录会话（{@link AuthenticatedOnly}），
 * 不要求 {@code system:read}，否则普通医生账号无法同步全站统一外观。
 * 该端点只返回 {@link #UI_SETTINGS_KEY} 一个键，不暴露任何安全或运维参数。
 * </p>
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "System Settings", description = "系统设置管理接口")
public class SystemSettingController {

    /**
     * 界面外观与导航外链的存储键。前端把全局外观配置序列化为 JSON 存于此键下。
     */
    public static final String UI_SETTINGS_KEY = "adminAppSettings";

    // 通用设置页仅管理注册项和现有专用表单。维护状态及备份证明由各自服务持有。
    private static final java.util.Set<String> FORM_KEYS = java.util.Set.of(
            UI_SETTINGS_KEY, "systemName", "systemShortName", "systemEnglishName", "organizationName",
            "systemDescription", "loginEnvironmentLabel", "loginFormDescription", "loginHelpText",
            "loginFooterText", "loginFeatureEnabled", "loginFeature1Title", "loginFeature1Description",
            "loginFeature2Title", "loginFeature2Description", "loginFeature3Title",
            "loginFeature3Description", "systemAdminContactEnabled", "systemAdminPublicVisible",
            "systemAdminDisplayName", "systemAdminDepartment", "systemAdminPhone", "systemAdminExtension",
            "systemAdminEmail", "systemAdminServiceHours", "systemAdminDescription",
            "documentationUserGuideUrl", "documentationDeveloperUrl", "documentationOperationsUrl",
            "imageSource", "archiveDefaultView", "archivePreviewMode", "archiveThumbnailSize",
            "archivePreloadCount", "archiveAutoFit", "archiveRememberSelection", "archiveWatermarkEnabled",
            "archiveWatermarkOpacity", "archiveIpMaxChanges", "patientIdCardRevealEnabled",
            "patientIdCardCopyEnabled", "developerModeEnabled", "developerModeApiAccessEnabled",
            "developerModeAllowedSources", "archiveDepartmentThemes", "ocrEnabled", "ocrProfile",
            "ocrLanguages", "ocrMaxConcurrency", "ocrPageTimeoutSeconds", "ocrMaxOutputBytes",
            "ocrAutoProcessNewScans", "ocrLowConfidenceThreshold", "classificationBatchReviewThreshold",
            "classificationAutoApplyEnabled");

    private boolean managedKey(String key) {
        return key != null && (FORM_KEYS.contains(key) || ArchiveDefaults.manages(key) || settingRegistry.find(key).isPresent());
    }

    private static final Logger logger = LoggerFactory.getLogger(SystemSettingController.class);

    /** 分组展示名。未列出的分组直接使用分组键本身。 */
    private static final Map<String, String> GROUP_LABELS = Map.of(
            SettingRegistry.GROUP_SECURITY, "安全策略",
            SettingRegistry.GROUP_OPS, "日志留存与清理"
    );

    private final SystemSettingService systemSettingService;
    private final SettingRegistry settingRegistry;
    private final RuntimeSettingStore runtimeSettingStore;

    public SystemSettingController(SystemSettingService systemSettingService,
                                   SettingRegistry settingRegistry,
                                   RuntimeSettingStore runtimeSettingStore) {
        this.systemSettingService = systemSettingService;
        this.settingRegistry = settingRegistry;
        this.runtimeSettingStore = runtimeSettingStore;
    }

    @Operation(summary = "获取可配置项的元数据（供前端动态渲染）")
    @GetMapping("/settings/schema")
    @RequirePermissions("system:read")
    public Result<Map<String, Object>> getSettingsSchema() {
        List<Map<String, Object>> items = settingRegistry.all().stream()
                .map(this::toSchemaItem)
                .toList();

        List<Map<String, Object>> groups = new ArrayList<>();
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (SettingDefinition definition : settingRegistry.all()) {
            if (seen.putIfAbsent(definition.group(), Boolean.TRUE) == null) {
                groups.add(Map.of(
                        "key", definition.group(),
                        "label", GROUP_LABELS.getOrDefault(definition.group(), definition.group())));
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("groups", groups);
        payload.put("items", items);
        return Result.success(payload);
    }

    private Map<String, Object> toSchemaItem(SettingDefinition definition) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("key", definition.key());
        item.put("group", definition.group());
        item.put("type", definition.type().name().toLowerCase(Locale.ROOT));
        item.put("label", definition.label());
        item.put("description", definition.description());
        item.put("unit", definition.unit());
        item.put("min", definition.min());
        item.put("max", definition.max());
        item.put("allowedValues", definition.allowedValues());
        item.put("effect", definition.effect().name());
        item.put("sensitive", definition.sensitive());
        item.put("defaultValue", definition.defaultRawValue());
        if (com.weepwood.imgapi.setting.ImageDirectoryRoutingRules.KEY.equals(definition.key())) {
            String override = systemSettingService.getSetting(definition.key());
            item.put("overrideValue", override);
            item.put("effectiveValue", override == null || override.isBlank() ? definition.defaultRawValue() : override);
            try {
                com.weepwood.imgapi.setting.ImageDirectoryRoutingRules.parse(override);
                item.put("valid", true);
            } catch (com.weepwood.imgapi.exception.BusinessException exception) {
                item.put("valid", false);
            }
        } else {
            String override = runtimeSettingStore.readOverrideStrict(definition.key());
            item.put("overrideValue", override);
            item.put("effectiveValue", override == null || override.isBlank() ? definition.defaultRawValue() : override.trim());
        }
        return item;
    }

    @Operation(summary = "获取全部系统设置（键值对）")
    @GetMapping("/settings")
    @RequirePermissions("system:read")
    public Result<Map<String, String>> getAllSettings() {
        logger.debug("获取全部系统设置");
        Map<String, String> visible = new LinkedHashMap<>();
        systemSettingService.getAllSettings().forEach((key, value) -> {
            if (managedKey(key)) visible.put(key, value);
        });
        return Result.success(visible);
    }

    /** 仅提供档案袋消费的展示默认值，避免要求普通阅片者读取整份管理配置。 */
    @Operation(summary = "获取影像档案袋阅读与打印默认值")
    @GetMapping("/settings/archive")
    @RequirePermissions("record:read")
    public Result<Map<String, String>> getArchiveSettings() {
        Map<String, String> defaults = new LinkedHashMap<>();
        Map<String, String> stored = systemSettingService.getAllSettings();
        for (String key : List.of("archiveDefaultView", "archivePreviewMode", "archiveThumbnailSize",
                "archivePreloadCount", "archiveAutoFit", "archiveRememberSelection")) {
            if (stored.containsKey(key)) defaults.put(key, stored.get(key));
        }
        ArchiveDefaults.addVisible(stored, defaults);
        return Result.success(defaults);
    }

    @Operation(summary = "获取全局界面外观与导航外链设置（仅需登录）")
    @GetMapping("/settings/ui")
    @AuthenticatedOnly
    public Result<Map<String, String>> getUiSettings() {
        Map<String, String> payload = new LinkedHashMap<>();
        String value = systemSettingService.getSetting(UI_SETTINGS_KEY);
        if (value != null && !value.isBlank()) {
            payload.put(UI_SETTINGS_KEY, value);
        }
        return Result.success(payload);
    }

    @Operation(summary = "获取单个设置值")
    @GetMapping("/settings/{key}")
    @RequirePermissions("system:read")
    public Result<String> getSetting(@PathVariable String key) {
        if (!managedKey(key)) return Result.fail(404, "设置项不存在");
        String value = systemSettingService.getSetting(key);
        if (value == null) {
            return Result.fail(404, "设置项不存在: " + key);
        }
        return Result.<String>successWithData(value);
    }

    @Operation(summary = "批量保存系统设置，_expected 提供修改前的原值")
    @PutMapping("/settings")
    @RequirePermissions("system:manage")
    public Result<Void> saveSettings(@RequestBody Map<String, ?> body) {
        if (body == null || body.isEmpty()) return Result.fail(400, "设置内容不能为空");
        Map<String, String> changes = new LinkedHashMap<>();
        for (var entry : body.entrySet()) {
            if ("_expected".equals(entry.getKey())) continue;
            if (!managedKey(entry.getKey()) || !(entry.getValue() instanceof String value)) {
                return Result.fail(400, "包含不可管理的设置项或无效值");
            }
            changes.put(entry.getKey(), value);
        }
        if (changes.isEmpty()) return Result.fail(400, "设置内容不能为空");
        return apply(changes, null, body);
    }

    @Operation(summary = "保存单个设置值")
    @PutMapping("/settings/{key}")
    @RequirePermissions("system:manage")
    public Result<Void> setSetting(@PathVariable String key, @RequestBody Map<String, ?> body) {
        if (!managedKey(key)) return Result.fail(400, "不可管理的设置项");
        if (body == null || !(body.get("value") instanceof String value)) {
            return Result.fail(400, "value 必须为字符串");
        }
        return apply(Map.of(key, value), null, body);
    }

    @Operation(summary = "删除单个设置")
    @DeleteMapping("/settings/{key}")
    @RequirePermissions("system:manage")
    public Result<Void> deleteSetting(@PathVariable String key, @RequestBody(required = false) Map<String, ?> body) {
        if (!managedKey(key)) return Result.fail(400, "不可管理的设置项");
        return apply(Map.of(), key, body);
    }

    private Result<Void> apply(Map<String, String> changes, String deleteKey, Map<String, ?> body) {
        if (body == null || !(body.get("_expected") instanceof Map<?, ?> raw)) {
            return Result.fail(409, "缺少设置原值，请刷新页面后重新核对");
        }
        Map<String, String> expected = new LinkedHashMap<>();
        for (var entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !managedKey(key)
                    || (entry.getValue() != null && !(entry.getValue() instanceof String))) {
                return Result.fail(400, "设置原值格式无效");
            }
            expected.put(key, (String) entry.getValue());
        }
        systemSettingService.changeIfUnchanged(changes, deleteKey, expected);
        return Result.<Void>success(null).message(deleteKey == null ? "设置已保存" : "设置已删除");
    }
}
