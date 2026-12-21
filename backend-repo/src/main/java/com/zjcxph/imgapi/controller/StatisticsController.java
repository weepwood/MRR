package com.zjcxph.imgapi.controller;

import com.zjcxph.imgapi.annotation.RequirePermissions;
import com.zjcxph.imgapi.dto.resp.BAHStatisticsDTO;
import com.zjcxph.imgapi.dto.resp.DateStatisticsDTO;
import com.zjcxph.imgapi.common.Result;
import com.zjcxph.imgapi.dto.resp.PageResult;
import com.zjcxph.imgapi.entity.Statistics;
import com.zjcxph.imgapi.exception.BusinessException;
import com.zjcxph.imgapi.service.StatisticsService;
import com.zjcxph.imgapi.service.importer.DataExchangeImportSupport;
import com.zjcxph.imgapi.utils.PaginationUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Statistics Controller
 * 提供 mr_statistics 表的统计查询接口
 */
@RestController
@RequestMapping("/api/v1/statistics")
@Tag(name = "Statistics Management", description = "病案统计管理接口")
@RequirePermissions({"statistics:read"})
public class StatisticsController {

    private static final Logger logger = LoggerFactory.getLogger(StatisticsController.class);
    private static final int EXPORT_LIMIT = StatisticsService.MAX_EXPORT_ROWS;

    private final StatisticsService statisticsService;

    public StatisticsController(StatisticsService statisticsService) {
        this.statisticsService = statisticsService;
    }

    @Operation(summary = "获取所有统计数据（分页+条件）")
    @GetMapping
    public Result<PageResult<Statistics>> getAllStatistics(
            @Parameter(description = "页码", example = "1")
            @RequestParam(defaultValue = "1") int page,
            @Parameter(description = "每页大小", example = "100")
            @RequestParam(defaultValue = "100") int size,
            @Parameter(description = "关键字，匹配设备、负责人、归档日期、类型、病人姓名、住院科室、病人ID和出院日期", example = "心内科")
            @RequestParam(required = false) String keyword,
            @Parameter(description = "病案号模糊匹配", example = "0078")
            @RequestParam(required = false) String bah,
            @Parameter(description = "上架号模糊匹配", example = "SJH001")
            @RequestParam(required = false) String sjh,
            @Parameter(description = "类型精确匹配", example = "普通")
            @RequestParam(required = false) String type,
            @Parameter(description = "开始日期，格式 yyyy-MM-dd", example = "2024-01-01")
            @RequestParam(required = false) String startDate,
            @Parameter(description = "结束日期，格式 yyyy-MM-dd", example = "2024-12-31")
            @RequestParam(required = false) String endDate,
            @Parameter(description = "排序字段：bah/cid/openerNo/date/type/pages/sjh/patientName/inpatientDepartment/patientId/dischargeDate", example = "date")
            @RequestParam(required = false) String sortBy,
            @Parameter(description = "排序方向：asc/desc", example = "desc")
            @RequestParam(required = false) String sortOrder) {

        logger.info("获取统计数据：page={}, size={}, keyword={}, bah={}, sjh={}, type={}, startDate={}, endDate={}, sortBy={}, sortOrder={}",
                page, size, keyword, bah, sjh, type, startDate, endDate, sortBy, sortOrder);

        PaginationUtils.validatePageParams(page, size);

        String normalizedKeyword = normalize(keyword);
        String normalizedBah = normalize(bah);
        String normalizedSjh = normalize(sjh);
        String normalizedType = normalize(type);
        String normalizedStartDate = normalize(startDate);
        String normalizedEndDate = normalize(endDate);
        String normalizedSortBy = normalizeSortBy(sortBy);
        String normalizedSortOrder = normalizeSortOrder(sortOrder);

        List<Statistics> statistics = statisticsService.findWithConditionAndPagination(
                page,
                size,
                normalizedKeyword,
                normalizedBah,
                normalizedSjh,
                normalizedType,
                normalizedStartDate,
                normalizedEndDate,
                normalizedSortBy,
                normalizedSortOrder
        );
        // 非首页空页可能越界，只有非空尾页或不足一页的首页能确定精确总数。
        long totalCount;
        if (statistics.size() < size && (page == 1 || !statistics.isEmpty())) {
            totalCount = (page - 1L) * size + statistics.size();
        } else {
            totalCount = statisticsService.getTotalCountByCondition(
                    normalizedKeyword, normalizedBah, normalizedSjh, normalizedType,
                    normalizedStartDate, normalizedEndDate);
        }

        PageResult<Statistics> pageResult = PageResult.of(statistics, totalCount, page, size);
        return Result.success(pageResult);
    }

