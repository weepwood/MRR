package com.zjcxph.imgapi.dto.resp;

import com.zjcxph.imgapi.entity.Patient;
import java.time.LocalDate;

/** Explicit legacy patient fields. Internal archive linkage is never serialized. */
public record PatientResponse(Integer id, String idCard, String bah, String sjh, String name,
                              LocalDate ruyuan, String admissiontime, String department,
                              String bingqu, String chuangwei) {
    public static PatientResponse from(Patient row) {
        return new PatientResponse(row.getId(), row.getIdCard(), row.getBah(), row.getSjh(), row.getName(),
                row.getRuyuan(), row.getAdmissiontime(), row.getDepartment(), row.getBingqu(), row.getChuangwei());
    }

    @Override
    public String toString() {
        return "PatientResponse{id=" + id + '}';
    }
}
