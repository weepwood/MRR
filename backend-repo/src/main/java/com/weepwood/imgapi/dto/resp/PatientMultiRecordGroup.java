package com.weepwood.imgapi.dto.resp;

import java.time.LocalDate;
import java.util.List;

/** Legacy grouping by distinct trimmed BAH strings; not a confirmed archive relationship. */
public record PatientMultiRecordGroup(
        String matchType,
        String confidence,
        String patientName,
        String maskedIdCard,
        long recordCount,
        long archiveCount,
        List<String> archiveNumbers,
        LocalDate firstAdmissionDate,
        LocalDate lastAdmissionDate
) {
}
