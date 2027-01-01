package com.weepwood.imgapi.entity;

/** Internal projection of a patient source and its observed master foreign key. */
@lombok.Getter
@lombok.Setter
public class PatientArchiveSource extends Patient {
    // Only used to verify the source before mapping to a public archive case.
    @Override
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String getIdCard() { return super.getIdCard(); }

    private String masterBah;
    private String masterSjh;
}
