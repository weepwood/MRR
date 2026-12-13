package com.zjcxph.imgapi.entity;

/** Internal projection of a patient source and its observed master foreign key. */
@lombok.Getter
@lombok.Setter
public class PatientArchiveSource extends Patient {
    private String masterBah;
    private String masterSjh;
}
