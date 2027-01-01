package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.audit.OperationChanges;
import com.weepwood.imgapi.dto.req.ArchiveBoxLookupRequest;
import com.weepwood.imgapi.dto.req.ArchiveBoxRecordRequest;
import com.weepwood.imgapi.dto.resp.ArchiveBoxGroupDTO;
import com.weepwood.imgapi.dto.resp.ArchiveBoxLookupRow;
import com.weepwood.imgapi.dto.resp.ArchiveBoxSummaryDTO;
import com.weepwood.imgapi.dto.resp.PageResult;
import com.weepwood.imgapi.entity.ArchiveBoxRecord;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.ArchiveBoxRecordMapper;
import com.weepwood.imgapi.service.importer.ArchiveImportClaimCheck;
import com.weepwood.imgapi.service.ArchiveBoxRecordService;
import com.weepwood.imgapi.utils.ArchiveBoxStatus;
import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;
import com.weepwood.imgapi.utils.PaginationUtils;
import org.springframework.stereotype.Service;
import org.springframework.cache.CacheManager;
import com.weepwood.imgapi.config.ScanQueryCacheInvalidation;
import com.weepwood.imgapi.security.MedicalAccess;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
public class ArchiveBoxRecordServiceImpl implements ArchiveBoxRecordService {

    private final ArchiveBoxRecordMapper mapper;

    private final MedicalAccess medicalAccess;
    private final CacheManager cacheManager;

    public ArchiveBoxRecordServiceImpl(ArchiveBoxRecordMapper mapper, MedicalAccess medicalAccess, CacheManager cacheManager) {
        this.mapper = mapper;
        this.medicalAccess = medicalAccess;
        this.cacheManager = cacheManager;
    }

    @Override
    @Transactional
    public ArchiveBoxRecord create(ArchiveBoxRecordRequest request) {
        medicalAccess.requireCurrentWrite("record:edit");
        ArchiveBoxRecord record = toEntity(null, request);
        ArchiveImportClaimCheck.validateManual(mapper, record.getBah(), record.getSjh());
        ensureSjhNotDuplicated(record.getSjh(), null);
        if (mapper.insert(record) != 1 || record.getId() == null) {
            throw new BusinessException("新增装箱记录失败，请刷新后核对");
        }
        checkArchive(record.getId());
        return readSavedRecord(record.getId());
    }

    @Override
    @Transactional
    public ArchiveBoxRecord update(Long id, ArchiveBoxRecordRequest request) {
        medicalAccess.requireCurrentWrite("record:edit");
        ArchiveBoxRecord existing = mapper.lockCodes(id);
        if (existing == null) {
            return null;
        }

        ArchiveBoxRecord record = toEntity(id, request);
        var original = request.getOriginalCodes();
        if (original != null && (!Objects.equals(existing.getBah(), original.bah())
                || !Objects.equals(existing.getSjh(), original.sjh()))) {
            throw new BusinessException(409, "装箱编号已变更，请刷新后重新编辑");
        }
        var details = request.getOriginalDetails();
        if (details != null && (!Objects.equals(existing.getBoxNo(), details.boxNo())
                || !Objects.equals(existing.getExpectedBoxNo(), details.expectedBoxNo())
                || !Objects.equals(existing.getStatus(), details.status())
                || !Objects.equals(existing.getRemark(), details.remark()))) {
            throw new BusinessException(409, "装箱明细已变更，请重新打开记录核对后再保存");
        }
        // PostgreSQL 的 UPDATE OF 依据 SET 列触发，即使值未改变。
        boolean changed = !Objects.equals(normalizeCode(existing.getBah()), record.getBah())
                || !Objects.equals(normalizeCode(existing.getSjh()), record.getSjh());
        if (changed) {
            ArchiveImportClaimCheck.validateManual(mapper, record.getBah(), record.getSjh());
            ensureSjhNotDuplicated(record.getSjh(), id);
        }
        Long owner = changed ? mapper.linkedArchiveId(id) : null;
        int updated = changed ? mapper.update(record) : mapper.updateDetails(record);
        if (updated != 1) {
            throw new BusinessException(409, "装箱记录未更新，请刷新后核对");
        }
        if (changed) {
            if (owner != null) ArchiveImportClaimCheck.requirePreservedOwner(owner, mapper.linkedArchiveId(id));
            checkArchive(id);
        }
        ArchiveBoxRecord saved = readSavedRecord(id);
        OperationChanges.box(existing, saved);
        return saved;
    }

