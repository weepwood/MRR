package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.AuthenticatedOnly;
import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.dto.req.FrontendResponseMetricBatchRequest;
import com.weepwood.imgapi.dto.resp.ResponseMetricAnalysisDTO;
import com.weepwood.imgapi.service.ResponseMetricService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1/response-metrics")
@Tag(name = "Response Metrics", description = "前后端响应性能指标")
public class ResponseMetricController {

    private static final int MAX_ANALYSIS_DAYS = 365;
    private final ResponseMetricService responseMetricService;

    public ResponseMetricController(ResponseMetricService responseMetricService) {
        this.responseMetricService = responseMetricService;
    }

    @PostMapping("/frontend/batch")
    @AuthenticatedOnly
    @Operation(summary = "批量记录前端响应指标")
    public Result<Void> saveFrontendMetrics(@RequestBody @Valid FrontendResponseMetricBatchRequest batch) {
        responseMetricService.saveFrontendMetrics(batch.getMetrics());
        return Result.success();
    }

    @GetMapping("/analysis")
    @RequirePermissions({"system:read"})
    @Operation(summary = "获取前后端响应分析")
    public Result<ResponseMetricAnalysisDTO> getAnalysis(
            @RequestParam(defaultValue = "365") @Min(1) @Max(MAX_ANALYSIS_DAYS) int days) {
        return Result.success(responseMetricService.getAnalysis(days));
    }
}
