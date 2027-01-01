package com.weepwood.imgapi.utils;

import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.exception.BusinessException;
import java.util.List;

/** Common read-result guard; no authority, cache freshness or master proof is inferred. */
public final class ArchiveImageReadGuard {
    private ArchiveImageReadGuard() {}

    /** Active-row checks follow the existing uploadflag != 0 predicate. */
    public static boolean matchesActiveId(Scan scan, Integer id) {
        return scan != null && id != null && id > 0 && id.equals(scan.getId())
                && scan.getUploadFlag() != null && scan.getUploadFlag() != 0;
    }

    /** Validate a complete encounter selector or a positive explicit shelf-only selector. */
    public static void requireValidSelector(String bah, String sjh) {
        String rawBah = MedicalRecordCodeUtils.normalizeOrEmpty(bah);
        String rawSjh = MedicalRecordCodeUtils.normalizeOrEmpty(sjh);
        boolean valid = rawBah.isEmpty()
                ? MedicalRecordCodeUtils.toSearchTerm(rawSjh).matches("[1-9][0-9]{0,7}")
                : EncounterReadIdentity.read(rawBah, rawSjh) != null;
        if (!valid) throw new BusinessException(400,"请输入有效的病案号或上架号");
    }

    public static final String EXPORT_SOURCE_CHANGED = "EXPORT_SOURCE_CHANGED";
    public static final String EXPORT_SOURCE_MESSAGE = "影像归属或内容可能已变化，请核实后重新导出";

    public static BusinessException staleExport() {
        return new BusinessException(409, EXPORT_SOURCE_MESSAGE, EXPORT_SOURCE_CHANGED);
    }

    public static final String EXPORT_ITEM_LIMIT = "WHOLE_ARCHIVE_ITEM_LIMIT";
    public static final String EXPORT_ITEM_LIMIT_MESSAGE = "整档影像数量超过导出上限，请选页分批导出或联系管理员";

    public static void requireExportBudget(int count, int maximum) {
        if (maximum < 0) throw new IllegalArgumentException("整档导出张数上限不能为负数");
        if (maximum > 0 && count > maximum) {
            throw new BusinessException(413, EXPORT_ITEM_LIMIT_MESSAGE, EXPORT_ITEM_LIMIT);
        }
    }

    public static void requireCompleteLinks(boolean hasOutsideActiveScan) {
        if (hasOutsideActiveScan) {
            throw new BusinessException(409, "影像关联不完整或存在其他归属，请联系管理员核实后重试");
        }
    }

    public static void requireMatchingImages(List<Scan> scans, String bah, String sjh) {
        if (scans.isEmpty()) return;
        String requestedBah = MedicalRecordCodeUtils.normalizeOrEmpty(bah);
        String requestedSjh = MedicalRecordCodeUtils.normalizeOrEmpty(sjh);
        var expected = EncounterReadIdentity.read(requestedBah,requestedSjh);
        Scan first = scans.getFirst();
        if (first == null) throw conflict();
        var observed = EncounterReadIdentity.read(first.getBah(),first.getSjh());
        boolean shelfOnly = requestedBah.isEmpty();
        String shelfKey = MedicalRecordCodeUtils.toSearchTerm(requestedSjh);
        if (observed == null || (shelfOnly
                ? observed.sjh().isEmpty() || !shelfKey.equals(observed.shelfKey())
                : !EncounterReadIdentity.same(expected,observed))) throw conflict();
        for (Scan scan : scans) {
            if (scan == null) throw conflict();
            var identity = EncounterReadIdentity.read(scan.getBah(),scan.getSjh());
            if (!EncounterReadIdentity.same(observed,identity)
                    || (!requestedSjh.isEmpty() && identity.sjh().isEmpty())) throw conflict();
        }
    }

    private static BusinessException conflict() {
        return new BusinessException(409,"影像编号与当前病案不一致，请重新核实");
    }
}
