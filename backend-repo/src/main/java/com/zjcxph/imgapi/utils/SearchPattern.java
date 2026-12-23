package com.zjcxph.imgapi.utils;

/** MyBatis 与 JDBC 共用 PostgreSQL ILIKE 字面子串参数，保留原始编号。 */
public final class SearchPattern {
    private SearchPattern() {}

    public static String containsPattern(String value) {
        return "%" + value.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_") + "%";
    }
}
