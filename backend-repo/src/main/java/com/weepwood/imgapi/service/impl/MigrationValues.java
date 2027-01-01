package com.weepwood.imgapi.service.impl;

import java.util.Map;

final class MigrationValues {
    private MigrationValues() {}

    static long number(Map<String, Object> values, String key) {
        Object value = values == null ? null : values.get(key);
        return value instanceof Number number ? number.longValue() : 0L;
    }

    static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
