package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.service.CensusReviewService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/system/data-relations/census/reviews")
@RequirePermissions({"system:manage","record:manage"})
public class CensusReviewController {
    private final CensusReviewService service;
    public CensusReviewController(CensusReviewService service){this.service=service;}
    public record Decision(Integer expectedRevision,String action) {}
    @GetMapping("/{kind}/{job}/{entity}")
    public Result<CensusReviewService.Context> context(@PathVariable String kind,@PathVariable long job,
            @PathVariable long entity,@RequestParam(defaultValue="0") int before,HttpServletResponse response){
        response.setHeader("Cache-Control","private, no-store");
        return Result.success(service.context(kind,job,entity,before));
    }
    @PostMapping("/{kind}/{job}/{entity}")
    @RequirePermissions({"system:manage","record:manage"})
    public Result<CensusReviewService.Event> decide(@PathVariable String kind,@PathVariable long job,
            @PathVariable long entity,@RequestBody Decision body,HttpServletResponse response){
        response.setHeader("Cache-Control","private, no-store");
        if(body.expectedRevision()==null) throw new com.weepwood.imgapi.exception.BusinessException(400,"缺少复核版本");
        return Result.success(service.decide(kind,job,entity,body.expectedRevision(),body.action()));
    }
}