    @Operation(summary = "根据病案号查询统计数据")
    @GetMapping("/bah/{bah}")
    public Result<List<Statistics>> getStatisticsByBah(
            @PathVariable
            @Parameter(description = "病案号", example = "00789508")
            String bah) {
        logger.info("查询病案号 {} 的统计数据", bah);

        if (bah == null || bah.isEmpty()) {
            return Result.fail("病案号不能为空");
        }

        List<Statistics> statistics = statisticsService.findByBah(bah);
        return Result.success(statistics);
    }

    @Operation(summary = "根据日期查询统计数据")
    @GetMapping("/date/{date}")
    public Result<List<Statistics>> getStatisticsByDate(
            @PathVariable
            @Parameter(description = "日期，格式：YYYY-MM-DD 或 YYYY.MM.DD", example = "2024-01-15")
            String date) {
        logger.info("查询日期 {} 的统计数据", date);

        if (date == null || date.isEmpty()) {
            return Result.fail("日期不能为空");
        }

        List<Statistics> statistics = statisticsService.findByDate(date);
        logger.info("查询到 {} 条记录", statistics.size());
        return Result.success(statistics);
    }

    @Operation(summary = "统计每个病案号的记录数和总页数")
    @GetMapping("/bah-summary")
    public Result<List<BAHStatisticsDTO>> getBAHStatistics(
            @Parameter(description = "页码从 1 开始，与 size 一起传入。两者均省略时兼容全量查询")
            @RequestParam(required = false) String page,
            @Parameter(description = "每页 1 至 1000 组")
            @RequestParam(required = false) String size) {
        logger.info("统计每个病案号的记录数和总页数");
        if (page == null && size == null) {
            return Result.success(statisticsService.getBAHStatistics());
        }
        int pageNumber;
        int pageSize;
        try {
            pageNumber = Integer.parseInt(page);
            pageSize = Integer.parseInt(size);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("请同时提供有效的整数页码和每页大小");
        }
        return Result.success(statisticsService.getBAHStatisticsPage(pageNumber, pageSize));
    }

    @Operation(summary = "统计每个日期的记录数和总页数")
    @GetMapping("/date-summary")
    public Result<List<DateStatisticsDTO>> getDateStatistics() {
        logger.info("统计每个日期的记录数和总页数");
        List<DateStatisticsDTO> dateStats = statisticsService.getDateStatistics();
        return Result.success(dateStats);
    }

    @Operation(summary = "按条件统计每日数据（支持日期范围和类型）")
    @GetMapping("/date-summary/condition")
    public Result<List<DateStatisticsDTO>> getDateStatisticsByCondition(
            @Parameter(description = "开始日期，格式：YYYY-MM-DD", example = "2024-01-01")
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate startDate,
            @Parameter(description = "结束日期，格式：YYYY-MM-DD", example = "2024-12-31")
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd") LocalDate endDate,
            @Parameter(description = "类型", example = "type1")
            @RequestParam(required = false) String type) {

        logger.info("按条件统计：startDate={}, endDate={}, type={}", startDate, endDate, type);

        String startDateStr = (startDate != null) ? startDate.format(DateTimeFormatter.ofPattern("yyyy-MM-dd")) : null;
        String endDateStr = (endDate != null) ? endDate.format(DateTimeFormatter.ofPattern("yyyy-MM-dd")) : null;

        if (startDate == null && endDate != null) {
            startDateStr = endDate.withMonth(1).withDayOfMonth(1).format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
        }

        if (startDate != null && endDate == null) {
            endDateStr = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
        }

        List<DateStatisticsDTO> dateStats = statisticsService.getDateStatisticsByCondition(startDateStr, endDateStr, type);
        return Result.success(dateStats);
    }

