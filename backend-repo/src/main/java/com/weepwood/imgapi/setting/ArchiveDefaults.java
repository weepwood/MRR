package com.weepwood.imgapi.setting;

import com.weepwood.imgapi.exception.BusinessException;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** 阅片账号可读取的新增配置。打印模板只接受固定的排版参数。 */
public final class ArchiveDefaults {
    private ArchiveDefaults() {}

    private static final String ACTIVE = "archivePrintTemplate";
    private static final Predicate<String> BOOLEAN = Set.of("true", "false")::contains;
    private static final Predicate<String> ORIENTATION = Set.of("portrait", "landscape")::contains;
    private static final Predicate<String> MARGIN = value -> value.matches("0|[1-9]|[1-4][0-9]|50");
    private static final Map<String, Predicate<String>> RULES = Map.ofEntries(
            Map.entry("archiveLayoutMode", Set.of("standard", "wall")::contains),
            Map.entry("archiveFullscreenAutoLong", BOOLEAN),
            Map.entry("archiveToolbarAutoHide", BOOLEAN),
            Map.entry(ACTIVE, Set.of("single", "double")::contains),
            Map.entry("archivePrintSingleOrientation", ORIENTATION),
            Map.entry("archivePrintSingleMargin", MARGIN),
            Map.entry("archivePrintSingleAutoRotate", BOOLEAN),
            Map.entry("archivePrintSinglePageNumbers", BOOLEAN),
            Map.entry("archivePrintDoubleOrientation", ORIENTATION),
            Map.entry("archivePrintDoubleMargin", MARGIN),
            Map.entry("archivePrintDoubleAutoRotate", BOOLEAN),
            Map.entry("archivePrintDoublePageNumbers", BOOLEAN));

    public static boolean manages(String key) {
        return RULES.containsKey(key);
    }

    public static void validate(String key, String value) {
        if (manages(key) && (value == null || !RULES.get(key).test(value))) {
            throw new BusinessException(400, "阅片或打印模板参数无效");
        }
    }

    public static void addVisible(Map<String, String> source, Map<String, String> target) {
        RULES.forEach((key, rule) -> {
            String value = source.get(key);
            if (value != null && rule.test(value)) target.put(key, value);
        });
    }

    // 同一套排版作为一个整体核对。编辑另一套模板不应造成冲突。
    public static boolean missingOriginals(Map<String, String> changes, String deleted, Set<String> expected) {
        for (String name : List.of("Single", "Double")) {
            String prefix = "archivePrint" + name;
            var fields = List.of(prefix + "Orientation", prefix + "Margin", prefix + "AutoRotate", prefix + "PageNumbers");
            boolean activating = name.equalsIgnoreCase(changes.get(ACTIVE))
                    || (ACTIVE.equals(deleted) && name.equals("Single"));
            if ((activating || fields.stream().anyMatch(key -> changes.containsKey(key) || key.equals(deleted)))
                    && (!expected.contains(ACTIVE) || !expected.containsAll(fields))) {
                return true;
            }
        }
        return false;
    }
}
