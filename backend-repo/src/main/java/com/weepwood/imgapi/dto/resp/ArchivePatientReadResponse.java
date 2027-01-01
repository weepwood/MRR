package com.weepwood.imgapi.dto.resp;

/** Minimal patient header; no identity document, bed, or other source attributes. */
public record ArchivePatientReadResponse(String archiveId, String state, Header patient) {
    public record Header(String bah, String sjh, String name, String department, String admissionTime) {}
}
