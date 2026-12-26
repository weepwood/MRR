package com.zjcxph.imgapi.service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.List;

/** Patient imports and manual edits accept the same calendar and time values. */
final class PatientAdmissionTime {
    private PatientAdmissionTime() {}

    private static final DateTimeFormatter NORMALIZED_DATE_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss");
    private static final List<DateTimeFormatter> DATE_TIME_FORMATTERS = List.of(
            DateTimeFormatter.ofPattern("uuuu-M-d H:m").withResolverStyle(ResolverStyle.STRICT),
            DateTimeFormatter.ofPattern("uuuu-M-d H:m:s").withResolverStyle(ResolverStyle.STRICT),
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withResolverStyle(ResolverStyle.STRICT),
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withResolverStyle(ResolverStyle.STRICT)
    );

    static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.replace('/', '-').replace('.', '-').replace('T', ' ');
        for (DateTimeFormatter formatter : DATE_TIME_FORMATTERS) {
            try {
                return LocalDateTime.parse(normalized, formatter).format(NORMALIZED_DATE_TIME);
            } catch (DateTimeParseException ignored) {
                // 尝试下一种受支持格式。
            }
        }
        throw new IllegalArgumentException("入院时间必须是 YYYY-MM-DD HH:MM 或 YYYY-MM-DD HH:MM:SS");
    }
}
