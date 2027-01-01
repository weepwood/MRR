package com.weepwood.imgapi.dto.req;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 外部系统申请影像档案袋访问票据。
 *
 * <p>明确编号定位条件采用并集语义，身份证候选不得作为外部授权依据。</p>
 */
@Data
public class ExternalArchiveTicketRequest {

    private String externalUserId;
    /** HISTORY requires an independently permitted client and one shelf. Absent keeps explicit scope. */
    private String scope;
    /** 保留旧请求字段以明确拒绝；当前不能用于签发外部票据。 */
    private String idCard;
    private String bah;
    private String sjh;
    private List<String> bahs = new ArrayList<>();
    private List<String> sjhs = new ArrayList<>();
    private List<ArchiveSelector> archives = new ArrayList<>();
    private boolean allowDownload;

    @Data
    public static class ArchiveSelector {
        private String bah;
        private String sjh;
    }
}
