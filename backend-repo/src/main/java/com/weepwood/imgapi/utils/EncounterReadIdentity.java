package com.weepwood.imgapi.utils;

import java.util.regex.Pattern;

/**
 * Read-side identity comparison, not source validation, relationship authority or access control.
 * This contract supports at most eight significant digits per legacy lookup code.
 */
public final class EncounterReadIdentity {
    private static final Pattern ASCII_CODE = Pattern.compile("[ \\t\\r\\n\\f\\x0B]*(?:([0-9]+)[ \\t\\r\\n\\f\\x0B]*)?");
    private static final Pattern POSITIVE_KEY = Pattern.compile("[1-9][0-9]{0,7}");

    private EncounterReadIdentity() {}

    public record Identity(String bah, String sjh, String bahKey, String shelfKey, boolean high) {}

    private static String cleanCode(String raw) {
        if (raw == null) return "";
        var match = ASCII_CODE.matcher(raw);
        return match.matches() ? java.util.Objects.toString(match.group(1), "") : null;
    }

    public static Identity read(String bah, String sjh) {
        String rawBah = cleanCode(bah);
        String rawSjh = cleanCode(sjh);
        if (rawBah == null || rawSjh == null) return null;
        String bahKey = MedicalRecordCodeUtils.toSearchTerm(rawBah);
        String sjhKey = MedicalRecordCodeUtils.toSearchTerm(rawSjh);
        if (!POSITIVE_KEY.matcher(bahKey).matches()
                || (!sjhKey.isEmpty() && !POSITIVE_KEY.matcher(sjhKey).matches())) return null;
        boolean high = MedicalRecordCodeUtils.requiresSjhForBah(bahKey);
        if (high ? sjhKey.isEmpty() : !sjhKey.isEmpty() && !sjhKey.equals(bahKey)) return null;
        return new Identity(rawBah, rawSjh, bahKey, high ? sjhKey : bahKey, high);
    }

    public static boolean same(Identity left, Identity right) {
        return left != null && right != null && left.bahKey().equals(right.bahKey())
                && left.shelfKey().equals(right.shelfKey());
    }

    public static boolean validArchiveId(Long archiveId) {
        return archiveId != null && archiveId > 0;
    }

    public static boolean validArchiveIdText(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) return false;
        try {
            return validArchiveId(Long.parseLong(value));
        } catch (NumberFormatException ignored) {
            return false;
        }
    }
}
