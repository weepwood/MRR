package com.weepwood.imgapi.integration.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.utils.AuditPayloadSanitizer;
import com.weepwood.imgapi.utils.JwtUtil;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import javax.sql.DataSource;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.assertj.core.api.Assertions.assertThat;

/** Synthetic native PG16 + full loopback application; never changes production configuration. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties={
    "server.address=127.0.0.1","management.server.port=-1",
    "aes.secret.key=synthetic-test-key-32-characters",
    "app.status.enabled=false","app.log-retention.enabled=false",
    "app.data-quality.enabled=false","app.data-quality.async-enabled=false",
    "app.access-log-partition.copy-enabled=false",
    "mrr.audit.admission.enabled=false","mrr.audit.spool.enabled=false",
    "mrr.audit.gap.enabled=false",
    "mrr.audit.hmac-key=synthetic-g07-hmac-only-not-for-production-20261212",
    "spring.datasource.hikari.connection-timeout=3000",
    "logging.file.name=${java.io.tmpdir}/mrr-g07-http-soak-synthetic.log"
})
class ArchiveSkewHttpSoakExperiment extends PostgresqlIntegrationTestSupport {
    static final long BASE=9007199254740992L, GIB=1L<<30;
    static final int N=1_000_000, WORKERS=20, SECONDS=600, PACE_MS=100;
    static final String ROOT="/api/v1/system/data-relations", REC=ROOT+"/reconciliation";
    static final String[] KINDS={"list","exact","support","scan","relation"};
    static final String[] ROUTES={REC+"/rows","/api/v1/search/archive-patient/{archiveId}",REC+"/master/{id}/support",ROOT+"/archives/{archiveId}/scans",ROOT+"/archives/{archiveId}"};
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource ds;
    final ObjectMapper json=new ObjectMapper();
    final HttpClient client=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build();
    final Actor[] actors=new Actor[WORKERS];
    record Actor(long id,String token){}
    record Receipt(String trace,long actor,int kind,String target){}
    final ConcurrentLinkedQueue<Receipt> receipts=new ConcurrentLinkedQueue<>();
    final AtomicInteger activePeak=new AtomicInteger(),waitPeak=new AtomicInteger();
    final LongAdder[] bands={new LongAdder(),new LongAdder(),new LongAdder()};
    static double seconds(long start){return (System.nanoTime()-start)/1e9;}
    static int scans(int i){return i<=100?5000:i<=1000?1000:i<=10000?100:i<=100000?10:i<=500000?2:0;}
    static int active(int i){return scans(i)-scans(i)/10;}
    static String bah(int i){return Integer.toString(i%5==0?11000000+i/20:1000000+i);}
    static String sjh(int i){return Integer.toString(1000000+i);}
    long count(String table){return jdbc.queryForObject("SELECT count(*) FROM app."+table,Long.class);}
    Path lab;
    void disk() throws Exception {assertThat(Files.getFileStore(lab).getUsableSpace()).isGreaterThan(20*GIB);}
    void guard() throws Exception {
        assertThat(Boolean.getBoolean("mrr.test.g07.http.soak.synthetic")).isTrue();
        String path=jdbc.queryForObject("SHOW data_directory",String.class);
        assertThat(path).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        lab=Path.of(path);disk();
        assertThat(jdbc.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        for(String table:List.of("mr_archive","mr_scan","mr_patient","mr_statistics","mr_archive_box_record","medical_audit_event","medical_audit_gap"))assertThat(count(table)).isZero();
        ds.unwrap(HikariDataSource.class).setMaximumPoolSize(10);
        assertThat(ds.unwrap(HikariDataSource.class).getConnectionTimeout()).isEqualTo(3000);
        assertThat(AuditPayloadSanitizer.hmacConfigured()).isTrue();
    }
    void fixture() throws Exception {
        long t=System.nanoTime();
        for(int first=1;first<=N;first+=10000){
            disk();
            int last=first+9999;
            jdbc.update("""
                INSERT INTO app.mr_archive(id,bah,sjh)
                SELECT ?+i,CASE WHEN i%5=0 THEN (11000000+i/20)::text ELSE (1000000+i)::text END,
                  (1000000+i)::text FROM generate_series(?,?) i
                """,BASE,first,last);
            jdbc.update("INSERT INTO app.mr_patient(archive_id,bah,sjh,name) SELECT id,bah,sjh,'synthetic-g07-patient' FROM app.mr_archive WHERE id BETWEEN ? AND ? AND (id-?)%10=0",BASE+first,BASE+last,BASE);
            jdbc.update("INSERT INTO app.mr_statistics(archive_id,bah,sjh,pages) SELECT id,bah,sjh,2 FROM app.mr_archive WHERE id BETWEEN ? AND ? AND (id-?)%5=0",BASE+first,BASE+last,BASE);
            jdbc.update("INSERT INTO app.mr_archive_box_record(archive_id,bah,sjh,box_no) SELECT id,bah,sjh,'synthetic' FROM app.mr_archive WHERE id BETWEEN ? AND ? AND (id-?)%20=0",BASE+first,BASE+last,BASE);
            if(last%250000==0)System.out.printf("G07S_GENERATE master=%d elapsed=%.3f%n",last,seconds(t));
        }
        for(int[] group:new int[][]{{1,100,5000},{101,1000,1000},{1001,10000,100},{10001,100000,10},{100001,500000,2}}){
            int step=Math.max(1,50000/group[2]);
            for(int first=group[0];first<=group[1];first+=step){
                disk();
                jdbc.update("""
                    INSERT INTO app.mr_scan(archive_id,bah,sjh,uploadflag,pages,filename)
                    SELECT a.id,a.bah,a.sjh,CASE WHEN j%10=0 THEN 0 ELSE 1 END,j,'synthetic-'||j||'.jpg'
                    FROM app.mr_archive a CROSS JOIN generate_series(1,?) j WHERE a.id BETWEEN ? AND ?
                    """,group[2],BASE+first,BASE+Math.min(group[1],first+step-1));
            }
            System.out.printf("G07S_GENERATE linked_through=%d per_master=%d elapsed=%.3f%n",group[1],group[2],seconds(t));
        }
        // Unmatched source codes outside the generated master namespace; do not fake links.
        jdbc.update("""
            INSERT INTO app.mr_scan(bah,sjh,uploadflag,pages,filename)
            SELECT (99000000+i)::text,NULL,1,1,'synthetic-orphan.jpg' FROM generate_series(1,10000) i
            """);
        for(String table:List.of("mr_archive","mr_scan","mr_patient","mr_statistics","mr_archive_box_record")){
            jdbc.execute("ANALYZE app."+table);
            System.out.printf("G07S_TABLE name=%s rows=%d bytes=%d indexes=%d%n",table,count(table),
                jdbc.queryForObject("SELECT pg_total_relation_size('app."+table+"')",Long.class),
                jdbc.queryForObject("SELECT pg_indexes_size('app."+table+"')",Long.class));
        }
        fixtureCounts();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_scan WHERE archive_id IS NULL",Long.class)).isEqualTo(10000L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_scan WHERE archive_id IS NOT NULL AND uploadflag<>0",Long.class)).isEqualTo(3680000L);
        for(int[] group:new int[][]{{1,100,5000},{101,1000,1000},{1001,10000,100},{10001,100000,10},{100001,500000,2},{500001,N,0}}){
            long linked=jdbc.queryForObject("SELECT count(*) FROM app.mr_scan WHERE archive_id BETWEEN ? AND ?",Long.class,BASE+group[0],BASE+group[1]);
            assertThat(linked).isEqualTo((long)(group[1]-group[0]+1)*group[2]);
            System.out.printf("G07S_DISTRIBUTION from=%d to=%d linked=%d each=%d%n",group[0],group[1],linked,group[2]);
        }
        System.out.printf("G07S_FIXTURE seconds=%.3f db_bytes=%d free_bytes=%d%n",seconds(t),jdbc.queryForObject("SELECT pg_database_size(current_database())",Long.class),Files.getFileStore(lab).getUsableSpace());
    }
    void fixtureCounts(){
        assertThat(count("mr_archive")).isEqualTo(N);
        assertThat(count("mr_scan")).isEqualTo(4010000L);
        assertThat(count("mr_patient")).isEqualTo(100000L);
        assertThat(count("mr_statistics")).isEqualTo(200000L);
        assertThat(count("mr_archive_box_record")).isEqualTo(50000L);
    }
    Actor actor(int i){
        String user="synthetic-g07-soak-"+i;
        long id=jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!','ADMIN','active',false) RETURNING id",Long.class,user);
        var s=new AuthSession();s.setId(id);s.setUsername(user);s.setRoleCode("ADMIN");
        s.setPasswordVersion(jdbc.queryForObject("SELECT password_version FROM app.mr_auth_user WHERE id=?",Integer.class,id));
        return new Actor(id,JwtUtil.getToken(s,TimeUnit.MINUTES.toMillis(30)));
    }
    String path(int kind,int i){
        long id=BASE+i;
        return switch(kind){
            case 0 -> REC+"/rows?kind=MASTER&limit=50&after="+(BASE+Math.min(i-1,N-50))+"&upper="+(BASE+N);
            case 1 -> "/api/v1/search/archive-patient/"+id+"?bah="+bah(i)+"&sjh="+sjh(i);
            case 2 -> REC+"/master/"+id+"/support";
            case 3 -> ROOT+"/archives/"+id+"/scans?limit=50";
            default -> ROOT+"/archives/"+id;
        };
    }
    void request(int kind,int i,Actor actor) throws Exception {
        String path=path(kind,i);
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(15))
            .header("Authorization","Bearer "+actor.token()).GET().build();
        var resp=client.send(req,HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).as("kind=%s id-offset=%d HTTP",KINDS[kind],i).isEqualTo(200);
        assertThat(resp.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        String trace=resp.headers().firstValue("X-Request-Id").orElseThrow();
        assertThat(trace).matches("[0-9a-f]{16}");
        receipts.add(new Receipt(trace,actor.id(),kind,kind<3?AuditPayloadSanitizer.protectedValue(path.contains("?")?path:path+"?"):null));
        var root=json.readTree(resp.body());
        assertThat(root.path("code").asInt()).isEqualTo(200);
        JsonNode data=root.path("data");
        switch(kind){
            case 0 -> {
                var rows=data.path("rows");assertThat(rows.size()).isEqualTo(50);
                long after=BASE+Math.min(i-1,N-50);
                for(int k=0;k<50;k++){
                    assertThat(rows.get(k).path("id").asText()).isEqualTo(Long.toString(after+k+1));
                    assertThat(rows.get(k).path("resolution_state").asText()).isEqualTo("UNIQUE_MATCH");
                }
                assertThat(resp.body()).doesNotContain("synthetic-g07-patient");
            }
            case 1 -> {
                assertThat(data.path("archiveId").asText()).isEqualTo(Long.toString(BASE+i));
                assertThat(data.path("state").asText()).isEqualTo(i%10==0?"LINKED":"UNLINKED");
                if(i%10==0)assertThat(data.path("patient").path("name").asText()).isEqualTo("synthetic-g07-patient");
                else assertThat(data.path("patient").isNull()).isTrue();
            }
            case 2 -> {
                assertThat(data.path("master_id").asText()).isEqualTo(Long.toString(BASE+i));
                assertThat(data.path("selection_state").asText()).isEqualTo(i%5==0?"SINGLE_SOURCE_CANDIDATE":"NO_LINKED_STATISTICS");
                assertThat(resp.body()).doesNotContain("synthetic-g07-patient");
            }
            case 3 -> {
                assertThat(data.path("archiveId").asText()).isEqualTo(Long.toString(BASE+i));
                var rows=data.path("rows");
                assertThat(rows.size()).isEqualTo(Math.min(50,active(i)));
                for(var row:rows){assertThat(row.path("archiveId").asText()).isEqualTo(Long.toString(BASE+i));assertThat(row.path("uploadFlag").asInt()).isNotZero();}
                assertThat(data.path("nextCursor").isNull()).isEqualTo(active(i)<=50);
            }
            default -> {
                assertThat(data.path("archive").path("id").asText()).isEqualTo(Long.toString(BASE+i));
                assertThat(data.path("scanSummary").path("activeCount").asLong()).isEqualTo(active(i));
                assertThat(data.path("scanSummary").path("deletedCount").asLong()).isEqualTo(scans(i)-active(i));
                assertThat(data.path("readOnly").asBoolean()).isTrue();
            }
        }
    }
    static class Stats{
        final LongAdder ok=new LongAdder(),errors=new LongAdder();
        final AtomicLongArray hist=new AtomicLongArray(15002);
        void success(long ns){hist.incrementAndGet((int)Math.min(hist.length()-1,(ns+999999)/1000000));ok.increment();}
        long p95(){long n=ok.sum(),seen=0;if(n==0)return -1;for(int i=0;i<hist.length();i++){seen+=hist.get(i);if(seen>=(long)Math.ceil(n*.95))return i;}return -1;}
    }
    int target(Random r){
        int pct=r.nextInt(100),band=pct<70?0:pct<90?1:2;
        bands[band].increment();
        return band==0?1+r.nextInt(1000):band==1?1001+r.nextInt(99000):100001+r.nextInt(900000);
    }
    int kind(int j){int k=j%20;return k<5?0:k<10?1:k<15?2:k<19?3:4;}
    long auditedReceipts(){return receipts.stream().filter(r->r.kind()<3).count();}
    void ledger() throws Exception {
        long expected=auditedReceipts();
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(30);
        while(count("medical_audit_event")<2*expected&&System.nanoTime()<deadline)Thread.sleep(100);
        long events=count("medical_audit_event");
        assertThat(events).isEqualTo(2*expected);
        assertThat(count("medical_audit_gap")).isZero();
        // Compare every observed HTTP request with the independent persisted ledger.
        // A private temp table on one connection avoids per-request auditing SQL during load.
        try(var c=ds.getConnection()){
            c.setAutoCommit(false);
            try(var stmt=c.createStatement()){
                stmt.execute("CREATE TEMP TABLE g07_expected(trace text PRIMARY KEY,actor bigint,kind integer,route text,target text) ON COMMIT DROP");
            }
            try(var insert=c.prepareStatement("INSERT INTO g07_expected VALUES (?,?,?,?,?)")){
                int b=0;
                for(var r:receipts){
                    insert.setString(1,r.trace());insert.setLong(2,r.actor());insert.setInt(3,r.kind());insert.setString(4,ROUTES[r.kind()]);insert.setString(5,r.target());insert.addBatch();
                    if(++b%1000==0)insert.executeBatch();
                }
                insert.executeBatch();
            }
            try(var stmt=c.createStatement()){
                stmt.execute("ANALYZE g07_expected");
                try(var rs=stmt.executeQuery("""
                    WITH actual AS (
                        SELECT request_id,count(*) n,count(*) FILTER(WHERE phase='INTENT' AND observation='ADMITTED' AND http_status IS NULL) ni,
                            count(*) FILTER(WHERE phase='OUTCOME' AND observation='HTTP_COMPLETED' AND http_status='200') no,
                            count(DISTINCT correlation_id) corr,min(actor_id) lo_actor,max(actor_id) hi_actor,
                            min(route) lo_route,max(route) hi_route,min(target) lo_target,max(target) hi_target,
                            bool_and(method='GET' AND target ~ '^hmac:v1:[0-9a-f]{64}$') safe
                        FROM app.medical_audit_event GROUP BY request_id
                    )
                    SELECT count(*) FILTER(WHERE e.kind<3 AND a.n=2 AND a.ni=1 AND a.no=1 AND a.corr=1
                            AND a.lo_actor=e.actor AND a.hi_actor=e.actor AND a.lo_route=e.route AND a.hi_route=e.route
                            AND a.lo_target=e.target AND a.hi_target=e.target AND a.safe) matched,
                        count(*) FILTER(WHERE e.kind<3) expected,
                        count(*) FILTER(WHERE e.trace IS NULL OR (e.kind>=3 AND a.request_id IS NOT NULL)) unexpected,
                        count(*) FILTER(WHERE e.kind<3 AND a.request_id IS NULL) missing
                    FROM g07_expected e FULL JOIN actual a ON a.request_id=e.trace
                    """)){
                    assertThat(rs.next()).isTrue();
                    System.out.printf("G07S_LEDGER http=%d expected=%d matched=%d unexpected=%d missing=%d events=%d%n",
                        receipts.size(),rs.getLong(2),rs.getLong(1),rs.getLong(3),rs.getLong(4),events);
                    assertThat(rs.getLong(1)).isEqualTo(expected);assertThat(rs.getLong(2)).isEqualTo(expected);
                    assertThat(rs.getLong(3)).isZero();assertThat(rs.getLong(4)).isZero();
                }
            }
            c.commit();
        }
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM app.medical_audit_event i LEFT JOIN app.medical_audit_event o
            ON o.correlation_id=i.correlation_id AND o.phase='OUTCOME'
            WHERE i.phase='INTENT' AND (o.event_id IS NULL OR o.observed_at<i.observed_at)
            """,Long.class)).isZero();
        System.out.printf("G07S_AUDIT events=%d gaps=0 bytes=%d indexes=%d%n",events,
            jdbc.queryForObject("SELECT pg_total_relation_size('app.medical_audit_event')",Long.class),
            jdbc.queryForObject("SELECT pg_indexes_size('app.medical_audit_event')",Long.class));
    }
    @Test void skewAndHttpSoak() throws Exception {
        guard();fixture();
        for(int w=0;w<WORKERS;w++)actors[w]=actor(w);
        // Every category and skew band before sustained load, including giant and empty archives.
        for(int i:new int[]{10,100,101,1000,1001,10000,10001,100000,100001,500000,500001,N})
            for(int k=0;k<KINDS.length;k++)request(k,i,actors[0]);
        int warmup=receipts.size();
        System.out.printf("G07S_WARMUP http=%d audited=%d%n",warmup,auditedReceipts());
        var stats=new Stats[10][5];for(var row:stats)Arrays.setAll(row,k->new Stats());
        var total=new Stats[5];Arrays.setAll(total,k->new Stats());
        var errors=new ConcurrentHashMap<String,LongAdder>();
        var pool=ds.unwrap(HikariDataSource.class).getHikariPoolMXBean();
        var executor=Executors.newFixedThreadPool(WORKERS);
        var sampler=Executors.newSingleThreadScheduledExecutor();
        var ready=new CountDownLatch(WORKERS);var go=new CountDownLatch(1);var clock=new AtomicLong();
        List<Future<?>> jobs=new ArrayList<>();
        long begin;
        try{
            sampler.scheduleAtFixedRate(()->{activePeak.accumulateAndGet(pool.getActiveConnections(),Math::max);waitPeak.accumulateAndGet(pool.getThreadsAwaitingConnection(),Math::max);},0,100,TimeUnit.MILLISECONDS);
            for(int w=0;w<WORKERS;w++){
                int worker=w;
                jobs.add(executor.submit(()->{
                    var random=new Random(7007+worker);ready.countDown();go.await();
                    long start=clock.get(),end=start+TimeUnit.SECONDS.toNanos(SECONDS);
                    // Stagger the clients, pacing each to at most ten requests/s.
                    TimeUnit.MILLISECONDS.sleep(worker*PACE_MS/WORKERS);
                    int j=worker;
                    while(System.nanoTime()<end){
                        long op=System.nanoTime();int minute=(int)Math.min(9,(op-start)/TimeUnit.MINUTES.toNanos(1));
                        int k=kind(j++),i=target(random);
                        try{request(k,i,actors[worker]);long elapsed=System.nanoTime()-op;stats[minute][k].success(elapsed);total[k].success(elapsed);}
                        catch(Exception|AssertionError failure){
                            stats[minute][k].errors.increment();total[k].errors.increment();
                            String key=KINDS[k]+":"+failure.getClass().getSimpleName();
                            errors.computeIfAbsent(key,x->new LongAdder()).increment();
                            if(errors.get(key).sum()==1)System.out.printf("G07S_ERROR kind=%s type=%s detail=%s%n",KINDS[k],failure.getClass().getSimpleName(),String.valueOf(failure.getMessage()).replaceAll("[\\r\\n]+"," "));
                        }
                        long left=TimeUnit.MILLISECONDS.toNanos(PACE_MS)-(System.nanoTime()-op);
                        if(left>0)TimeUnit.NANOSECONDS.sleep(left);
                    }
                    return null;
                }));
            }
            assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue();
            begin=System.nanoTime();clock.set(begin);go.countDown();
            for(int minute=1;minute<=10;minute++){
                long until=begin+TimeUnit.MINUTES.toNanos(minute);
                while(System.nanoTime()<until)TimeUnit.NANOSECONDS.sleep(Math.min(TimeUnit.SECONDS.toNanos(1),until-System.nanoTime()));
                disk();
                long done=Arrays.stream(total).mapToLong(s->s.ok.sum()).sum(),fail=Arrays.stream(total).mapToLong(s->s.errors.sum()).sum();
                System.out.printf("G07S_PROGRESS minute=%d ok=%d errors=%d audit_events=%d pool_active_peak=%d pool_wait_peak=%d%n",minute,done,fail,count("medical_audit_event"),activePeak.get(),waitPeak.get());
            }
            for(var job:jobs)job.get(30,TimeUnit.SECONDS);
        }finally{go.countDown();sampler.shutdownNow();executor.shutdownNow();assertThat(executor.awaitTermination(20,TimeUnit.SECONDS)).isTrue();}
        double wall=seconds(begin);
        long ok=0,failed=0;
        for(int m=0;m<10;m++)for(int k=0;k<5;k++){
            var s=stats[m][k];
            System.out.printf("G07S_MINUTE minute=%d kind=%s ok=%d errors=%d p95_ms_upper=%d%n",m+1,KINDS[k],s.ok.sum(),s.errors.sum(),s.p95());
            assertThat(s.ok.sum()).isPositive();
        }
        for(int k=0;k<5;k++){
            var s=total[k];ok+=s.ok.sum();failed+=s.errors.sum();
            System.out.printf("G07S_KIND kind=%s ok=%d errors=%d p95_ms_upper=%d%n",KINDS[k],s.ok.sum(),s.errors.sum(),s.p95());
        }
        System.out.printf(Locale.ROOT,"G07S_SOAK seconds=%.3f ok=%d errors=%d ops_s=%.2f hot=%d warm=%d cold=%d warmup=%d pool_active_peak=%d pool_wait_peak=%d types=%s%n",
            wall,ok,failed,ok/wall,bands[0].sum(),bands[1].sum(),bands[2].sum(),warmup,activePeak.get(),waitPeak.get(),errors);
        assertThat(wall).isGreaterThanOrEqualTo(600);
        assertThat(failed).isZero();assertThat(receipts.size()).isEqualTo(ok+warmup);
        ledger();fixtureCounts();disk();
        System.out.printf("G07S_FINAL db_bytes=%d free_bytes=%d active_connections=%d%n",jdbc.queryForObject("SELECT pg_database_size(current_database())",Long.class),Files.getFileStore(lab).getUsableSpace(),pool.getActiveConnections());
    }
}
