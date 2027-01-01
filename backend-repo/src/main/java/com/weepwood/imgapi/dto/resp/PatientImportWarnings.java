package com.weepwood.imgapi.dto.resp;

/** Counts only. No patient identifiers or source field values in preflight warnings. */
public record PatientImportWarnings(int dateConflictRows, int sourceOnlyShelfRows) {}
