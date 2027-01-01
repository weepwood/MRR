package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.dto.req.ScanRequest;
import com.weepwood.imgapi.dto.resp.ArchiveLookupResult;
import com.weepwood.imgapi.dto.resp.ArchiveExportSummary;
import com.weepwood.imgapi.dto.resp.CursorPageResult;
import com.weepwood.imgapi.entity.PathDO;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.mapper.ScanMapper;
import com.weepwood.imgapi.service.importer.ArchiveImportClaimCheck;
import com.weepwood.imgapi.service.ScanService;
import com.weepwood.imgapi.service.ImageTypeService;
import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;
import com.weepwood.imgapi.utils.ArchiveImageReadGuard;
import com.weepwood.imgapi.utils.PaginationUtils;
import org.springframework.cache.CacheManager;
import com.weepwood.imgapi.config.ScanQueryCacheInvalidation;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import com.weepwood.imgapi.security.MedicalAccess;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.weepwood.imgapi.dto.resp.ArchiveLookupResult.FallbackReason.ARCHIVE_HAS_NO_LINKED_SCANS;
import static com.weepwood.imgapi.dto.resp.ArchiveLookupResult.FallbackReason.ARCHIVE_NOT_FOUND;
import static com.weepwood.imgapi.dto.resp.ArchiveLookupResult.Strategy.ARCHIVE_ID_COMPAT;
import static com.weepwood.imgapi.dto.resp.ArchiveLookupResult.Strategy.ARCHIVE_ID_EXACT;

@Service
public class ScanServiceImpl implements ScanService {

    private static final int MAX_LEGACY_QUERY_LIMIT = 1000;

    private final ScanMapper scanMapper;
    private final ImageTypeService imageTypes;

    private final MedicalAccess medicalAccess;
    private final CacheManager cacheManager;

