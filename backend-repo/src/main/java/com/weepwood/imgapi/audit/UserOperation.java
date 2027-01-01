package com.weepwood.imgapi.audit;

import com.weepwood.imgapi.dto.resp.DataExchangeImportResult;
import com.weepwood.imgapi.dto.resp.PatientImportResult;
import com.weepwood.imgapi.entity.Log;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 只认服务端路由模板或已有审计动作。未匹配的请求、后台轮询和双阶段事件保留在原日志中。 */
public enum UserOperation {
    LOGIN("登录", "POST auth/login"),
    LOGOUT("退出登录", "POST auth/logout"),
    REGISTER("提交注册申请", "POST auth/register"),
    REGISTRATION_APPROVE("通过注册申请", "POST auth/users/{id}/registration/approve"),
    REGISTRATION_REJECT("拒绝注册申请", "POST auth/users/{id}/registration/reject"),
    REGISTRATION_REOPEN("恢复注册申请", "POST auth/users/{id}/registration/reopen"),
    USER_CREATED("创建账号"), USER_UPDATED("修改账号"), USER_DISABLED("停用账号"),
    USER_PASSWORD_RESET("重置账号密码"), USER_PASSWORD_CHANGED("修改本人密码"),
    USER_FIRST_PASSWORD_CHANGED("首次或重置后改密"),
    LIST_USERS("查询账号"), LIST_ROLES("查询角色"), UPDATE_ROLE("调整角色权限"),
    SETTING_UPDATE("修改运行参数"), SETTING_DELETE("删除运行参数"),

    PATIENT_QUERY("查询患者", "GET patients", "POST patients/query", "GET patients/bah/{bah}", "GET search/patient/{bah}"),
    PATIENT_ID_QUERY("按证件查询", "GET patients/idcard/{idCard}", "POST patients/idcard",
            "GET search/getBAHByID/{idCard}", "POST search/getBAHByID", "GET search/getBAHByEncryptID",
            "GET search/getBAHByEncryptIDLegacy"),
    PATIENT_EDIT("修改患者资料", "PUT patients/{id}"),
    ARCHIVE_QUERY("检索病案", "GET search/archive-cases", "POST search/archive-cases", "POST search/archive-history",
            "GET archive-records/resolve", "GET system/data-relations/archives/search"),
    ARCHIVE_FAVORITE("调整病案收藏", "PUT archive-search-history/{id}/favorite"),
    ARCHIVE_VIEW("查询病案详情", "GET search/archive-patient/{archiveId}", "GET archive-records/{id}",
            "GET system/data-relations/archives/{archiveId}"),
    SCAN_QUERY("查询扫描记录", "GET scan", "GET scan/cursor", "POST scan/cursor/condition", "GET scan/{id}",
            "GET scan/bah/{bah}", "GET scan/brxh/{brxh}", "GET scan/page", "POST scan/condition",
            "POST scan/page/condition", "GET archive-records/{id}/scans", "GET system/data-relations/archives/{archiveId}/scans"),
    SCAN_CREATE("新增扫描记录", "POST scan"), SCAN_EDIT("修改扫描记录", "PUT scan/{id}"),
    SCAN_DELETE("删除扫描记录", "DELETE scan/{id}"),
    BOX_QUERY("查询装箱", "GET archive-box-records", "GET archive-box-records/{id}",
            "GET archive-box-records/record/{code}", "GET archive-box-records/box/{boxNo}", "GET archive-box-records/boxes",
            "POST archive-box-records/batch-lookup"),
    BOX_CREATE("新增装箱", "POST archive-box-records"), BOX_EDIT("修改装箱", "PUT archive-box-records/{id}"),
    BOX_DELETE("删除装箱", "DELETE archive-box-records/{id}"),
    STATISTICS_QUERY("查询病案统计", "GET statistics", "POST statistics/batch-query", "GET statistics/bah/{bah}", "GET statistics/date/{date}",
            "GET statistics/date-summary/condition", "GET statistics/bah-summary", "GET statistics/date-summary"),
    LIST("查询影像列表"), VIEW_IMAGE("请求影像"), VIEW_OSS_IMAGE("请求 OSS 影像"),
    DOWNLOAD("下载影像包"), TYPE_CHANGE("变更影像分类"),
    EXTERNAL_TICKET("签发外调票据", "POST integration/archive/tickets"),
    EXTERNAL_SESSION("建立外调会话", "POST external/archive/session"),
    EXTERNAL_IMAGE_LIST("外调影像列表", "GET external/archive/images"),
    EXTERNAL_IMAGE("外调影像", "GET external/archive/image/{id}"),
    EXTERNAL_DOWNLOAD("外调下载", "GET external/archive/download"),
    EXTERNAL_LOGOUT("外调退出", "POST external/archive/logout"),

