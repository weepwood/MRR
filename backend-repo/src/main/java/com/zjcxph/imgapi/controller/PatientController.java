package com.zjcxph.imgapi.controller;

import com.zjcxph.imgapi.annotation.RequirePermissions;
import com.zjcxph.imgapi.common.Result;
import com.zjcxph.imgapi.dto.req.IdCardQueryRequest;
import com.zjcxph.imgapi.dto.resp.PageResult;
import com.zjcxph.imgapi.dto.resp.PatientAnalyticsSummary;
import com.zjcxph.imgapi.dto.resp.PatientImportResult;
import com.zjcxph.imgapi.dto.resp.PatientMultiRecordGroup;
import com.zjcxph.imgapi.entity.Patient;
import com.zjcxph.imgapi.exception.BusinessException;
import com.zjcxph.imgapi.mapper.SearchMapper;
import com.zjcxph.imgapi.service.PatientAnalyticsService;
import com.zjcxph.imgapi.service.PatientImportService;
import com.zjcxph.imgapi.utils.MedicalRecordCodeUtils;
import com.zjcxph.imgapi.utils.PaginationUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

/**
 * 患者管理 Controller
 * 提供患者信息分页查询、统计分析、文件导入与导出等功能。
 */
@RestController
@RequestMapping("/api/v1/patients")
@Tag(name = "Patient Management", description = "患者信息管理接口")
@RequirePermissions({"record:read"})
public class PatientController {

    private static final Logger logger = LoggerFactory.getLogger(PatientController.class);
    private static final int MAX_ANALYTICS_PAGE_SIZE = 200;

    private final SearchMapper searchMapper;
    private final PatientImportService patientImportService;
    private final PatientAnalyticsService patientAnalyticsService;

    public PatientController(
            SearchMapper searchMapper,
            PatientImportService patientImportService,
            PatientAnalyticsService patientAnalyticsService
    ) {
        this.searchMapper = searchMapper;
        this.patientImportService = patientImportService;
        this.patientAnalyticsService = patientAnalyticsService;
    }

    @Operation(summary = "分页查询患者列表（支持关键字搜索）")
    @GetMapping
    public Result<PageResult<Patient>> listPatients(
            @Parameter(description = "页码", example = "1")
            @RequestParam(defaultValue = "1") int page,
            @Parameter(description = "每页大小", example = "20")
            @RequestParam(defaultValue = "20") int size,
            @Parameter(description = "关键字（匹配病案号/姓名/身份证号/科室）")
            @RequestParam(required = false) String keyword
    ) {
        PaginationUtils.validatePageParams(page, size);
        String normalizedKeyword = keyword != null ? keyword.trim() : null;
        if (normalizedKeyword != null && normalizedKeyword.isEmpty()) {
            normalizedKeyword = null;
        }
        int offset = PaginationUtils.calculateOffset(page, size);
        List<Patient> patients = searchMapper.findAllPaginated(offset, size, normalizedKeyword);
        int total = searchMapper.countAll(normalizedKeyword);
        return Result.<PageResult<Patient>>success().data(PageResult.of(patients, total, page, size));
    }

    public record PatientQuery(Integer page, Integer size, String keyword) {}

