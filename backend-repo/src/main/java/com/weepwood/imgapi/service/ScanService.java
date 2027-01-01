package com.weepwood.imgapi.service;

import com.weepwood.imgapi.dto.req.ScanRequest;
import com.weepwood.imgapi.dto.resp.ArchiveLookupResult;
import com.weepwood.imgapi.dto.resp.ArchiveExportSummary;
import com.weepwood.imgapi.dto.resp.CursorPageResult;
import com.weepwood.imgapi.entity.PathDO;
import com.weepwood.imgapi.entity.Scan;

import java.util.List;

public interface ScanService {
    /** Returns null when the existing full lookup/ambiguity validation must be used. */
    ArchiveExportSummary getLinkedArchiveExportSummaryByCode(
            String normalizedBah, String bahSearchCode, String normalizedSjh, String sjhSearchCode);

    /** Opaque creation/delivery check. A missing revision is never a valid match. */
    String archiveExportRevision(String bah, String sjh, List<Integer> selected, int expectedCount);

    ArchiveLookupResult getImageLookupByBAH(String normalizedCode, String searchCode);

    ArchiveLookupResult getImageLookupByCode(
            String normalizedBah,
            String bahSearchCode,
            String normalizedSjh,
            String sjhSearchCode
    );

    List<Scan> getImageListByBAH(String normalizedCode, String searchCode);

    List<Scan> getImageListByCode(
            String normalizedBah,
            String bahSearchCode,
            String normalizedSjh,
            String sjhSearchCode
    );

    /** Security-sensitive consumers must not authorize from a stale lookup cache. */
    List<Scan> getFreshImageListByCode(String normalizedBah, String bahSearchCode,
                                      String normalizedSjh, String sjhSearchCode);

    /** Uncached export projection only. Never returns a truncated result. */
    List<Scan> getFreshExportImagesByCode(String normalizedBah, String bahSearchCode,
                                         String normalizedSjh, String sjhSearchCode, int maxItems);

    List<PathDO> getImagePathList(List<String> ids);

    List<Scan> findActiveByIds(List<Integer> ids);

    int updateImageType(Integer id, Integer type);

    Scan create(Scan scan);

    boolean softDeleteById(Integer id);

    Scan update(Scan scan);

    List<Scan> findAll(int limit);

    CursorPageResult<Scan> findByConditionAfterId(ScanRequest request, Integer afterId, int size);

    CursorPageResult<Scan> findLegacyConditionAfterId(ScanRequest request, Integer afterId, int size);

    CursorPageResult<Scan> findAfterId(Integer afterId, int size);

    Scan findById(Integer id);

    List<Scan> findByBah(String bah);

    List<Scan> findByBrxh(String brxh);

    List<Scan> findAllWithPagination(int page, int size);

    List<Scan> findByCondition(ScanRequest request, int limit);

    List<Scan> findByConditionWithPagination(ScanRequest request, int page, int size);

    long countByCondition(ScanRequest request);
}
