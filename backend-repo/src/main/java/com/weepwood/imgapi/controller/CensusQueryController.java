package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.service.CensusQueryService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;

/** Read-only governance projections. Durable disclosure admission is required for every route. */
@RestController
@RequestMapping("/api/v1/system/data-relations/census")
@RequirePermissions({"system:manage","record:manage"})
public class CensusQueryController {
    private final CensusQueryService service;
    public CensusQueryController(CensusQueryService service){this.service=service;}
    private static void noStore(HttpServletResponse response){response.setHeader("Cache-Control","private, no-store");}
    @GetMapping("/jobs")
    public Result<CensusQueryService.Page> jobs(@RequestParam String kind,@RequestParam(required=false) Long before,
            @RequestParam(defaultValue="20") int limit,HttpServletResponse response){
        noStore(response);return Result.success(service.jobs(kind,before,limit));
    }
    @GetMapping("/scan/{id}/summary")
    public Result<CensusQueryService.ScanSummary> scanSummary(@PathVariable long id,HttpServletResponse response){
        noStore(response);return Result.success(service.scanSummary(id));
    }
    @GetMapping("/shelf/{id}/summary")
    public Result<CensusQueryService.ShelfSummary> shelfSummary(@PathVariable long id,HttpServletResponse response){
        noStore(response);return Result.success(service.shelfSummary(id));
    }
    @GetMapping("/scan/{id}/issues")
    public Result<CensusQueryService.Page> scanIssues(@PathVariable long id,@RequestParam(required=false) Integer after,
            @RequestParam(required=false) String link,@RequestParam(required=false) String candidate,
            @RequestParam(defaultValue="50") int limit,HttpServletResponse response){
        noStore(response);return Result.success(service.scanIssues(id,after,link,candidate,limit));
    }
    @GetMapping("/scan/{id}/shelf-groups")
    public Result<CensusQueryService.ShelfGroups> scanShelfGroups(@PathVariable long id,
            @RequestParam(defaultValue="-1") long after,@RequestParam(defaultValue="50") int limit,HttpServletResponse response){
        noStore(response);return Result.success(service.scanShelfGroups(id,after,limit));
    }
    @GetMapping("/scan/{id}/shelf-groups/{shelf}/issues")
    public Result<CensusQueryService.Page> scanShelfIssues(@PathVariable long id,@PathVariable long shelf,
            @RequestParam(required=false) Integer after,@RequestParam(defaultValue="50") int limit,HttpServletResponse response){
        noStore(response);return Result.success(service.scanShelfIssues(id,shelf,after,limit));
    }
    @GetMapping("/shelf/{id}/matrix")
    public Result<CensusQueryService.Page> shelfMatrix(@PathVariable long id,@RequestParam(defaultValue="0") long after,
            @RequestParam(defaultValue="ALL") String filter,@RequestParam(defaultValue="50") int limit,HttpServletResponse response){
        noStore(response);return Result.success(service.shelfMatrix(id,after,filter,limit));
    }
}
