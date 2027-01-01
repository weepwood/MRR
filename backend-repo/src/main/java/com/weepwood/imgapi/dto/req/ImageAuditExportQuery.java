package com.weepwood.imgapi.dto.req;

/** 排行项是附加的精确限制，不能替换已经提交的筛选条件。 */
public record ImageAuditExportQuery(
        String keyword, String username, String clientIp, String auditAction,
        String responseStatus, String startTime, String endTime,
        String exactUsername, String exactTarget) {
}
