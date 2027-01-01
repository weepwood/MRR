package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.common.AuthSession;
import com.weepwood.imgapi.dto.resp.ArchiveReadSummaryV1;
import com.weepwood.imgapi.exception.BusinessException;
import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.mapper.ArchiveRecordMapper;
import com.weepwood.imgapi.mapper.ArchiveRecordMapper.IdentityRow;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository;
import com.weepwood.imgapi.repository.ArchiveIdentityObservationRepository.Observation;
import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ArchiveReadModel;
import com.weepwood.imgapi.service.ArchiveReadModel.IdentityState;
import com.weepwood.imgapi.service.ArchiveReadModel.MasterObservation;
import com.weepwood.imgapi.service.ArchiveReconciliationService;
import com.weepwood.imgapi.utils.AuthContext;
import com.weepwood.imgapi.utils.EncounterReadIdentity;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.JsonNode;

import javax.sql.DataSource;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Explicit synthetic-only experiment, not a default Failsafe IT or production caller. */
@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({MedicalAccess.class, ArchiveIdentityObservationRepository.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class ArchiveIdentityShadowExperiment extends PostgresqlIntegrationTestSupport {
    private static final long BASE=9_007_199_254_740_992L;
    private static final int SIZE=10_000, PAGE=50;
    private static final String FULL="R3_SHADOW_FULL", LEGACY="R3_SHADOW_LEGACY";
    private static final String BATCH="""
        WITH page AS MATERIALIZED (
          SELECT id,bah,sjh FROM app.mr_archive WHERE id>? AND id<=? ORDER BY id LIMIT ?
        )
        SELECT p.id,p.bah,p.sjh,k.identity_state,r.resolution_state,
               r.archive_id::text AS resolved_id,r.candidate_count_lower_bound,r.rule_version
        FROM page p
        CROSS JOIN LATERAL app.archive_identity_key_v1(p.bah,p.sjh) k
        CROSS JOIN LATERAL app.resolve_archive_identity_v1(p.bah,p.sjh) r
        ORDER BY p.id
        """;
    private static final String OLD_SQL="""
        SELECT master_id::text AS id,identity_state,resolution_state,candidate_count_lower_bound,rule_version
        FROM app.archive_identity_census_v1(?,?,?) ORDER BY master_id
        """;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource datasource;
    @Autowired PlatformTransactionManager manager;
    @Autowired MedicalAccess access;
    @Autowired ArchiveRecordMapper masters;
    @Autowired ArchiveIdentityObservationRepository identities;

    // Count actual application business SELECT calls, excluding the separately
    // identified authorization query, SET LOCAL, and instrumentation.
    static final class CountingJdbc extends JdbcTemplate {
        int reads;
        CountingJdbc(DataSource ds){super(ds);}
        @Override public List<Map<String,Object>> queryForList(String sql,Object... args){
            reads++;return super.queryForList(sql,args);
        }
        @Override public Map<String,Object> queryForMap(String sql){
            reads++;return super.queryForMap(sql);
        }
        @Override public Map<String,Object> queryForMap(String sql,Object... args){
            reads++;return super.queryForMap(sql,args);
        }
    }
    static long number(Map<String,Object> r,String key){return ((Number)r.get(key)).longValue();}
    static String text(Map<String,Object> r,String key){return Objects.toString(r.get(key),null);}
    static void count(Map<String,Integer> counts,String key){counts.merge(key,1,Integer::sum);}
    static void require(boolean b,String gate){if(!b)throw new AssertionError(gate);}
    static String cohort(int n){
        if(n<=6000)return "LOW_UNIQUE";
        if(n<=8000)return "SAME_BAH_DIFFERENT_SJH";
        if(n<=9000)return "NORMALIZED_COMPETITION";
        if(n<=9500)return "MISSING_SJH";
        if(n<=9800)return "CONTRADICTORY_LOW";
        return "OVERSIZE_READ_CONTRACT";
    }
    private long actor(String role){
        jdbc.update("INSERT INTO app.mr_auth_role(code,name,permissions) VALUES (?,?,?)",role,role,
            FULL.equals(role)?"system:manage,record:manage,search:read":"system:manage,record:manage");
        return jdbc.queryForObject("INSERT INTO app.mr_auth_user(username,password_hash,role_code,status,must_change_password) VALUES (?,'synthetic-disabled',?,'active',false) RETURNING id",Long.class,role,role);
    }
    private void useActor(long id){var actor=new AuthSession();actor.setId(id);AuthContext.setCurrentUser(actor);}
    private void authorize(){
        var actor=AuthContext.getCurrentUser();
        if(actor==null)throw new BusinessException(401,"missing actor");
        access.require(actor.getId(),"system:manage","record:manage","system:read","record:read","search:read");
    }
    private ArchiveReadSummaryV1 projection(Map<String,Object> r){
        long id=number(r,"id");
        var master=new IdentityRow(id,text(r,"bah"),text(r,"sjh"));
        var evidence=new Observation(text(r,"identity_state"),text(r,"resolution_state"),text(r,"resolved_id"),
            (int)number(r,"candidate_count_lower_bound"),null,null,null,(int)number(r,"rule_version"),null,null);
        return ArchiveReadSummaryV1.project(ArchiveReadModel.compose(id,new MasterObservation(master,evidence),
                null,null,null,null),ArchiveReadSummaryV1.Scope.IDENTITY_ONLY);
    }
    private static double percentile(List<Long> ns,double p){
        var sorted=ns.stream().sorted().toList();
        return sorted.get((int)Math.ceil(p*sorted.size())-1)/1_000_000.0;
    }
    private static void planNodes(JsonNode node,Set<String> types,Set<String> indexes){
        types.add(node.path("Node Type").asString());
        if(node.has("Index Name"))indexes.add(node.path("Index Name").asString());
        for(var child:node.path("Plans"))planNodes(child,types,indexes);
    }
    private void plan(String label,String sql,long cursor,long upper,int size) throws Exception{
        var raw=jdbc.queryForObject("EXPLAIN (ANALYZE,BUFFERS,FORMAT JSON) "+sql,String.class,cursor,upper,size);
        var root=JsonMapper.builder().build().readTree(raw).get(0);
        var node=root.path("Plan");
        Set<String> types=new TreeSet<>(),indexes=new TreeSet<>();
        planNodes(node,types,indexes);
        System.out.printf(Locale.ROOT,"SHADOW_PLAN %s nodes=%s indexes=%s execution_ms=%.3f shared_hit=%d shared_read=%d actual_rows=%d%n",
            label,types,indexes,root.path("Execution Time").asDouble(),node.path("Shared Hit Blocks").asLong(),
            node.path("Shared Read Blocks").asLong(),node.path("Actual Rows").asInt());
    }

    @Test void sameSnapshotSyntheticCensus() {
        // Refuse any populated database rather than select/delete pre-existing records.
        require(Boolean.getBoolean("mrr.test.shadow.synthetic"),"explicit synthetic experiment required");
        require(jdbc.queryForObject("SELECT count(*) FROM app.mr_archive",Long.class)==0L,"empty fixture database required");
        var write=new TransactionTemplate(manager);
        long[] actors=write.execute(tx->{
            jdbc.update("""
                INSERT INTO app.mr_archive(id,bah,sjh)
                SELECT ?+n,
                  CASE WHEN n<=6000 THEN (100000+n)::text
                       WHEN n<=8000 THEN '10100001'
                       WHEN n<=9000 THEN CASE WHEN n%2=0 THEN '0' ELSE '' END||(4000000+(n-8001)/2)::text
                       WHEN n<=9500 THEN (10200000+n)::text
                       WHEN n<=9800 THEN (5000000+n)::text
                       ELSE (100000000+n)::text END,
                  CASE WHEN n<=6000 THEN NULL
                       WHEN n<=8000 THEN (3000000+n)::text
                       WHEN n<=9500 THEN NULL
                       WHEN n<=9800 THEN (6000000+n)::text
                       ELSE (7000000+n)::text END
                FROM generate_series(1,10000) n
                """,BASE);
            return new long[]{actor(FULL),actor(LEGACY)};
        });
        try {
            jdbc.execute("ANALYZE app.mr_archive");
            var read=new TransactionTemplate(manager);
            read.setReadOnly(true);read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
            var counter=new CountingJdbc(datasource);
            var legacy=new ArchiveReconciliationService(counter,access);
            useActor(actors[1]);
            read.executeWithoutResult(tx->{
                require(legacy.page("MASTER",BASE,BASE+SIZE,PAGE).rows().size()==PAGE,"legacy permission");
                int before=counter.reads;
                assertThatThrownBy(this::authorize).isInstanceOf(BusinessException.class)
                    .satisfies(e->assertThat(((BusinessException)e).getCode()).isEqualTo(403));
                require(counter.reads==before,"unauthorized shadow query");
            });
            useActor(actors[0]);
            Map<String,Integer> distribution=new TreeMap<>(),diffs=new TreeMap<>(),states=new TreeMap<>(),violations=new TreeMap<>();
            List<Long> oldNs=new ArrayList<>(),newNs=new ArrayList<>();
            var json=JsonMapper.builder().build();
            int[] maxReads={0,0},sumReads={0,0},pointChecks={0};
            long[] cursor={BASE};
            for(int page=0;page<SIZE/PAGE;page++){
                final int p=page;
                read.executeWithoutResult(tx->{
                    require("repeatable read".equals(jdbc.queryForObject("SHOW transaction_isolation",String.class)),"isolation");
                    require("on".equals(jdbc.queryForObject("SHOW transaction_read_only",String.class)),"read only");
                    // Both actual service and batch execute on the bound connection.
                    String snapshot=jdbc.queryForObject("SELECT pg_current_snapshot()::text",String.class);
                    int pid=jdbc.queryForObject("SELECT pg_backend_pid()",Integer.class);
                    int start=counter.reads;
                    long t=System.nanoTime();
                    var old=legacy.page("MASTER",p==0?null:cursor[0],p==0?null:BASE+SIZE,PAGE);
                    oldNs.add(System.nanoTime()-t);
                    int oldReads=counter.reads-start;
                    start=counter.reads;
                    t=System.nanoTime();
                    authorize();
                    jdbc.execute("SET LOCAL statement_timeout='4s'");
                    jdbc.execute("SET LOCAL lock_timeout='1s'");
                    var observed=counter.queryForList(BATCH,cursor[0],BASE+SIZE,PAGE);
                    var projected=observed.stream().map(this::projection).toList();
                    newNs.add(System.nanoTime()-t);
                    int newReads=counter.reads-start;
                    maxReads[0]=Math.max(maxReads[0],oldReads);maxReads[1]=Math.max(maxReads[1],newReads);
                    sumReads[0]+=oldReads;sumReads[1]+=newReads;
                    require(old.rows().size()==PAGE&&projected.size()==PAGE,"page cardinality");
                    require(oldReads==(p==0?2:1)&&newReads==1,"page query count");
                    require(snapshot.equals(jdbc.queryForObject("SELECT pg_current_snapshot()::text",String.class))
                        &&pid==jdbc.queryForObject("SELECT pg_backend_pid()",Integer.class),"snapshot mismatch");
                    for(int i=0;i<PAGE;i++){
                        int n=p*PAGE+i+1;
                        var r=observed.get(i);var l=old.rows().get(i);var v=projected.get(i);
                        String group=cohort(n);count(distribution,group);count(states,v.identity().state().name());
                        long id=BASE+n;
                        if(number(r,"id")!=id||!Long.toString(id).equals(text(l,"id")))count(violations,"WRONG_TARGET");
                        boolean oldUnique="COMPLETE".equals(text(l,"identity_state"))&&"UNIQUE_MATCH".equals(text(l,"resolution_state"))
                            &&number(l,"candidate_count_lower_bound")==1&&number(l,"rule_version")==1;
                        boolean expectedUnique=n<=8000;
                        boolean unique=v.identity().state()==IdentityState.UNIQUE_OBSERVED;
                        if(unique!=expectedUnique)count(violations,"WRONG_UNIQUENESS");
                        if(unique&&(!Long.toString(id).equals(v.identity().archiveId())
                            ||!Objects.equals(v.identity().bah(),text(r,"bah"))
                            ||!Objects.equals(v.identity().sjh(),text(r,"sjh"))))count(violations,"WRONG_IDENTITY");
                        if(oldUnique!=unique){
                            if(oldUnique&&!unique&&"OVERSIZE_READ_CONTRACT".equals(group)
                                &&EncounterReadIdentity.read(text(r,"bah"),text(r,"sjh"))==null)count(diffs,"STRICT_READ_CODE_LIMIT");
                            else count(violations,"UNEXPLAINED_STATE");
                        }else count(diffs,unique?"MATCH_UNIQUE":"MATCH_REVIEW");
                        var tree=json.valueToTree(v);
                        Set<String> top=new TreeSet<>(),keys=new TreeSet<>();
                        tree.propertyNames().forEach(top::add);
                        tree.path("identity").propertyNames().forEach(keys::add);
                        if(!top.equals(Set.of("schemaVersion","scope","identity","relations"))
                            ||!keys.equals(Set.of("state","archiveId","bah","sjh"))
                            ||!tree.path("relations").isNull()||(!unique&&(!tree.at("/identity/archiveId").isNull()
                            ||!tree.at("/identity/bah").isNull()||!tree.at("/identity/sjh").isNull())))
                            count(violations,"PROJECTION_DISCLOSURE");
                        count(diffs,"KNOWN_DIAGNOSTIC_FIELDS_OMITTED");
                        if(unique)count(diffs,"KNOWN_RAW_CODES_ADDED_INTERNAL_ONLY");
                        // One point from every page: actual existing mapper/repository and R3 compose,
                        // same snapshot, no REQUIRES_NEW full-domain assembly.
                        if(i==0){
                            var m=masters.findIdentityById(id);
                            var e=EncounterReadIdentity.read(m.bah(),m.sjh())==null?null:identities.observe(m.bah(),m.sjh());
                            var point=ArchiveReadSummaryV1.project(ArchiveReadModel.compose(id,new MasterObservation(m,e),null,null,null,null),ArchiveReadSummaryV1.Scope.IDENTITY_ONLY);
                            if(!v.equals(point))count(violations,"POINT_MODEL_MISMATCH");
                            pointChecks[0]++;
                        }
                    }
                    cursor[0]=BASE+(p+1)*PAGE;
                });
            }
            read.executeWithoutResult(tx->{
                try {plan("legacy",OLD_SQL,BASE,BASE+SIZE,PAGE+1);plan("batch",BATCH,BASE,BASE+SIZE,PAGE);}
                catch(Exception e){throw new IllegalStateException("plan experiment failed",e);}
            });
            System.out.println("SHADOW_DISTRIBUTION "+distribution);
            System.out.println("SHADOW_STATES "+states);
            System.out.println("SHADOW_DIFFS "+diffs);
            System.out.println("SHADOW_VIOLATIONS "+violations);
            System.out.printf(Locale.ROOT,"SHADOW_COST pages=%d old_total=%d batch_total=%d old_max=%d batch_max=%d old_p50_ms=%.3f old_p95_ms=%.3f batch_p50_ms=%.3f batch_p95_ms=%.3f point_checks=%d%n",
                oldNs.size(),sumReads[0],sumReads[1],maxReads[0],maxReads[1],percentile(oldNs,.5),percentile(oldNs,.95),percentile(newNs,.5),percentile(newNs,.95),pointChecks[0]);
            require(violations.isEmpty(),"shadow violation counters nonzero");
            require(distribution.values().stream().mapToInt(Integer::intValue).sum()==SIZE,"coverage");
        }finally{
            AuthContext.clear();
            write.executeWithoutResult(tx->{
                jdbc.update("DELETE FROM app.mr_archive WHERE id>? AND id<=?",BASE,BASE+SIZE);
                jdbc.update("DELETE FROM app.mr_auth_user WHERE id IN (?,?)",actors[0],actors[1]);
                jdbc.update("DELETE FROM app.mr_auth_role WHERE code IN (?,?)",FULL,LEGACY);
            });
        }
    }
}
