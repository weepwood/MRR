package com.weepwood.imgapi.integration.service;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.security.TokenBlacklist;
import com.weepwood.imgapi.utils.JwtUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

/** Explicit local synthetic experiment; no new handler or production switch. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
    "server.address=127.0.0.1", "management.server.port=-1",
    "aes.secret.key=synthetic-test-key-32-characters",
    "app.status.enabled=false", "app.log-retention.enabled=false",
    "app.data-quality.enabled=false", "app.data-quality.async-enabled=false",
    "app.access-log-partition.copy-enabled=false",
    "logging.file.name=${java.io.tmpdir}/mrr-r3-http-synthetic.log"
})
class ArchiveReadHttpExperiment extends PostgresqlIntegrationTestSupport {
    private static final long BASE = 9_007_199_254_740_992L;
    private static final String PREFIX = "/api/v1/system/data-relations";
    private static final String ROWS = PREFIX + "/reconciliation/rows?kind=MASTER";
    private static final String NAME = "synthetic-r3-private-patient";
    private static final String BAH = "10100291", SJH = "7400291";
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired TokenBlacklist blacklist;
    @Autowired com.weepwood.imgapi.security.MedicalAccess access;
    @Autowired javax.sql.DataSource datasource;
    @Autowired com.weepwood.imgapi.service.ArchiveReconciliationService legacy;
    @Autowired org.springframework.transaction.PlatformTransactionManager manager;
    private int dualPages, dualRows;

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private void guard() {
        assertThat(Boolean.getBoolean("mrr.test.r3.http.synthetic")).isTrue();
        assertThat(jdbc.queryForObject("SELECT current_setting('data_directory')", String.class))
            .matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_archive", Long.class)).isZero();
    }
    private record Actor(long id,String token) {}
    private Actor actor(String role, String permissions) {
        if (permissions != null) {
            jdbc.update("INSERT INTO app.mr_auth_role(code,name,permissions) VALUES (?,?,?)",role,role,permissions);
        }
        String username = "synthetic-r3-" + role;
        long id = jdbc.queryForObject("""
            INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password)
            VALUES (?,'!synthetic-disabled!',?,'active',false) RETURNING id
            """,Long.class,username,role);
        var session = new AuthSession();
        session.setId(id); session.setUsername(username); session.setRoleCode(role);
        session.setPasswordVersion(jdbc.queryForObject("SELECT password_version FROM app.mr_auth_user WHERE id=?",Integer.class,id));
        return new Actor(id,JwtUtil.getToken(session));
    }
    private HttpResponse<String> get(String path, String token, int status) throws Exception {
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(10));
        if(token!=null)req.header("Authorization","Bearer "+token);
        var result=client.send(req.GET().build(),HttpResponse.BodyHandlers.ofString());
        assertThat(result.statusCode()).as(path).isEqualTo(status);
        if(status>=400) assertThat(result.body()).doesNotContain(NAME,BAH,SJH,"patientname","password_hash");
        return result;
    }
    private JsonNode data(HttpResponse<String> response) throws Exception {
        return json.readTree(response.body()).path("data");
    }
    private void audit(HttpResponse<String> response, long actor, boolean paired) throws Exception {
        String trace=response.headers().firstValue("X-Request-Id").orElseThrow();
        List<Map<String,Object>> events=List.of();
        for(int i=0;i<100;i++){
            events=jdbc.queryForList("SELECT phase,actor_id,correlation_id,observation,http_status,target FROM app.medical_audit_event WHERE request_id=? ORDER BY phase",trace);
            if(!paired||events.size()>=2)break;
            Thread.sleep(20);
        }
        if(!paired){assertThat(events).isEmpty();return;}
        assertThat(events).hasSize(2);
        assertThat(events.get(0).get("phase")).isEqualTo("INTENT");
        assertThat(events.get(1).get("phase")).isEqualTo("OUTCOME");
        assertThat(events.get(0).get("correlation_id")).isEqualTo(events.get(1).get("correlation_id"));
        assertThat(events.get(0).get("actor_id")).isEqualTo(actor);
        assertThat(events.get(1).get("actor_id")).isEqualTo(actor);
        assertThat(events.get(0).get("observation")).isEqualTo("ADMITTED");
        assertThat(events.get(1).get("observation")).isEqualTo("HTTP_COMPLETED");
        assertThat(String.valueOf(events.get(1).get("http_status"))).isEqualTo(""+response.statusCode());
        assertThat(events.toString()).doesNotContain(NAME,BAH,SJH);
    }

    @Test void rolesAuditAndRevocation() throws Exception {
        guard();
        long master=BASE+1;
        jdbc.update("INSERT INTO app.mr_archive(id,bah,sjh) VALUES (?,?,?)",master,BAH,SJH);
        jdbc.update("INSERT INTO app.mr_patient(archive_id,bah,sjh,name,department) VALUES (?,?,?,?,?)",master,BAH,SJH,NAME,"synthetic-department");
        int source=jdbc.queryForObject("INSERT INTO app.mr_statistics(archive_id,bah,sjh,patientname) VALUES (?,?,?,?) RETURNING id",Integer.class,master,BAH,SJH,NAME);
        String[] paths={ROWS,PREFIX+"/reconciliation/master/"+master+"/support",
            PREFIX+"/reconciliation/sources/STATISTICS/"+source+"/fusion-preview",
            PREFIX+"/archives/"+master,PREFIX+"/archives/"+master+"/scans",
            "/api/v1/search/archive-patient/"+master+"?bah="+BAH+"&sjh="+SJH};
        String[][] roles={
            {"ADMIN",null,"111"},{"DOCTOR",null,"001"},{"NURSE",null,"001"},{"READER",null,"000"},
            {"R3_M","system:manage,record:manage","110"},
            {"R3_R","system:manage,record:manage,search:read","111"},
            {"R3_D","system:read,record:read,search:read","011"},
            {"R3_P","record:read,search:read","001"},
            {"R3_SM","system:manage","000"},{"R3_RM","record:manage","000"},
            {"R3_RR","record:read","000"},{"R3_SR","search:read","000"}
        };
        int allowed=0,denied=0,pairs=0;
        Actor full=null;
        try {
            for(var role:roles){
                var user=actor(role[0],role[1]);
                if(role[0].equals("R3_R"))full=user;
                for(int i=0;i<paths.length;i++){
                    boolean permit=role[2].charAt(i<3?0:i<5?1:2)=='1';
                    var response=get(paths[i],user.token(),permit?200:403);
                    if(permit)allowed++;else denied++;
                    boolean disclosure=permit&&(i<3||i==5);
                    audit(response,user.id(),disclosure);
                    if(disclosure)pairs++;
                    if(permit&&i==5)assertThat(data(response).path("patient").path("name").asText()).isEqualTo(NAME);
                    if(permit&&i<3)assertThat(response.body()).doesNotContain(NAME,BAH,SJH);
                }
            }
            for(String path:paths){audit(get(path,null,401),0,false);audit(get(path,"invalid-synthetic-jwt",401),0,false);}
            assertThat(full).isNotNull();
            jdbc.update("UPDATE app.mr_auth_role SET permissions='system:read' WHERE code='R3_R'");
            for(String path:paths)audit(get(path,full.token(),403),full.id(),false);
            jdbc.update("UPDATE app.mr_auth_role SET permissions='system:manage,record:manage,search:read' WHERE code='R3_R'");
            var revoked=JwtUtil.verifyToken(full.token());
            blacklist.revoke(revoked.jti(),revoked.expiresAtMillis());
            for(String path:paths)audit(get(path,full.token(),401),full.id(),false);
            var disabled=actor("R3_DISABLED","system:manage,record:manage,search:read");
            jdbc.update("UPDATE app.mr_auth_user SET status='disabled' WHERE id=?",disabled.id());
            for(String path:paths)audit(get(path,disabled.token(),401),disabled.id(),false);
            var change=actor("R3_CHANGE","system:manage,record:manage,search:read");
            jdbc.update("UPDATE app.mr_auth_user SET must_change_password=true WHERE id=?",change.id());
            for(String path:paths)audit(get(path,change.token(),428),change.id(),false);
            var admin=actor("R3_ERR","system:manage,record:manage,search:read");
            audit(get(PREFIX+"/reconciliation/master/"+(BASE+99)+"/support",admin.token(),404),admin.id(),true);
            audit(get(ROWS+"&limit=0",admin.token(),400),admin.id(),true);
            var cross=get("/api/v1/search/archive-patient/"+master+"?bah="+BAH+"&sjh=7400292",admin.token(),200);
            assertThat(data(cross).path("state").asText()).isEqualTo("REVIEW_REQUIRED");
            assertThat(data(cross).path("patient").isNull()).isTrue();
            assertThat(cross.body()).doesNotContain(NAME,BAH,SJH);
            audit(cross,admin.id(),true);
            var invalid=get(ROWS+"&after=synthetic-r3-invalid-cursor&upper=1",admin.token(),400);
            assertThat(invalid.body()).doesNotContain("synthetic-r3-invalid-cursor");
            assertThat(invalid.headers().firstValue("Cache-Control").orElseThrow()).contains("no-store");
            audit(invalid,admin.id(),true);
            // Hold an exclusive relation lock before the HTTP request. Observe the
            // actual blocked business bounds SELECT, then commit role revocation.
            var flight=actor("R3_FLIGHT","system:manage,record:manage,search:read");
            try(var lock=datasource.getConnection()){
                lock.setAutoCommit(false);
                try(var statement=lock.createStatement()){
                    statement.execute("LOCK TABLE app.mr_archive IN ACCESS EXCLUSIVE MODE");
                    var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+ROWS))
                        .header("Authorization","Bearer "+flight.token()).GET().build();
                    var pending=client.sendAsync(request,HttpResponse.BodyHandlers.ofString());
                    boolean observed=false;
                    for(int i=0;i<40;i++){
                        if(jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock' AND query LIKE 'SELECT (SELECT id FROM app.mr_archive%'",Integer.class)>0){
                            observed=true;break;
                        }
                        Thread.sleep(10);
                    }
                    assertThat(observed).as("business read blocked after authorization snapshot").isTrue();
                    assertThat(pending.isDone()).isFalse();
                    jdbc.update("UPDATE app.mr_auth_role SET permissions='system:read' WHERE code='R3_FLIGHT'");
                    lock.commit();
                    var response=pending.get(5,java.util.concurrent.TimeUnit.SECONDS);
                    assertThat(response.statusCode()).isEqualTo(200);
                    assertThat(data(response).path("rows").get(0).path("id").asText()).isEqualTo(""+master);
                    audit(response,flight.id(),true);
                    audit(get(ROWS,flight.token(),403),flight.id(),false);
                    System.out.println("R3_INFLIGHT snapshot_before_revoke=200 next_request=403 blocked_query_observed=1");
                } finally {lock.rollback();}
            }
            System.out.printf("R3_G03 matrix=%d allowed=%d denied=%d audit_pairs=%d auth_negatives=36 error_cases=3 cross_encounter=1%n",allowed+denied,allowed,denied,pairs);
        } finally {
            jdbc.update("DELETE FROM app.mr_statistics WHERE id=?",source);
            jdbc.update("DELETE FROM app.mr_patient WHERE archive_id=?",master);
            jdbc.update("DELETE FROM app.mr_archive WHERE id=?",master);
        }
    }

    private JsonNode page(String token,String query,int status) throws Exception {
        return data(get(ROWS+query,token,status));
    }
    private void dual(Actor actor,Long after,Long upper,int limit) {
        var session=new AuthSession();session.setId(actor.id());
        com.weepwood.imgapi.utils.AuthContext.setCurrentUser(session);
        var tx=new org.springframework.transaction.support.TransactionTemplate(manager);
        tx.setReadOnly(true);
        tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
        try {
            tx.executeWithoutResult(status->{
                String snapshot=jdbc.queryForObject("SELECT pg_current_snapshot()::text",String.class);
                int pid=jdbc.queryForObject("SELECT pg_backend_pid()",Integer.class);
                var original=legacy.page("MASTER",after,upper,limit);
                access.require(actor.id(),"system:manage","record:manage","system:read","record:read","search:read");
                Long high=upper;
                if(high==null) high=jdbc.queryForObject("SELECT max(id) FROM app.mr_archive",Long.class);
                List<Map<String,Object>> candidate=high==null?List.of():jdbc.queryForList("""
                    WITH page AS MATERIALIZED (
                        SELECT id,bah,sjh FROM app.mr_archive WHERE id>? AND id<=? ORDER BY id LIMIT ?
                    )
                    SELECT p.id::text AS id,k.identity_state,r.resolution_state,r.candidate_count_lower_bound,r.rule_version
                    FROM page p CROSS JOIN LATERAL app.archive_identity_key_v1(p.bah,p.sjh) k
                    CROSS JOIN LATERAL app.resolve_archive_identity_v1(p.bah,p.sjh) r ORDER BY p.id
                    """,after==null?Long.MIN_VALUE:after,high,limit+1);
                var visible=candidate.subList(0,Math.min(limit,candidate.size()));
                String next=candidate.size()>limit?String.valueOf(visible.getLast().get("id")):null;
                assertThat(original.rows()).isEqualTo(visible);
                assertThat(original.upperId()).isEqualTo(high==null?null:high.toString());
                assertThat(original.nextCursor()).isEqualTo(next);
                assertThat(jdbc.queryForObject("SELECT pg_current_snapshot()::text",String.class)).isEqualTo(snapshot);
                assertThat(jdbc.queryForObject("SELECT pg_backend_pid()",Integer.class)).isEqualTo(pid);
                dualPages++;dualRows+=visible.size();
            });
        } finally {com.weepwood.imgapi.utils.AuthContext.clear();}
    }
    private void verifyPage(JsonNode page,List<Long> expected,Long upper,Long next) {
        assertThat(page.properties().stream().map(Map.Entry::getKey).toList())
            .containsExactlyInAnyOrder("rows","upperId","nextCursor");
        assertThat(page.path("rows").size()).isEqualTo(expected.size());
        for(int i=0;i<expected.size();i++){
            var row=page.path("rows").get(i);
            assertThat(row.properties().stream().map(Map.Entry::getKey).toList())
                .containsExactlyInAnyOrder("id","identity_state","resolution_state","candidate_count_lower_bound","rule_version");
            assertThat(row.path("id").isTextual()).isTrue();
            assertThat(row.path("id").asText()).isEqualTo(expected.get(i).toString());
            assertThat(row.path("candidate_count_lower_bound").isIntegralNumber()).isTrue();
            assertThat(row.path("candidate_count_lower_bound").asInt()).isEqualTo(1);
            assertThat(row.path("rule_version").asInt()).isEqualTo(1);
            assertThat(row.path("resolution_state").asText()).isEqualTo("UNIQUE_MATCH");
        }
        for(String key:List.of("upperId","nextCursor")){
            Long value=key.equals("upperId")?upper:next;
            if(value==null)assertThat(page.path(key).isNull()).isTrue();
            else {assertThat(page.path(key).isTextual()).isTrue();assertThat(page.path(key).asText()).isEqualTo(value.toString());}
        }
    }
    @Test void legacyPaginationBoundaries() throws Exception {
        guard();
        var user=actor("R3_PAGE","system:manage,record:manage");
        var shadow=actor("R3_PAGE_SHADOW","system:manage,record:manage,search:read");
        String token=user.token();
        verifyPage(page(token,"",200),List.of(),null,null);
        dual(shadow,null,null,50);
        int pages=1,rows=0;
        try {
            for(int count:new int[]{1,49,50,51,100,101}){
                jdbc.update("DELETE FROM app.mr_archive WHERE id>? AND id<=?",BASE,BASE+1000);
                jdbc.update("INSERT INTO app.mr_archive(id,bah) SELECT ?+n*2,(2000000+n)::text FROM generate_series(1,?) n",BASE,count);
                long upper=BASE+count*2L;
                var ids=new ArrayList<Long>();
                for(int i=1;i<=count;i++)ids.add(BASE+i*2L);
                for(int limit:new int[]{1,50,100}){
                    String query="&limit="+limit;
                    for(int start=0;start<count;start+=limit){
                        int end=Math.min(count,start+limit);
                        Long next=end<count?ids.get(end-1):null;
                        verifyPage(page(token,query,200),ids.subList(start,end),upper,next);
                        dual(shadow,start==0?null:ids.get(start-1),start==0?null:upper,limit);
                        pages++;rows+=end-start;
                        if(next!=null)query="&limit="+limit+"&after="+next+"&upper="+upper;
                    }
                    verifyPage(page(token,"&after="+upper+"&upper="+upper+"&limit="+limit,200),List.of(),upper,null);
                    dual(shadow,upper,upper,limit);
                    pages++;
                }
            }
            for(String query:List.of("&limit=0","&limit=101","&after=1","&after=2&upper=1","&after=bad&upper=1"))page(token,query,400);
            // A new row beyond the pinned upper bound is excluded; a deleted row
            // disappears on the next live snapshot. No fake total count.
            long pinned=BASE+202;
            jdbc.update("DELETE FROM app.mr_archive WHERE id=?",BASE+102);
            jdbc.update("INSERT INTO app.mr_archive(id,bah) VALUES (?,?)",BASE+204,"3000002");
            var live=new ArrayList<Long>();
            for(int n=52;n<=101;n++)live.add(BASE+2L*n);
            verifyPage(page(token,"&after="+(BASE+100)+"&upper="+pinned,200),live,pinned,null);
            dual(shadow,BASE+100,pinned,50);
            jdbc.update("INSERT INTO app.mr_archive(id,bah) VALUES (?,?)",Long.MIN_VALUE,"3000001");
            page(token,"",409);
            System.out.printf("R3_G05 pages=%d rows=%d invalid_ranges=5 min_long=1 total_fields=0 dual_pages=%d dual_rows=%d live_insert_delete=1%n",pages+1,rows+live.size(),dualPages,dualRows);
        } finally {
            jdbc.update("DELETE FROM app.mr_archive WHERE id=? OR (id>? AND id<=?)",Long.MIN_VALUE,BASE,BASE+1000);
        }
    }
}