    PATIENT_IMPORT("患者导入请求", "POST data-exchange/patients/import", "POST patients/import"),
    SCAN_IMPORT("扫描导入请求", "POST data-exchange/scan/import"),
    BOX_IMPORT("装箱导入请求", "POST data-exchange/archive-boxes/import"),
    STATISTICS_IMPORT("统计导入请求", "POST data-exchange/statistics/import"),
    PATIENT_EXPORT("导出患者数据", "GET data-exchange/patients/export/csv", "POST data-exchange/patients/export/csv", "GET patients/export/excel", "POST patients/export/excel"),
    SCAN_EXPORT("导出扫描数据", "GET data-exchange/scan/export/csv"),
    BOX_EXPORT("导出装箱数据", "GET data-exchange/archive-boxes/export/csv", "POST archive-box-records/batch-lookup/export"),
    STATISTICS_EXPORT("导出统计数据", "GET data-exchange/statistics/export/csv", "GET statistics/export/csv", "POST statistics/batch-query/export/csv"),
    ARCHIVE_EXPORT("导出主档", "GET data-exchange/archives/export/csv"),
    ZIP_EXPORT("导出 ZIP", "GET archive-exports/zip", "POST scan/batch-download"),
    PDF_EXPORT("导出 PDF", "GET archive-exports/pdf", "POST archive-exports/pdf/selection"),
    EXPORT_JOB("提交影像导出", "POST archive-exports/jobs"),
    EXPORT_CANCEL("申请取消导出", "POST archive-exports/jobs/{id}/cancel"),
    EXPORT_DOWNLOAD("下载导出文件", "GET archive-exports/jobs/{id}/download"),
    EXPORT_TRANSFER("传输导出文件"),

