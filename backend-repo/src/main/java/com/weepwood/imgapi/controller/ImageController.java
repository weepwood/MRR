package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.dto.req.ImageRequest;
import com.weepwood.imgapi.dto.resp.ArchiveLookupResult;
import com.weepwood.imgapi.dto.resp.BAHDataResponseDTO;
import com.weepwood.imgapi.entity.Scan;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.service.ArchiveAccessService;
import com.weepwood.imgapi.service.ArchiveExportService;
import com.weepwood.imgapi.service.ImageUrlService;
import com.weepwood.imgapi.service.ScanService;
import com.weepwood.imgapi.service.ImageContentService;
import com.weepwood.imgapi.common.ArchiveAccessAttributes;
import com.weepwood.imgapi.common.ResultCode;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import com.weepwood.imgapi.utils.MedicalRecordCodeUtils;
import com.weepwood.imgapi.utils.EncounterReadIdentity;
import com.weepwood.imgapi.utils.ArchiveImageReadGuard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Validated
@RestController
@RequestMapping("/api/v1/img")
@Tag(name = "IMG Controller", description = "图片管理接口")
@RequirePermissions({"record:read"})
public class ImageController {

    private static final Logger logger = LoggerFactory.getLogger(ImageController.class);
    private static final String BAH_REQUIRES_SJH_MESSAGE =
            "病案号大于等于 10000000 时必须使用上架号查询";
    private static final String LOOKUP_STRATEGY_HEADER = "X-MRR-Lookup-Strategy";
    private static final String LOOKUP_ARCHIVE_ID_HEADER = "X-MRR-Archive-Id";
    private static final String LOOKUP_FALLBACK_REASON_HEADER = "X-MRR-Fallback-Reason";
    private static final String LOOKUP_IMAGE_COUNT_HEADER = "X-MRR-Image-Count";

    private final ScanService scanService;
    private final ArchiveExportService archiveExportService;
    private final ImageContentService imageContentService;
    private final ImageUrlService imageUrlService;
    private final ArchiveAccessService archiveAccessService;

    public ImageController(ScanService scanService,
                           ArchiveExportService archiveExportService,
                           ImageContentService imageContentService,
                           ImageUrlService imageUrlService,
                           ArchiveAccessService archiveAccessService) {
        this.scanService = scanService;
        this.archiveExportService = archiveExportService;
        this.imageContentService = imageContentService;
        this.imageUrlService = imageUrlService;
        this.archiveAccessService = archiveAccessService;
    }

    @Operation(summary = "服务器心跳")
    @GetMapping("/hello")
    public Result<Map<String, Object>> hello() {
        Map<String, Object> data = new HashMap<>();
        data.put("message", "服务正常");
        return Result.success(data);
    }