    private ArchiveBoxRecord readSavedRecord(Long id) {
        ArchiveBoxRecord saved = mapper.findById(id);
        if (saved == null || !id.equals(saved.getId())) {
            throw new BusinessException("装箱记录保存核验失败，请刷新后核对");
        }
        ScanQueryCacheInvalidation.afterCommit(cacheManager);
        return saved;
    }

    @Override
    @Transactional
    public boolean delete(Long id, String expectedVersion) {
        medicalAccess.requireCurrentWrite("record:edit");
        if (expectedVersion == null || expectedVersion.isBlank()) {
            throw new BusinessException(409, "缺少装箱记录版本，请刷新页面后重新核对");
        }
        var current = mapper.lockCodes(id);
        if (current == null) return false;
        if (!expectedVersion.equals(current.getEditVersion())) {
            throw new BusinessException(409, "装箱记录已变更，请核对最新内容后重新确认删除");
        }
        if (mapper.deleteById(id) != 1) {
            throw new BusinessException(409, "装箱记录未删除，请刷新核对");
        }
        ScanQueryCacheInvalidation.afterCommit(cacheManager);
        return true;
    }

    @Override
    public ArchiveBoxRecord findById(Long id) {
        return mapper.findById(id);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<ArchiveBoxRecord> getRecordPage(
            int page, int size, String keyword, String bah, String sjh, String boxNo,
            String status, String sortBy, String sortOrder) {
        var rows = findPage(page, size, keyword, bah, sjh, boxNo, status, sortBy, sortOrder);
        long total = PaginationUtils.resolveTotal(page, size, rows.size(),
                () -> countPage(keyword, bah, sjh, boxNo, status));
        return PageResult.of(rows, total, page, size);
    }

    @Override
    public List<ArchiveBoxRecord> findPage(
            int page,
            int size,
            String keyword,
            String bah,
            String sjh,
            String boxNo,
            String status,
            String sortBy,
            String sortOrder
    ) {
        PaginationUtils.validatePageParams(page, size);
        int offset = PaginationUtils.calculateOffset(page, size);
        return mapper.findPage(
                offset,
                size,
                trimToNull(keyword),
                normalizeCode(bah),
                searchCodeOrNull(bah),
                normalizeCode(sjh),
                searchCodeOrNull(sjh),
                trimToNull(boxNo),
                ArchiveBoxStatus.filter(status),
                normalizeSortBy(sortBy),
                normalizeSortOrder(sortOrder)
        );
    }

    @Override
    public long countPage(String keyword, String bah, String sjh, String boxNo, String status) {
        return mapper.countPage(
                trimToNull(keyword),
                normalizeCode(bah),
                searchCodeOrNull(bah),
                normalizeCode(sjh),
                searchCodeOrNull(sjh),
                trimToNull(boxNo),
                ArchiveBoxStatus.filter(status)
        );
    }

    @Override
    public List<ArchiveBoxLookupRow> lookupBatch(ArchiveBoxLookupRequest request) {
        var shelves = request.items().stream().map(ArchiveBoxLookupRequest.Item::sjh).distinct().toList();
        var byShelf = mapper.findByShelfCodes(shelves).stream()
                .collect(Collectors.groupingBy(ArchiveBoxRecord::getSjh));
        return request.items().stream().map(item -> {
            var records = byShelf.getOrDefault(item.sjh(), List.of());
            if (records.size() != 1) {
                return new ArchiveBoxLookupRow(item.bah(), item.sjh(), null,
                        records.isEmpty() ? "NOT_FOUND" : "AMBIGUOUS");
            }
            var record = records.getFirst();
            // 双列必须同时匹配原值。不能把其他病案编号或箱号返回给冲突行。
            if ("MISMATCH".equals(record.getStatus())
                    || (item.bah() != null && !item.bah().equals(record.getBah()))) {
                return new ArchiveBoxLookupRow(item.bah(), item.sjh(), null, "MISMATCH");
            }
            String status = ArchiveBoxStatus.canonical(record.getStatus());
            if (status == null || !ArchiveBoxStatus.SUPPORTED_STATUSES.contains(status)
                    || ("NORMAL".equals(status) && trimToNull(record.getBoxNo()) == null)) {
                status = "OTHER";
            }
            return new ArchiveBoxLookupRow(record.getBah(), record.getSjh(), record.getBoxNo(), status);
        }).toList();
    }

    @Override
    public List<ArchiveBoxRecord> findByRecordCode(String code) {
        String normalizedCode = normalizeCode(code);
        if (normalizedCode == null) {
            return List.of();
        }
        return mapper.findByRecordCode(normalizedCode, MedicalRecordCodeUtils.toSearchTerm(code));
    }

    @Override
    public List<ArchiveBoxRecord> findByBoxNo(String boxNo) {
        String normalizedBoxNo = trimToNull(boxNo);
        if (normalizedBoxNo == null) {
            return List.of();
        }
        return mapper.findByBoxNo(normalizedBoxNo);
    }

    @Override
    public ArchiveBoxSummaryDTO getSummary() {
        return mapper.getSummary();
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<ArchiveBoxGroupDTO> getBoxGroupPage(int page, int size, String keyword) {
        var groups = findBoxGroups(page, size, keyword);
        long total = PaginationUtils.resolveTotal(page, size, groups.size(), () -> countBoxGroups(keyword));
        return PageResult.of(groups, total, page, size);
    }

    @Override
    public List<ArchiveBoxGroupDTO> findBoxGroups(int page, int size, String keyword) {
        PaginationUtils.validatePageParams(page, size);
        int offset = PaginationUtils.calculateOffset(page, size);
        return mapper.findBoxGroups(offset, size, trimToNull(keyword));
    }

    @Override
    public long countBoxGroups(String keyword) {
        return mapper.countBoxGroups(trimToNull(keyword));
    }

    private ArchiveBoxRecord toEntity(Long id, ArchiveBoxRecordRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("装箱记录不能为空");
        }

        String bah = normalizeCode(request.getBah());
        String sjh = normalizeCode(request.getSjh());
        String boxNo = trimToNull(request.getBoxNo());
        String expectedBoxNo = trimToNull(request.getExpectedBoxNo());
        String status = ArchiveBoxStatus.forWrite(request.getStatus());
        String remark = trimToNull(request.getRemark());

        if (bah == null && sjh == null) {
            throw new IllegalArgumentException("病案号和上架号至少填写一项");
        }
        if (!ArchiveBoxStatus.STATUS_MISSING.equals(status) && boxNo == null) {
            throw new IllegalArgumentException("非缺失状态必须填写实际箱号");
        }

        ArchiveBoxRecord record = new ArchiveBoxRecord();
        record.setId(id);
        record.setBah(bah);
        record.setSjh(sjh);
        record.setBoxNo(boxNo);
        record.setExpectedBoxNo(expectedBoxNo);
        record.setStatus(status);
        record.setRemark(remark);
        return record;
    }

    private void ensureSjhNotDuplicated(String sjh, Long currentId) {
        if (sjh == null) {
            return;
        }
        ArchiveBoxRecord duplicate = mapper.findBySjh(sjh);
        if (duplicate != null && !duplicate.getId().equals(currentId)) {
            throw new IllegalArgumentException("上架号已存在装箱记录");
        }
    }

    private String normalizeSortBy(String sortBy) {
        String value = trimToNull(sortBy);
        if (value == null) {
            return "updatedAt";
        }
        return switch (value) {
            case "bah", "sjh", "boxNo", "status", "createdAt", "updatedAt" -> value;
            default -> "updatedAt";
        };
    }

    private String normalizeSortOrder(String sortOrder) {
        return "asc".equalsIgnoreCase(trimToNull(sortOrder)) ? "asc" : "desc";
    }

    private void checkArchive(Long id) {
        if (mapper.conflictsWithArchive(id)) {
            throw new BusinessException(409, "装箱编号与关联主档不一致，请核实后再保存");
        }
    }

    private String normalizeCode(String value) {
        String normalized = MedicalRecordCodeUtils.normalize(value);
        return normalized == null || normalized.isBlank() ? null : normalized;
    }

    private String searchCodeOrNull(String value) {
        String code = MedicalRecordCodeUtils.toSearchTerm(value);
        return code.isBlank() ? null : code;
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