    REPAIR_EVENT("工单事务事件"),
    REPAIR_REQUEST("关联修复请求", "POST system/data-quality/repair-orders", "POST system/data-quality/repair-orders/{id}/approve",
            "POST system/data-quality/repair-orders/{id}/apply", "POST system/data-quality/repair-orders/{id}/verify",
            "POST system/data-quality/repair-orders/{id}/cancel", "POST system/data-quality/repair-orders/{id}/compensate",
            "POST system/data-relations/census/scan/{job}/issues/{scanId}/repair"),
    DATABASE_CHECK("数据库检查", "POST system/data-quality/database-check"),
    DATABASE_CHECK_CANCEL("取消数据库检查", "POST system/data-quality/database-check/{id}/cancel"),
    DATABASE_CHECK_EXPORT("导出脱敏汇总", "GET system/data-quality/database-check/{id}/export"),
    QUALITY_CHECK("执行质控", "POST system/data-quality/run", "POST system/data-quality/runs"),
    QUALITY_CANCEL("取消质控", "POST system/data-quality/runs/{runId}/cancel"),
    QUALITY_REVIEW("人工复核异常", "POST system/data-quality/case-reviews/issue/{issueId}",
            "POST system/data-relations/census/reviews/{kind}/{job}/{entity}"),
    CENSUS_START("创建数据普查", "POST system/data-relations/census/scan/jobs", "POST system/data-relations/census/shelf/jobs"),
    CENSUS_ADVANCE("推进数据普查", "POST system/data-relations/census/scan/{id}/advance", "POST system/data-relations/census/shelf/{id}/advance"),
    CENSUS_TRANSITION("调整普查任务状态", "POST system/data-relations/census/scan/{id}/transition/{operation}",
            "POST system/data-relations/census/shelf/{id}/transition/{operation}"),
    MANIFEST_CANCEL("取消影像核验", "POST operations/archive-manifests/{version}/cancel"),
    MANIFEST_RESUME("恢复影像核验", "POST operations/archive-manifests/{version}/resume"),
    IMAGE_VERIFY("核验单张影像", "POST operations/image-content/verify"),
    MANIFEST_CHECK("核验影像完整性", "POST operations/archive-manifests"),
    OCR_BATCH_PREVIEW("预览识别批次", "POST ocr/batches/preview"),
    OCR_BATCH_TRANSITION("调整识别批次状态", "POST ocr/batches/{id}/{action:pause|resume|cancel}"),
    OCR_ROLLBACK_PREVIEW("预览分类回退", "GET ocr/batches/{id}/rollback/preview"),
    OCR_ROLLBACK("请求回退自动分类", "POST ocr/batches/{id}/rollback", "POST ocr/batches/{id}/rollback/v2"),
    OCR_START("创建识别任务", "POST archive-records/{id}/ocr/jobs", "POST ocr/batches"),
    OCR_CANCEL("取消识别任务", "POST ocr/jobs/{id}/cancel"),
    OCR_READ("查询识别内容", "GET scan/{id}/ocr"),
    CLASSIFICATION_REVIEW("审核分类建议", "POST classification/suggestions/{id}/review"),
    RULE_CREATE("创建分类规则集", "POST classification/rule-sets"),
    RULE_SAVE("修改分类规则集", "PUT classification/rule-sets/{version}"),
    RULE_PUBLISH("发布分类规则集", "POST classification/rule-sets/{version}/publish"),
    RULE_RESTORE("从历史规则创建草稿", "POST classification/rule-sets/{version}/restore"),
    RULE_TEST("测试分类规则", "POST classification/rule-sets/{version}/test"),
    OSS_BROWSE("浏览 OSS 目录", "GET oss/browser"),
    OSS_SIGNED_URL("请求 OSS 文件链接", "GET oss/url/{scanId}", "GET oss/browser/url"),
    OSS_PROBE("检查 OSS 能力", "POST system/oss-capabilities"),
    NGINX_BROWSE("浏览影像目录", "GET nginx-browser"),
    NGINX_FILE("请求影像文件", "GET nginx-browser/file"),
    OSS_UPLOAD("上传至 OSS"), DELETE_OSS_OBJECT("删除 OSS 对象"),
    MIGRATION_START("创建迁移", "POST oss/migration/jobs"),
    MIGRATION_PAUSE("暂停迁移", "POST oss/migration/jobs/{id}/pause"),
    MIGRATION_RESUME("恢复迁移", "POST oss/migration/jobs/{id}/resume"),
    MIGRATION_CANCEL("取消迁移", "POST oss/migration/jobs/{id}/cancel"),
    MIGRATION_RETRY("重试迁移", "POST oss/migration/retry"),
    OSS_CREDENTIAL("更新 OSS 凭据", "POST system/oss-credentials"),
    MAINTENANCE_START("启用维护模式", "POST operations/maintenance/enable"),
    MAINTENANCE_END("退出维护模式", "POST operations/maintenance/disable"),
    DIAGNOSTICS("执行运维体检", "POST operations/diagnostics/run"),
    DATA_BROWSE("浏览数据表", "GET system/database/browse/tables/{tableKey}/rows"),
    ERROR_STATUS("修改错误处理状态", "POST system-errors/{id}/status"),
    READINESS_REFRESH("刷新部署就绪检查", "POST operations/readiness/refresh"),
    PERMISSION_SNAPSHOT("保存权限矩阵快照", "POST operations/permission-matrix/snapshots"),
    LOG_PARTITION_COPY("复制历史日志", "POST operations/access-log-partition/copy"),
    LOG_PARTITION_MAINTAIN("维护日志分区", "POST operations/access-log-partition/maintain"),
    LOG_PARTITION_CUTOVER("切换日志分区", "POST operations/access-log-partition/cutover"),
    LOG_PARTITION_ROLLBACK("回退日志分区", "POST operations/access-log-partition/rollback"),
    LOG_PARTITION_ABORT("放弃日志分区迁移", "POST operations/access-log-partition/abort"),
    LOG_DETAIL("查看访问日志详情", "GET logs/{id}"),
    IMAGE_AUDIT_REVIEW("查阅图片审计", "GET logs/audit/images", "GET logs/audit/images/analytics"),
    AUDIT_EXPORT("导出图片审计", "GET logs/audit/images/export"),
    LOG_EXPORT("导出到期日志", "GET logs/retention/export"),
    LOG_CLEANUP("请求清理日志", "POST logs/retention/cleanup"),
    OPERATION_REVIEW("查阅用户操作审计", "GET logs/audit/operations");

