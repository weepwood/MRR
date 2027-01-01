package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.*;
import com.weepwood.imgapi.service.ArchiveIdentityCommandCandidate.*;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import com.weepwood.imgapi.utils.AuthContext;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** Test-only bridge: real import previews, then separate candidate CREATE commands.
 * Never call legacy import(false), install a production bean or publish source rows.
 */
@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import(MedicalAccess.class)
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveImportLockDomainExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource ds;
    @Autowired PlatformTransactionManager manager;
    @Autowired MedicalAccess access;
    enum Source { SCAN, BOX, STATISTICS, PATIENT }
    record Prepared(Source source,long actor,UUID material,Map<String,String> fields,String bahKey,String shelfKey,Command command) {}
    final List<Long> actors=new ArrayList<>();
    final TabularImportFileReader reader=new TabularImportFileReader();
    boolean isolated;

    long count(String table){return jdbc.queryForObject("SELECT count(*) FROM app."+table,Long.class);}
    static void auth(long actor){var session=new AuthSession();session.setId(actor);AuthContext.setCurrentUser(session);}
    @BeforeEach void setup() throws Exception {
        assertThat(Boolean.getBoolean("mrr.test.w3.import.synthetic")).isTrue();
        assertThat(jdbc.queryForObject("SHOW data_directory",String.class)).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
        assertThat(jdbc.queryForObject("SHOW server_version_num",Integer.class)).isBetween(160000,169999);
        assertThat(count("mr_archive")).isZero();
        assertNoSources();
        isolated=true;
        ds.unwrap(HikariDataSource.class).setMaximumPoolSize(8);
        new ResourceDatabasePopulator(new ClassPathResource("contracts/w2-isolated-command-schema.sql")).execute(ds);
        for(Source source:Source.values()){
            actors.add(jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'!synthetic-disabled!','ADMIN','active',false) RETURNING id",
                Long.class,"synthetic-w3-import-"+source+"-"+UUID.randomUUID()));
        }
    }
    @AfterEach void cleanup(){
        AuthContext.clear();
        if(!isolated)return;
        jdbc.execute("DROP TABLE IF EXISTS app.mrr_w3_gap,app.mrr_w3_key,app.mrr_w2_event,app.mrr_w2_claim,app.mrr_w2_command");
        jdbc.update("DELETE FROM app.mr_archive");
        for(long actor:actors)jdbc.update("DELETE FROM app.mr_auth_user WHERE id=?",actor);
    }
    void assertNoSources(){
        for(String table:List.of("mr_scan","mr_archive_box_record","mr_statistics","mr_patient"))
            assertThat(count(table)).as(table+" must not be written by this preview-only bridge").isZero();
    }
    MockMultipartFile file(Source source,String bah,String sjh){
        String csv=switch(source){
            case SCAN -> "sjh,bah,brxh,folder,filename,btype,filesize\n"+sjh+","+bah+",,synthetic-w3,one.jpg,0,10\n";
            case BOX -> "bah,sjh,box_no,expected_box_no,status,remark\n"+bah+","+sjh+",A,A,NORMAL,\n";
            case STATISTICS -> "bah,cid,openerno,date,type,pages,sjh,patientname,inpatientdepartment,patientid,dischargedate\n"+bah+",C01,U01,2026-01-02,synthetic,12,"+sjh+",synthetic,,,\n";
            case PATIENT -> "bah,name,idcard,ruyuan,admissiontime,department,bingqu,chuangwei,sjh\n"+bah+",synthetic,,,,,,,"+sjh+"\n";
        };
        return new MockMultipartFile("file","synthetic.csv","text/csv",csv.getBytes(StandardCharsets.UTF_8));
    }
    Prepared preview(Source source,String bah,String sjh) throws IOException{
        var file=file(source,bah,sjh);
        long actor=actors.get(source.ordinal());
        var cache=mock(org.springframework.cache.CacheManager.class);
        var tx=new TransactionTemplate(manager);
        tx.setTimeout(15);
        auth(actor);
        try{
            tx.executeWithoutResult(status->{
                try{
                    if(source==Source.PATIENT){
                        var r=new PatientImportService(jdbc,reader,access).importPatients(file,true);
                        assertThat(r.dryRun()&&r.canImport()).as(source.toString()).isTrue();
                        assertThat(r.validRows()).isEqualTo(1);
                    }else{
                        var r=switch(source){
                            case SCAN -> new ScanDataExchangeService(jdbc,reader,cache,access).importScans(file,true);
                            case BOX -> new ArchiveBoxDataExchangeService(jdbc,reader,access,cache).importArchiveBoxes(file,true);
                            case STATISTICS -> new StatisticsDataExchangeService(jdbc,reader,access,cache).importStatistics(file,true);
                            default -> throw new AssertionError(source);
                        };
                        assertThat(r.dryRun()&&r.canImport()).as(source.toString()).isTrue();
                        assertThat(r.validRows()).isEqualTo(1);
                    }
                }catch(IOException ex){throw new java.io.UncheckedIOException(ex);}
            });
        }finally{AuthContext.clear();}
        assertNoSources();
        assertThat(count("mr_archive")).isZero();
        // Recover only identity fields from the same one-row fixture, not a caller-provided target ID.
        var parsed=reader.read(file,1024*1024,1);
        assertThat(parsed.rows()).hasSize(1);
        var values=parsed.rows().getFirst().values();
        Map<String,String> fields=Map.of("bah",values.get(parsed.headers().indexOf("bah")),"sjh",values.get(parsed.headers().indexOf("sjh")));
        var key=jdbc.queryForMap("SELECT * FROM app.archive_identity_key_v1(?,?)",fields.get("bah"),fields.get("sjh"));
        assertThat(key.get("identity_state")).isEqualTo("COMPLETE");
        UUID material=UUID.randomUUID();
        return new Prepared(source,actor,material,fields,(String)key.get("bah_key"),(String)key.get("shelf_key"),new Command(UUID.randomUUID(),material,fields,0L));
    }
    ArchiveIdentityCommandCandidate candidate(Prepared input,CountDownLatch entered,CountDownLatch release){
        return new ArchiveIdentityCommandCandidate(jdbc,access,manager,true,(actor,material,bah,shelf)->{
            assertThat(actor).isEqualTo(input.actor());
            assertThat(material).isEqualTo(input.material());
            assertThat(bah).isEqualTo(input.bahKey());
            assertThat(shelf).isEqualTo(input.shelfKey());
            if(entered!=null){
                entered.countDown();
                try{if(!release.await(3,TimeUnit.SECONDS))throw new IllegalStateException("winner release timeout");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
            }
            return true;
        });
    }
    Result invoke(Prepared input,ArchiveIdentityCommandCandidate svc,Command command){
        auth(input.actor());
        try{return svc.create(command);}finally{AuthContext.clear();}
    }
    void paired(Prepared input,Command command,Result result){
        var row=jdbc.queryForMap("SELECT actor_id,state,reason,archive_id FROM app.mrr_w2_command WHERE operation_id=?",command.operationId());
        assertThat(row).containsEntry("actor_id",input.actor()).containsEntry("state",result.state().name()).containsEntry("reason",result.reason());
        assertThat(row.get("archive_id")).isEqualTo(result.archiveId());
        assertThat(jdbc.queryForList("SELECT phase,observation FROM app.mrr_w2_event WHERE operation_id=? ORDER BY phase",command.operationId()))
            .containsExactly(Map.of("phase","INTENT","observation","ADMITTED"),Map.of("phase","OUTCOME","observation",result.state().name()));
    }
    @ParameterizedTest
    @ValueSource(ints={0,1,2,3,4,5,6,7})
    void fourSourceMatrix(int round) throws Exception{
        int leader=round%4;
        boolean conflict=round>=4;
        boolean low=!conflict&&round%2==0;
        String shelf=Integer.toString(7654400+round);
        String high="10114433";
        var inputs=new ArrayList<Prepared>();
        for(Source source:Source.values()){
            int i=source.ordinal();
            String bah=low?shelf:high;
            if(conflict&&i!=leader)bah=(i==(leader+1)%4)?shelf:Integer.toString(10114434+i);
            // Preserve raw aliases in input; all four must resolve to exactly one lock key.
            if(!conflict&&low&&i%2==1)bah="0"+bah;
            inputs.add(preview(source,bah,i%2==0?shelf:"0"+shelf));
        }
        assertThat(inputs.stream().map(Prepared::shelfKey).distinct().toList()).containsExactly(shelf);
        assertThat(count("mrr_w2_command")).isZero();
        var winner=inputs.get(leader);
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        var pool=Executors.newFixedThreadPool(4);
        var futures=new HashMap<Source,Future<Result>>();
        var services=new EnumMap<Source,ArchiveIdentityCommandCandidate>(Source.class);
        for(var input:inputs)services.put(input.source(),candidate(input,input==winner?entered:null,input==winner?release:null));
        try{
            futures.put(winner.source(),pool.submit(()->invoke(winner,services.get(winner.source()),winner.command())));
            assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            for(var input:inputs)if(input!=winner)futures.put(input.source(),pool.submit(()->invoke(input,services.get(input.source()),input.command())));
            long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(1400);
            long blocked=0;
            while(System.nanoTime()<deadline){
                blocked=jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock' AND lower(query) LIKE '%insert into app.mrr_w3_key%'",Long.class);
                if(blocked==3)break;
                Thread.sleep(10);
            }
            assertThat(blocked).as("three actual PostgreSQL waiters on common key insert").isEqualTo(3L);
            release.countDown();
            var outcomes=new EnumMap<Source,Result>(Source.class);
            for(var input:inputs)outcomes.put(input.source(),futures.get(input.source()).get(10,TimeUnit.SECONDS));
            var committed=outcomes.get(winner.source());
            assertThat(committed.state()).isEqualTo(State.COMMITTED);
            for(var input:inputs){
                var result=outcomes.get(input.source());
                if(input!=winner)assertThat(result).isEqualTo(new Result(State.REJECTED,"REVISION_CHANGED",null));
                paired(input,input.command(),result);
                assertThat(invoke(input,services.get(input.source()),input.command())).isEqualTo(result);
            }
            assertThat(count("mrr_w2_event")).isEqualTo(8L);
            var master=jdbc.queryForList("SELECT * FROM app.mr_archive ORDER BY id");
            assertThat(master).hasSize(1);
            assertThat(master.getFirst()).containsEntry("id",committed.archiveId());
            assertThat(jdbc.queryForMap("SELECT archive_id,resolution_state FROM app.resolve_archive_identity_v1(?,?)",winner.fields().get("bah"),winner.fields().get("sjh")))
                .containsEntry("archive_id",committed.archiveId()).containsEntry("resolution_state","UNIQUE_MATCH");
            // Re-admit each losing source at the current revision: prove domain refusal, not merely stale revision.
            for(var input:inputs)if(input!=winner){
                var cmd=new Command(UUID.randomUUID(),input.material(),input.fields(),1L);
                var result=invoke(input,services.get(input.source()),cmd);
                assertThat(result).isEqualTo(new Result(State.REJECTED,conflict?"CODE_CONFLICT":"EXISTING_MASTER",null));
                paired(input,cmd,result);
                assertThat(invoke(input,services.get(input.source()),cmd)).isEqualTo(result);
            }
            assertThat(jdbc.queryForList("SELECT * FROM app.mr_archive ORDER BY id")).isEqualTo(master);
            assertThat(count("mrr_w2_command")).isEqualTo(7L);
            assertThat(count("mrr_w2_event")).isEqualTo(14L);
            assertThat(count("mrr_w2_claim")).isEqualTo(1L);
            assertThat(jdbc.queryForMap("SELECT shelf_key,operation_id FROM app.mrr_w2_claim"))
                .containsEntry("shelf_key",shelf).containsEntry("operation_id",winner.command().operationId());
            assertThat(jdbc.queryForMap("SELECT shelf_key,revision FROM app.mrr_w3_key")).containsEntry("shelf_key",shelf).containsEntry("revision",1L);
            assertThat(count("mrr_w3_gap")).isZero();
            assertNoSources();
            System.out.printf("W3_IMPORT round=%d leader=%s mode=%s previews=4 waiters=3 committed=1 stale_rejected=3 domain_rejected=3 paired=7 events=14 replay=7 sources_written=0%n",
                round+1,winner.source(),conflict?"conflict":low?"low-alias":"high-alias");
        }finally{release.countDown();pool.shutdownNow();assertThat(pool.awaitTermination(10,TimeUnit.SECONDS)).isTrue();}
    }
}
