package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.entity.ArchiveRecord;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.ArchiveRecordMapper;
import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.service.ArchiveRecordService;
import com.weepwood.imgapi.utils.ArchiveImageReadGuard;
import com.weepwood.imgapi.utils.EncounterReadIdentity;
import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;

@Service
public class ArchiveRecordServiceImpl implements ArchiveRecordService {

    private final ArchiveRecordMapper archiveRecordMapper;
    private final ScanMapper scanMapper;

    public ArchiveRecordServiceImpl(ArchiveRecordMapper archiveRecordMapper, ScanMapper scanMapper) {
        this.scanMapper = scanMapper;
        this.archiveRecordMapper = archiveRecordMapper;
    }

    @Override
    @Transactional(readOnly = true)
    public ArchiveRecord findById(Long id) {
        if (id == null || id <= 0) {
            return null;
        }
        ArchiveRecord record = archiveRecordMapper.findById(id);
        if (record != null && !id.equals(record.getId())) throw identityConflict();
        return record;
    }

    @Override
    @Transactional(readOnly = true)
    public ArchiveRecord findByCode(String bah, String sjh) {
        String normalizedBah = normalizeNullable(bah);
        String normalizedSjh = normalizeNullable(sjh);
        if (!isResolvable(normalizedBah, normalizedSjh)) {
            return null;
        }
        ArchiveImageReadGuard.requireValidSelector(normalizedBah, normalizedSjh);
        ArchiveRecord record = archiveRecordMapper.findByCode(normalizedBah, normalizedSjh);
        if (record == null) return null;
        var observed = EncounterReadIdentity.read(record.getBah(),record.getSjh());
        boolean matches = observed != null && EncounterReadIdentity.validArchiveId(record.getId())
                && (normalizedBah == null
                    ? !observed.sjh().isEmpty() && observed.shelfKey().equals(MedicalRecordCodeUtils.toSearchTerm(normalizedSjh))
                    : EncounterReadIdentity.same(EncounterReadIdentity.read(normalizedBah,normalizedSjh),observed))
                && (normalizedSjh == null || !observed.sjh().isEmpty());
        if (!matches) throw identityConflict();
        return record;
    }

    @Override
    @Transactional(readOnly = true)
    public Long resolveArchiveId(String bah, String sjh, boolean createWhenSjhPresent) {
        String normalizedBah = normalizeNullable(bah);
        String normalizedSjh = normalizeNullable(sjh);
        if (!isResolvable(normalizedBah, normalizedSjh)) {
            return null;
        }
        if (createWhenSjhPresent && normalizedSjh != null) {
            throw new BusinessException(409, "病案查询不允许创建主档，请通过受控流程核实归属");
        }
        return archiveRecordMapper.resolveArchiveId(normalizedBah, normalizedSjh);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 5)
    public List<Scan> findScans(Long archiveId) {
        if (!EncounterReadIdentity.validArchiveId(archiveId)) return null;
        var master = archiveRecordMapper.findIdentityById(archiveId);
        if (master == null) return null;
        var expected = EncounterReadIdentity.read(master.bah(),master.sjh());
        if (!archiveId.equals(master.id()) || expected == null) throw identityConflict();
        ArchiveImageReadGuard.requireCompleteLinks(
                scanMapper.hasOutsideActiveScan(archiveId, !expected.sjh().isEmpty(), expected.shelfKey()));
        List<Scan> rows = archiveRecordMapper.findScans(archiveId);
        if (rows == null) throw identityConflict();
        var ids = new HashSet<Integer>();
        for (Scan scan : rows) {
            if (scan == null || !ArchiveImageReadGuard.matchesActiveId(scan,scan.getId())
                    || !archiveId.equals(scan.getArchiveId())
                    || !EncounterReadIdentity.same(expected,EncounterReadIdentity.read(scan.getBah(),scan.getSjh()))
                    || !ids.add(scan.getId())) throw identityConflict();
        }
        return rows;
    }

    private static BusinessException identityConflict() {
        return new BusinessException(409,"病案身份或关联记录不一致，请重新核实");
    }

    private boolean isResolvable(String normalizedBah, String normalizedSjh) {
        if (normalizedBah == null && normalizedSjh == null) {
            return false;
        }
        return normalizedSjh != null || !MedicalRecordCodeUtils.requiresSjhForBah(normalizedBah);
    }

    private String normalizeNullable(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = MedicalRecordCodeUtils.normalizeOrEmpty(value);
        return normalized.isBlank() ? null : normalized;
    }
}