    private Map<String, Object> buildTotalsResponse(String totalsKey) {
        // Keep the distinct count at the response root without mutating the MyBatis result.
        var totals = new HashMap<>(statisticsService.getTotalStatistics());
        Map<String, Object> response = new HashMap<>();
        response.put("uniqueBAHCount", totals.remove("uniqueBAHCount"));
        response.put(totalsKey, totals);
        return response;
    }

    @Operation(summary = "获取总体统计信息")
    @GetMapping("/summary")
    public Result<Map<String, Object>> getTotalStatistics() {
        logger.info("获取总体统计信息");

        Map<String, Object> summary = buildTotalsResponse("total");
        List<Map<String, Object>> typeStats = statisticsService.getTypeStatistics();
        summary.put("byType", typeStats);

        return Result.success(summary);
    }

    @Operation(summary = "按类型统计")
    @GetMapping("/type-summary")
    public Result<List<Map<String, Object>>> getTypeStatistics() {
        logger.info("按类型统计");
        List<Map<String, Object>> typeStats = statisticsService.getTypeStatistics();
        return Result.success(typeStats);
    }

    @Operation(summary = "获取综合统计面板数据")
    @GetMapping("/dashboard")
    public Result<Map<String, Object>> getDashboardData() {
        logger.info("获取综合统计面板数据");

        Map<String, Object> dashboard = buildTotalsResponse("overview");

        LocalDate thirtyDaysAgo = LocalDate.now().minusDays(30);
        List<DateStatisticsDTO> recentDateStats = statisticsService.getDateStatisticsByCondition(
                thirtyDaysAgo.format(DateTimeFormatter.ofPattern("yyyy-MM-dd")),
                LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd")),
                null
        );
        dashboard.put("recentTrend", recentDateStats);

        // Preserve the existing first-ten-by-BAH contract without materializing all groups.
        dashboard.put("topBAH", statisticsService.getDashboardBAHStatistics());

        return Result.success(dashboard);
    }

