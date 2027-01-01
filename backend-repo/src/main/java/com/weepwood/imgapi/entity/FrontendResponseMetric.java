package com.weepwood.imgapi.entity;

import lombok.Data;

import java.sql.Timestamp;

@Data
public class FrontendResponseMetric {
    private String requestId;
    private String routePattern;
    private String method;
    private Integer httpStatus;
    private Integer businessCode;
    private Boolean success;
    private Long clientDurationMs;
    private Long serverDurationMs;
    private Integer retryCount;
    private String retryOutcome;
    private Timestamp occurredAt;
}
