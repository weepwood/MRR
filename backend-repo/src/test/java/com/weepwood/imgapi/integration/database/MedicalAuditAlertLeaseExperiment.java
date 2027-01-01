package com.weepwood.imgapi.integration.database;

import com.sun.net.httpserver.HttpServer;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import org.junit.jupiter.api.*;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.annotation.*;
import javax.sql.DataSource;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Pattern;
import static org.assertj.core.api.Assertions.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class MedicalAuditAlertLeaseExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate db;
    @Autowired DataSource ds;
    boolean guarded;
    Path lab;
    final List<Child> children=new ArrayList<>();
    static final Pattern BODY=Pattern.compile("\\{\"notificationId\":\"([0-9a-f-]{36})\",\"kind\":\"(OPEN|RECOVERED)\",\"alertId\":\"([0-9a-f-]{36})\"\\}");
    long n(String sql){return db.queryForObject(sql,Long.class);}
    @BeforeEach void setup(){
        assertThat(Boolean.getBoolean("mrr.test.g04.lease.synthetic")).isTrue();
        String directory=db.queryForObject("SHOW data_directory",String.class);
        assertThat(directory).matches(SyntheticPostgresLab::matches, "isolated runner data directory");
        assertThat(db.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        assertThat(n("SELECT count(*) FROM app.medical_audit_gap")).isZero();
        assertThat(n("SELECT count(*) FROM app.medical_audit_event")).isZero();
        lab=Path.of(directory).getParent();
        guarded=true;
        new ResourceDatabasePopulator(new ClassPathResource("contracts/g04-isolated-alert-outbox.sql"),
            new ClassPathResource("contracts/g04-isolated-alert-lease.sql")).execute(ds);
    }
    @AfterEach void cleanup() throws Exception{
        for(Child child:children)if(child.process().isAlive()){
            child.process().destroyForcibly();
            assertThat(child.process().waitFor(10,TimeUnit.SECONDS)).isTrue();
        }
        if(guarded){
            db.execute("DROP TABLE IF EXISTS app.mrr_test_gap_receipt,app.mrr_test_gap_delivery");
            db.update("DELETE FROM app.medical_audit_gap");
            db.update("DELETE FROM app.medical_audit_event");
        }
    }
    void seed(int gaps,int recovered){
        db.update("""
            INSERT INTO app.medical_audit_gap(correlation_id,detected_at,recovered_at)
            SELECT gen_random_uuid()::text,clock_timestamp()-interval '7 days',NULL
            FROM generate_series(1,?)
            """,gaps);
        db.update("""
            UPDATE app.medical_audit_gap SET recovered_at=clock_timestamp()-interval '6 days'
            WHERE correlation_id IN(SELECT correlation_id FROM app.medical_audit_gap ORDER BY correlation_id LIMIT ?)
            """,recovered);
        db.update("""
            INSERT INTO app.medical_audit_event(event_id,correlation_id,request_id,phase,actor_id,method,route,observed_at,observation,http_status)
            SELECT gen_random_uuid()::text,correlation_id,correlation_id,'INTENT',1,'GET','/synthetic',detected_at-interval '11 minutes','ADMITTED',NULL
            FROM app.medical_audit_gap
            UNION ALL
            SELECT gen_random_uuid()::text,correlation_id,correlation_id,'OUTCOME',1,'GET','/synthetic',recovered_at,'HTTP_COMPLETED','200'
            FROM app.medical_audit_gap WHERE recovered_at IS NOT NULL
            """);
        db.update("""
            INSERT INTO app.mrr_test_gap_delivery(correlation_id,kind,next_attempt_at)
            SELECT correlation_id,'OPEN',detected_at FROM app.medical_audit_gap
            UNION ALL SELECT correlation_id,'RECOVERED',recovered_at FROM app.medical_audit_gap WHERE recovered_at IS NOT NULL
            """);
        assertThat(n("SELECT count(*) FROM app.mrr_test_gap_delivery")).isEqualTo(gaps+recovered);
    }
    final class Receiver implements AutoCloseable{
        final HttpServer server;
        final ExecutorService workers=Executors.newFixedThreadPool(4);
        final LongAdder requests=new LongAdder(),duplicates=new LongAdder(),failures=new LongAdder(),errors=new LongAdder();
        final Set<UUID> failAfterAcceptance;
        volatile CountDownLatch responseEntered, responseRelease;
        Receiver(Set<UUID> failAfterAcceptance) throws Exception{
            this.failAfterAcceptance=Set.copyOf(failAfterAcceptance);
            server=HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),0),32);
            server.setExecutor(workers);
            server.createContext("/alerts",ex->{
                try(ex){
                    requests.increment();
                    String body=new String(ex.getRequestBody().readNBytes(1025),StandardCharsets.UTF_8);
                    var m=BODY.matcher(body);
                    if(!"POST".equals(ex.getRequestMethod())||!m.matches()||!m.group(1).equals(ex.getRequestHeaders().getFirst("Idempotency-Key"))){
                        errors.increment();ex.sendResponseHeaders(400,-1);return;
                    }
                    UUID id=UUID.fromString(m.group(1)),open=UUID.fromString(m.group(3));
                    boolean isOpen=m.group(2).equals("OPEN");
                    if(isOpen!=id.equals(open)||(!isOpen&&db.queryForObject("SELECT count(*) FROM app.mrr_test_gap_receipt WHERE notification_id=? AND body LIKE '%\"kind\":\"OPEN\"%'",Long.class,open)!=1)){
                        errors.increment();ex.sendResponseHeaders(409,-1);return;
                    }
                    int inserted=db.update("INSERT INTO app.mrr_test_gap_receipt(notification_id,body) VALUES (?,?) ON CONFLICT DO NOTHING",id,body);
                    if(inserted==0){
                        duplicates.increment();
                        if(!body.equals(db.queryForObject("SELECT body FROM app.mrr_test_gap_receipt WHERE notification_id=?",String.class,id))){
                            errors.increment();ex.sendResponseHeaders(409,-1);return;
                        }
                    }
                    if(inserted==1&&failAfterAcceptance.contains(id)){
                        failures.increment();ex.sendResponseHeaders(503,-1);return;
                    }
                    if(responseEntered!=null){
                        responseEntered.countDown();
                        if(!responseRelease.await(1,TimeUnit.SECONDS))throw new IllegalStateException("Test response barrier expired");
                    }
                    ex.sendResponseHeaders(204,-1);
                }catch(Exception e){errors.increment();}
            });
            server.start();
        }
        int port(){return server.getAddress().getPort();}
        public void close() throws Exception{server.stop(0);workers.shutdownNow();assertThat(workers.awaitTermination(10,TimeUnit.SECONDS)).isTrue();}
    }
    record Child(Process process,Path log){}
    Child launch(int port,String mode) throws Exception{
        String cp=System.getProperty("surefire.test.class.path",System.getProperty("java.class.path"));
        Path log=Files.createTempFile(lab,"g04-worker-",".log");
        var builder=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
            "-Xms32m","-Xmx96m","-cp",cp,AlertLeaseWorker.class.getName(),Integer.toString(port),mode);
        builder.environment().put("MRR_TEST_G04_LAB",lab.resolve("data").toString());
        builder.redirectErrorStream(true).redirectOutput(log.toFile());
        Child c=new Child(builder.start(),log);children.add(c);return c;
    }
    String exit(Child c,int expected) throws Exception{
        assertThat(c.process().waitFor(200,TimeUnit.SECONDS)).isTrue();
        String log=Files.readString(c.log());
        assertThat(c.process().exitValue()).as(log).isEqualTo(expected);
        System.out.print(log);
        return log;
    }
    void assertDrained(long total){
        assertThat(n("SELECT count(*) FROM app.mrr_test_gap_delivery WHERE delivered_at IS NULL OR lease_token IS NOT NULL")).isZero();
        assertThat(n("SELECT count(*) FROM app.mrr_test_gap_receipt")).isEqualTo(total);
        assertThat(n("""
            SELECT count(*) FROM app.mrr_test_gap_delivery d
            LEFT JOIN app.mrr_test_gap_receipt r USING(notification_id)
            JOIN app.mrr_test_gap_delivery o ON o.correlation_id=d.correlation_id AND o.kind='OPEN'
            WHERE r.notification_id IS NULL OR r.body<>('{"notificationId":"'||d.notification_id||'","kind":"'||d.kind||'","alertId":"'||o.notification_id||'"}')
            """)).isZero();
        assertThat(n("SELECT count(*) FROM app.mrr_test_gap_delivery")).isEqualTo(total);
    }
    @Test void processCrashLeaseTakeoverAndPersistentDedup() throws Exception{
        seed(1,0);
        UUID id,old;
        long started;
        try(Receiver receiver=new Receiver(Set.of())){
            Child crashed=launch(receiver.port(),"crash");
            exit(crashed,42);
            assertThat(receiver.requests.sum()).isEqualTo(1);
            assertThat(receiver.errors.sum()).isZero();
            id=db.queryForObject("SELECT notification_id FROM app.mrr_test_gap_delivery",UUID.class);
            old=db.queryForObject("SELECT lease_token FROM app.mrr_test_gap_delivery",UUID.class);
            assertThat(old).isNotNull();
            assertThat(n("SELECT count(*) FROM app.mrr_test_gap_delivery WHERE delivered_at IS NULL AND lease_until>clock_timestamp()")).isEqualTo(1);
            started=System.nanoTime();
            exit(launch(receiver.port(),"probe"),0);
            assertThat(n("SELECT sum(attempts) FROM app.mrr_test_gap_delivery")).isEqualTo(1);
        }
        // Restart the actual receiver; dedup lives in PostgreSQL, not a Java map.
        try(Receiver restarted=new Receiver(Set.of())){
            restarted.responseRelease=new CountDownLatch(1);
            restarted.responseEntered=new CountDownLatch(1);
            Child replacement=launch(restarted.port(),"drain");
            try{
                assertThat(restarted.responseEntered.await(10,TimeUnit.SECONDS)).isTrue();
                UUID fresh=db.queryForObject("SELECT lease_token FROM app.mrr_test_gap_delivery",UUID.class);
                assertThat(fresh).isNotNull().isNotEqualTo(old);
                assertThat(n("SELECT count(*) FROM app.mrr_test_gap_delivery WHERE delivered_at IS NULL AND lease_until>clock_timestamp()")).isEqualTo(1);
                try(var conn=ds.getConnection()){
                    assertThat(AlertLeaseWorker.finish(conn,id,old,true)).isZero();
                    assertThat(AlertLeaseWorker.finish(conn,id,old,false)).isZero();
                }
                assertThat(db.queryForObject("SELECT lease_token FROM app.mrr_test_gap_delivery",UUID.class)).isEqualTo(fresh);
            }finally{restarted.responseRelease.countDown();}
            exit(replacement,0);
            double recovery=(System.nanoTime()-started)/1e9;
            assertDrained(1);
            assertThat(n("SELECT sum(attempts) FROM app.mrr_test_gap_delivery")).isEqualTo(2);
            assertThat(restarted.requests.sum()).isEqualTo(1);
            assertThat(restarted.duplicates.sum()).isEqualTo(1);
            assertThat(restarted.errors.sum()).isZero();
            assertThat(n("SELECT count(*) FROM app.medical_audit_event")).isEqualTo(1);
            System.out.printf(Locale.ROOT,"G04_LEASE crash_exit=42 probe_blocked=1 takeover=1 stale_rejected=2 persistent_dedup=1 requests=2 recovery_seconds=%.3f%n",recovery);
        }
    }
    static Map<Long,Long> rss(Collection<Long> pids) throws Exception{
        String list=String.join(",",pids.stream().map(String::valueOf).toList());
        Process ps=new ProcessBuilder("ps","-o","pid=,rss=","-p",list).redirectErrorStream(true).start();
        String output=new String(ps.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
        assertThat(ps.waitFor(5,TimeUnit.SECONDS)).isTrue();
        assertThat(ps.exitValue()).isZero();
        Map<Long,Long> result=new HashMap<>();
        for(String line:output.strip().split("\\R")){
            String[] fields=line.strip().split("\\s+");
            if(fields.length==2&&fields[0].matches("[0-9]+")&&fields[1].matches("[0-9]+"))
                result.put(Long.parseLong(fields[0]),Long.parseLong(fields[1])*1024);
        }
        return result;
    }
    @Test void sevenDayBacklogDrainFourProcesses() throws Exception{
        seed(10_000,2_000);
        long count=12_000;
        Set<UUID> faults=new HashSet<>(db.query("SELECT notification_id FROM app.mrr_test_gap_delivery WHERE kind='OPEN' ORDER BY notification_id LIMIT 100",(rs,i)->rs.getObject(1,UUID.class)));
        assertThat(faults).hasSize(100);
        long parent=ProcessHandle.current().pid(),baseline=rss(List.of(parent)).get(parent);
        long peakParent=baseline,peakWorkers=0,samples=0,peakEach=0;
        Map<Long,Long> byPid=new HashMap<>();
        List<Child> group=new ArrayList<>();
        long started=System.nanoTime();
        try(Receiver receiver=new Receiver(faults)){
            for(int i=0;i<4;i++)group.add(launch(receiver.port(),"drain"));
            assertThat(group.stream().map(c->c.process().pid()).distinct().count()).isEqualTo(4);
            assertThat(group.stream().allMatch(c->c.process().isAlive())).isTrue();
            long deadline=started+Duration.ofSeconds(205).toNanos();
            while(group.stream().anyMatch(c->c.process().isAlive())){
                assertThat(System.nanoTime()).isLessThan(deadline);
                var pids=new ArrayList<Long>();pids.add(parent);
                for(Child c:group)if(c.process().isAlive())pids.add(c.process().pid());
                var current=rss(pids);
                peakParent=Math.max(peakParent,current.getOrDefault(parent,0L));
                long sum=0;
                for(Child c:group){
                    long pid=c.process().pid(),bytes=current.getOrDefault(pid,0L);
                    sum+=bytes;byPid.merge(pid,bytes,Math::max);peakEach=Math.max(peakEach,bytes);
                }
                peakWorkers=Math.max(peakWorkers,sum);samples++;Thread.sleep(250);
            }
            double seconds=(System.nanoTime()-started)/1e9;
            long delivered=0,failed=0,fenced=0,peakHeap=0;
            for(Child c:group){
                String log=exit(c,0);
                var matcher=Pattern.compile("claims=(\\d+) delivered=(\\d+) failed=(\\d+) fenced=(\\d+) idle=(\\d+) heap_initial=(\\d+) heap_peak=(\\d+)").matcher(log);
                assertThat(matcher.find()).as(log).isTrue();
                long d=Long.parseLong(matcher.group(2));assertThat(d).isPositive();delivered+=d;
                failed+=Long.parseLong(matcher.group(3));fenced+=Long.parseLong(matcher.group(4));peakHeap=Math.max(peakHeap,Long.parseLong(matcher.group(7)));
                assertThat(byPid.getOrDefault(c.process().pid(),0L)).isPositive();
            }
            assertDrained(count);
            assertThat(delivered).isEqualTo(count);
            assertThat(failed).isEqualTo(100);
            assertThat(fenced).isZero();
            assertThat(receiver.failures.sum()).isEqualTo(100);
            assertThat(receiver.errors.sum()).isZero();
            assertThat(receiver.duplicates.sum()).isEqualTo(100);
            assertThat(receiver.requests.sum()).isEqualTo(count+100);
            assertThat(n("SELECT sum(attempts) FROM app.mrr_test_gap_delivery")).isEqualTo(count+100);
            assertThat(n("SELECT count(*) FROM app.medical_audit_event")).isEqualTo(count);
            assertThat(n("SELECT count(*) FROM app.medical_audit_gap WHERE recovered_at IS NOT NULL")).isEqualTo(2000);
            long bytes=n("SELECT pg_total_relation_size('app.mrr_test_gap_delivery')+pg_total_relation_size('app.mrr_test_gap_receipt')");
            System.out.printf(Locale.ROOT,"G04_CAPACITY age_days=7 gaps=10000 open=10000 recovered=2000 workers=4 delivered=%d requests=%d dedup=%d errors=0 pending=0 seconds=%.3f rate=%.2f samples=%d worker_rss_peak_sum=%d worker_rss_peak_single=%d worker_heap_sampled_peak=%d parent_rss_initial=%d parent_rss_peak=%d storage_bytes=%d%n",
                delivered,receiver.requests.sum(),receiver.duplicates.sum(),seconds,delivered/seconds,samples,peakWorkers,peakEach,peakHeap,baseline,peakParent,bytes);
        }
    }
}
