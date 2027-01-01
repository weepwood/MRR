package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.dto.req.FrontendResponseMetricRequest;
import com.weepwood.imgapi.dto.resp.ResponseMetricAnalysisDTO;
import com.weepwood.imgapi.entity.FrontendResponseMetric;
import com.weepwood.imgapi.mapper.ResponseMetricMapper;
import com.weepwood.imgapi.service.ResponseMetricService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

@Service
public class ResponseMetricServiceImpl implements ResponseMetricService {

    static final int MAX_BATCH_SIZE = 200;
    private static final int MAX_ANALYSIS_DAYS = 365;
    private static final int SLOW_ENDPOINT_LIMIT = 10;
    private static final String INGESTION_ROUTE = "/api/v1/response-metrics/frontend/batch";

    private final ResponseMetricMapper responseMetricMapper;

    public ResponseMetricServiceImpl(ResponseMetricMapper responseMetricMapper) {
        this.responseMetricMapper = responseMetricMapper;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void saveFrontendMetrics(List<FrontendResponseMetricRequest> metrics) {
        if (metrics == null || metrics.isEmpty()) {
            throw new IllegalArgumentException("前端响应指标批次不能为空");
        }
        if (metrics.size() > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("前端响应指标单批不能超过 " + MAX_BATCH_SIZE + " 条");
        }

        List<FrontendResponseMetric> rows = metrics.stream()
                .filter(metric -> metric != null && !INGESTION_ROUTE.equals(metric.getRoutePattern()))
                .map(this::toEntity)
                .toList();
        if (!rows.isEmpty()) {
            responseMetricMapper.batchInsert(rows);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public ResponseMetricAnalysisDTO getAnalysis(int days) {
        if (days < 1 || days > MAX_ANALYSIS_DAYS) {
            throw new IllegalArgumentException("days 必须在 1 到 " + MAX_ANALYSIS_DAYS + " 之间");
        }

        ResponseMetricAnalysisDTO.Overview serverOverview = responseMetricMapper.getServerOverview(days);
        ResponseMetricAnalysisDTO.Overview frontendOverview = responseMetricMapper.getFrontendOverview(days);
        ResponseMetricAnalysisDTO result = new ResponseMetricAnalysisDTO();
        result.setOverview(mergeOverview(serverOverview, frontendOverview));
        result.setTrend(mergeTrend(
                responseMetricMapper.getServerTrend(days),
                responseMetricMapper.getFrontendTrend(days)
        ));
        List<ResponseMetricAnalysisDTO.SlowEndpoint> slowEndpoints =
                responseMetricMapper.getSlowEndpoints(days, SLOW_ENDPOINT_LIMIT);
        result.setSlowEndpoints(slowEndpoints == null ? List.of() : slowEndpoints);
        return result;
    }

    private FrontendResponseMetric toEntity(FrontendResponseMetricRequest request) {
        FrontendResponseMetric metric = new FrontendResponseMetric();
        metric.setRequestId(request.getRequestId());
        metric.setRoutePattern(request.getRoutePattern());
        metric.setMethod(request.getMethod() == null ? null : request.getMethod().toUpperCase());
        metric.setHttpStatus(request.getHttpStatus());
        metric.setBusinessCode(request.getBusinessCode());
        metric.setSuccess(isSuccessful(request));
        metric.setClientDurationMs(request.getClientDurationMs());
        metric.setServerDurationMs(request.getServerDurationMs());
        metric.setRetryCount(request.getRetryCount() == null ? 0 : request.getRetryCount());
        metric.setRetryOutcome(request.getRetryOutcome());
        metric.setOccurredAt(Timestamp.from(Instant.now()));
        return metric;
    }

    private boolean isSuccessful(FrontendResponseMetricRequest request) {
        Integer httpStatus = request.getHttpStatus();
        Integer businessCode = request.getBusinessCode();
        boolean httpSucceeded = httpStatus != null && httpStatus >= 200 && httpStatus < 300;
        boolean businessSucceeded = businessCode == null || businessCode == 200 || businessCode == 1;
        return httpSucceeded && businessSucceeded;
    }

    private ResponseMetricAnalysisDTO.Overview mergeOverview(
            ResponseMetricAnalysisDTO.Overview server,
            ResponseMetricAnalysisDTO.Overview frontend
    ) {
        ResponseMetricAnalysisDTO.Overview overview = server == null
                ? new ResponseMetricAnalysisDTO.Overview()
                : server;
        if (frontend != null) {
            overview.setFrontendSampleCount(frontend.getFrontendSampleCount());
            overview.setAvgClientDurationMs(frontend.getAvgClientDurationMs());
            overview.setP95ClientDurationMs(frontend.getP95ClientDurationMs());
        }
        return overview;
    }

    private List<ResponseMetricAnalysisDTO.TrendPoint> mergeTrend(
            List<ResponseMetricAnalysisDTO.TrendPoint> serverPoints,
            List<ResponseMetricAnalysisDTO.TrendPoint> frontendPoints
    ) {
        Map<LocalDateTime, ResponseMetricAnalysisDTO.TrendPoint> byBucket = new TreeMap<>();
        if (serverPoints != null) {
            for (ResponseMetricAnalysisDTO.TrendPoint point : serverPoints) {
                byBucket.put(point.getBucket(), point);
            }
        }
        if (frontendPoints != null) {
            for (ResponseMetricAnalysisDTO.TrendPoint frontendPoint : frontendPoints) {
                ResponseMetricAnalysisDTO.TrendPoint target = byBucket.computeIfAbsent(
                        frontendPoint.getBucket(),
                        ignored -> newTrendPoint(frontendPoint.getBucket())
                );
                target.setFrontendSampleCount(frontendPoint.getFrontendSampleCount());
                target.setAvgClientDurationMs(frontendPoint.getAvgClientDurationMs());
            }
        }
        return new ArrayList<>(byBucket.values());
    }

    private ResponseMetricAnalysisDTO.TrendPoint newTrendPoint(LocalDateTime bucket) {
        ResponseMetricAnalysisDTO.TrendPoint point = new ResponseMetricAnalysisDTO.TrendPoint();
        point.setBucket(bucket);
        return point;
    }
}
