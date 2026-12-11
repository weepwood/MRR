package com.zjcxph.imgapi.integration.service;

import com.zjcxph.imgapi.service.ExternalArchiveAccessService;
import jakarta.servlet.http.*;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Explicitly enabled test-only admission check; not a transaction-spanning production fence. */
final class ArchiveRangeFence implements HandlerInterceptor {
    final JdbcTemplate db;
    final ExternalArchiveAccessService access;
    volatile boolean enabled;
    volatile Runnable afterValidCheck=()->{}; // Deterministic test fault window only.
    private Path file;
    private int scan;
    ArchiveRangeFence(JdbcTemplate db,ExternalArchiveAccessService access){this.db=db;this.access=access;}
    @TestConfiguration(proxyBeanMethods=false)
    static class Config {
        @Bean ArchiveRangeFence rangeFence(JdbcTemplate db,ExternalArchiveAccessService access){return new ArchiveRangeFence(db,access);}
        @Bean WebMvcConfigurer rangeFenceConfigurer(ArchiveRangeFence gate){
            return new WebMvcConfigurer(){
                @Override public void addInterceptors(InterceptorRegistry registry){
                    registry.addInterceptor(gate).addPathPatterns("/api/v1/external/archive/image/*").order(100);
                }
            };
        }
    }
    void setup(Path file,int scan)throws Exception{
        if(!Boolean.getBoolean("mrr.test.http.range.synthetic"))throw new IllegalStateException("Synthetic flag required");
        String lab=db.queryForObject("SHOW data_directory",String.class);
        if(!lab.matches("/(?:private/)?tmp/mrr-it-[^/]+/data")||
            !file.toRealPath().startsWith(Path.of(lab).toRealPath().getParent()))
            throw new IllegalStateException("Synthetic lab required");
        this.file=file;this.scan=scan;
        db.execute("""
            CREATE TABLE app.mrr_test_range_binding(
                session_hash text PRIMARY KEY, scan_id integer NOT NULL,
                master_id bigint NOT NULL, snapshot text NOT NULL, digest text NOT NULL)
            """);
        enabled=true;
    }
    static String hash(byte[] bytes)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
    String sessionHash(String token)throws Exception{return hash(token.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
    record Version(long master,String snapshot,String digest){}
    Version version()throws Exception{
        var row=db.queryForMap("""
            SELECT a.id AS master_id, jsonb_build_array(a.xmin::text,s.xmin::text,to_jsonb(a),to_jsonb(s))::text AS snapshot
            FROM app.mr_scan s JOIN app.mr_archive a ON a.id=s.archive_id WHERE s.id=?
            """,scan);
        return new Version(((Number)row.get("master_id")).longValue(),(String)row.get("snapshot"),hash(Files.readAllBytes(file)));
    }
    void bind(String session)throws Exception{
        if(!enabled)throw new IllegalStateException("OFF");
        var v=version();
        if(db.update("INSERT INTO app.mrr_test_range_binding VALUES (?,?,?,?,?)",sessionHash(session),scan,v.master(),v.snapshot(),v.digest())!=1)
            throw new IllegalStateException("Binding failed");
    }
    void close(){
        enabled=false;
        db.execute("DROP TABLE app.mrr_test_range_binding");
    }
    @Override public boolean preHandle(HttpServletRequest request,HttpServletResponse response,Object handler)throws Exception{
        if(!enabled||request.getDispatcherType()==jakarta.servlet.DispatcherType.ASYNC)return true;
        String token=Arrays.stream(Optional.ofNullable(request.getCookies()).orElse(new Cookie[0]))
            .filter(c->c.getName().equals("MRR_ARCHIVE_SESSION")).map(Cookie::getValue).findFirst().orElse(null);
        // Real session authorization remains mandatory, including for rejection audit identity.
        var grant=access.requireSession(token);
        if(!grant.allows(ArchiveCustomAuthHttpExperiment.BAH,ArchiveCustomAuthHttpExperiment.SJH))
            throw new com.zjcxph.imgapi.exception.BusinessException(403,"Synthetic scope denied");
        if(!request.getRequestURI().equals(ArchiveCustomAuthHttpExperiment.EXT+"/image/"+scan))
            throw new com.zjcxph.imgapi.exception.BusinessException(403,"Synthetic image denied");
        var v=version();
        boolean valid=Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM app.mrr_test_range_binding WHERE session_hash=? AND scan_id=?
              AND master_id=? AND snapshot=? AND digest=?)
            """,Boolean.class,sessionHash(token),scan,v.master(),v.snapshot(),v.digest()));
        if(valid){afterValidCheck.run();return true;}
        String trace=(String)request.getAttribute("requestId");
        if(trace==null)throw new IllegalStateException("No trusted trace");
        access.requireAuditIntent(grant,null,null,"IMAGE_VIEW",scan,"127.0.0.1");
        access.recordAudit(grant,null,null,"IMAGE_VIEW",scan,"127.0.0.1",null,trace,"DENIED","SYNTHETIC_STALE_BINDING");
        response.setStatus(409);
        response.setHeader("Cache-Control","private, no-store");
        response.setHeader("X-Synthetic-Range-Fence","STALE_OR_UNBOUND");
        response.setContentLength(0);
        return false;
    }
}
