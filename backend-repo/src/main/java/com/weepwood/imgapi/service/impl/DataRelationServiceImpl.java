package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.repository.DataRelationRepository;
import com.weepwood.imgapi.service.DataRelationService;
import com.weepwood.imgapi.utils.ArchiveCompatibilitySemantics;
import com.weepwood.imgapi.utils.EncounterReadIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class DataRelationServiceImpl implements DataRelationService {

    private static final int MAX_SEARCH_RESULTS = 50;

    private final DataRelationRepository repository;

    public DataRelationServiceImpl(DataRelationRepository repository) {
        this.repository = repository;
    }

    @Override
    public Map<String, Object> getOverview() {
        List<Map<String, Object>> relations = new ArrayList<>();
        relations.add(estimatedArchiveCoverage(
                "mr_statistics",
                "统计记录",
                "mr_statistics.archive_id → mr_archive.id"
        ));
        relations.add(estimatedScanCoverage());
        relations.add(estimatedArchiveCoverage(
                "mr_archive_box_record",
                "装箱记录",
                "mr_archive_box_record.archive_id → mr_archive.id"
        ));
        relations.add(patientCoverage());

        long linkedTotal = 0;
        long relationTotal = 0;
        for (Map<String, Object> relation : relations) {
            if (!Boolean.TRUE.equals(relation.get("coverageIncluded"))) {
                continue;
            }
            linkedTotal += number(relation.get("linkedCount"));
            relationTotal += number(relation.get("totalCount"));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("generatedAt", Instant.now().toString());
        result.put("archiveCount", repository.countTable("mr_archive"));
        result.put("healthScore", relationTotal == 0 ? null : percentage(linkedTotal, relationTotal));
        result.put("healthScoreScope", "仅估算 archive_id 非空率，未核实孤立或冲突，未知项不计入");
        result.put("relations", relations);
        var run = repository.latestQualityRun();
        result.put("latestQualityRun", run);
        result.put("relationChecks", run != null && run.get("id") instanceof Number id
                ? repository.relationChecks(id.longValue()) : List.of());
        result.put("notes", List.of(
                "mr_scan 覆盖率来自 PostgreSQL 统计信息，页面打开时不会全表扫描三千万级数据",
                "患者关联键非空率单独估算，不计入综合分，不能证明住院归属正确",
                "所有概览计数为统计估算，精确关联完整性以分批检查和外键验收为准"
        ));
        return result;
    }

    @Override
    public List<Map<String, Object>> searchArchives(String type, String value, int limit) {
        String searchType = DataRelationComparisonUtils.normalizeSearchType(type);
        String searchValue = DataRelationComparisonUtils.normalizeText(value);
        if (searchValue == null) {
            throw new BusinessException(400, "查询值不能为空");
        }
        int safeLimit = Math.max(1, Math.min(limit, MAX_SEARCH_RESULTS));

        return switch (searchType) {
            case "ARCHIVE_ID" -> repository.searchByArchiveId(parseArchiveId(searchValue));
            case "BAH" -> repository.searchByCode("bah", searchValue, safeLimit);
            case "SJH" -> repository.searchByCode("sjh", searchValue, safeLimit);
            default -> throw new BusinessException(400, "查询类型仅支持 ARCHIVE_ID、BAH 或 SJH");
        };
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(readOnly=true,timeout=5)
    public List<Map<String,Object>> reconcileShelves(long from,long to) {
        if(from<=0 || to<from || to-from>=50)
            throw new BusinessException(400,"上架号区间必须为正整数且最多50个编号");
        return repository.reconcileShelves(from,to);
    }

    @Override
    public ScanPage activeScanPage(long archiveId,Integer afterPage,Integer afterId,int limit) {
        if(archiveId<=0 || limit<1 || limit>100 || (afterId!=null && afterId<=0) || (afterPage!=null && afterId==null))
            throw new BusinessException(400,"无效影像分页参数");
        var page = repository.activeScanPage(archiveId, afterPage, afterId, limit);
        var next = page.nextCursor();
        var rows = page.rows().stream().map(DataRelationServiceImpl::scanResponse).toList();
        return new ScanPage(page.archiveId(), rows, next == null ? null : new ScanCursor(next.pages(), next.id()));
    }

    // Preserve nullable page numbers while keeping storage and identity columns out of this API.
    private static Map<String, Object> scanResponse(Map<String, Object> row) {
        var response = new LinkedHashMap<String, Object>();
        for (String key : List.of("id", "archiveId", "pages", "btype", "uploadFlag", "migrationStatus")) {
            response.put(key, row.get(key));
        }
        return response;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 5)
    public Map<String, Object> getArchiveRelation(long archiveId) {
        Instant observedAt = Instant.now();
        int limit = DataRelationRepository.DETAIL_SAMPLE_LIMIT;
        Map<String, Object> archive = repository.findArchive(archiveId);
        if (archive == null) {
            throw new BusinessException(404, "病案主档不存在");
        }

        String bah = DataRelationComparisonUtils.normalizeText(archive.get("bah"));
        String sjh = DataRelationComparisonUtils.normalizeText(archive.get("sjh"));
        List<String> warnings = new ArrayList<>();
        var master = identityOf(archive);
        boolean unique = master != null && "UNIQUE_MATCH".equals(archive.get("resolutionState"));
        if (!unique) warnings.add("主档编号未能唯一确认，关联记录仅供复核");
        var statisticsRows = repository.relatedStatistics(archiveId, bah, sjh);
        var statistics = reviewedSamples(statisticsRows, archiveId, master, unique, "统计", warnings);
        List<Map<String, Object>> patientRows = repository.patientRelationRows(archiveId);
        List<Map<String, Object>> linkedPatients = patientRows.stream()
                .filter(row -> "ARCHIVE_ID".equals(row.get("relationMode"))).toList();
        List<Map<String, Object>> candidates = patientRows.stream()
                .filter(row -> row.get("archiveId") == null
                        && ("LEGACY_BAH_EXACT".equals(row.get("relationMode"))
                            || "LEGACY_BAH_FORMAT".equals(row.get("relationMode")))).toList();
        boolean patientSampleTruncated = candidates.size() > limit;
        List<Map<String, Object>> patients = candidates.stream().limit(limit).map(row -> {
            Map<String, Object> candidate = new LinkedHashMap<>();
            for (String key : List.of("id", "bah", "sjh", "relationMode")) candidate.put(key, row.get(key));
            return candidate;
        }).toList();
        Map<String, Object> patientRelation = new LinkedHashMap<>();
        boolean validLinkedPatient = linkedPatients.size() == 1
                && Long.toString(archiveId).equals(linkedPatients.getFirst().get("archiveId"));
        patientRelation.put("state", linkedPatients.isEmpty() ? "UNLINKED" : validLinkedPatient ? "LINKED" : "CONFLICT");
        boolean matches = unique && validLinkedPatient && Boolean.TRUE.equals(linkedPatients.getFirst().get("identityMatch"))
                && EncounterReadIdentity.same(master,
                    EncounterReadIdentity.read((String) linkedPatients.getFirst().get("bah"),
                                               (String) linkedPatients.getFirst().get("sjh")));
        patientRelation.put("identityState", linkedPatients.isEmpty() ? "UNLINKED" : matches ? "MATCH" : "REVIEW_REQUIRED");
        patientRelation.put("patient", matches ? linkedPatients.getFirst() : null);
        patientRelation.put("candidateTruncated", patientSampleTruncated);
        var boxRows = repository.relatedBoxes(archiveId, bah, sjh);
        var boxes = reviewedSamples(boxRows, archiveId, master, unique, "装箱", warnings);
        Map<String, Object> rawScanSummary = repository.scanSummary(archiveId, bah, sjh);
        Map<String, Object> scanSummary = normalizeScanSummary(rawScanSummary);
        var scanRows = repository.scanSamples(archiveId);
        var scanSamples = reviewedSamples(scanRows, archiveId, master, unique, "扫描", warnings);
        Map<String, Object> migrationSummary = repository.migrationSummary(archiveId);
        List<Map<String, Object>> comparisons = buildComparisons(
                archive,
                statistics,
                boxes,
                scanSamples,
                scanSummary
        );

        warnings.add("未关联患者记录仅为同病案号（BAH）有限样本，不能确认本次住院，不参与主档字段对比");
        if ("CONFLICT".equals(patientRelation.get("state"))) {
            warnings.add("患者外键关联存在冲突，未选取任何患者作为本次住院记录");
        }
        if (validLinkedPatient && !matches) warnings.add("患者外键已关联，但编号未能唯一确认，请复核");
        if (statisticsRows.size() > limit) warnings.add("统计样本已截断，仅显示前" + limit + "条");
        if (boxRows.size() > limit) warnings.add("装箱样本已截断，仅显示前" + limit + "条");
        if (scanRows.size() > limit) warnings.add("扫描样本已截断，仅显示前" + limit + "条");
        if (patientSampleTruncated) warnings.add("未关联患者样本达到50条上限，不能据此判断全部候选");
        warnings.add("未关联扫描候选仅检查最近100万ID窗口；样本为0不能证明全库没有未关联记录");
        if (number(scanSummary.get("unlinkedCandidateCount")) > 0) {
            warnings.add("发现未关联扫描候选，仅按单项编号匹配，须复核另一编号及历史归属");
        }
        if (number(scanSummary.get("duplicatePageCount")) > 0) {
            warnings.add("有效扫描行中有空页值或同页多行，不能据此认定重复影像");
        }
        if (hasLegacyRows(statistics)) {
            warnings.add("存在尚未写入 archive_id、仅通过编号兼容匹配的统计记录");
        }
        if (hasLegacyRows(boxes)) {
            warnings.add("存在尚未写入 archive_id、仅通过编号兼容匹配的装箱记录");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("observedAt", observedAt);
        result.put("sampleTruncated", Map.of("statistics", statisticsRows.size() > limit,
                "boxes", boxRows.size() > limit, "scanSamples", scanRows.size() > limit,
                "patients", patientSampleTruncated));
        var detailArchive = new LinkedHashMap<>(archive);
        if (master == null) detailArchive.put("resolutionState", "REVIEW_REQUIRED");
        result.put("archive", detailArchive);
        result.put("attributeSemantics", ArchiveCompatibilitySemantics.DETAIL);
        result.put("statistics", statistics);
        result.put("patients", patients);
        result.put("patientRelation", patientRelation);
        result.put("boxes", boxes);
        result.put("scanSummary", scanSummary);
        result.put("scanSamples", scanSamples);
        result.put("migrationSummary", migrationSummary);
        result.put("comparisons", comparisons);
        result.put("warnings", warnings);
        result.put("readOnly", true);
        return result;
    }

    private static EncounterReadIdentity.Identity identityOf(Map<String, Object> row) {
        return EncounterReadIdentity.read((String) row.get("bah"), (String) row.get("sjh"));
    }

    private static List<Map<String, Object>> reviewedSamples(List<Map<String, Object>> rows, long archiveId,
            EncounterReadIdentity.Identity master, boolean unique, String label, List<String> warnings) {
        List<Map<String, Object>> samples = new ArrayList<>();
        int conflicts = 0;
        int pending = 0;
        for (var row : rows) {
            if (samples.size() == DataRelationRepository.DETAIL_SAMPLE_LIMIT) break;
            var sample = new LinkedHashMap<>(row);
            var source = identityOf(row);
            Object linked = row.get("archiveId");
            String state;
            if (linked != null && !Long.toString(archiveId).equals(linked.toString())) {
                throw new BusinessException(409, "关联样本主档不一致，请重新查询");
            }
            if (source != null && master != null && !EncounterReadIdentity.same(master, source)) {
                state = "CODE_CONFLICT";
                conflicts++;
            } else if (!unique || source == null) {
                state = "REVIEW_REQUIRED";
                pending++;
            } else {
                state = linked == null ? "UNLINKED_CANDIDATE" : "MATCH";
            }
            if (!"MATCH".equals(state)) {
                sample.keySet().removeAll(List.of("patientName", "patientId", "department", "dischargeDate",
                        "remark", "filename", "boxNo", "expectedBoxNo"));
            }
            sample.put("identityState", state);
            samples.add(sample);
        }
        if (conflicts > 0) warnings.add(label + "样本中有 " + conflicts + " 条编号冲突");
        if (pending > 0) warnings.add(label + "样本中有 " + pending + " 条编号待核实");
        return samples;
    }

    private Map<String, Object> estimatedArchiveCoverage(String tableName, String label, String relation) {
        Map<String, Object> counts = repository.archiveCoverage(tableName);
        long total = number(counts.get("total_count"));
        long linked = number(counts.get("linked_count"));
        Map<String,Object> result = relationOverview(tableName, label, relation, total, linked, true, "POSTGRES_STATISTICS", true);
        result.put("analyzedAt", counts.get("analyzed_at"));
        if (!Boolean.TRUE.equals(counts.get("statistics_available"))) markUnavailable(result);
        return result;
    }

    private Map<String, Object> estimatedScanCoverage() {
        List<Map<String, Object>> rows = repository.estimatedScanCoverage();
        long total = rows.isEmpty() ? 0 : number(rows.getFirst().get("estimated_total"));
        double nullFraction = rows.isEmpty() ? 0 : decimal(rows.getFirst().get("null_fraction"));
        long missing = Math.max(0, Math.round(total * nullFraction));
        long linked = Math.max(0, total - missing);
        Map<String, Object> overview = relationOverview(
                "mr_scan",
                "扫描记录",
                "mr_scan.archive_id → mr_archive.id",
                total,
                linked,
                true,
                "POSTGRES_STATISTICS",
                true
        );
        overview.put("analyzedAt", rows.isEmpty() ? null : rows.getFirst().get("analyzed_at"));
        if (rows.isEmpty() || !Boolean.TRUE.equals(rows.getFirst().get("statistics_available"))) {
            markUnavailable(overview);
        }
        overview.put("estimatedMissingCount", overview.get("missingCount"));
        overview.put("totalBytes", rows.isEmpty() ? 0 : number(rows.getFirst().get("total_bytes")));
        return overview;
    }

    private void markUnavailable(Map<String,Object> relation) {
        relation.put("coverageIncluded", false);relation.put("status", "UNKNOWN");relation.put("source", "STATISTICS_UNAVAILABLE");
        for (String key : List.of("coverage","totalCount","linkedCount","missingCount")) relation.put(key,null);
    }

    private Map<String, Object> patientCoverage() {
        var stats = repository.archiveCoverage("mr_patient");
        // Metadata only. Preserve the original score denominator and never certify patient identity.
        long estimated = number(stats.get("total_count"));
        long linked = number(stats.get("linked_count"));
        if (Boolean.TRUE.equals(stats.get("statistics_available")) && stats.get("analyzed_at") != null
                && estimated > 0 && stats.get("linked_count") instanceof Number && linked >= 0 && linked <= estimated) {
            var result = relationOverview("mr_patient", "患者记录", "mr_patient.archive_id → mr_archive.id",
                    estimated, linked, true, "PATIENT_ARCHIVE_ESTIMATE", false);
            result.put("analyzedAt", stats.get("analyzed_at"));
            result.put("status", "UNKNOWN");
            return result;
        }
        Long estimatedTotal = repository.countTable("mr_patient");
        long total = estimatedTotal == null ? 0 : estimatedTotal;
        Map<String, Object> result = relationOverview(
                "mr_patient",
                "患者记录",
                "mr_patient.archive_id → mr_archive.id（覆盖率待核实）",
                total,
                0,
                false,
                "PATIENT_LINK_NOT_MEASURED",
                false
        );
        result.put("estimated", true);
        result.put("totalCount", estimatedTotal);
        result.put("status", "UNKNOWN");
        result.put("linkedCount", null);
        result.put("missingCount", null);
        result.put("coverage", null);
        return result;
    }

    private Map<String, Object> relationOverview(
            String tableName,
            String label,
            String relation,
            long total,
            long linked,
            boolean estimated,
            String source,
            boolean coverageIncluded
    ) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tableName", tableName);
        result.put("label", label);
        result.put("relation", relation);
        result.put("totalCount", total);
        result.put("linkedCount", linked);
        result.put("missingCount", Math.max(0, total - linked));
        result.put("coverage", total > 0 ? percentage(linked, total) : null);
        result.put("estimated", estimated);
        result.put("source", source);
        result.put("coverageIncluded", coverageIncluded && total > 0);
        result.put("status", total > 0 ? coverageStatus(linked, total) : "UNKNOWN");
        return result;
    }

    private Map<String, Object> normalizeScanSummary(Map<String, Object> raw) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("activeCount", number(raw.get("active_count")));
        result.put("deletedCount", number(raw.get("deleted_count")));
        result.put("distinctPageCount", number(raw.get("distinct_page_count")));
        result.put("minPage", raw.get("min_page"));
        result.put("maxPage", raw.get("max_page"));
        // Legacy clients use the whole difference, including rows with NULL pages.
        long difference = Math.max(0L, number(raw.get("active_count")) - number(raw.get("distinct_page_count")));
        result.put("duplicatePageCount", difference);
        if (raw.get("missing_page_value_count") instanceof Number missing) {
            result.put("missingPageValueCount", missing.longValue());
            result.put("repeatedPageValueExcess", difference - missing.longValue());
        }
        result.put("ossCount", number(raw.get("oss_count")));
        result.put("unlinkedCandidateCount", number(raw.get("unlinked_candidate_count")));
        return result;
    }

    private List<Map<String, Object>> buildComparisons(
            Map<String, Object> archive,
            List<Map<String, Object>> statistics,
            List<Map<String, Object>> boxes,
            List<Map<String, Object>> scans,
            Map<String, Object> scanSummary
    ) {
        List<Map<String, Object>> comparisons = new ArrayList<>();
        Map<String, Object> statisticsRow = firstOrEmpty(statistics);
        Map<String, Object> boxRow = firstOrEmpty(boxes);
        Map<String, Object> scanRow = firstOrEmpty(scans);

        comparisons.add(DataRelationComparisonUtils.compareCode("BAH", archive.get("bah"), "mr_statistics", statisticsRow.get("bah")));
        comparisons.add(DataRelationComparisonUtils.compareCode("BAH", archive.get("bah"), "mr_archive_box_record", boxRow.get("bah")));
        comparisons.add(DataRelationComparisonUtils.compareCode("BAH", archive.get("bah"), "mr_scan", scanRow.get("bah")));
        comparisons.add(DataRelationComparisonUtils.compareCode("SJH", archive.get("sjh"), "mr_statistics", statisticsRow.get("sjh")));
        comparisons.add(DataRelationComparisonUtils.compareCode("SJH", archive.get("sjh"), "mr_archive_box_record", boxRow.get("sjh")));
        comparisons.add(DataRelationComparisonUtils.compareCode("SJH", archive.get("sjh"), "mr_scan", scanRow.get("sjh")));
        comparisons.add(DataRelationComparisonUtils.compareText("患者姓名", archive.get("patientName"), "mr_statistics", statisticsRow.get("patientName")));
        comparisons.add(DataRelationComparisonUtils.compareText("科室", archive.get("department"), "mr_statistics", statisticsRow.get("department")));
        comparisons.add(DataRelationComparisonUtils.compareNumber("页数", archive.get("pageCount"), "mr_scan.activeCount", scanSummary.get("activeCount")));
        for (Map<String,Object> comparison : comparisons) {
            String field = (String) comparison.get("field");
            boolean identityField = "BAH".equals(field) || "SJH".equals(field);
            comparison.put("canonicalSource", identityField ? "MASTER_IDENTITY" : ArchiveCompatibilitySemantics.ATTRIBUTE_SOURCE);
            comparison.put("comparisonScope", "mr_scan.activeCount".equals(comparison.get("source"))
                    ? "CROSS_METRIC_REFERENCE" : "FIRST_RETURNED_SAMPLE");
        }
        return comparisons;
    }

    private long parseArchiveId(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw new BusinessException(400, "archive_id 必须是整数");
        }
    }

    private boolean hasLegacyRows(List<Map<String, Object>> rows) {
        return rows.stream().anyMatch(row -> "LEGACY_CODE".equals(row.get("relationMode")));
    }

    private Map<String, Object> firstOrEmpty(List<Map<String, Object>> rows) {
        return rows.isEmpty() ? Map.of() : rows.getFirst();
    }

    private long number(Object value) {
        return value instanceof Number number ? number.longValue() : 0;
    }

    private double decimal(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0;
    }

    private double percentage(long numerator, long denominator) {
        // Round only for display so a small number of missing keys cannot disappear.
        return 100.0 * numerator / denominator;
    }

    private String coverageStatus(long linked, long total) {
        double coverage = percentage(linked, total);
        if (coverage >= 99.9) {
            return "HEALTHY";
        }
        if (coverage >= 95) {
            return "WARNING";
        }
        return "CRITICAL";
    }
}
