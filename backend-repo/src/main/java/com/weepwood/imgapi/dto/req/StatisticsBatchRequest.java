package com.weepwood.imgapi.dto.req;

import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/** 批量编号按原值匹配。普通筛选仍使用原有查询语义。 */
public record StatisticsBatchRequest(
        @NotNull @Size(min = 1, max = 200) List<@NotNull @Valid Item> batch,
        String keyword, String bah, String sjh, String type, String startDate, String endDate,
        Integer page, Integer size, String sortBy, String sortOrder) {
    private static final String CODE = "[^\\s\\p{Z}\\p{Cc},，]{1,64}";

    public record Item(@Pattern(regexp = CODE) String bah, @Pattern(regexp = CODE) String sjh) {}

    public StatisticsBatchRequest {
        keyword = MedicalRecordCodeUtils.normalize(keyword);
        bah = MedicalRecordCodeUtils.toSearchTerm(bah);
        sjh = MedicalRecordCodeUtils.toSearchTerm(sjh);
        type = MedicalRecordCodeUtils.normalize(type);
        startDate = MedicalRecordCodeUtils.normalize(startDate);
        endDate = MedicalRecordCodeUtils.normalize(endDate);
    }

    @AssertTrue(message = "请使用同一列编号或完整的病案号和上架号两列")
    public boolean isConsistentBatch() {
        if (batch == null || batch.isEmpty() || batch.size() > 200 || batch.getFirst() == null) {
            return false;
        }
        boolean hasBah = batch.getFirst().bah() != null;
        boolean hasSjh = batch.getFirst().sjh() != null;
        return (hasBah || hasSjh) && batch.stream().allMatch(item -> item != null
                && (item.bah() != null) == hasBah && (item.sjh() != null) == hasSjh);
    }
}
