package com.weepwood.imgapi.integration.service;

import com.fasterxml.jackson.databind.*;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.config.ImageProperties;
import java.nio.file.*;
import java.util.zip.ZipInputStream;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.utils.JwtUtil;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.context.annotation.Import(ArchiveRangeFence.Config.class)
@TestPropertySource(properties={
    "server.address=127.0.0.1","management.server.port=-1",
    "mybatis.configuration.map-underscore-to-camel-case=true","mybatis.mapper-locations=classpath*:mapper/*.xml",
    "aes.secret.key=synthetic-test-key-32-characters","app.status.enabled=false",
    "app.log-retention.enabled=false","app.data-quality.enabled=false",
    "app.data-quality.async-enabled=false","app.access-log-partition.copy-enabled=false",
    "mrr.audit.admission.enabled=false","mrr.audit.spool.enabled=false","mrr.audit.gap.enabled=false",
    "mrr.audit.external.strict-intent=true","mrr.integration.enabled=true",
    "mrr.integration.clients[0].client-id=synthetic-client",
    "mrr.integration.clients[0].allowed-ips[0]=127.0.0.1",
    "logging.file.name=${java.io.tmpdir}/mrr-custom-http-synthetic.log"
})
class ArchiveCustomAuthHttpExperiment extends PostgresqlIntegrationTestSupport {
    static final String EXT="/api/v1/external/archive", ISSUE="/api/v1/integration/archive/tickets";
    static final String DOC="/api/v1/documentation/access", SECRET=UUID.randomUUID().toString()+UUID.randomUUID();
    static final String BAH="707001", SJH="707001", NAME="synthetic-private-patient";
    static final String BODY="{\"externalUserId\":\"synthetic-external-user\",\"bah\":\""+BAH+"\",\"sjh\":\""+SJH+"\",\"allowDownload\":false}";
    static final String LOG="app.mr_external_archive_access_log";
    static final String COOKIE="MRR_ARCHIVE_SESSION", DOC_COOKIE="MRR_DOCS_ACCESS";
    @DynamicPropertySource static void syntheticConfig(DynamicPropertyRegistry r){
        r.add("mrr.integration.clients[0].client-id",()->"synthetic-client");
        r.add("mrr.integration.clients[0].allowed-ips[0]",()->"127.0.0.1");
        r.add("mrr.integration.clients[0].secret",()->SECRET);
        r.add("mrr.audit.hmac-key",()->SECRET);
    }
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired ImageProperties imageProperties;
    @Autowired ArchiveRangeFence rangeFence;
    @Autowired com.weepwood.imgapi.service.DeploymentReadinessService readiness;
    final ObjectMapper json=new ObjectMapper();
    final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    final Set<String> visited=new TreeSet<>();
    final Map<String,String> expected=new LinkedHashMap<>();
    int requests,publicReads,invalidExternal,invalidDoc,logoutNoOp,authCases,scopeDenied,failClosed;
    record Response(int status,String trace,byte[] bytes,java.net.http.HttpHeaders headers){
        String body(){return new String(bytes,StandardCharsets.UTF_8);}
    }
    Response call(String method,String path,String body,Map<String,String> headers)throws Exception{
        requests++;visited.add(method+" "+path.split("\\?",2)[0].replaceAll("/image/\\d+$","/image/{id}"));
        var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(10));
        headers.forEach(b::header);
        if(body!=null)b.header("Content-Type","application/json");
        var r=client.send(b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofByteArray());
        return new Response(r.statusCode(),r.headers().firstValue("X-Request-Id").orElse(""),r.body(),r.headers());
    }
    Response get(String p,Map<String,String> h)throws Exception{return call("GET",p,null,h);}
    Response post(String p,String body,Map<String,String> h)throws Exception{return call("POST",p,body,h);}
    JsonNode data(Response r)throws Exception{return json.readTree(r.body()).path("data");}
    void success(Response r)throws Exception{status(r,200);assertThat(json.readTree(r.body()).path("code").asInt()).isEqualTo(200);}
    void status(Response r,int code){assertThat(r.status()).as("expected HTTP %d",code).isEqualTo(code);}
    void privateDataAbsent(Response r){assertThat(r.body()).doesNotContain(NAME,BAH,SJH,SECRET,"synthetic-external-user");}
    long count(String t){return jdbc.queryForObject("SELECT count(*) FROM app."+t,Long.class);}
    Map<String,String> cookie(String name,String value){return Map.of("Cookie",name+"="+value);}
    Map<String,String> doc(String token){var h=new HashMap<String,String>();h.put("X-Original-URI","/docs/internal/");if(token!=null)h.put("Cookie",DOC_COOKIE+"="+token);return h;}
    String hash(String s)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
    Map<String,String> sign(String body,String ts,String nonce,boolean valid)throws Exception{
        var mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        String signature=HexFormat.of().formatHex(mac.doFinal(("POST\n"+ISSUE+"\n"+ts+"\n"+nonce+"\n"+hash(body)).getBytes(StandardCharsets.UTF_8)));
        return Map.of("X-MRR-Client-Id","synthetic-client","X-MRR-Timestamp",ts,"X-MRR-Nonce",nonce,"X-MRR-Signature",valid?signature:"0".repeat(64));
    }
    Map<String,String> sign(String body)throws Exception{return sign(body,Long.toString(Instant.now().getEpochSecond()),UUID.randomUUID().toString(),true);}
    void audit(Response r,String action,String terminal){assertThat(r.trace()).isNotBlank();assertThat(expected.put(r.trace(),action+":"+terminal)).isNull();}
    String issue()throws Exception{return issue(BODY);}
    String issue(String body)throws Exception{
        var r=post(ISSUE,body,sign(body));success(r);audit(r,"TICKET_CREATE","SUCCESS");
        String ticket=data(r).path("ticket").asText();assertThat(ticket).isNotBlank();return ticket;
    }
    String exchange(String ticket)throws Exception{
        var r=post(EXT+"/session",json.writeValueAsString(Map.of("ticket",ticket)),Map.of());success(r);audit(r,"SESSION_CREATE","SUCCESS");
        String h=r.headers().firstValue("Set-Cookie").orElseThrow();assertThat(h).contains("HttpOnly","SameSite=Lax","Path=/api/v1/external/archive");
        return h.split(";",2)[0].substring(COOKIE.length()+1);
    }
    AuthSession actor(String role){
        var a=new AuthSession();a.setUsername("synthetic-"+role);a.setRoleCode(role);a.setStatus("active");return a;
    }
    void publicContract(String forged,String expired)throws Exception{
        String[] paths={"/api/v1/img/hello","/api/v1/public/config/client-environment","/api/v1/public/config/documentation","/api/v1/public/config/login-page",
            "/api/v1/public/status/daily","/api/v1/public/status/developer-mode","/api/v1/public/status/incidents","/api/v1/public/status/minutes","/api/v1/public/status/ping","/api/v1/public/status/summary"};
        for(String p:paths)for(String bearer:Arrays.asList(null,forged,expired)){
            var r=get(p,bearer==null?Map.of():Map.of("Authorization","Bearer "+bearer));success(r);privateDataAbsent(r);
            assertThat(r.headers().firstValue("Set-Cookie")).isEmpty();
            assertThat(data(r).toString()).doesNotContain("\"token\"","password_hash","secret","jdbc:");
            if(p.endsWith("developer-mode")){assertThat(data(r).path("enabled").asBoolean()).isFalse();assertThat(data(r).path("apiPermissionBypassEnabled").asBoolean()).isFalse();}
            if(p.endsWith("/documentation"))assertThat(data(r).size()).isEqualTo(3);
            publicReads++;
        }
    }
    static String tampered(String token){
        int start=token.lastIndexOf('.')+1;
        return token.substring(0,start)+(token.charAt(start)=='A'?'B':'A')+token.substring(start+1);
    }
    void documentation(AuthSession admin,String forged)throws Exception{
        String expired=JwtUtil.getToken(admin,1,JwtUtil.DOCUMENTATION_TOKEN_TYPE);
        Thread.sleep(1100);
        for(String t:Arrays.asList(null,forged,tampered(JwtUtil.getToken(admin,60000,JwtUtil.DOCUMENTATION_TOKEN_TYPE)),expired,JwtUtil.getToken(admin))){
            var r=get(DOC,doc(t));status(r,401);assertThat(r.body()).isEmpty();invalidDoc++;
        }
        status(get(DOC,doc(JwtUtil.getToken(admin,60000,JwtUtil.DOCUMENTATION_TOKEN_TYPE))),204);
        status(get(DOC,doc(JwtUtil.getToken(actor("NURSE"),60000,JwtUtil.DOCUMENTATION_TOKEN_TYPE))),403);
    }
    void auth(String forged,String expired)throws Exception{
        long before=count("mr_auth_user");
        for(String t:Arrays.asList(null,forged,expired)){
            var h=t==null?Map.<String,String>of():Map.of("Authorization","Bearer "+t);
            var bad=post("/api/v1/auth/login","{\"username\":\"synthetic-absent\",\"password\":\"invalid\"}",h);
            assertThat(bad.status()).isBetween(400,499);privateDataAbsent(bad);assertThat(bad.body()).doesNotContain("\"token\"");authCases++;
            var reg=post("/api/v1/auth/register","{\"username\":\"x\",\"password\":\"x\"}",h);
            assertThat(reg.status()).isBetween(400,499);assertThat(reg.body()).doesNotContain("\"token\"");authCases++;
        }
        assertThat(count("mr_auth_user")).isEqualTo(before);
    }
    Response resetDuringBody(String path,Map<String,String> headers)throws Exception{
        return resetDuringBody(path,headers,200);
    }
    Response resetDuringBody(String path,Map<String,String> headers,int expectedStatus)throws Exception{
        requests++;
        visited.add("GET "+path.split("\\?",2)[0].replaceAll("/image/\\d+$","/image/{id}"));
        try(var socket=new java.net.Socket()){
            socket.setReceiveBufferSize(1024);
            socket.setSoTimeout(5000);
            socket.setSoLinger(true,0);
            socket.connect(new java.net.InetSocketAddress("127.0.0.1",port),2000);
            var request=new StringBuilder("GET "+path+" HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n");
            headers.forEach((k,v)->request.append(k).append(": ").append(v).append("\r\n"));
            socket.getOutputStream().write(request.append("\r\n").toString().getBytes(StandardCharsets.US_ASCII));
            var in=socket.getInputStream();
            var head=new java.io.ByteArrayOutputStream();
            int ending=0;
            while(ending!=0x0d0a0d0a){
                int next=in.read();if(next<0||head.size()>=16384)throw new AssertionError("Incomplete HTTP headers");
                head.write(next);ending=(ending<<8)|next;
            }
            var lines=head.toString(StandardCharsets.US_ASCII).split("\r\n");
            int code=Integer.parseInt(lines[0].split(" ")[1]);
            var responseHeaders=new TreeMap<String,List<String>>(String.CASE_INSENSITIVE_ORDER);
            for(int i=1;i<lines.length;i++){
                int colon=lines[i].indexOf(':');
                if(colon>0)responseHeaders.computeIfAbsent(lines[i].substring(0,colon),k->new ArrayList<>()).add(lines[i].substring(colon+1).trim());
            }
            var h=java.net.http.HttpHeaders.of(responseHeaders,(k,v)->true);
            assertThat(code).isEqualTo(expectedStatus);
            assertThat(h.firstValue("Cache-Control").orElse("")).contains("no-store");
            byte[] prefix=in.readNBytes(1024);
            assertThat(prefix).hasSize(1024);
            assertThat(h.firstValue("Content-Length").map(Long::parseLong).orElse(Long.MAX_VALUE)).isGreaterThan(prefix.length);
            // Slow receive window plus a large incompressible file ensures the client has not consumed the body.
            Thread.sleep(100);
            return new Response(code,h.firstValue("X-Request-Id").orElseThrow(),prefix,h);
        } // SO_LINGER=0 sends a real TCP reset, not a mocked OutputStream exception.
    }
    void awaitPair(Response response,String action,String terminal)throws Exception{
        audit(response,action,terminal);
        long deadline=System.nanoTime()+Duration.ofSeconds(10).toNanos();
        List<String> results;
        do{
            results=jdbc.queryForList("SELECT result FROM "+LOG+" WHERE request_id=? AND action=? ORDER BY id",String.class,response.trace(),action);
            if(results.size()>=2)break;
            Thread.sleep(25);
        }while(System.nanoTime()<deadline);
        assertThat(results).as("durable stream outcome").containsExactly("INTENT",terminal);
    }
    void checkZip(Response zip,byte[] fixture)throws Exception{
        status(zip,200);
        assertThat(zip.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        try(var stream=new ZipInputStream(new java.io.ByteArrayInputStream(zip.bytes()))){
            assertThat(stream.getNextEntry()).isNotNull();
            assertThat(stream.readAllBytes()).isEqualTo(fixture);
            assertThat(stream.getNextEntry()).isNull();
        }
    }
    void actualDisconnects(Path file,byte[] original,String imagePath,String zipPath,Map<String,String> headers)throws Exception{
        byte[] payload=new byte[32*1024*1024];
        new Random(20261212L).nextBytes(payload);
        System.arraycopy(original,0,payload,0,original.length);
        long archives=count("mr_archive"),scans=count("mr_scan"),patients=count("mr_patient");
        long tickets=count("mr_external_archive_ticket"),sessions=count("mr_external_archive_session");
        var facts=jdbc.queryForList("SELECT to_jsonb(s)::text FROM app.mr_scan s ORDER BY id",String.class);
        Files.write(file,payload);
        try{
            for(var pair:List.of(Map.entry(imagePath,"IMAGE_VIEW"),Map.entry(zipPath,"ARCHIVE_DOWNLOAD"))){
                var aborted=resetDuringBody(pair.getKey(),headers);
                awaitPair(aborted,pair.getValue(),"FAILED");
                for(int attempt=0;attempt<2;attempt++){
                    var retry=get(pair.getKey(),headers);
                    if(pair.getValue().equals("IMAGE_VIEW")){
                        status(retry,200);assertThat(retry.bytes()).isEqualTo(payload);
                    }else checkZip(retry,payload);
                    awaitPair(retry,pair.getValue(),"SUCCESS");
                }
            }
            // Repeating reads is not replaying a write command; each new HTTP attempt has its own audit pair.
            assertThat(count("mr_archive")).isEqualTo(archives);assertThat(count("mr_scan")).isEqualTo(scans);
            assertThat(count("mr_patient")).isEqualTo(patients);assertThat(count("mr_external_archive_ticket")).isEqualTo(tickets);
            assertThat(count("mr_external_archive_session")).isEqualTo(sessions);
            assertThat(jdbc.queryForList("SELECT to_jsonb(s)::text FROM app.mr_scan s ORDER BY id",String.class)).isEqualTo(facts);
            assertThat(Files.readAllBytes(file)).isEqualTo(payload);
            System.out.println("HTTP_DISCONNECT routes=2 bytes_per_source=33554432 resets=2 prefix_bytes=1024 failed_pairs=2 successful_retries=4 retry_pairs=4 duplicate_events=0");
        }finally{Files.write(file,original);}
    }
    static double percentile(long[] values,double percentile){
        long[] sorted=values.clone();
        Arrays.sort(sorted);
        int index=(int)Math.ceil(percentile*sorted.length)-1;
        return sorted[Math.max(0,Math.min(index,sorted.length-1))]/1_000_000.0;
    }
    void deliveryPerformance(Path file,byte[] original,String imagePath,String zipPath,Map<String,String> headers)throws Exception{
        byte[] payload=new byte[8*1024*1024];
        new Random(20261231L).nextBytes(payload);
        System.arraycopy(original,0,payload,0,original.length);
        Files.write(file,payload);
        try{
            for(var pair:List.of(Map.entry(imagePath,"IMAGE_VIEW"),Map.entry(zipPath,"ARCHIVE_DOWNLOAD"))){
                long[] elapsed=new long[3];
                for(int i=0;i<elapsed.length;i++){
                    long started=System.nanoTime();
                    var response=get(pair.getKey(),headers);
                    elapsed[i]=System.nanoTime()-started;
                    if(pair.getValue().equals("IMAGE_VIEW")){
                        status(response,200);assertThat(response.bytes()).isEqualTo(payload);
                    }else checkZip(response,payload);
                    awaitPair(response,pair.getValue(),"SUCCESS");
                }
                double p50=percentile(elapsed,.50),p95=percentile(elapsed,.95);
                double throughput=payload.length*3.0/(Arrays.stream(elapsed).sum()/1_000_000_000.0)/1024/1024;
                System.out.printf("MRR_STAGE3_PERF route=%s requests=3 bytes=%d p50_ms=%.2f p95_ms=%.2f throughput_mib_s=%.2f%n",
                    pair.getValue().equals("IMAGE_VIEW")?"image":"zip",payload.length,p50,p95,throughput);
            }
        }finally{Files.write(file,original);}
    }
    void revokeDuringBody(Path file,byte[] original,String imagePath,String session)throws Exception{
        byte[] payload=new byte[32*1024*1024];
        new Random(20261230L).nextBytes(payload);
        System.arraycopy(original,0,payload,0,original.length);
        Files.write(file,payload);
        requests++;
        visited.add("GET "+imagePath.split("\\?",2)[0].replaceAll("/image/\\d+$","/image/{id}"));
        try(var socket=new java.net.Socket()){
            socket.setReceiveBufferSize(1024);
            socket.setSoTimeout(10000);
            socket.connect(new java.net.InetSocketAddress("127.0.0.1",port),2000);
            var request="GET "+imagePath+" HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\nCookie: "+COOKIE+"="+session+"\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            var in=socket.getInputStream();
            var head=new java.io.ByteArrayOutputStream();
            int ending=0;
            while(ending!=0x0d0a0d0a){
                int next=in.read();
                if(next<0||head.size()>=16384)throw new AssertionError("Incomplete HTTP headers");
                head.write(next);ending=(ending<<8)|next;
            }
            var lines=head.toString(StandardCharsets.US_ASCII).split("\\r\\n");
            int code=Integer.parseInt(lines[0].split(" ")[1]);
            var responseHeaders=new TreeMap<String,List<String>>(String.CASE_INSENSITIVE_ORDER);
            for(int i=1;i<lines.length;i++){
                int colon=lines[i].indexOf(':');
                if(colon>0)responseHeaders.computeIfAbsent(lines[i].substring(0,colon),k->new ArrayList<>()).add(lines[i].substring(colon+1).trim());
            }
            var h=java.net.http.HttpHeaders.of(responseHeaders,(k,v)->true);
            assertThat(code).isEqualTo(200);
            byte[] prefix=in.readNBytes(1024);
            assertThat(prefix).hasSize(1024);
            long revokedAt=System.nanoTime();
            assertThat(jdbc.update("UPDATE app.mr_external_archive_session SET revoked_at=clock_timestamp() WHERE session_hash=?",hash(session))).isEqualTo(1);
            long received=prefix.length,afterRevoke=0;
            byte[] buffer=new byte[16*1024];
            int read;
            while((read=in.read(buffer))>=0){received+=read;afterRevoke+=read;}
            long stoppedAt=System.nanoTime();
            double stopMs=(stoppedAt-revokedAt)/1_000_000.0;
            var response=new Response(code,h.firstValue("X-Request-Id").orElseThrow(),prefix,h);
            awaitPair(response,"IMAGE_VIEW","FAILED");
            assertThat(afterRevoke).as("bytes delivered after the session was revoked").isLessThanOrEqualTo(4L*1024*1024);
            assertThat(stopMs).as("synthetic revoke stop latency").isLessThan(5000.0);
            System.out.printf("MRR_STAGE3_REVOKE total_bytes=%d after_revoke_bytes=%d stop_ms=%.2f bound_bytes=%d bound_ms=5000 window_bytes=%d%n",
                received,afterRevoke,stopMs,4L*1024*1024,1024*1024,1024);
        }finally{Files.write(file,original);}
    }
    Map<String,String> rangeHeaders(String session,String range){
        var headers=new HashMap<>(cookie(COOKIE,session));
        if(range!=null)headers.put("Range",range);
        return headers;
    }
    void rangePart(Response response,byte[] payload,int start,int end)throws Exception{
        status(response,206);
        assertThat(response.headers().firstValue("Content-Range")).contains("bytes "+start+"-"+end+"/"+payload.length);
        assertThat(response.headers().firstValue("Content-Length")).contains(Integer.toString(end-start+1));
        assertThat(response.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        assertThat(response.bytes()).isEqualTo(Arrays.copyOfRange(payload,start,end+1));
        awaitPair(response,"IMAGE_VIEW","SUCCESS");
    }
    void staleRange(String path,String session,String range)throws Exception{
        staleRangeResponse(get(path,rangeHeaders(session,range)));
    }
    void staleRangeResponse(Response rejected)throws Exception{
        assertThat(rejected.status()).as("stale range must fail closed").isIn(401,409);
        if(rejected.status()==401){
            privateDataAbsent(rejected);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM "+LOG+" WHERE request_id=?",Long.class,rejected.trace())).isZero();
            return;
        }
        assertThat(rejected.bytes()).isEmpty();
        assertThat(rejected.headers().firstValue("Content-Range")).isEmpty();
        assertThat(rejected.headers().firstValue("X-Synthetic-Range-Fence")).contains("STALE_OR_UNBOUND");
        awaitPair(rejected,"IMAGE_VIEW","DENIED");
    }
    void actualRanges(Path file,byte[] original,String path,int image,String session)throws Exception{
        byte[] payload=new byte[32*1024*1024];
        new Random(20261213L).nextBytes(payload);
        System.arraycopy(original,0,payload,0,original.length);
        Files.write(file,payload);
        rangeFence.setup(file,image);
        try{
            rangeFence.bind(session);
            var aborted=resetDuringBody(path,rangeHeaders(session,"bytes=0-"),206);
            assertThat(aborted.headers().firstValue("Content-Range")).contains("bytes 0-"+(payload.length-1)+"/"+payload.length);
            assertThat(aborted.bytes()).isEqualTo(Arrays.copyOf(payload,1024));
            awaitPair(aborted,"IMAGE_VIEW","FAILED");
            var resumed=get(path,rangeHeaders(session,"bytes=1024-"));
            rangePart(resumed,payload,1024,payload.length-1);
            var digest=MessageDigest.getInstance("SHA-256");digest.update(aborted.bytes());digest.update(resumed.bytes());
            assertThat(digest.digest()).isEqualTo(MessageDigest.getInstance("SHA-256").digest(payload));
            rangePart(get(path,rangeHeaders(session,"bytes=0-1023")),payload,0,1023);
            rangePart(get(path,rangeHeaders(session,"bytes=-1024")),payload,payload.length-1024,payload.length-1);
            var invalid=get(path,rangeHeaders(session,"bytes="+payload.length+"-"));
            status(invalid,416);assertThat(invalid.bytes()).isEmpty();
            assertThat(invalid.headers().firstValue("Content-Range")).contains("bytes */"+payload.length);
            awaitPair(invalid,"IMAGE_VIEW","FAILED");
            var ifRange=rangeHeaders(session,"bytes=1024-");ifRange.put("If-Range","\"synthetic-unverified\"");
            var fallback=get(path,ifRange);status(fallback,200);
            assertThat(fallback.bytes()).isEqualTo(payload);assertThat(fallback.headers().firstValue("Content-Range")).isEmpty();
            awaitPair(fallback,"IMAGE_VIEW","SUCCESS");
            // Source row ABA, identical bytes: the old snapshot must not be refreshed.
            jdbc.update("UPDATE app.mr_scan SET pages=2 WHERE id=?",image);
            jdbc.update("UPDATE app.mr_scan SET pages=1 WHERE id=?",image);
            staleRange(path,session,"bytes=1024-");
            staleRange(path,session,null);
            var staleIfRange=rangeHeaders(session,"bytes=1024-");staleIfRange.put("If-Range","\"synthetic-unverified\"");
            staleRangeResponse(get(path,staleIfRange));
            String fresh=exchange(issue(BODY.replace("false","true")));
            staleRange(path,fresh,"bytes=1024-");
            rangeFence.bind(fresh);
            rangePart(get(path,rangeHeaders(fresh,"bytes=1024-2047")),payload,1024,2047);
            // Same-size replacement without a DB change: digest must reject old continuation.
            payload[2048]^=1;Files.write(file,payload);
            staleRange(path,fresh,"bytes=2048-");
            String latest=exchange(issue(BODY.replace("false","true")));
            rangeFence.bind(latest);
            rangePart(get(path,rangeHeaders(latest,"bytes=2048-3071")),payload,2048,3071);
            staleRange(path,session,"bytes=0-");
            // A master-row version change with an unchanged scan and unchanged file also invalidates.
            jdbc.update("UPDATE app.mr_archive SET sjh=sjh WHERE id=(SELECT archive_id FROM app.mr_scan WHERE id=?)",image);
            staleRange(path,latest,"bytes=3072-");
            assertThat(count("mr_archive")).isEqualTo(1);assertThat(count("mr_scan")).isEqualTo(1);
            System.out.println("HTTP_RANGE source_bytes=33554432 reset=1 resumed_sha256=1 partial_success=5 invalid_range=1 if_range_full=1 stale_or_unbound=7 fresh_bindings=2 range_pairs=15");
        }finally{rangeFence.close();Files.write(file,original);}
    }
    static void awaitRace(java.util.concurrent.CountDownLatch latch){
        try{
            if(!latch.await(5,java.util.concurrent.TimeUnit.SECONDS))throw new IllegalStateException("Race deadline");
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
    }
    void reproduceRangeCheckOpenGap(Path file,byte[] original,String path,int image,String session)throws Exception{
        byte[] before={37,1,2,3},after={99,1,2,3};
        Files.write(file,before);
        rangeFence.setup(file,image);
        var checked=new java.util.concurrent.CountDownLatch(1);
        var changed=new java.util.concurrent.CountDownLatch(1);
        var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{
            rangeFence.bind(session);
            rangeFence.afterValidCheck=()->{checked.countDown();awaitRace(changed);};
            // HTTP request runs in another thread, pauses after validation but before actual controller.
            var pending=pool.submit(()->get(path,rangeHeaders(session,"bytes=0-0")));
            awaitRace(checked);
            Files.write(file,after); // same size; old binding already checked
            changed.countDown();
            var leaked=pending.get(10,java.util.concurrent.TimeUnit.SECONDS);
            status(leaked,206);assertThat(leaked.bytes()).containsExactly(after[0]);
            assertThat(leaked.bytes()).isNotEqualTo(new byte[]{before[0]});
            awaitPair(leaked,"IMAGE_VIEW","SUCCESS");
            rangeFence.afterValidCheck=()->{};
            staleRange(path,session,"bytes=0-0");
            System.out.println("HTTP_TOCTOU legacy_stale_disclosure=1 post_change_reject=1 audit_pairs=2");
        }finally{
            changed.countDown();pool.shutdownNow();
            assertThat(pool.awaitTermination(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            rangeFence.afterValidCheck=()->{};rangeFence.close();Files.write(file,original);
        }
    }
    @Test void actualPublicAndExternalHttp()throws Exception{
        assertThat(Boolean.getBoolean("mrr.test.http.custom.synthetic")).isTrue();
        assertThat(jdbc.queryForObject("SHOW data_directory",String.class)).matches(".*/mrr-it-[^/]+/data");
        assertThat(jdbc.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        for(String t:List.of("mr_archive","mr_patient","mr_scan","mr_external_archive_ticket","mr_external_archive_session","mr_external_archive_access_log"))assertThat(count(t)).isZero();
        long id=jdbc.queryForObject("INSERT INTO app.mr_archive(bah,sjh) VALUES (?,?) RETURNING id",Long.class,BAH,SJH);
        jdbc.update("INSERT INTO app.mr_patient(archive_id,bah,sjh,name) VALUES (?,?,?,?)",id,BAH,SJH,NAME);
        int image=jdbc.queryForObject("INSERT INTO app.mr_scan(archive_id,bah,sjh,filename,folder,pages,uploadflag) VALUES (?,?,?,'synthetic.png','synthetic',1,1) RETURNING id",Integer.class,id,BAH,SJH);
        Path lab=Path.of(jdbc.queryForObject("SHOW data_directory",String.class)).getParent();
        Path imageRoot=Files.createDirectory(lab.resolve("synthetic-images"));
        byte[] pixels=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aNioAAAAASUVORK5CYII=");
        Path file=imageRoot.resolve("synthetic.png");
        Files.write(file,pixels);
        imageProperties.setBasePath(imageRoot.toString());
        jdbc.update("UPDATE app.mr_scan SET source_type='LOCAL',source_ref='synthetic.png' WHERE id=?",image);
        var admin=actor("ADMIN");
        String forged=tampered(JwtUtil.getToken(admin)),expired=JwtUtil.getToken(admin,1);
        Thread.sleep(1100);
        publicContract(forged,expired);
        documentation(admin,forged);
        // First demonstrate the real readiness interlock, then supply a reachable
        // synthetic loopback source and run the actual health check without stubbing.
        var initial=post("/api/v1/auth/register","{}",Map.of());
        status(initial,503);
        var source=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        source.createContext("/",exchange->{exchange.sendResponseHeaders(204,-1);exchange.close();});
        source.start();
        try{
            imageProperties.setUrl("http://127.0.0.1:"+source.getAddress().getPort());
            readiness.refreshSnapshot();
            assertThat(readiness.isReadOnly()).isFalse();
            auth(forged,expired);
        }finally{source.stop(0);}
        System.out.println("CUSTOM_AUTH_HEALTH degraded_register=1 healthy_validation=6");
        for(var h:List.of(Map.<String,String>of(),sign(BODY,Long.toString(Instant.now().getEpochSecond()),"synthetic-invalid",false),sign(BODY,Long.toString(Instant.now().getEpochSecond()-600),"synthetic-expired",true))){
            var r=post(ISSUE,BODY,h);status(r,401);privateDataAbsent(r);invalidExternal++;
        }
        assertThat(count("mr_external_archive_ticket")).isZero();
        var headers=sign(BODY);
        var issued=post(ISSUE,BODY,headers);success(issued);audit(issued,"TICKET_CREATE","SUCCESS");
        String ticket=data(issued).path("ticket").asText();
        status(post(ISSUE,BODY,headers),409);invalidExternal++;
        status(post(EXT+"/session","{}",Map.of()),400);invalidExternal++;
        status(post(EXT+"/session","{\"ticket\":\"synthetic-invalid\"}",Map.of()),401);invalidExternal++;
        String expiredTicket=issue();
        jdbc.update("UPDATE app.mr_external_archive_ticket SET expires_at=NOW()-interval '1 minute' WHERE ticket_hash=?",hash(expiredTicket));
        status(post(EXT+"/session",json.writeValueAsString(Map.of("ticket",expiredTicket)),Map.of()),401);invalidExternal++;
        String session=exchange(ticket);
        status(post(EXT+"/session",json.writeValueAsString(Map.of("ticket",ticket)),Map.of()),401);invalidExternal++;
        String expiredSession=exchange(issue());
        jdbc.update("UPDATE app.mr_external_archive_session SET expires_at=NOW()-interval '1 minute' WHERE session_hash=?",hash(expiredSession));
        String q="?bah="+BAH+"&sjh="+SJH;
        String[] reads={EXT+"/context",EXT+"/images"+q,EXT+"/image/"+image,EXT+"/download"+q};
        for(String path:reads)for(String t:Arrays.asList(null,forged,expiredSession)){
            var r=get(path,t==null?Map.of():cookie(COOKIE,t));status(r,401);privateDataAbsent(r);invalidExternal++;
        }
        var h=cookie(COOKIE,session);
        var ctx=get(reads[0],h);success(ctx);audit(ctx,"SESSION_CONTEXT","SUCCESS");
        var list=get(reads[1],h);success(list);assertThat(data(list).size()).isEqualTo(1);audit(list,"ARCHIVE_VIEW","SUCCESS");
        status(get(reads[3],h),403);scopeDenied++;
        var denied=get(EXT+"/images?bah=707002&sjh=707002",h);status(denied,403);privateDataAbsent(denied);scopeDenied++;
        String downloading=exchange(issue(BODY.replace("false","true")));
        var downloadCookie=cookie(COOKIE,downloading);
        var img=get(reads[2],downloadCookie);status(img,200);
        assertThat(img.bytes()).isEqualTo(pixels);audit(img,"IMAGE_VIEW","SUCCESS");
        assertThat(img.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        var zip=get(reads[3],downloadCookie);status(zip,200);audit(zip,"ARCHIVE_DOWNLOAD","SUCCESS");
        assertThat(zip.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        try(var stream=new ZipInputStream(new java.io.ByteArrayInputStream(zip.bytes()))){
            assertThat(stream.getNextEntry()).isNotNull();assertThat(stream.readAllBytes()).isEqualTo(pixels);assertThat(stream.getNextEntry()).isNull();
        }
        if(Boolean.getBoolean("mrr.test.http.delivery.performance.synthetic"))deliveryPerformance(file,pixels,reads[2],reads[3],downloadCookie);
        if(Boolean.getBoolean("mrr.test.http.revoke.synthetic")){
            String revoking=exchange(issue(BODY.replace("false","true")));
            revokeDuringBody(file,pixels,reads[2],revoking);
        }
        if(Boolean.getBoolean("mrr.test.http.disconnect.synthetic"))actualDisconnects(file,pixels,reads[2],reads[3],downloadCookie);
        if(Boolean.getBoolean("mrr.test.http.range.synthetic"))actualRanges(file,pixels,reads[2],image,downloading);
        if(Boolean.getBoolean("mrr.test.http.toctou.synthetic"))reproduceRangeCheckOpenGap(file,pixels,reads[2],image,downloading);
        // Range and source-fence checks intentionally advance row versions. Start
        // the final fail-closed pass with a fresh explicit grant after those edits.
        var verificationCookie=cookie(COOKIE,exchange(issue(BODY.replace("false","true"))));
        String[] actions={"SESSION_CONTEXT","ARCHIVE_VIEW","IMAGE_VIEW","ARCHIVE_DOWNLOAD"};
        for(int i=0;i<actions.length;i++){
            jdbc.execute("ALTER TABLE "+LOG+" ADD CONSTRAINT synthetic_deny_intent CHECK (result <> 'INTENT' OR action <> '"+actions[i]+"') NOT VALID");
            try{
                var blocked=get(reads[i],verificationCookie);status(blocked,503);privateDataAbsent(blocked);failClosed++;
                assertThat(jdbc.queryForObject("SELECT count(*) FROM "+LOG+" WHERE request_id=?",Long.class,blocked.trace())).isZero();
            }finally{jdbc.execute("ALTER TABLE "+LOG+" DROP CONSTRAINT synthetic_deny_intent");}
        }
        var downloadLogout=post(EXT+"/logout","{}",verificationCookie);success(downloadLogout);audit(downloadLogout,"SESSION_LOGOUT","SUCCESS");
        for(String t:Arrays.asList(null,forged,expiredSession)){
            var r=post(EXT+"/logout","{}",t==null?Map.of():cookie(COOKIE,t));success(r);
            assertThat(r.headers().firstValue("Set-Cookie").orElseThrow()).contains("Max-Age=0");logoutNoOp++;
        }
        var logoutCookie=cookie(COOKIE,exchange(issue(BODY.replace("false","true"))));
        var logout=post(EXT+"/logout","{}",logoutCookie);success(logout);audit(logout,"SESSION_LOGOUT","SUCCESS");
        for(String path:reads){var r=get(path,logoutCookie);status(r,401);privateDataAbsent(r);invalidExternal++;}
        long deadline=System.nanoTime()+Duration.ofSeconds(5).toNanos();
        while(count("mr_external_archive_access_log")<2L*expected.size()&&System.nanoTime()<deadline)Thread.sleep(25);
        for(var e:expected.entrySet()){
            var audit=jdbc.queryForList("SELECT action,result,client_id,external_user_id FROM "+LOG+" WHERE request_id=?",e.getKey());
            assertThat(audit).hasSize(2);
            var parts=e.getValue().split(":");
            assertThat(audit).allSatisfy(row->{assertThat(row.get("action")).isEqualTo(parts[0]);assertThat(row.get("client_id")).isEqualTo("synthetic-client");assertThat(row.get("external_user_id")).isEqualTo("synthetic-external-user");});
            assertThat(audit.stream().map(row->row.get("result")).toList()).containsExactlyInAnyOrder("INTENT",parts[1]);
        }
        assertThat(count("mr_external_archive_access_log")).isEqualTo(2L*expected.size());
        assertThat(count("mr_archive")).isEqualTo(1);assertThat(count("mr_scan")).isEqualTo(1);assertThat(count("mr_patient")).isEqualTo(1);
        Files.delete(file);Files.delete(imageRoot);
        assertThat(visited).hasSize(20);
        System.out.printf("CUSTOM_RESULT routes=%d requests=%d public=%d doc_invalid=%d external_invalid=%d scope_denied=%d logout_noop=%d auth_cases=%d fail_closed=%d audit_pairs=%d audit_events=%d%n",visited.size(),requests,publicReads,invalidDoc,invalidExternal,scopeDenied,logoutNoOp,authCases,failClosed,expected.size(),count("mr_external_archive_access_log"));
        for(String route:visited)System.out.println("CUSTOM_ROUTE "+route);
    }
}
