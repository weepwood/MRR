package com.weepwood.imgapi.service;

import java.time.LocalDate;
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

    // Preserve the original clock precision for exact duplicate detection on legacy CSV replays.
    private static final java.util.regex.Pattern CLOCK = java.util.regex.Pattern.compile(
            "(?:[01]?[0-9]|2[0-3]):[0-5][0-9](?::[0-5][0-9](?:[.][0-9]{1,9})?)?");

    // Both source values are valid independently. Their clinical interpretation belongs to the hospital.
    static boolean hasDateConflict(LocalDate date, String normalizedTime) {
        return date != null && normalizedTime != null && !CLOCK.matcher(normalizedTime).matches()
                && !normalizedTime.startsWith(date.toString() + " ");
    }

    static String normalize(LocalDate admissionDate, String value) {
        if (value == null) {
            return null;
        }
        if (CLOCK.matcher(value).matches()) {
            if (admissionDate == null) {
                throw new IllegalArgumentException("单独填写时分时请同时提供入院日期");
            }
            return value;
        }
        String normalized = value.replace('/', '-').replace('.', '-').replace('T', ' ');
        for (DateTimeFormatter formatter : DATE_TIME_FORMATTERS) {
            try {
                LocalDateTime dateTime = LocalDateTime.parse(normalized, formatter);
                return dateTime.format(NORMALIZED_DATE_TIME);
            } catch (DateTimeParseException ignored) {
                // 尝试下一种受支持格式。
            }
        }
        throw new IllegalArgumentException("请填写有效的入院时间，可填写完整日期时间或配合入院日期填写时分（可含秒）");
    }
}
