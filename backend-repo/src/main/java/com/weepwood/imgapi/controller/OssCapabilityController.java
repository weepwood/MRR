package com.weepwood.imgapi.controller;

import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.Result;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.OssCapabilityProbe;
import com.weepwood.imgapi.utils.AuthContext;
import jakarta.servlet.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@RestController
@RequestMapping("/api/v1/system/oss-capabilities")
@RequirePermissions("system:manage")
public class OssCapabilityController {
    private final OssCapabilityProbe probe;
    private final MedicalAccess access;
    private final TransactionTemplate tx;
    public OssCapabilityController(OssCapabilityProbe probe,MedicalAccess access,PlatformTransactionManager manager){
        this.probe=probe;this.access=access;this.tx=new TransactionTemplate(manager);
        tx.setTimeout(5);
    }
    private void admin(){
        var current=AuthContext.getCurrentUser();
        if(current==null||!access.require(current.getId(),"system:manage").isAdmin())
            throw new BusinessException(403,"仅管理员可检测 OSS 存储能力");
    }
    @GetMapping
    public Result<OssCapabilityProbe.Settings> settings(HttpServletResponse response){
        response.setHeader("Cache-Control","no-store");admin();return Result.success(probe.settings());
    }
    @PostMapping
    @RequirePermissions("system:manage")
    public Result<OssCapabilityProbe.Report> run(@RequestBody ProbeRequest body,HttpServletRequest request,HttpServletResponse response){
        response.setHeader("Cache-Control","no-store");
        if(body==null||!("read".equals(body.mode())||"write".equals(body.mode())))
            throw new BusinessException(400,"检测模式无效");
        boolean write="write".equals(body.mode());
        if(write&&!OssCredentialController.safeTransport(request))throw new BusinessException(403,"写入检测需要 HTTPS 或本机访问");
        if(write)tx.executeWithoutResult(status->{
            if(!access.requireCurrentWrite("system:manage").isAdmin())throw new BusinessException(403,"仅管理员可执行写入检测");
        });
        else admin();
        return Result.success(probe.run(write,Boolean.TRUE.equals(body.confirmed())));
    }
    public record ProbeRequest(String mode,Boolean confirmed){}
}
