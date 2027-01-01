package com.weepwood.imgapi.utils;

/** MyBatis 与 JDBC 共用 PostgreSQL ILIKE 字面子串参数，保留原始编号。 */
public final class SearchPattern {
    private SearchPattern() {}

    /** Only an explicit request-id selector changes ordinary keyword semantics. */
    public static String exactRequestId(String value) {
        return value != null && value.matches("request-id:[0-9a-f]{16}") ? value.substring(11) : null;
    }

    public static String containsPattern(String value) {
        return "%" + value.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_") + "%";
    }
}
