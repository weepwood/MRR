package com.weepwood.imgapi.dto.resp;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.List;

@Data
@AllArgsConstructor
public class ExternalArchiveSessionResponse {
    private String clientId;
    private String externalUserId;
    private boolean allowDownload;
    private int expiresIn;
    private List<ExternalArchiveCaseDTO> cases;
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
    private boolean history;
}