    @Operation(summary = "下载病案压缩包")
    @GetMapping("/download/{BAH}")
    @RequirePermissions({"record:download"})
    public ResponseEntity<StreamingResponseBody> download(
            @PathVariable
            @Pattern(regexp = "\\d{1,8}", message = "请输入 1-8 位数字病案号")
            @Parameter(description = "病案号，可省略前导零", example = "789508")
            String BAH,
            @RequestParam(required = false)
            @Pattern(regexp = "\\d{1,8}", message = "请输入 1-8 位数字上架号")
            @Parameter(description = "唯一上架号；病案号大于等于 10000000 时必填")
            String sjh) {
        String normalizedBah = MedicalRecordCodeUtils.normalizeOrEmpty(BAH);
        String normalizedSjh = MedicalRecordCodeUtils.normalizeOrEmpty(sjh);
        if (MedicalRecordCodeUtils.requiresSjhForBah(normalizedBah) && normalizedSjh.isEmpty()) {
            throw new BusinessException(400, BAH_REQUIRES_SJH_MESSAGE);
        }

        ArchiveExportService.BatchZipExport export =
                archiveExportService.prepareArchive(normalizedBah, normalizedSjh);
        if (export.itemCount() == 0) {
            throw new BusinessException(404, "未找到匹配档案的图片");
        }

        StreamingResponseBody body = outputStream ->
                archiveExportService.writeBatchZip(export, outputStream);
        String archiveCode = normalizedBah + (normalizedSjh.isEmpty() ? "" : "-" + normalizedSjh);
        String fileName = archiveCode + ".zip";
        String contentDisposition = ContentDisposition.attachment()
                .filename(fileName, StandardCharsets.UTF_8)
                .build()
                .toString();

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition)
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header(HttpHeaders.PRAGMA, "no-cache")
                .header(HttpHeaders.EXPIRES, "0")
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(body);
    }

    @Operation(summary = "获取唯一病案号下的图片数据")
    @GetMapping("/{bah}")
    public Result<List<BAHDataResponseDTO>> getDataByBAH(
            @PathVariable
            @Pattern(regexp = "\\d{1,8}", message = "请输入 1-8 位数字病案号")
            @Parameter(description = "小于 10000000 的唯一病案号，可省略前导零", example = "789508")
            String bah,
            HttpServletResponse response) {
        String normalizedBah = MedicalRecordCodeUtils.normalizeOrEmpty(bah);
        if (MedicalRecordCodeUtils.requiresSjhForBah(normalizedBah)) {
            return Result.fail(BAH_REQUIRES_SJH_MESSAGE + "，请使用 /search 接口");
        }
        String bahSearchCode = MedicalRecordCodeUtils.toSearchTerm(bah);
        if (EncounterReadIdentity.read(bah,null)==null) return Result.fail("请输入有效的正整数病案号");
        ArchiveLookupResult lookupResult = scanService.getImageLookupByBAH(normalizedBah, bahSearchCode);
        ArchiveImageReadGuard.requireMatchingImages(lookupResult.scans(),normalizedBah,"");
        applyLookupMetadata(response, lookupResult);
        List<BAHDataResponseDTO> items = imageUrlService.toDtoList(lookupResult.scans());
        return Result.success(items).meta(lookupMeta(lookupResult));
    }

    @Operation(summary = "按统一规则查询图片数据")
    @GetMapping("/search")
    public Result<List<BAHDataResponseDTO>> searchByCode(
            @Parameter(description = "病案号；小于 10000000 时作为查询键，大于等于 10000000 时与上架号共同校验返回身份")
            @Pattern(regexp = "\\d{1,8}", message = "请输入 1-8 位数字病案号")
            @RequestParam(required = false) String bah,
            @Parameter(description = "唯一上架号；病案号大于等于 10000000 时作为查询键")
            @Pattern(regexp = "\\d{1,8}", message = "请输入 1-8 位数字上架号")
            @RequestParam(required = false) String sjh,
            @Parameter(description = "调用方内网系统当前用户 ID")
            @RequestParam(required = false) String userid,
            HttpServletRequest request,
            HttpServletResponse response) {
        String normalizedBah = MedicalRecordCodeUtils.normalizeOrEmpty(bah);
        String normalizedSjh = MedicalRecordCodeUtils.normalizeOrEmpty(sjh);
        if (normalizedBah.isEmpty() && normalizedSjh.isEmpty()) {
            return Result.fail("病案号和上架号不能同时为空");
        }

        boolean useSjh = normalizedBah.isEmpty()
                || MedicalRecordCodeUtils.requiresSjhForBah(normalizedBah);
        if (useSjh && normalizedSjh.isEmpty()) {
            return Result.<List<BAHDataResponseDTO>>fail(BAH_REQUIRES_SJH_MESSAGE).meta(Map.of("reasonCode", "NEEDS_SJH", "lookupStrategy", "SJH_REQUIRED"));
        }

        // Low BAH remains the established primary selector; the supplied shelf is not a low-BAH filter.
        if (normalizedBah.isEmpty()
                ? !MedicalRecordCodeUtils.toSearchTerm(normalizedSjh).matches("[1-9][0-9]{0,7}")
                : EncounterReadIdentity.read(normalizedBah,useSjh?normalizedSjh:null)==null) {
            return Result.fail("请输入有效的病案号或上架号");
        }

        archiveAccessService.verifyAndRecord(userid, normalizedBah, normalizedSjh, request);

        String queryBah = useSjh ? "" : normalizedBah;
        String queryBahSearchCode = useSjh ? "" : MedicalRecordCodeUtils.toSearchTerm(bah);
        String querySjh = useSjh ? normalizedSjh : "";
        String querySjhSearchCode = useSjh ? MedicalRecordCodeUtils.toSearchTerm(sjh) : "";

        ArchiveLookupResult lookupResult = scanService.getImageLookupByCode(
                queryBah,
                queryBahSearchCode,
                querySjh,
                querySjhSearchCode
        );
        // SJH remains the lookup key for high BAH; do not silently filter conflicting rows.
        ArchiveImageReadGuard.requireMatchingImages(lookupResult.scans(),normalizedBah,querySjh);
        applyLookupMetadata(response, lookupResult);
        List<BAHDataResponseDTO> items = imageUrlService.toDtoList(lookupResult.scans());
        return Result.success(items).meta(lookupMeta(lookupResult));
    }

    private Map<String, Object> lookupMeta(ArchiveLookupResult result) {
        Map<String,Object> meta = new HashMap<>();
        meta.put("lookupStrategy",result.strategy().name());
        meta.put("reasonCode",result.resultCount() == 0 ? "NO_MATCHING_IMAGES" : result.fallbackReason().name());
        if (result.archiveId()!=null && result.resultCount()>0
                && (result.strategy()==ArchiveLookupResult.Strategy.ARCHIVE_ID_EXACT
                    || result.strategy()==ArchiveLookupResult.Strategy.ARCHIVE_ID_COMPAT)
                && result.scans().stream().allMatch(scan->result.archiveId().equals(scan.getArchiveId()))) {
            meta.put("linkedArchiveId",result.archiveId().toString());
        }
        return meta;
    }

    @Operation(summary = "获取病案号下的对应单张图片")
    @GetMapping("image/{BAH}/{BRXH}/{FOLDER}/{FILENAME}")
    public ResponseEntity<?> getImage(
            @Parameter(description = "病案号", example = "00789508")
            @PathVariable String BAH,
            @Parameter(description = "病人序号", example = "605746")
            @PathVariable String BRXH,
            @Parameter(description = "文件夹", example = "24.04.30")
            @PathVariable String FOLDER,
            @Parameter(description = "文件名", example = "0072.jpg")
            @PathVariable String FILENAME) {
        try {
            var content = imageContentService.openLegacy(BAH, BRXH, FOLDER, FILENAME);
            var request = RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                    ? attributes.getRequest() : null;
            if (request != null && content.auditTarget() != null) {
                request.setAttribute(ArchiveAccessAttributes.AUDIT_TARGET, content.auditTarget());
            }
            return ImageContentResponse.create(request, content, () -> {}, () -> {});
        } catch (BusinessException exception) {
            return ResponseEntity.status(ResultCode.resolveHttpStatus(exception.getCode()))
                    .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                    .body(Result.fail(exception.getCode(), exception.getMessage()));
        }
    }

    @Operation(summary = "根据图片id修改对应图片类型")
    @PutMapping("/updateImageType/{id}")
    public Result<Void> updateImageType(
            @PathVariable
            @Parameter(description = "图片id", example = "1")
            Integer id,
            @RequestBody ImageRequest req) {
        Integer imageType = req.getBtype();
        if (imageType == null) {
            return Result.fail("图片类型不能为空");
        }
        if (id == null) {
            return Result.fail("图片id不能为空");
        }
        if (imageType < 0 || imageType > 15) {
            return Result.fail("图片类型错误，仅支持 0-15，其中 0 表示暂未分类");
        }
        int result = scanService.updateImageType(id, imageType);
        if (result != 1) {
            logger.error("修改图片类型失败");
            return Result.fail("修改图片类型失败");
        }
        return Result.success("修改图片类型成功");
    }

    @Operation(summary = "获取图片URL（遵循系统图片来源设置）")
    @GetMapping("/url/{id}")
    public Result<String> getImageUrl(
            @PathVariable
            @Parameter(description = "扫描记录 ID", example = "1")
            Integer id) {
        Scan scan = findActiveScan(id);
        if (scan == null) {
            return Result.fail("扫描记录不存在");
        }
        String url = imageUrlService.buildDeliveryUrl(scan);
        if (url == null) {
            return Result.fail("无法构造图片URL，缺少必要字段");
        }
        return Result.<String>successWithData(url);
    }

    @Operation(summary = "通过后端代理获取 OSS 图片")
    @GetMapping("/oss-image/{id}")
    public ResponseEntity<?> getOssImage(
            @PathVariable
            @Parameter(description = "扫描记录 ID", example = "1")
            Integer id) {
        Scan scan = findActiveScan(id);
        if (scan == null) {
            return ResponseEntity.notFound().build();
        }

        // 旧 OSS 入口也通过统一内容网关；相对跳转保留反向代理前缀与上下文路径。
        return ResponseEntity.status(HttpStatus.FOUND)
                .header(HttpHeaders.LOCATION, "../content/" + id)
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .build();
    }

    private Scan findActiveScan(Integer id) {
        if (id == null || id <= 0) return null;
        // URL delivery must use a fresh active record, not a cached unfiltered ID lookup.
        return scanService.findActiveByIds(List.of(id)).stream().findFirst().orElse(null);
    }

    private void applyLookupMetadata(
            HttpServletResponse response,
            ArchiveLookupResult lookupResult
    ) {
        response.setHeader(LOOKUP_STRATEGY_HEADER, lookupResult.strategy().name());
        response.setHeader(LOOKUP_FALLBACK_REASON_HEADER, lookupResult.fallbackReason().name());
        response.setHeader(LOOKUP_IMAGE_COUNT_HEADER, Integer.toString(lookupResult.resultCount()));
        if (lookupResult.archiveId() != null) {
            response.setHeader(LOOKUP_ARCHIVE_ID_HEADER, Long.toString(lookupResult.archiveId()));
        }

        logger.info(
                "影像档案查询完成: strategy={}, fallbackReason={}, archiveId={}, resultCount={}",
                lookupResult.strategy(),
                lookupResult.fallbackReason(),
                lookupResult.archiveId(),
                lookupResult.resultCount()
        );
    }
}
