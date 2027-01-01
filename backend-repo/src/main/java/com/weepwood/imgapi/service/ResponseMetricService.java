package com.weepwood.imgapi.service;

import com.weepwood.imgapi.dto.req.FrontendResponseMetricRequest;
import com.weepwood.imgapi.dto.resp.ResponseMetricAnalysisDTO;

import java.util.List;

public interface ResponseMetricService {

    void saveFrontendMetrics(List<FrontendResponseMetricRequest> metrics);

    ResponseMetricAnalysisDTO getAnalysis(int days);
}