    @Operation(summary = "导出统计明细 CSV")
    @GetMapping("/export/csv")
    public void exportCsv(
            @Parameter(description = "关键字，匹配设备、负责人、归档日期、类型、病人姓名、住院科室、病人ID和出院日期")
            @RequestParam(required = false) String keyword,
            @Parameter(description = "病案号模糊匹配")
            @RequestParam(required = false) String bah,
            @Parameter(description = "上架号模糊匹配")
            @RequestParam(required = false) String sjh,
            @Parameter(description = "类型精确匹配")
            @RequestParam(required = false) String type,
            @Parameter(description = "开始日期")
            @RequestParam(required = false) String startDate,
            @Parameter(description = "结束日期")
            @RequestParam(required = false) String endDate,
            HttpServletResponse response) {

        String normalizedKeyword = normalize(keyword);
        String normalizedBah = normalize(bah);
        String normalizedSjh = normalize(sjh);
        String normalizedType = normalize(type);
        String normalizedStartDate = normalize(startDate);
        String normalizedEndDate = normalize(endDate);

        Long expectedCount = statisticsService.getTotalCountByCondition(
                normalizedKeyword, normalizedBah, normalizedSjh,
                normalizedType, normalizedStartDate, normalizedEndDate);
        if (expectedCount == null) {
            throw new BusinessException(503, "暂时无法确认统计导出总量，请稍后重试");
        }
        if (expectedCount > EXPORT_LIMIT) {
            throw new BusinessException(413, "统计导出超过单次 100000 条上限，请缩小筛选范围");
        }
        List<Statistics> list = statisticsService.findWithConditionForExport(
                EXPORT_LIMIT + 1,
                normalizedKeyword,
                normalizedBah,
                normalizedSjh,
                normalizedType,
                normalizedStartDate,
                normalizedEndDate
        );
        if (list.size() > EXPORT_LIMIT) {
            throw new BusinessException(413, "统计导出超过单次 100000 条上限，请缩小筛选范围");
        }
        if (list.size() != expectedCount) {
            throw new BusinessException(409, "导出时记录数量发生变化，请重新查询后重试");
        }

        response.setContentType("text/csv; charset=UTF-8");
        response.setHeader("Cache-Control", "private, no-store");
        response.setHeader("Content-Disposition", "attachment; filename=\"statistics.csv\"");
        response.setCharacterEncoding("UTF-8");

        try (OutputStreamWriter writer = new OutputStreamWriter(response.getOutputStream(), StandardCharsets.UTF_8)) {
            writer.write('\uFEFF');
            writer.write("病案号,病人姓名,病人ID,住院科室,出院日期,设备,负责人,归档日期,类型,页数,上架号\n");
            for (Statistics s : list) {
                writer.write(escapeCsv(s.getBah()));
                writer.write(',');
                writer.write(escapeCsv(s.getPatientName()));
                writer.write(',');
                writer.write(escapeCsv(s.getPatientId()));
                writer.write(',');
                writer.write(escapeCsv(s.getInpatientDepartment()));
                writer.write(',');
                writer.write(escapeCsv(s.getDischargeDate()));
                writer.write(',');
                writer.write(escapeCsv(s.getCid()));
                writer.write(',');
                writer.write(escapeCsv(s.getOpenerNo()));
                writer.write(',');
                writer.write(escapeCsv(s.getDate()));
                writer.write(',');
                writer.write(escapeCsv(s.getType()));
                writer.write(',');
                writer.write(s.getPages() != null ? String.valueOf(s.getPages()) : "");
                writer.write(',');
                writer.write(escapeCsv(s.getSjh()));
                writer.write('\n');
            }
            writer.flush();
        } catch (Exception e) {
            logger.error("导出 CSV 失败", e);
            response.setStatus(500);
        }
    }

    /** GET /api/v1/statistics/departments — 获取所有住院科室列表 */
    @GetMapping("/departments")
    @Operation(summary = "获取所有住院科室列表（去重、排序）")
    public Result<List<String>> getDepartments() {
        List<String> departments = statisticsService.getDistinctDepartments();
        return Result.success(departments);
    }

    private String escapeCsv(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        // 复用数据交换模块的文本防护规则，避免 Excel/WPS 解释公式并保留编号精度。
        String safeValue = DataExchangeImportSupport.protectSpreadsheetValue(value);
        if (safeValue.contains(",") || safeValue.contains("\"")
                || safeValue.contains("\r") || safeValue.contains("\n")) {
            return "\"" + safeValue.replace("\"", "\"\"") + "\"";
        }
        return safeValue;
    }

    private String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String normalizeSortBy(String sortBy) {
        String value = normalize(sortBy);
        if (value == null) {
            return "date";
        }
        switch (value) {
            case "bah":
            case "cid":
            case "openerNo":
            case "date":
            case "type":
            case "pages":
            case "sjh":
            case "patientName":
            case "inpatientDepartment":
            case "patientId":
            case "dischargeDate":
                return value;
            default:
                return "date";
        }
    }

    private String normalizeSortOrder(String sortOrder) {
        String value = normalize(sortOrder);
        if (value == null) {
            return "desc";
        }
        if ("asc".equalsIgnoreCase(value) || "ascending".equalsIgnoreCase(value)) {
            return "asc";
        }
        return "desc";
    }
}
