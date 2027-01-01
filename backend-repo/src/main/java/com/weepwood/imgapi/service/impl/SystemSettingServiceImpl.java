package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.entity.SystemSetting;
import com.weepwood.imgapi.config.ImageProperties;
import com.weepwood.imgapi.setting.ImageDirectoryRoutingRules;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.SystemSettingMapper;
import com.weepwood.imgapi.service.DeveloperApiAccessService;
import com.weepwood.imgapi.service.DeveloperModeService;
import com.weepwood.imgapi.service.SystemSettingService;
import com.weepwood.imgapi.setting.ArchiveDefaults;
import com.weepwood.imgapi.setting.SettingRegistry;
import com.weepwood.imgapi.utils.AuthContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class SystemSettingServiceImpl implements SystemSettingService {

    private static final Logger logger = LoggerFactory.getLogger(SystemSettingServiceImpl.class);

    private static final String OCR_ENABLED = "ocrEnabled";
    private static final String OCR_PROFILE = "ocrProfile";
    private static final String OCR_LANGUAGES = "ocrLanguages";
    private static final String OCR_MAX_CONCURRENCY = "ocrMaxConcurrency";
    private static final String OCR_PAGE_TIMEOUT_SECONDS = "ocrPageTimeoutSeconds";
    private static final String OCR_MAX_OUTPUT_BYTES = "ocrMaxOutputBytes";
    private static final String OCR_AUTO_PROCESS_NEW_SCANS = "ocrAutoProcessNewScans";
    private static final String OCR_LOW_CONFIDENCE_THRESHOLD = "ocrLowConfidenceThreshold";
    private static final String CLASSIFICATION_BATCH_REVIEW_THRESHOLD = "classificationBatchReviewThreshold";
    private static final double MIN_BATCH_REVIEW_THRESHOLD = 0.90D;

    private final SystemSettingMapper systemSettingMapper;
    private final DeveloperModeService developerModeService;
    private final DeveloperApiAccessService developerApiAccessService;
    private final SettingRegistry settingRegistry;
    private final ImageProperties imageProperties;

    public SystemSettingServiceImpl(SystemSettingMapper systemSettingMapper,
                                    DeveloperModeService developerModeService,
                                    DeveloperApiAccessService developerApiAccessService,
                                    SettingRegistry settingRegistry, ImageProperties imageProperties) {
        this.systemSettingMapper = systemSettingMapper;
        this.developerModeService = developerModeService;
        this.developerApiAccessService = developerApiAccessService;
        this.settingRegistry = settingRegistry;
        this.imageProperties = imageProperties;
    }

    @Override
    public Map<String, String> getAllSettings() {
        List<SystemSetting> settings = systemSettingMapper.findAll();
        return settings.stream()
                .filter(s -> s.getSettingKey() != null && !s.getSettingKey().isEmpty())
                .collect(Collectors.toMap(
                        SystemSetting::getSettingKey,
                        s -> s.getSettingValue() != null ? s.getSettingValue() : "",
                        (a, b) -> b,
                        LinkedHashMap::new
                ));
    }

    @Override
    public String getSetting(String key) {
        SystemSetting setting = systemSettingMapper.findByKey(key);
        return setting != null ? setting.getSettingValue() : null;
    }

    private static final List<Set<String>> RELATED_KEYS = List.of(
            Set.of("systemAdminContactEnabled", "systemAdminPublicVisible", "systemAdminPhone", "systemAdminEmail"),
            Set.of(DeveloperModeService.SETTING_KEY, DeveloperModeService.ALLOWED_SOURCES_SETTING_KEY,
                    DeveloperApiAccessService.SETTING_KEY),
            Set.of(OCR_ENABLED, OCR_PROFILE));

    @Override
    @Transactional
    public void changeIfUnchanged(Map<String, String> changes, String deleteKey, Map<String, String> expected) {
        if ((deleteKey == null) == changes.isEmpty()) {
            throw new BusinessException(400, "请指定一组修改或一个待恢复的设置");
        }
        Set<String> keys = deleteKey == null ? changes.keySet() : Set.of(deleteKey);
        if (!expected.keySet().containsAll(keys)
                || ArchiveDefaults.missingOriginals(changes, deleteKey, expected.keySet())
                || RELATED_KEYS.stream()
                .anyMatch(group -> group.stream().anyMatch(keys::contains) && !expected.keySet().containsAll(group))) {
            throw new BusinessException(409, "设置缺少原值，请刷新页面后重新核对");
        }

        // 已有固定快照的外层事务在等到表锁之后仍可能看到旧值，不能用它判定原值一致。
        if (systemSettingMapper.hasIncompatibleChangeIsolation()) {
            throw new BusinessException(409, "无法在当前事务中核对系统设置，请使用 READ COMMITTED 事务重新提交");
        }
        // 比较和写入共用一个短事务，包含尚未插入的键。普通读取不需等待。
        systemSettingMapper.lockForChange();
        Map<String, String> current = getAllSettings();
        if (expected.entrySet().stream().anyMatch(entry ->
                !Objects.equals(current.get(entry.getKey()), entry.getValue()))) {
            throw new BusinessException(409, "设置已被其他人修改，请核对最新值后再保存");
        }
        if (deleteKey == null) {
            saveSettings(changes, null);
        } else {
            deleteSetting(deleteKey);
        }
    }

    @Override
    @Transactional
    public void saveSettings(Map<String, String> settings, String updatedBy) {
        validateRuntimeSettings(settings);
        String operator = resolveOperator(updatedBy);
        List<SystemSetting> entities = settings.entrySet().stream()
                .map(e -> new SystemSetting(e.getKey(), e.getValue(), null))
                .peek(s -> s.setUpdatedBy(operator))
                .toList();
        if (systemSettingMapper.upsertAll(entities) != entities.size()) {
            throw new BusinessException(409, "设置未完整写入，请重新核对");
        }
        invalidateDeveloperSettingsAfterCommit(settings.keySet());
        logger.info("系统设置已批量保存: {} 项, 操作者: {}", entities.size(), operator);
    }

    @Override
    @Transactional
    public void setSetting(String key, String value, String updatedBy) {
        validateRuntimeSettings(Map.of(key, value == null ? "" : value));
        String operator = resolveOperator(updatedBy);
        SystemSetting setting = new SystemSetting(key, value, null);
        setting.setUpdatedBy(operator);
        if (systemSettingMapper.upsert(setting) != 1) {
            throw new BusinessException(409, "设置写入未确认，请重新核对");
        }
        invalidateDeveloperSettingsAfterCommit(java.util.Set.of(key));
        logger.info("系统设置已更新: {} = ..., 操作者: {}", key, operator);
    }

    @Override
    @Transactional
    public void deleteSetting(String key) {
        systemSettingMapper.deleteByKey(key);
        invalidateDeveloperSettingsAfterCommit(java.util.Set.of(key));
        logger.info("系统设置已删除: {}", key);
    }

    private void validateRuntimeSettings(Map<String, String> settings) {
        // 注册表驱动的校验：负责类型与安全值域，未注册的键不受约束（保持既有设置键行为）。
        for (Map.Entry<String, String> entry : settings.entrySet()) {
            settingRegistry.validate(entry.getKey(), entry.getValue());
            ArchiveDefaults.validate(entry.getKey(), entry.getValue());
            if (ImageDirectoryRoutingRules.KEY.equals(entry.getKey())) {
                var routing = ImageDirectoryRoutingRules.parse(entry.getValue());
                if (!routing.inherited()) {
                    for (var rule : routing.rules()) {
                        String url = switch (rule.node()) {
                            case "default" -> imageProperties.getServerUrlDefault();
                            case "ba01" -> imageProperties.getServerUrlBa01();
                            case "ba02" -> imageProperties.getServerUrlBa02();
                            case "ba03" -> imageProperties.getServerUrlBa03();
                            default -> imageProperties.getUrl();
                        };
                        if (url == null || url.isBlank()) {
                            throw new BusinessException(400, "目录路由目标节点未配置，请先核对部署配置");
                        }
                    }
                    if (imageProperties.getUrl() == null || imageProperties.getUrl().isBlank()) {
                        throw new BusinessException(400, "目录路由通用节点未配置，请先核对部署配置");
                    }
                }
            }
        }

        if (settings.containsKey(DeveloperModeService.ALLOWED_SOURCES_SETTING_KEY)) {
            developerModeService.validateAllowedSourcesValue(
                    settings.get(DeveloperModeService.ALLOWED_SOURCES_SETTING_KEY));
        }

        validateBoolean(settings, OCR_ENABLED, "是否启用 OCR");
        validateBoolean(settings,"classificationAutoApplyEnabled","是否启用已验收类别自动归类");
        validateBoolean(settings, OCR_AUTO_PROCESS_NEW_SCANS, "新扫描自动 OCR");
        validateOcrProfile(settings.get(OCR_PROFILE));
        validateOcrLanguages(settings.get(OCR_LANGUAGES));
        validateInteger(settings, OCR_MAX_CONCURRENCY, 1, 4, "OCR 最大并发数");
        validateInteger(settings, OCR_PAGE_TIMEOUT_SECONDS, 5, 300, "OCR 单页超时");
        validateInteger(settings, OCR_MAX_OUTPUT_BYTES, 65_536, 16_777_216, "OCR 最大输出大小");
        validateDecimal(settings, OCR_LOW_CONFIDENCE_THRESHOLD, 0D, 1D, "OCR 低质量阈值");
        validateDecimal(settings, CLASSIFICATION_BATCH_REVIEW_THRESHOLD,
                MIN_BATCH_REVIEW_THRESHOLD, 1D, "批量确认阈值");

        boolean effectiveEnabled = settings.containsKey(OCR_ENABLED)
                ? parseBoolean(settings.get(OCR_ENABLED))
                : parseStoredBoolean(getSetting(OCR_ENABLED));
        String effectiveProfile = normalize(settings.containsKey(OCR_PROFILE)
                ? settings.get(OCR_PROFILE)
                : getSetting(OCR_PROFILE));
        if (effectiveEnabled && effectiveProfile.isEmpty()) {
            throw new BusinessException(400, "启用 OCR 前必须选择服务端白名单配置");
        }
    }

    private void validateBoolean(Map<String, String> settings, String key, String label) {
        if (!settings.containsKey(key)) {
            return;
        }
        String normalized = normalize(settings.get(key));
        if (!"true".equalsIgnoreCase(normalized) && !"false".equalsIgnoreCase(normalized)) {
            throw new BusinessException(400, label + "必须是 true 或 false");
        }
    }

    private boolean parseBoolean(String value) {
        return "true".equalsIgnoreCase(normalize(value));
    }

    private boolean parseStoredBoolean(String value) {
        String normalized = normalize(value);
        if (normalized.isEmpty()) {
            return false;
        }
        if (!"true".equalsIgnoreCase(normalized) && !"false".equalsIgnoreCase(normalized)) {
            logger.warn("数据库中的 OCR 开关值无效，按关闭处理: {}", normalized);
            return false;
        }
        return Boolean.parseBoolean(normalized);
    }

    private void validateOcrProfile(String value) {
        if (value == null) {
            return;
        }
        String normalized = normalize(value);
        if (!normalized.isEmpty() && !normalized.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new BusinessException(400, "OCR 配置名称仅允许字母、数字、点、下划线和短横线");
        }
    }

    private void validateOcrLanguages(String value) {
        if (value == null) {
            return;
        }
        String normalized = normalize(value);
        if (normalized.isEmpty() || !normalized.matches("[A-Za-z0-9_+,-]{1,64}")) {
            throw new BusinessException(400, "OCR 识别语言格式不正确");
        }
    }

    private void validateInteger(Map<String, String> settings,
                                 String key,
                                 int min,
                                 int max,
                                 String label) {
        if (!settings.containsKey(key)) {
            return;
        }
        try {
            int parsed = Integer.parseInt(normalize(settings.get(key)));
            if (parsed < min || parsed > max) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException exception) {
            throw new BusinessException(400, label + "必须在 " + min + " 到 " + max + " 之间");
        }
    }

    private void validateDecimal(Map<String, String> settings,
                                 String key,
                                 double min,
                                 double max,
                                 String label) {
        if (!settings.containsKey(key)) {
            return;
        }
        try {
            double parsed = Double.parseDouble(normalize(settings.get(key)));
            if (!Double.isFinite(parsed) || parsed < min || parsed > max) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException exception) {
            throw new BusinessException(400, label + "必须在 " + min + " 到 " + max + " 之间");
        }
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    /**
     * Never publish uncommitted values or replay an older transaction's values into the cache.
     * Both runtime readers reload from the committed database on their next use.
     */
    private void invalidateDeveloperSettingsAfterCommit(java.util.Set<String> keys) {
        if (!keys.contains(DeveloperModeService.SETTING_KEY)
                && !keys.contains(DeveloperModeService.ALLOWED_SOURCES_SETTING_KEY)
                && !keys.contains(DeveloperApiAccessService.SETTING_KEY)) {
            return;
        }
        Runnable invalidate = () -> {
            developerModeService.invalidate();
            developerApiAccessService.invalidate();
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    invalidate.run();
                }
            });
        } else {
            invalidate.run();
        }
    }

    private String resolveOperator(String provided) {
        if (provided != null && !provided.isBlank()) {
            return provided;
        }
        try {
            var session = AuthContext.getCurrentUser();
            if (session != null && session.getUsername() != null) {
                return session.getUsername();
            }
        } catch (Exception ignored) {
            // auth context unavailable
        }
        return "system";
    }
}
