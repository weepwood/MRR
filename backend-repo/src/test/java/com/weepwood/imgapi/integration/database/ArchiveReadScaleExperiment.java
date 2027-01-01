package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.repository.*;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.*;
import com.weepwood.imgapi.service.impl.SearchServiceImpl;
import com.weepwood.imgapi.utils.AuthContext;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.assertThat;

/** Explicit local native PG experiment; no real data, external database or HTTP. */
@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({ArchiveReadAssemblyService.class,ArchiveIdentityObservationRepository.class,ArchiveReadObservationRepository.class,
    SearchServiceImpl.class,MedicalAccess.class,ArchiveReconciliationService.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveReadScaleExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource datasource;
    @Autowired PlatformTransactionManager manager;
    @Autowired ArchiveReadAssemblyService assembler;
    @Autowired ArchiveReconciliationService legacy;
    @Autowired SearchService patients;
    @Autowired MedicalAccess access;
    long actor;
    final static long BASE=9007199254740992L;
    static final long GIB=1024L*1024*1024;
    static final long STAGE2_RESERVE=20*GIB, STAGE2_PER_MILLION=4*GIB;
    static final int STAGE2_MAX=5000000;
    final boolean stage3=Boolean.getBoolean("mrr.test.r3.scale.stage3");
    final boolean stage2=Boolean.getBoolean("mrr.test.r3.scale.stage2");
    final boolean stage3Replay=Boolean.getBoolean("mrr.test.r3.scale.stage3.replay");
    // Above 9M the low-BAH fixture wraps to an unused range, but its SJH stays
    // high. The resolver must reject these deliberate contradictory claims.
    static boolean fixtureConflict(int i){return i>9000000&&i%5!=0;}
    final boolean extended=stage2||stage3;
    static final int STAGE3_MAX=10000000;
    static final long STAGE3_STEP_BUDGET=5*GIB/2, STAGE3_BATCH_HEADROOM=GIB/2;
    final static String[] WORK={"page","exact","relations"};
    // Return only the last fully committed 10k batch; never label an incomplete target as measured.
    int fixture(int old,int n) throws Exception{
        long t=System.nanoTime();
        var store=Files.getFileStore(Path.of(jdbc.queryForObject("SHOW data_directory",String.class)));
        int completed=old;
        for(int start=old+1;start<=n;start+=10000){
            int end=Math.min(start+9999,n);
            final int first=start;
            if(extended){
                long free=store.getUsableSpace();
                if(stage3&&free<=STAGE2_RESERVE+STAGE3_BATCH_HEADROOM){
                    System.out.printf("G07_STAGE3_CAPACITY_STOP completed=%d target=%d free_bytes=%d required_bytes=%d reason=batch_guard%n",
                        completed,n,free,STAGE2_RESERVE+STAGE3_BATCH_HEADROOM);
                    break;
                }
                assertThat(free).as("remaining disk reserve").isGreaterThan(STAGE2_RESERVE);
                if((start-1)%250000==0)System.out.printf(Locale.ROOT,
                    "G07_GENERATE_PROGRESS completed=%d target=%d free_bytes=%d elapsed_s=%.3f%n",start-1,n,free,seconds(t));
            }
            new TransactionTemplate(manager).executeWithoutResult(tx->{
                jdbc.update("""
                    INSERT INTO app.mr_archive(id,bah,sjh)
                    SELECT ?+i,CASE WHEN i%5=0 THEN (11000000+i/20)::text WHEN i>9000000 THEN (i-9000000)::text ELSE (1000000+i)::text END,
                    (1000000+i)::text FROM generate_series(?,?) i
                    """,BASE,first,end);
                jdbc.update("""
                    INSERT INTO app.mr_patient(archive_id,bah,sjh,name)
                    SELECT id,bah,sjh,'synthetic' FROM app.mr_archive WHERE id BETWEEN ? AND ? AND (id-?)%10=0
                    """,BASE+first,BASE+end,BASE);
                jdbc.update("""
                    INSERT INTO app.mr_statistics(archive_id,bah,sjh,pages)
                    SELECT id,bah,sjh,2 FROM app.mr_archive WHERE id BETWEEN ? AND ? AND (id-?)%5=0
                    """,BASE+first,BASE+end,BASE);
                jdbc.update("""
                    INSERT INTO app.mr_scan(archive_id,bah,sjh,uploadflag,pages)
                    SELECT id,bah,sjh,CASE WHEN j=3 THEN 0 ELSE 1 END,j
                    FROM app.mr_archive CROSS JOIN generate_series(1,3) j WHERE id BETWEEN ? AND ?
                    """,BASE+first,BASE+end);
                jdbc.update("""
                    INSERT INTO app.mr_archive_box_record(archive_id,bah,sjh,box_no)
                    SELECT id,bah,sjh,'synthetic' FROM app.mr_archive WHERE id BETWEEN ? AND ? AND (id-?)%20=0
                    """,BASE+first,BASE+end,BASE);
            });
            completed=end;
        }
        System.out.printf(Locale.ROOT,"G07_GENERATE n=%d delta=%d seconds=%.3f%n",completed,completed-old,seconds(t));
        return completed;
    }
    void measureVolume(int n){
        for(String table:List.of("mr_archive","mr_patient","mr_statistics","mr_scan","mr_archive_box_record")){
            jdbc.execute("ANALYZE app."+table);
            long count=jdbc.queryForObject("SELECT count(*) FROM app."+table,Long.class);
            long expected=switch(table){case "mr_archive"->n;case "mr_patient"->n/10;case "mr_statistics"->n/5;case "mr_scan"->3L*n;default->n/20;};
            assertThat(count).as(table).isEqualTo(expected);
            System.out.printf("G07_TABLE n=%d name=%s rows=%d heap=%d indexes=%d total=%d%n",n,table,count,
                jdbc.queryForObject("SELECT pg_relation_size('app."+table+"')",Long.class),
                jdbc.queryForObject("SELECT pg_indexes_size('app."+table+"')",Long.class),
                jdbc.queryForObject("SELECT pg_total_relation_size('app."+table+"')",Long.class));
        }
        System.out.printf("G07_DATABASE n=%d bytes=%d%n",n,jdbc.queryForObject("SELECT pg_database_size(current_database())",Long.class));
        if(extended){
            for(var row:jdbc.queryForList("""
                SELECT t.relname AS table_name, i.relname AS index_name, pg_relation_size(i.oid) AS bytes
                FROM pg_index x JOIN pg_class t ON t.oid=x.indrelid
                JOIN pg_class i ON i.oid=x.indexrelid JOIN pg_namespace ns ON ns.oid=t.relnamespace
                WHERE ns.nspname='app' AND t.relname IN ('mr_archive','mr_patient','mr_statistics','mr_scan','mr_archive_box_record')
                ORDER BY t.relname,i.relname
                """))System.out.printf("G07_INDEX_SIZE n=%d table=%s index=%s bytes=%s%n",n,row.get("table_name"),row.get("index_name"),row.get("bytes"));
        }
    }
    static double seconds(long t){return (System.nanoTime()-t)/1e9;}
    static double quantile(List<Long> ns,double q){var a=ns.stream().sorted().toList();return a.get((int)Math.ceil(q*a.size())-1)/1e6;}
    void runOne(String work,int i,int n){
        var auth=new AuthSession();auth.setId(actor);AuthContext.setCurrentUser(auth);
        try{
            long id=BASE+i;
            if(work.equals("page")){
                int start=Math.min(i,n-51);
                var page=legacy.page("MASTER",BASE+start,BASE+n,50);
                assertThat(page.rows()).hasSize(50);
                for(int k=0;k<50;k++){
                    int row=start+k+1;
                    assertThat(page.rows().get(k)).containsEntry("id",Long.toString(BASE+row))
                        .containsEntry("resolution_state",fixtureConflict(row)?"CODE_CONFLICT":"UNIQUE_MATCH");
                }
            }else if(work.equals("exact")){
                var tx=new TransactionTemplate(manager);
                tx.setReadOnly(true);tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);tx.setTimeout(5);
                var r=tx.execute(s->{
                    access.require(actor,"record:read","search:read");
                    return patients.getPatientByArchive(id,Integer.toString(i%5==0?11000000+i/20:i>9000000?i-9000000:1000000+i),Integer.toString(1000000+i));
                });
                assertThat(r.archiveId()).isEqualTo(Long.toString(id));
                assertThat(r.state()).isEqualTo(fixtureConflict(i)?"REVIEW_REQUIRED":i%10==0?"LINKED":"UNLINKED");
                if(fixtureConflict(i))assertThat(r.patient()).isNull();
            }else{
                var r=assembler.observe(id);
                if(fixtureConflict(i)){
                    assertThat(r.identity().state().name()).isEqualTo("REVIEW_REQUIRED");
                    assertThat(r.identity().archiveId()).isNull();
                    assertThat(r.patient().state().name()).isEqualTo("NOT_OBSERVED");
                    assertThat(r.registration().state().name()).isEqualTo("NOT_OBSERVED");
                    assertThat(r.images().activeLinkedRowCount()).isNull();
                    assertThat(r.physicalLocation().linkedCountLowerBound()).isNull();
                    return;
                }
                assertThat(r.identity().archiveId()).isEqualTo(Long.toString(id));
                assertThat(r.patient().state().name()).isEqualTo(i%10==0?"LINKED":"UNLINKED");
                assertThat(r.registration().state().name()).isEqualTo(i%5==0?"SINGLE_SOURCE_CANDIDATE":"NO_LINKED_STATISTICS");
                assertThat(r.images().activeLinkedRowCount()).isEqualTo(2L);
                assertThat(r.physicalLocation().linkedCountLowerBound()).isEqualTo(i%20==0?1:0);
            }
        }finally{AuthContext.clear();}
    }
    int target(Random r,int n,int j){return j%2==0?1+r.nextInt(Math.min(n,1000)):1+r.nextInt(n);}
    int workTarget(Random r,int n,int j,String work){
        int i=target(r,n,j);
        if(!stage3||work.equals("page"))return i;
        // Do not mix cheap rejection latency into successful exact/relations measurements.
        while(fixtureConflict(i))i=target(r,n,j);
        return i;
    }
    void latency(int n){
        for(String work:WORK){
            Random r=new Random(1107);
            for(int j=0;j<10;j++)runOne(work,workTarget(r,n,j,work),n);
            List<Long> times=new ArrayList<>();
            for(int j=0;j<100;j++){int i=workTarget(r,n,j,work);long t=System.nanoTime();runOne(work,i,n);times.add(System.nanoTime()-t);}
            System.out.printf(Locale.ROOT,"G07_LATENCY n=%d work=%s samples=%d p50_ms=%.3f p95_ms=%.3f p99_ms=%.3f%n",n,work,times.size(),quantile(times,.5),quantile(times,.95),quantile(times,.99));
        }
    }
    void concurrent(int n,int concurrency) throws Exception{
        var pool=Executors.newFixedThreadPool(concurrency);
        var ready=new CountDownLatch(concurrency);var start=new CountDownLatch(1);
        var times=new ConcurrentLinkedQueue<Long>();
        var errors=new ConcurrentLinkedQueue<String>();
        var futures=new ArrayList<Future<?>>();
        var byWork=new ConcurrentHashMap<String,ConcurrentLinkedQueue<Long>>();
        for(String work:WORK)byWork.put(work,new ConcurrentLinkedQueue<>());
        int per=extended?60:12;
        try{
            for(int k=0;k<concurrency;k++){
                final int worker=k;
                futures.add(pool.submit(()->{
                    Random r=new Random(1207+worker);ready.countDown();start.await();
                    for(int j=0;j<per;j++){
                        String work=WORK[(worker+j)%3];int i=workTarget(r,n,j,work);long t=System.nanoTime();
                        try{
                            runOne(work,i,n);
                            long elapsed=System.nanoTime()-t;times.add(elapsed);byWork.get(work).add(elapsed);
                        }
                        catch(Exception|AssertionError e){errors.add(e.getClass().getSimpleName());}
                    }return null;
                }));
            }
            assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue();long t=System.nanoTime();start.countDown();
            for(var f:futures)f.get(120,TimeUnit.SECONDS);
            double wall=seconds(t);
            System.out.printf(Locale.ROOT,"G07_CONCURRENT n=%d workers=%d attempts=%d success=%d errors=%d types=%s seconds=%.3f ops_s=%.2f p50_ms=%.3f p95_ms=%.3f%n",n,concurrency,concurrency*per,times.size(),errors.size(),new TreeSet<>(errors),wall,times.size()/wall,quantile(new ArrayList<>(times),.5),quantile(new ArrayList<>(times),.95));
            assertThat(errors).isEmpty();
            assertThat(times).hasSize(concurrency*per);
            if(extended)for(String work:WORK){
                var samples=new ArrayList<>(byWork.get(work));
                assertThat(samples).hasSize(concurrency*per/WORK.length);
                System.out.printf(Locale.ROOT,"G07_CONCURRENT_WORK n=%d workers=%d work=%s samples=%d p50_ms=%.3f p95_ms=%.3f p99_ms=%.3f%n",
                    n,concurrency,work,samples.size(),quantile(samples,.5),quantile(samples,.95),quantile(samples,.99));
            }
        }finally{start.countDown();pool.shutdownNow();}
    }
    void plan(int n,String label,String sql,Object... args){
        String json=jdbc.queryForObject("EXPLAIN (ANALYZE,BUFFERS,FORMAT JSON) "+sql,String.class,args);
        System.out.println("G07_PLAN n="+n+" label="+label+" "+json.replaceAll("\\s+"," "));
    }
    void plans(int n) throws Exception{
        long id=BASE+n/2;
        plan(n,"page","SELECT master_id::text AS id,identity_state,resolution_state,candidate_count_lower_bound,rule_version FROM app.archive_identity_census_v1(?,?,?) ORDER BY master_id",id,BASE+n,51);
        String exact=String.join(" ",com.weepwood.imgapi.mapper.SearchMapper.class.getMethod("observeArchivePatient",long.class).getAnnotation(org.apache.ibatis.annotations.Select.class).value()).replace("#{archiveId}","?");
        plan(n,"exact",exact,id);
        plan(n,"statistics","SELECT * FROM app.archive_statistics_candidate_v1(?)",id);
        plan(n,"scan_probe","SELECT id FROM app.mr_scan WHERE archive_id=? AND uploadflag<>0 LIMIT 1001",id);
        plan(n,"box_probe","SELECT id FROM app.mr_archive_box_record WHERE archive_id=? LIMIT 51",id);
        plan(n,"key_probe","SELECT id FROM app.mr_archive WHERE app.numeric_code_key(sjh)=? LIMIT 2",Integer.toString(1000000+n/2));
    }
    void stage3Measure(int n) throws Exception{
        measureVolume(n);
        plans(n);latency(n);concurrent(n,50);
        if(n>9000000){
            int denied=0;
            for(int i:new int[]{8999999,9000000,9000001,n}){
                for(String work:List.of("exact","relations"))runOne(work,i,n);
                if(fixtureConflict(i))denied+=2;
            }
            int conflictCount=(n-9000000)-(n/5-1800000);
            assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM app.mr_archive
                WHERE id>? AND length(bah)<8 AND bah<>sjh
                """,Long.class,BASE+9000000)).isEqualTo((long)conflictCount);
            // Sample contradictory point paths separately with deterministic coverage.
            int samples=0;
            for(int i=9000001;i<=n&&samples<100;i+=5){
                runOne("exact",i,n);runOne("relations",i,n);samples++;
            }
            System.out.printf("G07_STAGE3_CONFLICT rows=%d boundary_denials=%d separate_point_pairs=%d%n",conflictCount,denied,samples);
        }
        var disk=Files.getFileStore(Path.of(jdbc.queryForObject("SHOW data_directory",String.class)));
        assertThat(disk.getUsableSpace()).isGreaterThan(STAGE2_RESERVE);
        System.out.printf("G07_STAGE3_RESULT target=%d reached=%d scans=%d full=%s free_bytes=%d%n",
            STAGE3_MAX,n,3L*n,n==STAGE3_MAX,disk.getUsableSpace());
    }
    @Test void scale() throws Exception{
        assertThat(Boolean.getBoolean("mrr.test.r3.scale.synthetic")).isTrue();
        String dir=jdbc.queryForObject("SHOW data_directory",String.class);
        assertThat(dir).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(Files.getFileStore(Path.of(dir)).getUsableSpace()).isGreaterThan(15L*1024*1024*1024);
        assertThat(jdbc.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        if(stage3Replay){
            assertThat(stage3&&!stage2).isTrue();
            assertThat(Path.of(dir).toRealPath()).isEqualTo(Path.of(Objects.requireNonNull(System.getenv("MRR_G07_REPLAY_DIR"))).toRealPath());
            assertThat(Files.getFileStore(Path.of(dir)).getUsableSpace()).isGreaterThan(STAGE2_RESERVE);
            actor=jdbc.queryForObject("SELECT id FROM app.mr_auth_user WHERE username='synthetic-g07' AND password_hash='!synthetic-disabled!'",Long.class);
            assertThat(jdbc.queryForObject("SELECT min(id) FROM app.mr_archive",Long.class)).isEqualTo(BASE+1);
            assertThat(jdbc.queryForObject("SELECT max(id) FROM app.mr_archive",Long.class)).isEqualTo(BASE+STAGE3_MAX);
            assertThat(jdbc.queryForObject("SELECT bah||':'||sjh FROM app.mr_archive WHERE id=?",String.class,BASE+9000001)).isEqualTo("1:10000001");
            datasource.unwrap(HikariDataSource.class).setMaximumPoolSize(10);
            System.out.println("G07_STAGE3_REPLAY read_only_business=true retained_synthetic_full_fixture=true");
            stage3Measure(STAGE3_MAX);
            return;
        }
        for(String table:List.of("mr_archive","mr_patient","mr_statistics","mr_scan","mr_archive_box_record"))
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app."+table,Long.class)).isZero();
        var disk=Files.getFileStore(Path.of(dir));
        assertThat(stage2&&stage3).isFalse();
        if(stage3){
            System.out.printf("G07_STAGE3_PREFLIGHT free_bytes=%d reserve_bytes=%d step_budget_bytes=%d batch_headroom_bytes=%d target_master=%d target_scan=%d%n",
                disk.getUsableSpace(),STAGE2_RESERVE,STAGE3_STEP_BUDGET,STAGE3_BATCH_HEADROOM,STAGE3_MAX,3L*STAGE3_MAX);
        }
        if(stage2){
            long free=disk.getUsableSpace();
            long required=STAGE2_RESERVE+3*STAGE2_PER_MILLION;
            System.out.printf("G07_STAGE2_PREFLIGHT free_bytes=%d required_bytes=%d reserve_bytes=%d max_master=%d max_scan=%d%n",
                free,required,STAGE2_RESERVE,STAGE2_MAX,3L*STAGE2_MAX);
            assertThat(free).as("3M/9M preflight").isGreaterThan(required);
        }
        var hikari=datasource.unwrap(HikariDataSource.class);
        hikari.setMaximumPoolSize(10);
        System.out.printf("G07_ENV pool=%d shared_buffers=%s max_connections=%s work_mem=%s%n",hikari.getMaximumPoolSize(),
            jdbc.queryForObject("SHOW shared_buffers",String.class),jdbc.queryForObject("SHOW max_connections",String.class),jdbc.queryForObject("SHOW work_mem",String.class));
        actor=jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES ('synthetic-g07','!synthetic-disabled!','ADMIN','active',false) RETURNING id",Long.class);
        int old=0;
        if(stage3){
            for(int target=1000000;target<=STAGE3_MAX;target+=1000000){
                long free=disk.getUsableSpace();
                System.out.printf("G07_STAGE3_ADMISSION from=%d to=%d free_bytes=%d required_bytes=%d%n",
                    old,target,free,STAGE2_RESERVE+STAGE3_STEP_BUDGET);
                if(free<=STAGE2_RESERVE+STAGE3_STEP_BUDGET){
                    System.out.printf("G07_STAGE3_CAPACITY_STOP completed=%d target=%d free_bytes=%d reason=step_guard%n",old,target,free);
                    break;
                }
                int actual=fixture(old,target);
                old=actual;
                if(actual<target)break;
                // No full-table count or load before the final size: measure actual final state once.
            }
            assertThat(old).as("at least one completed synthetic batch").isPositive();
            assertThat(disk.getUsableSpace()).as("reserve before final read-only measurement").isGreaterThan(STAGE2_RESERVE);
            stage3Measure(old);
            return;
        }
        for(int n:stage2?new int[]{3000000,STAGE2_MAX}:new int[]{100000,1000000}){
            if(stage2&&old>0){
                long free=disk.getUsableSpace(), required=STAGE2_RESERVE+(n-old)/1000000*STAGE2_PER_MILLION;
                System.out.printf("G07_STAGE2_EXTENSION from=%d to=%d free_bytes=%d required_bytes=%d%n",old,n,free,required);
                if(free<=required){System.out.println("G07_STAGE2_CAPACITY_STOP n="+old+" reason=disk_budget");break;}
            }
            assertThat(Files.getFileStore(Path.of(dir)).getUsableSpace()).isGreaterThan(12L*1024*1024*1024);
            assertThat(fixture(old,n)).isEqualTo(n);old=n;measureVolume(n);
            plans(n);latency(n);if(!stage2)concurrent(n,10);concurrent(n,50);
            System.out.println("G07_INDEX_STATS n="+n+" "+jdbc.queryForList("""
                SELECT relname,indexrelname,idx_scan,idx_tup_read,idx_tup_fetch FROM pg_stat_user_indexes
                WHERE schemaname='app' AND relname IN ('mr_archive','mr_patient','mr_statistics','mr_scan','mr_archive_box_record') AND idx_scan>0
                ORDER BY relname,indexrelname
                """));
            System.out.printf("G07_STAGE_COMPLETE n=%d free_bytes=%d%n",n,Files.getFileStore(Path.of(dir)).getUsableSpace());
        }
    }
}
