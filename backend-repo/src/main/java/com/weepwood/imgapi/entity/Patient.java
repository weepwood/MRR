package com.weepwood.imgapi.entity;

import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;
import lombok.Data;

import java.time.LocalDate;

@Data
public class Patient {
    private Integer id;
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String editVersion;
    // 身份证号
    private String idCard;
    // 病人序号
//    private String brxh;
    // 病案号
    private String bah;
    // 来源实际提供的上架号；不得作为已确认身份
    private String sjh;
    @com.fasterxml.jackson.annotation.JsonIgnore
    private Long archiveId;
    // 用户名
    private String name;
    // 入院日期
    private LocalDate ruyuan;
    // 入院时间
    private String admissiontime;
    // 住院科室
    private String department;
    // 病区
    private String bingqu;
    // 床位
    private String chuangwei;

    public Patient(Integer id, String idCard, String bah, String name, String admissiontime,
                   String department) {
        this(id, idCard, bah, name, null, admissiontime, department, null, null);
    }

    public Patient(Integer id, String idCard, String bah, String name, LocalDate ruyuan,
                   String admissiontime, String department, String bingqu, String chuangwei) {
        this.id = id;
        this.idCard = idCard;
        setBah(bah);
        this.name = name;
        this.ruyuan = ruyuan;
        this.admissiontime = admissiontime;
        this.department = department;
        this.bingqu = bingqu;
        this.chuangwei = chuangwei;
    }

    public Patient() {
    }

    public void setBah(String bah) {
        this.bah = MedicalRecordCodeUtils.normalize(bah);
    }

    /** Diagnostic identity only; patient fields must not enter ordinary logs. */
    @Override
    public String toString() {
        return "Patient{id=" + id + '}';
    }
}
