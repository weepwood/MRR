package com.weepwood.imgapi.entity;

/** Internal single-statement observation of a master and its optional patient source. */
@lombok.Getter
@lombok.Setter
public class ArchivePatientObservation {
    private Long masterId;
    private String masterBah;
    private String masterSjh;
    private Long resolvedArchiveId;
    private String resolutionState;
    private Integer candidateCountLowerBound;
    private Integer ruleVersion;
    private Integer patientId;
    private Long patientArchiveId;
    private String patientBah;
    private String patientSjh;
    private String name;
    private String department;
    private String admissionTime;
}