    public record Route(String method, String template, String action) {}
    private static final String LOGIN_ACTOR = UserOperation.class.getName() + ".actor";
    private static final String IMPORT_SUMMARY = UserOperation.class.getName() + ".summary";
    private static final Map<String, UserOperation> BY_ROUTE = new LinkedHashMap<>();
    public static final List<Route> ROUTES;
    public static final List<String> CODES = Arrays.stream(values()).map(Enum::name).toList();
    private final String label;
    private final String[] endpoints;

    static {
        var routes = new java.util.ArrayList<Route>();
        for (var action : values()) {
            for (String endpoint : action.endpoints) {
                String[] parts = endpoint.split(" ", 2);
                String template = "/api/v1/" + parts[1];
                if (BY_ROUTE.put(parts[0] + " " + template, action) != null) {
                    throw new IllegalStateException("重复审计路由 " + endpoint);
                }
                routes.add(new Route(parts[0], template, action.name()));
            }
        }
        ROUTES = List.copyOf(routes);
    }

    UserOperation(String label, String... endpoints) {
        this.label = label;
        this.endpoints = endpoints;
    }

    public String label() { return label; }

    /** 只在认证服务签发令牌后绑定，不接受表单账号或请求头。 */
    public static void authenticated(HttpServletRequest request, String username) {
        if (username != null && !username.isBlank()) request.setAttribute(LOGIN_ACTOR, username);
    }

    public static void captureImport(HttpServletRequest request, Object data) {
        if (data instanceof DataExchangeImportResult r) {
            String updates = r.changedRows() == null
                    ? "更新 " + r.updatedRows()
                    : "匹配 " + r.matchedRows() + " 变化 " + r.changedRows();
            recordImport(request, r.dryRun(), r.canImport(), r.errorRows(), r.insertedRows(), updates, r.duplicateRows());
        } else if (data instanceof PatientImportResult r) {
            recordImport(request, r.dryRun(), r.canImport(), r.errorRows(), r.insertedRows(), "更新 0", r.duplicateRows());
        }
    }

    private static void recordImport(HttpServletRequest request, boolean preview, boolean allowed, int errors,
                                     int inserted, String updates, int duplicates) {
        String summary = preview ? "预校验" : "正式导入";
        if (!allowed || errors > 0) summary += "未通过";
        else if (preview) summary += "通过";
        else summary += " 新增 " + inserted + " " + updates + " 重复 " + duplicates;
        request.setAttribute(IMPORT_SUMMARY, summary);
    }

    public static void annotate(HttpServletRequest request, Log log) {
        if (log.getAuditAction() != null) return;
        var operation = BY_ROUTE.get(log.getMethod() + " " + log.getEndpointTemplate());
        if (operation == null) return;
        if (operation == LOGIN && request.getAttribute(LOGIN_ACTOR) instanceof String actor) log.setUsername(actor);
        log.setAuditAction(operation.name());
        log.setAuditDescription(request.getAttribute(IMPORT_SUMMARY) instanceof String summary ? summary : operation.label);
        if (request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> variables) {
            if (operation == OCR_BATCH_TRANSITION || operation == CENSUS_TRANSITION) {
                Object state = variables.get(operation == OCR_BATCH_TRANSITION ? "action" : "operation");
                log.setAuditDescription(switch (String.valueOf(state)) {
                    case "PAUSE", "pause" -> "请求暂停";
                    case "RESUME", "resume" -> "请求恢复";
                    case "CANCEL", "cancel" -> "请求取消";
                    default -> operation.label;
                });
            }
            // Only opaque record references; never use arbitrary values, paths or identity parameters.
            for (String key : List.of("id", "archiveId", "issueId", "scanId", "runId", "version")) {
                if (variables.get(key) instanceof String value && !value.isBlank()) {
                    log.setAuditTarget(value);
                    break;
                }
            }
        }
    }
}
