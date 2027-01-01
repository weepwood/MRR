package com.weepwood.imgapi.dto.resp;

import lombok.Data;

import java.time.LocalDate;
import java.util.List;

/**
 * 身份证检索影像档案袋响应。
 *
 * <p>响应不返回身份证原文，只返回可安全放入 URL 的服务端令牌和脱敏展示值。</p>
 */
@Data
@lombok.ToString(onlyExplicitlyIncluded = true)
public class IdCardArchiveSearchResponse {
    private String token;
    private String maskedIdCard;
    private List<ArchiveCase> cases;

    public IdCardArchiveSearchResponse(String token, String maskedIdCard, List<ArchiveCase> cases) {
        this.token = token;
        this.maskedIdCard = maskedIdCard;
        this.cases = cases;
    }

    @Data
    @lombok.ToString(onlyExplicitlyIncluded = true)
    public static class ArchiveCase {
        private Integer patientRecordId;
        private String bah;
        private String sjh;
        private String name;
        private LocalDate ruyuan;
        private String admissionTime;
        private String department;
        private String bingqu;
        private String chuangwei;
        /** Observed identity relation, never an authorization grant. */
        private String relationState;
        private String archiveId;

        public ArchiveCase(Integer patientRecordId, String bah, String sjh, String name,
                           LocalDate ruyuan, String admissionTime, String department,
                           String bingqu, String chuangwei) {
            this.patientRecordId = patientRecordId;
            this.bah = bah;
            this.sjh = sjh;
            this.name = name;
            this.ruyuan = ruyuan;
            this.admissionTime = admissionTime;
            this.department = department;
            this.bingqu = bingqu;
            this.chuangwei = chuangwei;
        }
    }
}
