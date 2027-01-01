package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.mapper.StatisticsMapper;
import com.weepwood.imgapi.dto.resp.BAHStatisticsDTO;
import com.weepwood.imgapi.dto.resp.DateStatisticsDTO;
import com.weepwood.imgapi.dto.resp.PageResult;
import com.weepwood.imgapi.dto.req.StatisticsBatchRequest;
import com.weepwood.imgapi.entity.Statistics;
import com.weepwood.imgapi.service.StatisticsService;
import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;
import com.weepwood.imgapi.utils.PaginationUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class StatisticsServiceImpl implements StatisticsService {

    private static final int MAX_EXPORT_QUERY_LIMIT = MAX_EXPORT_ROWS + 1;

    private final StatisticsMapper statisticsMapper;

    public StatisticsServiceImpl(StatisticsMapper statisticsMapper) {
        this.statisticsMapper = statisticsMapper;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<Statistics> getBatchPage(StatisticsBatchRequest filters, String sortBy, String sortOrder) {
        int page = filters.page() == null ? 1 : filters.page();
        int size = filters.size() == null ? 100 : filters.size();
        int offset = PaginationUtils.calculateOffset(page, size);
        var rows = statisticsMapper.findBatch(filters, offset, size, sortBy, sortOrder);
        long total = PaginationUtils.resolveTotal(page, size, rows.size(),
                () -> statisticsMapper.countBatch(filters, null));
        return PageResult.of(rows, total, page, size);
    }

    @Override
    public Long getBatchExportCount(StatisticsBatchRequest filters) {
        return statisticsMapper.countBatch(filters, MAX_EXPORT_QUERY_LIMIT);
    }

    @Override
    public List<Statistics> findBatchForExport(StatisticsBatchRequest filters) {
        return statisticsMapper.findBatch(filters, 0, MAX_EXPORT_QUERY_LIMIT, "date", "asc");
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<Statistics> getPageSnapshot(int page, int size, String keyword, String bah, String sjh,
                                                  String type, String startDate, String endDate, String sortBy, String sortOrder) {
        List<Statistics> rows = findWithConditionAndPagination(
                page, size, keyword, bah, sjh, type, startDate, endDate, sortBy, sortOrder);
        long total = PaginationUtils.resolveTotal(page, size, rows.size(),
                () -> getTotalCountByCondition(keyword, bah, sjh, type, startDate, endDate));
        return PageResult.of(rows, total, page, size);
    }

    @Override
    public List<Statistics> findWithConditionAndPagination(
            int page,
            int size,
            String keyword,
            String bah,
            String sjh,
            String type,
            String startDate,
            String endDate,
            String sortBy,
            String sortOrder
    ) {
        PaginationUtils.validatePageParams(page, size);
        int offset = PaginationUtils.calculateOffset(page, size);
        return statisticsMapper.findWithConditionAndPagination(
                offset,
                size,
                keyword,
                normalizeSearchCode(bah),
                normalizeSearchCode(sjh),
                type,
                startDate,
                endDate,
                sortBy,
                sortOrder
        );
    }

    @Override
    public List<Statistics> findWithConditionForExport(
            int limit,
            String keyword,
            String bah,
            String sjh,
            String type,
            String startDate,
            String endDate
    ) {
        if (limit < 1 || limit > MAX_EXPORT_QUERY_LIMIT) {
            throw new IllegalArgumentException("导出读取条数必须在1-" + MAX_EXPORT_QUERY_LIMIT + "之间");
        }
        return statisticsMapper.findWithConditionAndPagination(
                0,
                limit,
                keyword,
                normalizeSearchCode(bah),
                normalizeSearchCode(sjh),
                type,
                startDate,
                endDate,
                "date",
                "asc"
        );
    }

    @Override
    public Long getTotalCountByCondition(String keyword, String bah, String sjh, String type, String startDate, String endDate) {
        return statisticsMapper.getTotalCountByCondition(
                keyword,
                normalizeSearchCode(bah),
                normalizeSearchCode(sjh),
                type,
                startDate,
                endDate
        );
    }

    @Override
    public Long getExportCount(String keyword, String bah, String sjh, String type, String startDate, String endDate) {
        return statisticsMapper.getExportCount(
                keyword,
                normalizeSearchCode(bah),
                normalizeSearchCode(sjh),
                type,
                startDate,
                endDate, MAX_EXPORT_QUERY_LIMIT
        );
    }

    @Override
    public List<Statistics> findByBah(String bah) {
        return statisticsMapper.findByBah(
                MedicalRecordCodeUtils.normalizeOrEmpty(bah),
                MedicalRecordCodeUtils.toSearchTerm(bah)
        );
    }

    @Override
    public List<Statistics> findByDate(String date) {
        return statisticsMapper.findByDate(date);
    }

    @Override
    public List<BAHStatisticsDTO> getBAHStatistics() {
        return statisticsMapper.getBAHStatistics();
    }

    @Override
    public List<BAHStatisticsDTO> getBAHStatisticsPage(int page, int size) {
        return statisticsMapper.getBAHStatisticsPage(PaginationUtils.calculateOffset(page, size), size);
    }

    @Override
    public List<BAHStatisticsDTO> getDashboardBAHStatistics() {
        return statisticsMapper.getDashboardBAHStatistics();
    }

    @Override
    public List<DateStatisticsDTO> getDateStatistics() {
        return statisticsMapper.getDateStatistics();
    }

    @Override
    public List<DateStatisticsDTO> getDateStatisticsByCondition(String startDate, String endDate, String type) {
        return statisticsMapper.getDateStatisticsByCondition(startDate, endDate, type);
    }

    private Map<String, Object> buildTotalsResponse(String totalsKey) {
        // Keep the distinct count at the response root without mutating the MyBatis result.
        var totals = new HashMap<>(getTotalStatistics());
        Map<String, Object> response = new HashMap<>();
        response.put("uniqueBAHCount", totals.remove("uniqueBAHCount"));
        response.put(totalsKey, totals);
        return response;
    }

    // 并发导入期间，同一响应中的总量和分组必须使用同一个 PostgreSQL 快照。
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> getSummarySnapshot() {
        var summary = buildTotalsResponse("total");
        summary.put("byType", getTypeStatistics());
        return summary;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> getDashboardSnapshot() {
        var dashboard = buildTotalsResponse("overview");
        LocalDate today = LocalDate.now();
        dashboard.put("recentTrend", getDateStatisticsByCondition(today.minusDays(30).toString(), today.toString(), null));
        dashboard.put("topBAH", getDashboardBAHStatistics());
        return dashboard;
    }

    @Override
    public Map<String, Object> getTotalStatistics() {
        return statisticsMapper.getTotalStatistics();
    }

    @Override
    public List<Map<String, Object>> getTypeStatistics() {
        return statisticsMapper.getTypeStatistics();
    }

    @Override
    public List<String> getDistinctDepartments() {
        return statisticsMapper.findDistinctDepartments();
    }

    private String normalizeSearchCode(String value) {
        if (value == null) {
            return null;
        }
        String searchTerm = MedicalRecordCodeUtils.toSearchTerm(value);
        return searchTerm.isEmpty() ? null : searchTerm;
    }
}
