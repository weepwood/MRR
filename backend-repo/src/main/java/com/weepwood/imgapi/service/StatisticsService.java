package com.weepwood.imgapi.service;

import com.weepwood.imgapi.dto.resp.BAHStatisticsDTO;
import com.weepwood.imgapi.dto.resp.DateStatisticsDTO;
import com.weepwood.imgapi.dto.resp.PageResult;
import com.weepwood.imgapi.dto.req.StatisticsBatchRequest;
import com.weepwood.imgapi.entity.Statistics;

import java.util.List;
import java.util.Map;

public interface StatisticsService {

    int MAX_EXPORT_ROWS = 100_000;

    PageResult<Statistics> getBatchPage(StatisticsBatchRequest filters, String sortBy, String sortOrder);

    Long getBatchExportCount(StatisticsBatchRequest filters);

    List<Statistics> findBatchForExport(StatisticsBatchRequest filters);

    /** 分页明细与精确总数来自同一个只读快照。 */
    PageResult<Statistics> getPageSnapshot(int page, int size, String keyword, String bah, String sjh, String type,
                                           String startDate, String endDate, String sortBy, String sortOrder);

    List<Statistics> findWithConditionAndPagination(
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
    );

    // 按筛选条件查询导出数据，允许多读一条用于检测超限
    List<Statistics> findWithConditionForExport(
            int limit,
            String keyword,
            String bah,
            String sjh,
            String type,
            String startDate,
            String endDate
    );

    // 获取符合条件的总记录数
    Long getTotalCountByCondition(String keyword, String bah, String sjh, String type, String startDate, String endDate);

    /** 返回匹配数，超限时只需返回上限加一。 */
    Long getExportCount(String keyword, String bah, String sjh, String type, String startDate, String endDate);

    // 根据病案号查询
    List<Statistics> findByBah(String bah);

    // 根据日期查询
    List<Statistics> findByDate(String date);

    // 统计每个病案号的记录数和总页数
    List<BAHStatisticsDTO> getBAHStatistics();

    List<BAHStatisticsDTO> getBAHStatisticsPage(int page, int size);

    List<BAHStatisticsDTO> getDashboardBAHStatistics();

    // 统计每个日期的记录数和总页数
    List<DateStatisticsDTO> getDateStatistics();

    // 按条件统计（日期范围和类型）
    List<DateStatisticsDTO> getDateStatisticsByCondition(String startDate, String endDate, String type);

    Map<String, Object> getSummarySnapshot();

    Map<String, Object> getDashboardSnapshot();

    // 获取总统计信息
    Map<String, Object> getTotalStatistics();

    // 按类型统计
    List<Map<String, Object>> getTypeStatistics();

    // 获取所有住院科室（去重、排序）
    List<String> getDistinctDepartments();
}
