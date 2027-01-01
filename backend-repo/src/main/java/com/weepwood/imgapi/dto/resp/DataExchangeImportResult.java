package com.weepwood.imgapi.dto.resp;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record DataExchangeImportResult(
        String dataset,
        String fileName,
        String encoding,
        boolean dryRun,
        boolean canImport,
        int totalRows,
        int validRows,
        int insertedRows,
        int updatedRows,
        int duplicateRows,
        int errorRows,
        boolean errorsTruncated,
        List<DataExchangeImportError> errors,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer changedRows,
        @JsonInclude(JsonInclude.Include.NON_NULL) PatientImportWarnings patientWarnings
) {
    // 统计导入沿用旧客户端的 updatedRows 匹配口径。变化数是其中的子集。
    @JsonProperty("matchedRows")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public Integer matchedRows() {
        return changedRows == null ? null : updatedRows;
    }
}
