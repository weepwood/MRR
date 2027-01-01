package com.weepwood.imgapi.dto.resp;

import java.util.List;

/**
 * Legacy BAH-string statistics over patient source rows, not distinct verified encounters.
 * totalArchives/yearArchives and date/department counts retain their existing wire contract.
 */
public record PatientAnalyticsSummary(
        int year,
        long totalRecords,
        long totalArchives,
        long yearArchives,
        long missingIdCardRecords,
        long confirmedMultiRecordGroups,
        long suspectedMultiRecordGroups,
        List<DateCount> dateCounts,
        List<DepartmentCount> departmentCounts
) {
    public record DateCount(String date, long count) {
    }

    public record DepartmentCount(String department, long count) {
    }
}