    @Operation(summary = "分页查询患者列表（请求体）")
    @PostMapping("/query")
    @RequirePermissions({"record:read"})
    public Result<PageResult<Patient>> listPatients(@RequestBody PatientQuery request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "private, no-store");
        return listPatients(request.page() == null ? 1 : request.page(),
                request.size() == null ? 20 : request.size(), request.keyword());
    }

    @Operation(summary = "获取患者数据质量与年度病案统计")
    @GetMapping("/analytics/summary")
    public Result<PatientAnalyticsSummary> getAnalyticsSummary(
            @Parameter(description = "统计年份，默认当前年份", example = "2026")
            @RequestParam(required = false) Integer year
    ) {
        try {
            return Result.success(patientAnalyticsService.getSummary(year));
        } catch (IllegalArgumentException exception) {
            return Result.fail(exception.getMessage());
        }
    }

    @Operation(summary = "分页查询身份证号为空的患者病案")
    @GetMapping("/analytics/missing-idcard")
    public Result<PageResult<Patient>> getMissingIdCardRecords(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        PaginationUtils.validatePageParams(page, size);
        size = Math.min(size, MAX_ANALYTICS_PAGE_SIZE);
        List<Patient> records = patientAnalyticsService.findMissingIdCardRecords(page, size);
        long total = patientAnalyticsService.countMissingIdCardRecords();
        return Result.success(PageResult.of(records, total, page, size));
    }

    @Operation(summary = "分页查询同一患者对应多份病案的分组")
    @GetMapping("/analytics/multi-record-groups")
    public Result<PageResult<PatientMultiRecordGroup>> getMultiRecordGroups(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @Parameter(description = "是否包含仅姓名相同且身份证号为空的疑似分组")
            @RequestParam(defaultValue = "true") boolean includeSuspected
    ) {
        PaginationUtils.validatePageParams(page, size);
        size = Math.min(size, MAX_ANALYTICS_PAGE_SIZE);
        List<PatientMultiRecordGroup> groups = patientAnalyticsService.findMultiRecordGroups(
                page,
                size,
                includeSuspected
        );
        long total = patientAnalyticsService.countMultiRecordGroups(includeSuspected);
        return Result.success(PageResult.of(groups, total, page, size));
    }

    @Operation(summary = "校验或导入患者 CSV/Excel 文件")
    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequirePermissions({"record:edit"})
    public Result<PatientImportResult> importPatients(
            @Parameter(description = "CSV、XLSX 或 XLS 文件")
            @RequestParam("file") MultipartFile file,
            @Parameter(description = "true 仅校验，false 正式导入")
            @RequestParam(defaultValue = "true") boolean dryRun
    ) {
        try {
            PatientImportResult result = patientImportService.importPatients(file, dryRun);
            String message = dryRun ? "患者文件校验完成" : "患者数据导入完成";
            return Result.success(message, result);
        } catch (IllegalArgumentException exception) {
            return Result.fail(exception.getMessage());
        } catch (IOException exception) {
            logger.warn("患者导入文件读取失败：file={}", safeFileName(file));
            return Result.fail("导入文件读取失败，请检查文件格式和编码");
        }
    }

    @Operation(summary = "根据病案号查询患者信息")
    @GetMapping("/bah/{bah}")
    public Result<List<Patient>> getByBah(@PathVariable String bah) {
        List<Patient> patients = searchMapper.findPatientByBah(
                MedicalRecordCodeUtils.normalizeOrEmpty(bah),
                MedicalRecordCodeUtils.toSearchTerm(bah)
        );
        return Result.<List<Patient>>success().data(patients);
    }

    @Deprecated
    @Operation(summary = "根据身份证号查询患者信息（兼容旧调用方，建议使用POST）")
    @GetMapping("/idcard/{idCard}")
    public Result<List<Patient>> getByIdCard(@PathVariable String idCard, HttpServletResponse response) {
        response.setHeader("Cache-Control", "private, no-store");
        return Result.<List<Patient>>success().data(searchMapper.findBAHByIDCard(idCard));
    }

    @Operation(summary = "根据身份证号查询患者信息（请求体）")
    @PostMapping("/idcard")
    @RequirePermissions({"record:read"})
    public Result<List<Patient>> getByIdCard(@Valid @RequestBody IdCardQueryRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "private, no-store");
        return Result.<List<Patient>>success().data(searchMapper.findBAHByIDCard(request.getIdCard()));
    }

    @Operation(summary = "导出患者列表为 Excel")
    @GetMapping("/export/excel")
    public void exportExcel(
            @Parameter(description = "关键字")
            @RequestParam(required = false) String keyword,
            HttpServletResponse response
    ) throws IOException {
        String normalizedKeyword = keyword != null ? keyword.trim() : null;
        if (normalizedKeyword != null && normalizedKeyword.isEmpty()) {
            normalizedKeyword = null;
        }

        int exportLimit = 100000;
        int expectedCount = searchMapper.countAll(normalizedKeyword);
        if (expectedCount > exportLimit) {
            throw new BusinessException(413, "患者导出超过单次 100000 条上限，请缩小筛选范围");
        }
        List<Patient> patients = searchMapper.findAllPaginated(0, exportLimit + 1, normalizedKeyword);
        if (patients.size() > exportLimit) {
            throw new BusinessException(413, "患者导出超过单次 100000 条上限，请缩小筛选范围");
        }
        if (patients.size() != expectedCount) {
            throw new BusinessException(409, "导出时记录数量发生变化，请重新查询后重试");
        }

        SXSSFWorkbook workbook = new SXSSFWorkbook(200);
        workbook.setCompressTempFiles(true);
        try (workbook) {
            Sheet sheet = workbook.createSheet("患者列表");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("ID");
            header.createCell(1).setCellValue("病案号");
            header.createCell(2).setCellValue("姓名");
            header.createCell(3).setCellValue("身份证号");
            header.createCell(4).setCellValue("入院日期");
            header.createCell(5).setCellValue("入院时间");
            header.createCell(6).setCellValue("科室");
            header.createCell(7).setCellValue("病区");
            header.createCell(8).setCellValue("床位");
            header.createCell(9).setCellValue("来源上架号");

            for (int i = 0; i < patients.size(); i++) {
                Patient patient = patients.get(i);
                Row row = sheet.createRow(i + 1);
                row.createCell(0).setCellValue(patient.getId() != null ? patient.getId() : 0);
                row.createCell(1).setCellValue(patient.getBah() != null ? patient.getBah() : "");
                row.createCell(2).setCellValue(patient.getName() != null ? patient.getName() : "");
                row.createCell(3).setCellValue(patient.getIdCard() != null ? patient.getIdCard() : "");
                row.createCell(4).setCellValue(patient.getRuyuan() != null ? patient.getRuyuan().toString() : "");
                row.createCell(5).setCellValue(patient.getAdmissiontime() != null ? patient.getAdmissiontime() : "");
                row.createCell(6).setCellValue(patient.getDepartment() != null ? patient.getDepartment() : "");
                row.createCell(7).setCellValue(patient.getBingqu() != null ? patient.getBingqu() : "");
                row.createCell(8).setCellValue(patient.getChuangwei() != null ? patient.getChuangwei() : "");
                row.createCell(9).setCellValue(patient.getSjh() != null ? patient.getSjh() : "");
            }

            int[] widths = {12, 18, 14, 24, 14, 22, 20, 18, 14, 20};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }

            response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
            response.setHeader("Cache-Control", "private, no-store");
            response.setHeader("Content-Disposition", "attachment; filename=patients.xlsx");
            workbook.write(response.getOutputStream());
        } finally {
            workbook.dispose();
        }
    }

    public record PatientExportQuery(String keyword) {}

    @Operation(summary = "导出患者列表为 Excel（请求体）")
    @PostMapping("/export/excel")
    @RequirePermissions({"record:read"})
    public void exportExcelByQuery(@RequestBody PatientExportQuery request, HttpServletResponse response) throws IOException {
        exportExcel(request.keyword(), response);
    }

    private String safeFileName(MultipartFile file) {
        if (file == null || file.getOriginalFilename() == null) {
            return "unknown";
        }
        String fileName = file.getOriginalFilename().replace('\\', '/');
        return fileName.substring(fileName.lastIndexOf('/') + 1);
    }
}
