package com.weepwood.imgapi.utils;

import java.util.Locale;
import java.util.Set;

/** 写入缺省为正常，空筛选则包含所有状态。 */
public final class ArchiveBoxStatus {
    private ArchiveBoxStatus() {}

    private static final String STATUS_NORMAL = "NORMAL";
    public static final String STATUS_MISSING = "MISSING";
    public static final Set<String> SUPPORTED_STATUSES = Set.of(
            STATUS_NORMAL,
            STATUS_MISSING,
            "MISPLACED",
            "CONFLICT",
            "OTHER"
    );

    public static String forWrite(String status) {
        String value = filter(status);
        return value == null ? STATUS_NORMAL : value;
    }

    public static String canonical(String status) {
        if (status == null || status.trim().isEmpty()) {
            return null;
        }
        return switch (status.trim()) {
            case "正常" -> STATUS_NORMAL;
            case "缺失" -> STATUS_MISSING;
            case "存放在其他箱子", "位置不一致" -> "MISPLACED";
            case "其他异常", "其他" -> "OTHER";
            case "箱号冲突", "冲突", "正常(箱号冲突)", "正常（箱号冲突）" -> "CONFLICT";
            default -> status.trim().toUpperCase(Locale.ROOT);
        };
    }

    public static String filter(String status) {
        String normalized = canonical(status);
        if (normalized != null && !SUPPORTED_STATUSES.contains(normalized)) {
            throw new IllegalArgumentException("不支持的装箱状态");
        }
        return normalized;
    }
}
