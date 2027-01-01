package com.weepwood.imgapi.integration.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.weepwood.imgapi.annotation.AuthenticatedOnly;
import com.weepwood.imgapi.annotation.RequirePermissions;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.security.ApiAccessPolicy;
import com.weepwood.imgapi.utils.JwtUtil;
import jakarta.servlet.http.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import static org.assertj.core.api.Assertions.assertThat;

/** Test-only outer admission prototype, not a transaction-spanning or production fence. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(ArchiveHttpEntryFenceExperiment.Config.class)
@TestPropertySource(properties={
    "server.address=127.0.0.1","management.server.port=-1",
    "aes.secret.key=synthetic-test-key-32-characters","app.status.enabled=false",
    "app.log-retention.enabled=false","app.data-quality.enabled=false",
    "app.data-quality.async-enabled=false","app.access-log-partition.copy-enabled=false",
    "mrr.audit.admission.enabled=false","mrr.audit.spool.enabled=false","mrr.audit.gap.enabled=false",
    "mrr.audit.hmac-key=synthetic-http-fence-hmac-only-not-for-production",
    "logging.file.name=${java.io.tmpdir}/mrr-http-entry-fence-synthetic.log"
})
class ArchiveHttpEntryFenceExperiment extends PostgresqlIntegrationTestSupport {
    static final String PREFIX="com.weepwood.imgapi.controller.";
    static final long MASTER=9007199254740993L;
    static final String BAH="700001", ROOT="/api/v1/system/data-relations/archives/";
    static final String EXACT="/api/v1/search/archive-patient/"+MASTER;
    static final Set<String> BOUND=Set.of(EXACT,ROOT+MASTER,ROOT+MASTER+"/scans");
    static final List<String> TABLES=List.of("mr_archive","mr_scan","mr_patient","mr_statistics","mr_archive_box_record");
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mappings;
    @Autowired Gate gate;
    final ObjectMapper json=new ObjectMapper();
    final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    @TestConfiguration(proxyBeanMethods=false)
    static class Config {
        @Bean Gate syntheticHttpEntryGate(JdbcTemplate db){return new Gate(db);}
        @Bean WebMvcConfigurer syntheticHttpFenceConfigurer(Gate gate){
            return new WebMvcConfigurer(){
                @Override public void addInterceptors(InterceptorRegistry registry){
                    // Before production interceptors: fail closed even for external/GET side effects.
                    // On a valid binding native auth, readiness and audit still execute.
                    registry.addInterceptor(gate).addPathPatterns("/**").order(-100);
                    // Safety net: native anonymous probes must never execute an actual
                    // handler, even if the real authentication layer unexpectedly permits it.
                    registry.addInterceptor(new HandlerInterceptor(){
                        @Override public boolean preHandle(HttpServletRequest req,HttpServletResponse resp,Object handler){
                            if(!gate.nativeProbe)return true;
                            resp.setStatus(503);resp.setHeader("X-Synthetic-Native-Fallback","REACHED");
                            return false;
                        }
                    }).addPathPatterns("/**").order(200);
                }
            };
        }
    }
    record Binding(String method,String path,String query,long generation,String snapshot){}
    static class Gate implements HandlerInterceptor {
        private final JdbcTemplate db;
        volatile boolean enabled=false,nativeProbe=false;
        final Map<String,Binding> tokens=new ConcurrentHashMap<>();
        Gate(JdbcTemplate db){this.db=db;}
        void verifyLab(){
            if(!Boolean.getBoolean("mrr.test.http.entry.fence.synthetic") ||
                !db.queryForObject("SHOW data_directory",String.class).matches("/(?:private/)?tmp/mrr-it-[^/]+/data"))
                throw new IllegalStateException("synthetic lab required");
        }
        long generation(){return db.queryForObject("SELECT generation FROM app.mrr_test_http_gate WHERE singleton",Long.class);}
        String snapshot(){
            // Entire selected master/source row versions, ordered and explicit; small synthetic fixture only.
            return db.queryForObject("""
                SELECT md5(string_agg(v,'|' ORDER BY v)) FROM (
                  SELECT 'A:'||id||':'||xmin::text v FROM app.mr_archive WHERE id=?
                  UNION ALL SELECT 'S:'||id||':'||xmin::text FROM app.mr_scan WHERE archive_id=?
                  UNION ALL SELECT 'P:'||id||':'||xmin::text FROM app.mr_patient WHERE archive_id=?
                  UNION ALL SELECT 'T:'||id||':'||xmin::text FROM app.mr_statistics WHERE archive_id=?
                  UNION ALL SELECT 'B:'||id||':'||xmin::text FROM app.mr_archive_box_record WHERE archive_id=?
                ) t
                """,String.class,MASTER,MASTER,MASTER,MASTER,MASTER);
        }
        String issue(String path,String query){
            verifyLab();
            if(!enabled||!BOUND.contains(path))throw new IllegalStateException("unbound route");
            String token=UUID.randomUUID().toString();
            tokens.put(token,new Binding("GET",path,query,generation(),snapshot()));
            return token;
        }
        @Override public boolean preHandle(HttpServletRequest req,HttpServletResponse resp,Object handler)throws Exception{
            if(!(handler instanceof HandlerMethod h)||!h.getBeanType().getName().startsWith(PREFIX))return true;
            verifyLab();
            if(nativeProbe)return true;
            String path=req.getRequestURI();
            String reason;
            if(!enabled)reason="OFF";
            else if(!BOUND.contains(path)||!req.getMethod().equals("GET"))reason="UNBOUND";
            else{
                String supplied=req.getHeader("X-Synthetic-Fence");
                Binding b=supplied==null?null:tokens.get(supplied);
                if(b==null||!b.method().equals(req.getMethod())||!b.path().equals(path)||!Objects.equals(b.query(),req.getQueryString()))reason="BINDING_REQUIRED";
                else if(b.generation()!=generation()||!Objects.equals(b.snapshot(),snapshot()))reason="STALE";
                else return true;
            }
            resp.setStatus(reason.equals("STALE")?409:503);
            resp.setHeader("X-Synthetic-Gate",reason);
            resp.setHeader("X-Synthetic-Handler",h.getBeanType().getSimpleName()+"#"+h.getMethod().getName());
            resp.setHeader("X-Synthetic-Pattern",String.valueOf(req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE)));
            resp.setHeader("Cache-Control","private, no-store");
            resp.setContentType("application/json");
            resp.getWriter().write("{\"code\":"+resp.getStatus()+",\"message\":\""+reason+"\"}");
            return false;
        }
    }
    record Route(String method,String pattern,String handler,String access,String conditions){}
    String access(HandlerMethod h,String method,String path){
        if(ApiAccessPolicy.isPublicApiPath(path))return "PUBLIC_OR_CUSTOM";
        String[] override=ApiAccessPolicy.requiredPermissionOverride(method,path);
        if(override!=null)return String.join(",",override);
        var p=AnnotatedElementUtils.findMergedAnnotation(h.getMethod(),RequirePermissions.class);
        var auth=AnnotatedElementUtils.hasAnnotation(h.getMethod(),AuthenticatedOnly.class);
        if(p==null&&!auth){
            p=AnnotatedElementUtils.findMergedAnnotation(h.getBeanType(),RequirePermissions.class);
            auth=AnnotatedElementUtils.hasAnnotation(h.getBeanType(),AuthenticatedOnly.class);
        }
        return auth?"AUTHENTICATED":p==null?"UNDECLARED":String.join(",",p.value());
    }
    List<Route> inventory(){
        var list=new ArrayList<Route>();
        mappings.getHandlerMethods().forEach((info,h)->{
            if(!h.getBeanType().getName().startsWith(PREFIX))return;
            for(String path:info.getPatternValues())for(var method:info.getMethodsCondition().getMethods()){
                String conditions=info.getParamsCondition()+";"+info.getHeadersCondition()+";"+info.getConsumesCondition()+";"+info.getProducesCondition();
                list.add(new Route(method.name(),path,h.getBeanType().getSimpleName()+"#"+h.getMethod().getName(),
                    access(h,method.name(),sample(path)),conditions));
            }
            assertThat(info.getMethodsCondition().getMethods()).as("explicit methods "+h.getMethod().getName()).isNotEmpty();
        });
        list.sort(Comparator.comparing(Route::method).thenComparing(Route::pattern).thenComparing(Route::handler));
        return list;
    }
    static String sample(String p){
        return p.replace("{action:pause|resume|cancel}","pause").replaceAll("\\{[^}]+}","1").replace("**","synthetic").replace("*","synthetic");
    }
    HttpResponse<String> call(String method,String path,String jwt,String token)throws Exception{
        return call(method,path,jwt,token,false);
    }
    HttpResponse<String> call(String method,String path,String jwt,String token,boolean multipart)throws Exception{
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(10));
        if(jwt!=null)req.header("Authorization","Bearer "+jwt);
        if(token!=null)req.header("X-Synthetic-Fence",token);
        var body=HttpRequest.BodyPublishers.noBody();
        if(multipart){
            req.header("Content-Type","multipart/form-data; boundary=mrrSyntheticFence");
            body=HttpRequest.BodyPublishers.ofString("--mrrSyntheticFence\r\nContent-Disposition: form-data; name=\"file\"; filename=\"synthetic.csv\"\r\nContent-Type: text/csv\r\n\r\nsynthetic\r\n--mrrSyntheticFence--\r\n");
        }
        return client.send(req.method(method,body).build(),HttpResponse.BodyHandlers.ofString());
    }
    String actor(){
        long id=jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES ('synthetic-http-fence','!synthetic-disabled!','ADMIN','active',false) RETURNING id",Long.class);
        var s=new AuthSession();s.setId(id);s.setUsername("synthetic-http-fence");s.setRoleCode("ADMIN");
        s.setPasswordVersion(jdbc.queryForObject("SELECT password_version FROM app.mr_auth_user WHERE id=?",Integer.class,id));
        return JwtUtil.getToken(s);
    }
    Map<String,String> snapshots(){
        Map<String,String> result=new TreeMap<>();
        for(String t:TABLES)result.put(t,jdbc.queryForObject("SELECT md5(coalesce(string_agg(to_jsonb(t)::text,'|' ORDER BY id),'')) FROM app."+t+" t",String.class));
        return result;
    }
    void denied(HttpResponse<String> response,String reason,String handler,String pattern){
        assertThat(response.statusCode()).isEqualTo(reason.equals("STALE")?409:503);
        assertThat(response.headers().firstValue("X-Synthetic-Gate")).contains(reason);
        assertThat(response.headers().firstValue("X-Synthetic-Handler")).contains(handler);
        assertThat(response.headers().firstValue("X-Synthetic-Pattern")).contains(pattern);
        assertThat(response.body()).doesNotContain(BAH,"synthetic-private");
    }
    @Test void inventoryAndAdmission()throws Exception{
        gate.verifyLab();
        assertThat(jdbc.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        for(String table:TABLES)assertThat(jdbc.queryForObject("SELECT count(*) FROM app."+table,Long.class)).isZero();
        jdbc.execute("CREATE TABLE app.mrr_test_http_gate(singleton boolean PRIMARY KEY CHECK(singleton),generation bigint NOT NULL)");
        jdbc.update("INSERT INTO app.mrr_test_http_gate VALUES(true,1)");
        jdbc.update("INSERT INTO app.mr_archive(id,bah,sjh) VALUES (?,?,?)",MASTER,BAH,BAH);
        jdbc.update("INSERT INTO app.mr_patient(archive_id,bah,sjh,name) VALUES (?,?,?,'synthetic-private')",MASTER,BAH,BAH);
        jdbc.update("INSERT INTO app.mr_scan(archive_id,bah,sjh,pages,uploadflag,filename) VALUES (?,?,?,1,1,'synthetic.jpg')",MASTER,BAH,BAH);
        String jwt=actor();
        var routes=inventory();
        assertThat(routes.size()).isGreaterThan(250);
        var lines=new ArrayList<String>();lines.add("method\tpath\thandler\tdeclared_access\tconditions\toff_http\tunbound_http\tnative_anonymous\thead_off");
        var before=snapshots();
        int off=0,unbound=0,anonymous=0,head=0;var unresolved=new ArrayList<String>();
        for(var r:routes){
            String path=sample(r.pattern());
            String offResult,unboundResult,authResult="NOT_RUN",headResult="N/A";
            boolean multipart=r.conditions().contains("multipart/form-data");
            // Conditions are retained in the inventory. No guessed content-type/header
            // semantics or dispatch to an unintended mapping counts as a success.
            gate.enabled=false;
            var response=call(r.method(),path,jwt,null,multipart);
            if(response.headers().firstValue("X-Synthetic-Handler").orElse("").equals(r.handler())&&
                response.headers().firstValue("X-Synthetic-Pattern").orElse("").equals(r.pattern())){
                denied(response,"OFF",r.handler(),r.pattern());off++;offResult="PASS";
                gate.enabled=true;
                response=call(r.method(),path,jwt,"unbound-synthetic-token",multipart);
                denied(response,"UNBOUND",r.handler(),r.pattern());unbound++;unboundResult="PASS";
                if(r.method().equals("GET")){
                    gate.enabled=false;
                    denied(call("HEAD",path,jwt,null),"OFF",r.handler(),r.pattern());head++;headResult="PASS";
                }
                if(!r.access().equals("PUBLIC_OR_CUSTOM")){
                    gate.nativeProbe=true;
                    try{
                        var nativeResponse=call(r.method(),path,null,null,multipart);
                        assertThat(nativeResponse.headers().firstValue("X-Synthetic-Native-Fallback")).isEmpty();
                        assertThat(nativeResponse.statusCode()).as("native anonymous "+r.pattern()).isEqualTo(401);
                        anonymous++;authResult="PASS_401";
                    }finally{gate.nativeProbe=false;}
                }else authResult="CUSTOM_AUTH_NOT_TESTED";
            }else{
                offResult="NOT_REACHED_"+response.statusCode();unboundResult="NOT_RUN";
                unresolved.add(r.method()+" "+r.pattern()+" "+r.handler()+" status="+response.statusCode());
            }
            lines.add(String.join("\t",r.method(),r.pattern(),r.handler(),r.access(),r.conditions(),offResult,unboundResult,authResult,headResult));
        }
        // Enumerated path variants are distinct requests, not extra registered routes.
        var action=routes.stream().filter(r->r.handler().equals("OcrBatchController#action")).findFirst().orElseThrow();
        for(String op:List.of("resume","cancel")){
            gate.enabled=false;
            denied(call("POST",sample(action.pattern()).replace("/pause","/"+op),jwt,null),"OFF",action.handler(),action.pattern());
            gate.enabled=true;
            denied(call("POST",sample(action.pattern()).replace("/pause","/"+op),jwt,null),"UNBOUND",action.handler(),action.pattern());
        }
        assertThat(snapshots()).isEqualTo(before);
        Path output=Path.of("target","http-entry-fence-inventory.tsv");
        Files.write(output,lines);
        System.out.printf("HTTPF_INVENTORY routes=%d handlers=%d off=%d unbound=%d unresolved=%d native_anonymous=%d head_off=%d action_extra=4 core_changes=0%n",routes.size(),routes.stream().map(Route::handler).distinct().count(),off,unbound,unresolved.size(),anonymous,head);
        unresolved.forEach(r->System.out.println("HTTPF_UNRESOLVED "+r));
        gate.enabled=true;
        Map<String,String> paths=new LinkedHashMap<>();
        paths.put(EXACT,"bah="+BAH+"&sjh="+BAH);paths.put(ROOT+MASTER,null);paths.put(ROOT+MASTER+"/scans",null);
        Map<String,String> tokens=new LinkedHashMap<>();
        for(var e:paths.entrySet()){
            String path=e.getKey()+(e.getValue()==null?"":"?"+e.getValue());
            String token=gate.issue(e.getKey(),e.getValue());tokens.put(path,token);
            var ok=call("GET",path,jwt,token);
            assertThat(ok.statusCode()).isEqualTo(200);
            assertThat(json.readTree(ok.body()).path("code").asInt()).isEqualTo(200);
            if(e.getKey().equals(EXACT))assertThat(ok.body()).contains("synthetic-private");
            assertThat(call("GET",path,null,token).statusCode()).isEqualTo(401);
            assertThat(call("GET",path,jwt,null).headers().firstValue("X-Synthetic-Gate")).contains("BINDING_REQUIRED");
        }
        assertThat(snapshots()).isEqualTo(before);
        // Actual source ABA (no value change) advances xmin without a generation bump.
        jdbc.update("UPDATE app.mr_scan SET pages=pages WHERE archive_id=?",MASTER);
        assertThat(snapshots()).isEqualTo(before);
        for(var e:tokens.entrySet()){
            var stale=call("GET",e.getKey(),jwt,e.getValue());
            assertThat(stale.statusCode()).isEqualTo(409);
            assertThat(stale.headers().firstValue("X-Synthetic-Gate")).contains("STALE");
        }
        tokens.clear();
        for(var e:paths.entrySet()){
            String path=e.getKey()+(e.getValue()==null?"":"?"+e.getValue());
            tokens.put(path,gate.issue(e.getKey(),e.getValue()));
            assertThat(call("GET",path,jwt,tokens.get(path)).statusCode()).isEqualTo(200);
        }
        jdbc.update("UPDATE app.mrr_test_http_gate SET generation=generation+1 WHERE singleton");
        for(var e:tokens.entrySet())assertThat(call("GET",e.getKey(),jwt,e.getValue()).statusCode()).isEqualTo(409);
        var wrong=call("GET",ROOT+MASTER+"/scans",jwt,tokens.get(EXACT+"?bah="+BAH+"&sjh="+BAH));
        assertThat(wrong.headers().firstValue("X-Synthetic-Gate")).contains("BINDING_REQUIRED");
        gate.enabled=false;
        for(var e:tokens.entrySet())assertThat(call("GET",e.getKey(),jwt,e.getValue()).headers().firstValue("X-Synthetic-Gate")).contains("OFF");
        assertThat(snapshots()).isEqualTo(before);
        System.out.println("HTTPF_BOUND routes=3 fresh=6 anonymous=3 missing=3 source_aba=3 generation_stale=3 wrong_route=1 off=3 core_changes=0");
        assertThat(unresolved).isEmpty();assertThat(off).isEqualTo(routes.size());assertThat(unbound).isEqualTo(off);
    }
}
