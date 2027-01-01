package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.*;
import com.weepwood.imgapi.service.ArchiveIdentityCommandCandidate.*;
import com.weepwood.imgapi.utils.AuthContext;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import javax.sql.DataSource;
import java.sql.Connection;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.assertj.core.api.Assertions.*;

/** Native isolated PG only. Never register candidates or enable production writes. */
@MybatisTest(properties="spring.datasource.hikari.connection-timeout=1000")
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({MedicalAccess.class,ArchiveReconciliationService.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveMixedSoakExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource ds;
    @Autowired PlatformTransactionManager manager;
    @Autowired MedicalAccess access;
    @Autowired ArchiveReconciliationService legacy;
    static final long BASE=9007199254740992L;
    static final int N=1_000_000, SECONDS=600, WORKERS=10;
    static final String[] KINDS={"read","shadow","create"};
    final UUID material=UUID.randomUUID();
    ArchiveReadRollout rollout;
    ArchiveIdentityCommandCandidate candidate;
    final AtomicInteger next=new AtomicInteger(3_000_000);
    final AtomicReference<UUID> last=new AtomicReference<>();
    final long[] actors=new long[WORKERS];

    long count(String table){return jdbc.queryForObject("SELECT count(*) FROM app."+table,Long.class);}
    void guard(){
        assertThat(Boolean.getBoolean("mrr.test.route04.synthetic")).isTrue();
        String dir=jdbc.queryForObject("SHOW data_directory",String.class);
        assertThat(dir).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(jdbc.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        try{assertThat(Files.getFileStore(Path.of(dir)).getUsableSpace()).isGreaterThan(8L<<30);}
        catch(java.io.IOException e){throw new IllegalStateException(e);}
    }
    void initialize() throws java.sql.SQLException{
        var pool=ds.unwrap(HikariDataSource.class);
        pool.setMaximumPoolSize(WORKERS);
        // Set acquisition timeout before pool creation; runtime setters propagate on housekeeping.
        assertThat(pool.getConnectionTimeout()).isEqualTo(1000);
        rollout=new ArchiveReadRollout(legacy,jdbc,access,manager);
        assertThat(rollout.state().mode()).isEqualTo(ArchiveReadRollout.Mode.OFF);
        rollout.configure("SHADOW",10000,2);
        candidate=new ArchiveIdentityCommandCandidate(jdbc,access,manager,true,(a,m,b,s)->material.equals(m));
    }
    void auth(long actor){var s=new AuthSession();s.setId(actor);AuthContext.setCurrentUser(s);}
    void fixture(){
        assertThat(count("mr_archive")).isZero();
        new ResourceDatabasePopulator(new ClassPathResource("contracts/w2-isolated-command-schema.sql")).execute(ds);
        long t=System.nanoTime();
        for(int start=1;start<=N;start+=10000){
            jdbc.update("""
                INSERT INTO app.mr_archive(id,bah,sjh)
                SELECT ?+i,CASE WHEN i%5=0 THEN (11000000+i/20)::text ELSE (1000000+i)::text END,
                (1000000+i)::text FROM generate_series(?,?) i
                """,BASE,start,start+9999);
        }
        jdbc.execute("ANALYZE app.mr_archive");
        assertThat(count("mr_archive")).isEqualTo(N);
        for(int i=0;i<WORKERS;i++)
            actors[i]=jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!','ADMIN','active',false) RETURNING id",Long.class,"synthetic-route04-"+i);
        System.out.printf(Locale.ROOT,"R04_FIXTURE master=%d seconds=%.3f pool=%d shared_buffers=%s%n",N,elapsed(t),WORKERS,jdbc.queryForObject("SHOW shared_buffers",String.class));
    }
    static double elapsed(long t){return (System.nanoTime()-t)/1e9;}
    void page(int kind,int i){
        long after=BASE+i;
        var r=kind==0?legacy.page("MASTER",after,BASE+N,10):rollout.page("MASTER",after,BASE+N,10);
        assertThat(r.rows()).hasSize(10);
        assertThat(r.rows().getFirst()).containsEntry("id",Long.toString(after+1)).containsEntry("resolution_state","UNIQUE_MATCH");
        assertThat(r.rows().getLast()).containsEntry("id",Long.toString(after+10));
    }
    void create(){
        var cmd=new Command(UUID.randomUUID(),material,Map.of("bah",Integer.toString(next.incrementAndGet())));
        var r=candidate.create(cmd);
        assertThat(r.state()).isEqualTo(State.COMMITTED);
        assertThat(r.archiveId()).isNotNull();
        last.set(cmd.operationId());
    }
    static class Stats {
        final LongAdder ok=new LongAdder(),error=new LongAdder();
        // 1ms bins through 5s, then overflow; upper bound on p95, bounded memory.
        final AtomicLongArray hist=new AtomicLongArray(5002);
        void success(long ns){ok.increment();hist.incrementAndGet((int)Math.min(5001,(ns+999999)/1000000));}
        long p95(){long target=(long)Math.ceil(ok.sum()*.95),seen=0;for(int i=0;i<hist.length();i++){seen+=hist.get(i);if(seen>=target)return i;}return -1;}
    }
    void soak() throws Exception{
        guard();fixture();initialize();
        var all=new Stats[10][3];
        for(var row:all)Arrays.setAll(row,i->new Stats());
        var errors=new ConcurrentHashMap<String,LongAdder>();
        var executor=Executors.newFixedThreadPool(WORKERS);
        var ready=new CountDownLatch(WORKERS);
        var start=new CountDownLatch(1);
        var clock=new AtomicLong();
        var futures=new ArrayList<Future<?>>();
        long t;
        try{
            for(int w=0;w<WORKERS;w++){
                final int worker=w,kind=w<6?0:w<8?1:2;
                futures.add(executor.submit(()->{
                    var random=new Random(4040+worker);
                    auth(actors[worker]);ready.countDown();
                    try{
                        start.await();
                        long begin=clock.get(),end=begin+TimeUnit.SECONDS.toNanos(SECONDS);
                        while(System.nanoTime()<end){
                            long op=System.nanoTime();
                            int minute=(int)Math.min(9,(op-begin)/TimeUnit.MINUTES.toNanos(1));
                            var stat=all[minute][kind];
                            try{if(kind==2)create();else page(kind,random.nextInt(N-10));stat.success(System.nanoTime()-op);}
                            catch(RuntimeException|AssertionError e){stat.error.increment();errors.computeIfAbsent(KINDS[kind]+":"+e.getClass().getSimpleName(),k->new LongAdder()).increment();}
                        }
                    }finally{AuthContext.clear();}
                    return null;
                }));
            }
            assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue();
            t=System.nanoTime();clock.set(t);start.countDown();
            for(int minute=0;minute<10;minute++){
                long until=t+TimeUnit.MINUTES.toNanos(minute+1);
                while(System.nanoTime()<until)TimeUnit.NANOSECONDS.sleep(Math.min(TimeUnit.SECONDS.toNanos(1),until-System.nanoTime()));
                // Previous minute is reported after its in-flight operations finish (final report below).
                System.out.printf("R04_PROGRESS minute=%d shadows=%d trips=%d%n",minute+1,rollout.counts().shadows(),rollout.counts().trips());
            }
            for(var f:futures)f.get(20,TimeUnit.SECONDS);
        }finally{start.countDown();executor.shutdownNow();assertThat(executor.awaitTermination(20,TimeUnit.SECONDS)).isTrue();}
        double wall=elapsed(t);
        assertThat(wall).isGreaterThanOrEqualTo(SECONDS);
        long writes=0,failures=0;
        for(int m=0;m<10;m++)for(int k=0;k<3;k++){
            Stats s=all[m][k];if(k==2)writes+=s.ok.sum();failures+=s.error.sum();
            System.out.printf(Locale.ROOT,"R04_MINUTE minute=%d kind=%s ok=%d errors=%d p95_ms_upper=%d ops_s=%.2f%n",m+1,KINDS[k],s.ok.sum(),s.error.sum(),s.p95(),s.ok.sum()/60.0);
        }
        System.out.printf(Locale.ROOT,"R04_SOAK seconds=%.3f writes=%d errors=%d types=%s shadow=%s%n",wall,writes,failures,errors,rollout.counts());
        ledger(writes);
        assertThat(failures).isZero();
        assertThat(rollout.counts().trips()).isZero();
        assertThat(rollout.counts().shadows()).isPositive();
        assertThat(all[0][0].ok.sum()).isPositive();
        for(var row:all)for(var s:row)assertThat(s.ok.sum()).isPositive();
    }
    void ledger(long writes){
        long commands=count("mrr_w2_command"),events=count("mrr_w2_event"),claims=count("mrr_w2_claim"),masters=count("mr_archive");
        long bytes=jdbc.queryForObject("SELECT sum(pg_total_relation_size('app.'||t)) FROM unnest(ARRAY['mrr_w2_command','mrr_w2_event','mrr_w2_claim','mrr_w3_key','mrr_w3_gap']) t",Long.class);
        System.out.printf("R04_LEDGER master=%d commands=%d events=%d claims=%d bytes=%d%n",masters,commands,events,claims,bytes);
        assertThat(masters).isEqualTo(N+writes);assertThat(commands).isEqualTo(writes);assertThat(events).isEqualTo(2*writes);assertThat(claims).isEqualTo(writes);
        assertThat(count("mrr_w3_gap")).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_w2_command WHERE state<>'COMMITTED'",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_w2_command c WHERE NOT EXISTS (SELECT 1 FROM app.mrr_w2_event e WHERE e.operation_id=c.operation_id AND e.phase='INTENT') OR NOT EXISTS (SELECT 1 FROM app.mrr_w2_event e WHERE e.operation_id=c.operation_id AND e.phase='OUTCOME' AND e.observation='COMMITTED')",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_w2_claim c JOIN app.mrr_w2_command m USING(operation_id) LEFT JOIN app.mr_archive a ON a.id=m.archive_id WHERE a.id IS NULL OR app.numeric_code_key(a.bah) IS DISTINCT FROM c.shelf_key",Long.class)).isZero();
        assertThat(count("mrr_w3_key")).isEqualTo(writes);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mrr_w3_key WHERE revision<>1",Long.class)).isZero();
    }
    void cold() throws Exception{
        guard();initialize();
        // Fresh JVM and PostgreSQL shared buffers, not OS page-cache purge.
        long actor=jdbc.queryForObject("SELECT id FROM app.mr_auth_user WHERE username='synthetic-route04-0'",Long.class);
        auth(actor);
        try{
            var random=new Random(4041);
            for(int k=0;k<2;k++){
                List<Long> times=new ArrayList<>();
                for(int i=0;i<100;i++){long t=System.nanoTime();page(k,random.nextInt(N-10));times.add(System.nanoTime()-t);}
                Collections.sort(times);
                System.out.printf(Locale.ROOT,"R04_RESTART kind=%s n=100 p95_ms=%.3f%n",KINDS[k],times.get(94)/1e6);
            }
            assertThat(rollout.counts().shadows()).isEqualTo(100);
            long writes=count("mrr_w2_command");ledger(writes);
            List<UUID> ids=jdbc.query("SELECT operation_id FROM app.mrr_w2_command ORDER BY operation_id LIMIT 100",(rs,n)->rs.getObject(1,UUID.class));
            assertThat(ids).hasSize(100);
            List<Long> times=new ArrayList<>();
            for(UUID id:ids){long t=System.nanoTime();assertThat(jdbc.queryForList("SELECT phase,observation FROM app.mrr_w2_event WHERE operation_id=?",id)).hasSize(2);times.add(System.nanoTime()-t);}
            Collections.sort(times);
            long t=System.nanoTime();assertThat(candidate.detectGaps()).isZero();
            System.out.printf(Locale.ROOT,"R04_AUDIT_QUERY n=100 p95_ms=%.3f gap_scan_ms=%.3f%n",times.get(94)/1e6,elapsed(t)*1000);
            poolRecovery();
        }finally{AuthContext.clear();}
    }
    void poolRecovery() throws Exception{
        var pool=ds.unwrap(HikariDataSource.class);
        assertThat(pool.getConnectionTimeout()).isEqualTo(1000);
        for(int round=0;round<3;round++){
            var held=new ArrayList<Connection>();
            long before=count("mrr_w2_command");
            var command=new Command(UUID.randomUUID(),material,Map.of("bah",Integer.toString(9500000+round)));
            double writeWait,readWait;
            try{
                for(int i=0;i<WORKERS;i++)held.add(pool.getConnection());
                assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isEqualTo(WORKERS);
                long t=System.nanoTime();
                assertThatThrownBy(()->candidate.create(command))
                    .isInstanceOf(org.springframework.transaction.CannotCreateTransactionException.class)
                    .hasRootCauseInstanceOf(java.sql.SQLTransientConnectionException.class);
                writeWait=elapsed(t)*1000;
                System.out.printf(Locale.ROOT,"R04_POOL_WAIT round=%d kind=write configured_ms=%d actual_ms=%.3f%n",round+1,pool.getConnectionTimeout(),writeWait);
                assertThat(writeWait).isBetween(750.0,2500.0);
                t=System.nanoTime();
                assertThatThrownBy(()->page(0,100))
                    .isInstanceOf(org.springframework.transaction.CannotCreateTransactionException.class)
                    .hasRootCauseInstanceOf(java.sql.SQLTransientConnectionException.class);
                readWait=elapsed(t)*1000;
                System.out.printf(Locale.ROOT,"R04_POOL_WAIT round=%d kind=read configured_ms=%d actual_ms=%.3f%n",round+1,pool.getConnectionTimeout(),readWait);
                assertThat(readWait).isBetween(750.0,2500.0);
            }finally{for(var c:held)c.close();}
            long released=System.nanoTime();
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
            page(0,100);
            double readMs=elapsed(released)*1000;
            assertThat(count("mrr_w2_command")).isEqualTo(before);
            assertThat(count("mr_archive")).isEqualTo(N+before);
            assertThat(count("mrr_w2_event")).isEqualTo(2*before);
            long t=System.nanoTime();
            var result=candidate.create(command);assertThat(result.state()).isEqualTo(State.COMMITTED);
            double writeMs=elapsed(t)*1000;
            assertThat(candidate.create(command)).isEqualTo(result);
            ledger(before+1);
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
            System.out.printf(Locale.ROOT,"R04_POOL_RECOVERY round=%d exhausted=%d rejected=2 read_ms=%.3f write_ms=%.3f replay=1%n",round+1,WORKERS,readMs,writeMs);
        }
    }
    @Test void route04() throws Exception{
        if(Boolean.getBoolean("mrr.test.route04.poolOnly")){
            guard();fixture();initialize();auth(actors[0]);
            try{poolRecovery();}finally{AuthContext.clear();}
        }else if(Boolean.getBoolean("mrr.test.route04.restart"))cold();else soak();
    }
}
