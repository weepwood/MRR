package com.weepwood.imgapi.entity;

import lombok.Data;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * 旧病案详情兼容投影；九个登记属性并非已确认的整行来源。
 *
 * <p>数据库主键始终使用 id；原始上架号约束并不证明规范身份唯一。scanPageCount 为旧页值求和。</p>
 */
@Data
public class ArchiveRecord {
    private Long id;
    private String sjh;
    private String bah;
    private String patientId;
    private String patientName;
    private String inpatientDepartment;
    private String deviceId;
    private String operatorNo;
    private LocalDate archiveDate;
    private LocalDate dischargeDate;
    private String archiveType;
    private Integer pageCount;
    private Integer sourceStatisticsId;
    private Long scanCount;
    private Long scanPageCount;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