    public ScanServiceImpl(ScanMapper scanMapper,ImageTypeService imageTypes, MedicalAccess medicalAccess, CacheManager cacheManager) {
        this.scanMapper = scanMapper;
        this.medicalAccess = medicalAccess;
        this.cacheManager = cacheManager;
        this.imageTypes=imageTypes;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ArchiveExportSummary getLinkedArchiveExportSummaryByCode(
            String normalizedBah, String bahSearchCode, String normalizedSjh, String sjhSearchCode) {
        ArchiveImageReadGuard.requireValidSelector(normalizedBah,normalizedSjh);
        // Budget estimate only. The actual export must re-read and validate every row.
        // Share the existing exact/compatible resolution and candidate ambiguity checks.
        ArchiveResolution resolution = resolveArchiveId(normalizedBah, bahSearchCode, normalizedSjh, sjhSearchCode);
        if (resolution.archiveId() == null) return null;
        ArchiveExportSummary summary = scanMapper.summarizeActiveByArchiveId(resolution.archiveId());
        if (summary == null || summary.itemCount() == 0) return null;
        requireCompleteLinks(resolution.archiveId(), normalizedBah, normalizedSjh);
        return summary;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public String archiveExportRevision(String bah, String sjh, List<Integer> selected, int expectedCount) {
        if (expectedCount <= 0 || (!selected.isEmpty() && selected.size() != expectedCount)) return null;
        String bahKey = MedicalRecordCodeUtils.toSearchTerm(bah);
        String shelfKey = MedicalRecordCodeUtils.toSearchTerm(sjh);
        Long master = null;
        if (selected.isEmpty()) {
            ArchiveImageReadGuard.requireValidSelector(bah, sjh);
            master = resolveArchiveId(bah, bahKey, sjh, shelfKey).archiveId();
            if (master != null) requireCompleteLinks(master, bah, sjh);
        }
        return scanMapper.archiveExportRevision(master, bah, bahKey, sjh, shelfKey, selected, expectedCount);
    }

    @Override
    @Cacheable(
            value = "scanLookupByBah", cacheResolver = "scanQueryCacheResolver",
            key = "#normalizedCode + ':' + #searchCode",
            sync = true
    )
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ArchiveLookupResult getImageLookupByBAH(String normalizedCode, String searchCode) {
        return performLookup(
                normalizedCode,
                searchCode,
                "",
                "",
                () -> scanMapper.findBAH(normalizedCode, searchCode)
        );
    }

    @Override
    @Cacheable(
            value = "scanLookupByCode", cacheResolver = "scanQueryCacheResolver",
            key = "#normalizedBah + ':' + #bahSearchCode + ':' + #normalizedSjh + ':' + #sjhSearchCode",
            sync = true
    )
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ArchiveLookupResult getImageLookupByCode(
            String normalizedBah,
            String bahSearchCode,
            String normalizedSjh,
            String sjhSearchCode
    ) {
        return performLookup(
                normalizedBah,
                bahSearchCode,
                normalizedSjh,
                sjhSearchCode,
                () -> scanMapper.findByCode(
                        normalizedBah,
                        bahSearchCode,
                        normalizedSjh,
                        sjhSearchCode
                )
        );
    }

    @Override
    @Cacheable(value = "scanByBah", cacheResolver = "scanQueryCacheResolver", key = "#normalizedCode + ':' + #searchCode", sync = true)
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Scan> getImageListByBAH(String normalizedCode, String searchCode) {
        return performLookup(
                normalizedCode,
                searchCode,
                "",
                "",
                () -> scanMapper.findBAH(normalizedCode, searchCode)
        ).scans();
    }

    @Override
    @Cacheable(
            value = "scanByCode", cacheResolver = "scanQueryCacheResolver",
            key = "#normalizedBah + ':' + #bahSearchCode + ':' + #normalizedSjh + ':' + #sjhSearchCode",
            sync = true
    )
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Scan> getImageListByCode(
            String normalizedBah,
            String bahSearchCode,
            String normalizedSjh,
            String sjhSearchCode
    ) {
        return getFreshImageListByCode(normalizedBah, bahSearchCode, normalizedSjh, sjhSearchCode);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Scan> getFreshImageListByCode(String normalizedBah, String bahSearchCode,
                                             String normalizedSjh, String sjhSearchCode) {
        return performLookup(
                normalizedBah,
                bahSearchCode,
                normalizedSjh,
                sjhSearchCode,
                () -> scanMapper.findByCode(
                        normalizedBah,
                        bahSearchCode,
                        normalizedSjh,
                        sjhSearchCode
                )
        ).scans();
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Scan> getFreshExportImagesByCode(String normalizedBah, String bahSearchCode,
                                                String normalizedSjh, String sjhSearchCode, int maxItems) {
        ArchiveImageReadGuard.requireValidSelector(normalizedBah, normalizedSjh);
        ArchiveImageReadGuard.requireExportBudget(0, maxItems);
        long probe = maxItems == 0 ? 0L : maxItems + 1L;
        return performLookup(normalizedBah, bahSearchCode, normalizedSjh, sjhSearchCode,
                id -> checkedExportRows(scanMapper.findExportByArchiveId(id, probe), maxItems),
                () -> checkedExportRows(scanMapper.findExportByCode(normalizedBah, bahSearchCode,
                        normalizedSjh, sjhSearchCode, probe), maxItems)).scans();
    }

    private List<Scan> checkedExportRows(List<Scan> rows, int maxItems) {
        if (rows == null) throw new BusinessException(409, "影像查询结果异常，请重新核实");
        ArchiveImageReadGuard.requireExportBudget(rows.size(), maxItems);
        return rows;
    }

    @Override
    public List<PathDO> getImagePathList(List<String> ids) {
        return scanMapper.getImagePathList(ids);
    }

    @Override
    public List<Scan> findActiveByIds(List<Integer> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return scanMapper.findActiveByIds(ids);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int updateImageType(Integer id, Integer type) {
        return imageTypes.manual(id,type);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Scan create(Scan scan) {
        medicalAccess.requireCurrentWrite("record:edit");
        normalizeStoredCodes(scan);
        ArchiveImportClaimCheck.validateManual(scanMapper, scan.getBah(), scan.getSjh());
        int inserted = scanMapper.insert(scan);
        if (inserted == 0) return null;
        // archive_id 由数据库触发器解析，重新读取以返回数据库最终状态。
        Scan saved = inserted == 1 && scan.getId() != null ? scanMapper.findById(scan.getId()) : null;
        if (saved == null || !scan.getId().equals(saved.getId())) {
            throw new BusinessException(409, "新增扫描记录回读不一致，已取消保存");
        }
        ScanQueryCacheInvalidation.afterCommit(cacheManager);
        return saved;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean softDeleteById(Integer id) {
        medicalAccess.requireCurrentWrite("record:edit");
        boolean deleted = scanMapper.softDeleteById(id) > 0;
        if (deleted) ScanQueryCacheInvalidation.afterCommit(cacheManager);
        return deleted;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Scan update(Scan scan) {
        medicalAccess.requireCurrentWrite("record:edit");
        normalizeStoredCodes(scan);
        if (scan.getBtype()!=null) imageTypes.manual(scan.getId(),scan.getBtype());
        ScanEdit edit = prepareEdit(scan);
        int updated = scanMapper.update(edit.patch());
        if (updated == 0 && scan.getBtype() == null) return null;
        // 改类及审计已加入本事务，后续写入未确认时必须一并回滚。
        if (updated != 1) throw new BusinessException(409, "扫描记录更新未确认");
        Scan stored = scanMapper.findById(scan.getId());
        if (stored == null || stored.getId() == null || !stored.getId().equals(scan.getId())
                || (scan.getBtype() != null && !scan.getBtype().equals(stored.getBtype()))) {
            throw new BusinessException(409, "扫描记录回读不一致");
        }
        if (edit.clearHighShelf()) {
            if (stored.getArchiveId() != null || stored.getSjh() != null) {
                throw new BusinessException(409, "上架号清空结果不一致，已取消保存");
            }
        } else {
            ArchiveImportClaimCheck.requirePreservedOwner(edit.owner(), stored.getArchiveId());
        }
        ScanQueryCacheInvalidation.afterCommit(cacheManager);
        return stored;
    }

    @Override
    public List<Scan> findAll(int limit) {
        return scanMapper.findAll(normalizeLegacyLimit(limit));
    }

    @Override
    public CursorPageResult<Scan> findAfterId(Integer afterId, int size) {
        PaginationUtils.validatePageParams(1, size);
        int safeAfterId = checkedCursor(afterId);
        List<Scan> fetched = scanMapper.findAfterId(safeAfterId, size + 1);
        boolean hasMore = fetched.size() > size;
        List<Scan> page = hasMore ? List.copyOf(fetched.subList(0, size)) : fetched;
        Long nextCursorId = hasMore && !page.isEmpty()
                ? page.get(page.size() - 1).getId().longValue()
                : null;
        return CursorPageResult.of(page, nextCursorId, hasMore, size);
    }

    @Override
    public CursorPageResult<Scan> findByConditionAfterId(ScanRequest request, Integer afterId, int size) {
        ScanRequest prepared = prepareCursorRequest(request);
        if (hasText(prepared.getFilename()) || hasText(prepared.getFolder())
                || hasText(prepared.getUploadDate()) || prepared.getPages() != null) {
            throw new BusinessException(400, "精确游标不支持这些条件，请使用兼容检索模式");
        }
        return filteredCursor(prepared, afterId, size, false);
    }

    @Override
    public CursorPageResult<Scan> findLegacyConditionAfterId(ScanRequest request, Integer afterId, int size) {
        return filteredCursor(prepareCursorRequest(request), afterId, size, true);
    }

    private static int checkedCursor(Integer afterId) {
        if (afterId != null && afterId < 0) throw new BusinessException(400, "扫描游标不能为负数");
        return afterId == null ? 0 : afterId;
    }

    private ScanRequest prepareCursorRequest(ScanRequest request) {
        // 在去除前导零之前限制原始输入，避免超长条件被缩短或变成空筛选。
        if (request != null) {
            for (String value : new String[]{request.getBah(), request.getSjh(), request.getBrxh(), request.getOpenerNo()}) {
                if (value != null && value.length() > 64) throw new BusinessException(400, "筛选条件不能超过64个字符");
            }
        }
        return prepareSearchRequest(request);
    }

    private boolean hasText(String value) { return value != null && !value.isEmpty(); }

    private CursorPageResult<Scan> filteredCursor(ScanRequest prepared, Integer afterId, int size, boolean legacy) {
        PaginationUtils.validatePageParams(1, size);
        if (legacy && ((prepared.getFilename() != null && prepared.getFilename().length() > 255)
                || (prepared.getFolder() != null && prepared.getFolder().length() > 255)
                || (prepared.getUploadDate() != null && prepared.getUploadDate().length() > 32))) {
            throw new BusinessException(400, "兼容筛选条件长度超限");
        }
        int cursor = checkedCursor(afterId);
        List<Scan> fetched = legacy ? scanMapper.findLegacyConditionAfterId(prepared, cursor, size + 1)
                : scanMapper.findByConditionAfterId(prepared, cursor, size + 1);
        boolean more = fetched.size() > size;
        List<Scan> page = more ? List.copyOf(fetched.subList(0, size)) : fetched;
        return CursorPageResult.of(page, more && !page.isEmpty() ? page.getLast().getId().longValue() : null, more, size);
    }

    @Override
    @Cacheable(value = "scanById", cacheResolver = "scanQueryCacheResolver", key = "#id", sync = true)
    public Scan findById(Integer id) {
        return scanMapper.findById(id);
    }

    @Override
    public List<Scan> findByBah(String bah) {
        return requireCompleteLegacyLookup(scanMapper.findByBah(
                MedicalRecordCodeUtils.normalizeOrEmpty(bah),
                MedicalRecordCodeUtils.toSearchTerm(bah), MAX_LEGACY_QUERY_LIMIT + 1
        ));
    }

    @Override
    public List<Scan> findByBrxh(String brxh) {
        return requireCompleteLegacyLookup(scanMapper.findByBrxh(brxh, MAX_LEGACY_QUERY_LIMIT + 1));
    }

    private List<Scan> requireCompleteLegacyLookup(List<Scan> rows) {
        if (rows.size() > MAX_LEGACY_QUERY_LIMIT) {
            throw new BusinessException(413, "扫描记录超过旧接口查询上限，请缩小范围或使用分页查询");
        }
        return rows;
    }

    @Override
    public List<Scan> findAllWithPagination(int page, int size) {
        PaginationUtils.validatePageParams(page, size);
        int offset = PaginationUtils.calculateOffset(page, size);
        return scanMapper.findAllWithPagination(offset, size);
    }

    @Override
    public List<Scan> findByCondition(ScanRequest request, int limit) {
        ScanRequest prepared = prepareSearchRequest(request);
        return scanMapper.findByCondition(prepared, normalizeLegacyLimit(limit));
    }

    @Override
    public List<Scan> findByConditionWithPagination(ScanRequest request, int page, int size) {
        PaginationUtils.validatePageParams(page, size);
        ScanRequest prepared = prepareSearchRequest(request);
        int offset = PaginationUtils.calculateOffset(page, size);
        return scanMapper.findByConditionWithPagination(prepared, offset, size);
    }

    @Override
    public long countByCondition(ScanRequest request) {
        return scanMapper.countByCondition(prepareSearchRequest(request));
    }

    private void requireCompleteLinks(long archiveId, String bah, String sjh) {
        boolean shelf = sjh != null && !sjh.isBlank();
        String code = MedicalRecordCodeUtils.toSearchTerm(shelf ? sjh : bah);
        ArchiveImageReadGuard.requireCompleteLinks(scanMapper.hasOutsideActiveScan(archiveId, shelf, code));
    }

    private ArchiveLookupResult performLookup(
            String normalizedBah,
            String bahSearchCode,
            String normalizedSjh,
            String sjhSearchCode,
            Supplier<List<Scan>> legacyQuery
    ) {
        return performLookup(normalizedBah, bahSearchCode, normalizedSjh, sjhSearchCode,
                scanMapper::findActiveByArchiveId, legacyQuery);
    }

    private ArchiveLookupResult performLookup(
            String normalizedBah, String bahSearchCode, String normalizedSjh, String sjhSearchCode,
            Function<Long, List<Scan>> linkedQuery, Supplier<List<Scan>> legacyQuery
    ) {
        ArchiveResolution resolution = resolveArchiveId(
                normalizedBah,
                bahSearchCode,
                normalizedSjh,
                sjhSearchCode
        );

        if (resolution.archiveId() != null) {
            List<Scan> linkedScans = safeList(linkedQuery.apply(resolution.archiveId()));
            if (!linkedScans.isEmpty()) {
                if (linkedScans.stream().anyMatch(scan -> scan == null || !resolution.archiveId().equals(scan.getArchiveId()))) {
                    throw new BusinessException(409, "影像关联与主档不一致，请联系管理员");
                }
                ArchiveImageReadGuard.requireMatchingImages(linkedScans,normalizedBah,normalizedSjh);
                requireCompleteLinks(resolution.archiveId(), normalizedBah, normalizedSjh);
                return ArchiveLookupResult.fastPath(
                        linkedScans,
                        resolution.strategy(),
                        resolution.archiveId()
                );
            }
        }

        ArchiveLookupResult.FallbackReason fallbackReason = resolution.archiveId() == null
                ? ARCHIVE_NOT_FOUND
                : ARCHIVE_HAS_NO_LINKED_SCANS;
        List<Scan> fallbackScans = safeList(legacyQuery.get());
        if (fallbackScans.stream().anyMatch(java.util.Objects::isNull)) {
            throw new BusinessException(409, "影像查询结果不完整，请重新核实");
        }
        boolean belongsToOtherArchive = resolution.archiveId() != null && fallbackScans.stream()
                .anyMatch(scan -> scan.getArchiveId() != null && !resolution.archiveId().equals(scan.getArchiveId()));
        boolean ambiguousUnlinkedBah = fallbackScans.stream().filter(scan -> scan.getArchiveId() == null)
                .map(Scan::getBah).filter(java.util.Objects::nonNull).map(String::trim).distinct().limit(2).count() > 1;
        if (belongsToOtherArchive || ambiguousUnlinkedBah
                || fallbackScans.stream().map(Scan::getArchiveId).filter(java.util.Objects::nonNull).distinct().limit(2).count() > 1
                || fallbackScans.stream().map(Scan::getSjh).filter(java.util.Objects::nonNull)
                .map(String::trim).filter(code -> !code.isEmpty()).distinct().limit(2).count() > 1) {
            throw new BusinessException(409, "编号匹配存在歧义，请使用准确上架号并联系管理员");
        }
        if (fallbackScans.isEmpty()) {
            return ArchiveLookupResult.notFound(fallbackReason, resolution.archiveId());
        }
        ArchiveImageReadGuard.requireMatchingImages(fallbackScans,normalizedBah,normalizedSjh);
        return ArchiveLookupResult.fallback(fallbackScans, fallbackReason, resolution.archiveId());
    }

    private ArchiveResolution resolveArchiveId(
            String normalizedBah,
            String bahSearchCode,
            String normalizedSjh,
            String sjhSearchCode
    ) {
        Long archiveId = scanMapper.resolveArchiveId(normalizedBah, normalizedSjh);
        // Exact raw-code resolution must not bypass the existing normalized-key ambiguity check.
        if (scanMapper.countArchiveCandidates(bahSearchCode, sjhSearchCode) > 1) {
            throw new BusinessException(409, "编号匹配存在歧义，请使用准确上架号并联系管理员");
        }
        if (archiveId != null) {
            return new ArchiveResolution(archiveId, ARCHIVE_ID_EXACT);
        }

        if (normalizedSjh != null && !normalizedSjh.isBlank()) {
            if (sjhSearchCode != null && !sjhSearchCode.isBlank()) {
                Long compatibleArchiveId = scanMapper.resolveArchiveIdBySearchCode("", sjhSearchCode);
                return compatibleArchiveId == null
                        ? ArchiveResolution.unresolved()
                        : new ArchiveResolution(compatibleArchiveId, ARCHIVE_ID_COMPAT);
            }
            return ArchiveResolution.unresolved();
        }

        if (normalizedBah != null
                && !normalizedBah.isBlank()
                && !MedicalRecordCodeUtils.requiresSjhForBah(normalizedBah)) {
            Long compatibleArchiveId = scanMapper.resolveArchiveIdBySearchCode(bahSearchCode, "");
            return compatibleArchiveId == null
                    ? ArchiveResolution.unresolved()
                    : new ArchiveResolution(compatibleArchiveId, ARCHIVE_ID_COMPAT);
        }

        return ArchiveResolution.unresolved();
    }

    private List<Scan> safeList(List<Scan> scans) {
        return scans == null ? List.of() : scans;
    }

    private int normalizeLegacyLimit(int limit) {
        if (limit < 1) {
            return 1;
        }
        return Math.min(limit, MAX_LEGACY_QUERY_LIMIT);
    }

    private record ScanEdit(Scan patch, Long owner, boolean clearHighShelf) {}

    private ScanEdit prepareEdit(Scan scan) {
        if (scan.getBah() == null && scan.getSjh() == null) return new ScanEdit(scan, null, false);
        Scan stored = scanMapper.lockCodes(scan.getId());
        if (stored == null) return new ScanEdit(scan, null, false);
        Scan patch = new Scan();
        org.springframework.beans.BeanUtils.copyProperties(scan, patch);
        // null 表示省略，空串仍可显式清除已有编号。
        if (MedicalRecordCodeUtils.normalizeOrEmpty(stored.getBah()).equals(scan.getBah())) patch.setBah(null);
        if (MedicalRecordCodeUtils.normalizeOrEmpty(stored.getSjh()).equals(scan.getSjh())) patch.setSjh(null);
        // Existing API: explicitly clearing only SJH on a high BAH must detach,
        // never resolve a different stay. An omitted SJH does not request this.
        if (patch.getBah() == null && "".equals(patch.getSjh())
                && MedicalRecordCodeUtils.requiresSjhForBah(stored.getBah())) {
            ArchiveImportClaimCheck.lockManual(scanMapper);
            return new ScanEdit(patch, stored.getArchiveId(), true);
        }
        if (patch.getBah() != null || patch.getSjh() != null) {
            ArchiveImportClaimCheck.validateManual(scanMapper,
                    patch.getBah() == null ? stored.getBah() : patch.getBah(),
                    patch.getSjh() == null ? stored.getSjh() : patch.getSjh());
        }
        return new ScanEdit(patch, stored.getArchiveId(), false);
    }

    private void normalizeStoredCodes(Scan scan) {
        if (scan == null) {
            return;
        }
        if (scan.getBah() != null) {
            scan.setBah(MedicalRecordCodeUtils.normalizeOrEmpty(scan.getBah()));
        }
        if (scan.getSjh() != null) {
            scan.setSjh(MedicalRecordCodeUtils.normalizeOrEmpty(scan.getSjh()));
        }
    }

    private ScanRequest prepareSearchRequest(ScanRequest request) {
        ScanRequest prepared = request == null ? new ScanRequest() : request;
        if (prepared.getBah() != null) {
            prepared.setBah(MedicalRecordCodeUtils.toSearchTerm(prepared.getBah()));
        }
        if (prepared.getSjh() != null) {
            prepared.setSjh(MedicalRecordCodeUtils.toSearchTerm(prepared.getSjh()));
        }
        return prepared;
    }

    private record ArchiveResolution(
            Long archiveId,
            ArchiveLookupResult.Strategy strategy
    ) {
        private static ArchiveResolution unresolved() {
            return new ArchiveResolution(null, null);
        }
    }
}
