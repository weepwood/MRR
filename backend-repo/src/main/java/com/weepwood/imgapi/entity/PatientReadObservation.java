package com.weepwood.imgapi.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.weepwood.imgapi.dto.resp.ArchivePatientReadResponse;

/** Internal point observation only. Source row ID is not a person identifier or authorization. */
public record PatientReadObservation(@JsonIgnore String archiveId, String state,
                                     @JsonIgnore String sourceId,
                                     @JsonIgnore ArchivePatientReadResponse.Header header) {
    @Override public String toString() { return "PatientReadObservation[redacted]"; }
}
