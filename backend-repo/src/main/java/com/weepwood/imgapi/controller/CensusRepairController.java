package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.service.DataQualityRepairOrderService;
import com.weepwood.imgapi.utils.AuthContext;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/system/data-relations/census/scan/{job}/issues/{scanId}/repair")
@RequirePermissions({"system:manage","record:manage"})
public class CensusRepairController {
    private final DataQualityRepairOrderService service;
    public CensusRepairController(DataQualityRepairOrderService service){this.service=service;}
    public record Proposal(String confirmationToken) {}
    @GetMapping
    public Result<DataQualityRepairOrderService.CensusPreview> preview(@PathVariable long job,@PathVariable int scanId,
            HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        return Result.success(service.previewCensus(job,scanId));
    }
    @PostMapping
    @RequirePermissions({"system:manage","record:manage"})
    public Result<DataQualityRepairOrderService.Order> propose(@PathVariable long job,@PathVariable int scanId,
            @RequestBody Proposal body,HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        var actor=AuthContext.getCurrentUser();
        if(actor==null || actor.getId()==null) throw new BusinessException(401,"请先登录");
        return Result.success(service.proposeCensus(job,scanId,body.confirmationToken(),actor.getId()));
    }
}
