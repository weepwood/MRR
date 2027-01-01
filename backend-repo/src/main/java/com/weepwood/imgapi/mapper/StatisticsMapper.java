package com.weepwood.imgapi.mapper;

import com.weepwood.imgapi.dto.resp.BAHStatisticsDTO;
import com.weepwood.imgapi.dto.resp.DateStatisticsDTO;
import com.weepwood.imgapi.dto.req.StatisticsBatchRequest;
import com.weepwood.imgapi.entity.Statistics;
import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

public interface StatisticsMapper {

    String BAH_SEARCH_EXPRESSION = "app.numeric_code_key(bah)";
    String CANONICAL_BAH_EXPRESSION = "CASE WHEN bah ~ '^[0-9]{1,8}$' " +
            "THEN LPAD(bah, 8, '0') ELSE bah END";


    
    List<Statistics> findBatch(@Param("q") StatisticsBatchRequest filters,
                               @Param("offset") int offset, @Param("limit") int limit,
                               @Param("sortBy") String sortBy, @Param("sortOrder") String sortOrder);

    Long countBatch(@Param("q") StatisticsBatchRequest filters, @Param("limit") Integer limit);

    // 动态条件查询（带分页和排序）- XML 实现
    List<Statistics> findWithConditionAndPagination(
            @Param("offset") int offset,
            @Param("limit") int limit,
            @Param("keyword") String keyword,
            @Param("bah") String bah,
            @Param("sjh") String sjh,
            @Param("type") String type,
            @Param("startDate") String startDate,
            @Param("endDate") String endDate,
            @Param("sortBy") String sortBy,
            @Param("sortOrder") String sortOrder
    );

    // 获取总记录数（根据条件）- XML 实现
    Long getTotalCountByCondition(
            @Param("keyword") String keyword,
            @Param("bah") String bah,
            @Param("sjh") String sjh,
            @Param("type") String type,
            @Param("startDate") String startDate,
            @Param("endDate") String endDate
    );

    Long getExportCount(
            @Param("keyword") String keyword,
            @Param("bah") String bah,
            @Param("sjh") String sjh,
            @Param("type") String type,
            @Param("startDate") String startDate,
            @Param("endDate") String endDate,
            @Param("limit") int limit
    );

    // 根据病案号查询，兼容历史短值
    @Select("SELECT * FROM mr_statistics WHERE bah = #{normalizedBah} " +
            "OR " + BAH_SEARCH_EXPRESSION + " = #{searchCode} ORDER BY date")
    List<Statistics> findByBah(
            @Param("normalizedBah") String normalizedBah,
            @Param("searchCode") String searchCode
    );

    /**
     * 保留旧的一参数调用方式，内部自动兼容有无前导零的病案号。
     */
    default List<Statistics> findByBah(String bah) {
        return findByBah(
                MedicalRecordCodeUtils.normalizeOrEmpty(bah),
                MedicalRecordCodeUtils.toSearchTerm(bah)
        );
    }

    // 根据日期查询（使用 LIKE 模糊匹配，支持多种格式）
    @Select("""
            SELECT * FROM mr_statistics
            WHERE app.try_parse_date(replace(date, '.', '-')) = app.try_parse_date(replace(#{date}, '.', '-'))
            ORDER BY bah, id
            """)
    List<Statistics> findByDate(@Param("date") String date);

    // 统计每个病案号的记录数和总页数，合并短值与补零值
    String BAH_SUMMARY_SQL = "SELECT " + CANONICAL_BAH_EXPRESSION + " AS bah, " +
            "COUNT(*) AS recordCount, SUM(pages) AS totalPages " +
            "FROM mr_statistics " +
            "GROUP BY " + CANONICAL_BAH_EXPRESSION + " " +
            "ORDER BY bah";

    @Select(BAH_SUMMARY_SQL)
    List<BAHStatisticsDTO> getBAHStatistics();

    @Select(BAH_SUMMARY_SQL + " LIMIT #{limit} OFFSET #{offset}")
    List<BAHStatisticsDTO> getBAHStatisticsPage(@Param("offset") int offset, @Param("limit") int limit);

    @Select(BAH_SUMMARY_SQL + " LIMIT 10")
    List<BAHStatisticsDTO> getDashboardBAHStatistics();

    // 与条件查询共用日期归一化规则，避免同一天在趋势图上出现两次。
    default List<DateStatisticsDTO> getDateStatistics() {
        return getDateStatisticsByCondition(null, null, null);
    }

    // 按日期范围和类型统计 - XML 实现
    List<DateStatisticsDTO> getDateStatisticsByCondition(
            @Param("startDate") String startDate,
            @Param("endDate") String endDate,
            @Param("type") String type);

    // 同一语句快照内计算三项总量，沿用病案号分组口径。
    @Select("SELECT COUNT(*) AS \"totalRecords\", COALESCE(SUM(pages), 0) AS \"totalPages\", " +
            "COUNT(DISTINCT " + CANONICAL_BAH_EXPRESSION + ") AS \"uniqueBAHCount\" FROM mr_statistics")
    Map<String, Object> getTotalStatistics();

    // PostgreSQL 会把未加引号的列名折叠成小写。保留旧键，同时提供前端契约中的驼峰键。
    @Select("SELECT type, COUNT(*) AS recordcount, SUM(pages) AS totalpages, " +
            "COUNT(*) AS \"recordCount\", SUM(pages) AS \"totalPages\" " +
            "FROM mr_statistics " +
            "GROUP BY type " +
            "ORDER BY type")
    List<Map<String, Object>> getTypeStatistics();

    // 获取所有住院科室（去重、非空、非 NULL）
    @Select("SELECT DISTINCT inpatientDepartment FROM mr_statistics " +
            "WHERE inpatientDepartment IS NOT NULL " +
            "AND TRIM(inpatientDepartment) != '' " +
            "AND inpatientDepartment <> 'NULL' " +
            "ORDER BY inpatientDepartment")
    List<String> findDistinctDepartments();
}
