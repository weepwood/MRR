package com.weepwood.imgapi.service;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.ArchiveHistoryMapper;
import com.weepwood.imgapi.mapper.ArchiveHistoryMapper.Stay;
import com.weepwood.imgapi.utils.EncounterReadIdentity;
import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.List;

@Service
public class ArchiveHistoryService {
    private final ArchiveHistoryMapper mapper;

    public ArchiveHistoryService(ArchiveHistoryMapper mapper) {
        this.mapper = mapper;
    }

    /** First row is always the anchor. Never substitute another admission if the anchor failed validation. */
    public List<Stay> history(String sjh, int limit) {
        String key = MedicalRecordCodeUtils.toSearchTerm(sjh);
        if (!MedicalRecordCodeUtils.isSupportedNumericCode(sjh) || !key.matches("[1-9][0-9]{0,7}")) {
            throw new BusinessException(400, "请提供一个有效上架号");
        }
        if (limit < 1 || limit == Integer.MAX_VALUE) throw new BusinessException(503, "历史调阅上限配置无效");
        var rows = mapper.byShelf(key, limit + 1);
        if (rows.isEmpty() || !key.equals(MedicalRecordCodeUtils.toSearchTerm(rows.getFirst().sjh()))) {
            return List.of();
        }
        // Only a verified anchor may reveal that the directory exceeds its limit.
        if (rows.size() > limit) throw new BusinessException(409, "历史病案数量超过上限，请分次指定病案", "ARCHIVE_HISTORY_LIMIT");
        var shelves = new HashSet<String>();
        var ids = new HashSet<Long>();
        for (Stay row : rows) {
            var identity = EncounterReadIdentity.read(row.bah(), row.sjh());
            if (identity == null || identity.sjh().isEmpty() || row.archiveId() <= 0 || row.patientId() <= 0
                    || !shelves.add(identity.shelfKey()) || !ids.add(row.archiveId())) {
                throw new BusinessException(409, "住院归属待核实，无法关联历史病案");
            }
        }
        return List.copyOf(rows);
    }
}
