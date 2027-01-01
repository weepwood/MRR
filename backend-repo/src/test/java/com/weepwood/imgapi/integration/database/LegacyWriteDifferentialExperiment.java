package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.integration.PostgresqlIntegrationTestSupport;
import com.weepwood.imgapi.service.DataQualityRepairOrderService;
import com.weepwood.imgapi.exception.BusinessException;
import org.junit.jupiter.api.*;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

@MybatisTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class LegacyWriteDifferentialExperiment extends PostgresqlIntegrationTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    static final long A=9007199254940993L,B=A+1;
    record Case(String label,String bah,String sjh,String ab,String as,String bb,String bs,String old,String order,String m1){}
    static final List<Case> CASES=List.of(
        new Case("LC01","123",null,"123",null,null,null,"A","A","UNIQUE_MATCH"),
        new Case("LC02","123",null,"000123",null,null,null,"NONE","A","UNIQUE_MATCH"),
        new Case("LC03","123","123","123",null,null,null,"NONE","REJECT","UNIQUE_MATCH"),
        new Case("LC04","123","456","123","456",null,null,"A","REJECT","CODE_CONFLICT"),
        new Case("LC05","123",null,"123","456",null,null,"A","REJECT","CODE_CONFLICT"),
        new Case("LC06","123",null,"123",null,"10000001","123","A","REJECT","AMBIGUOUS"),
        new Case("LC07","123","123","123",null,"123","123","B","REJECT","AMBIGUOUS"),
        new Case("LC08","10000001","1234","10000001","1234","1234",null,"A","REJECT","AMBIGUOUS"),
        new Case("LC09","10000001","456","10000001","456",null,null,"A","REJECT","UNIQUE_MATCH"),
        new Case("LC10","10000001","000456","10000001","456",null,null,"NONE","A","UNIQUE_MATCH"),
        new Case("LC11","10000001","4567","10000002","4567",null,null,"A","REJECT","CODE_CONFLICT"),
        new Case("LC12","0",null,"0",null,null,null,"A","REJECT","INVALID_CODE"),
        new Case("LC13","10000001","9223372036854775808","10000001","9223372036854775808",null,null,"A","REJECT","INVALID_CODE"),
        new Case("LC14",null,"4567","10000001","4567",null,null,"A","REJECT","SHELF_ONLY_CANDIDATE"));
    @BeforeEach void guard(){
        assertThat(Boolean.getBoolean("mrr.test.w1.synthetic")).isTrue();
        assertThat(jdbc.queryForObject("SHOW data_directory",String.class)).matches("/(?:private/)?tmp/mrr-it-[^/]+/data");
    }
    TransactionTemplate tx(){var t=new TransactionTemplate(manager);t.setTimeout(15);return t;}
    void master(long id,String bah,String sjh){jdbc.update("INSERT INTO app.mr_archive(id,bah,sjh) VALUES (?,?,?)",id,bah,sjh);}
    String id(Long id){return id==null?"NONE":id==A?"A":id==B?"B":"NEW";}
    String candidate(Case c) {
        try{
            var svc=new DataQualityRepairOrderService(jdbc,null,null,null,false,null,null);
            Class<?> source=Class.forName(DataQualityRepairOrderService.class.getName()+"$Source");
            var ctor=source.getDeclaredConstructors()[0];ctor.setAccessible(true);
            Object row=ctor.newInstance(null,"synthetic","1",c.bah,c.sjh,1);
            Method m=DataQualityRepairOrderService.class.getDeclaredMethod("uniqueCandidate",source);m.setAccessible(true);
            Object result=m.invoke(svc,row);
            Method key=result.getClass().getDeclaredMethod("archiveId");key.setAccessible(true);
            return id((Long)key.invoke(result));
        }catch(InvocationTargetException e){
            if(e.getCause() instanceof BusinessException)return "REJECT";
            throw new AssertionError(e.getCause());
        }catch(ReflectiveOperationException e){throw new AssertionError(e);}
    }
    Map<String,Object> resolve(String bah,String sjh){return jdbc.queryForMap("SELECT archive_id,resolution_state,candidate_count_lower_bound FROM app.resolve_archive_identity_v1(?,?)",bah,sjh);}
    void fixtures(Case c){
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_archive WHERE id IN (?,?)",Long.class,A,B)).isZero();
        master(A,c.ab,c.as);if(c.bb!=null||c.bs!=null)master(B,c.bb,c.bs);
    }
    @Test void lc14ActualLegacyCandidateAndTriggerDifferential(){
        for(Case c:CASES){
            tx().executeWithoutResult(t->{
                fixtures(c);
                String old=id(jdbc.queryForObject("SELECT app.resolve_archive_id(?,?,false)",Long.class,c.bah,c.sjh));
                String order=candidate(c);
                var m1=resolve(c.bah,c.sjh);
                assertThat(old).as(c.label+" old").isEqualTo(c.old);
                assertThat(order).as(c.label+" order").isEqualTo(c.order);
                assertThat(m1.get("resolution_state")).as(c.label+" M1").isEqualTo(c.m1);
                if(!c.m1.equals("UNIQUE_MATCH"))assertThat(m1.get("archive_id")).isNull();
                System.out.printf("W1_LC %s old=%s order=%s m1=%s target=%s%n",c.label,old,order,c.m1,id((Long)m1.get("archive_id")));
                t.setRollbackOnly();
            });
            for(String source:List.of("scan","box","statistics")){
                tx().executeWithoutResult(t->{
                    fixtures(c);
                    long before=jdbc.queryForObject("SELECT count(*) FROM app.mr_archive",Long.class);
                    String sql=switch(source){
                        case "scan"->"INSERT INTO app.mr_scan(bah,sjh,uploadflag) VALUES (?,?,1) RETURNING archive_id";
                        case "box"->"INSERT INTO app.mr_archive_box_record(bah,sjh,box_no) VALUES (?,?,'synthetic-w1') RETURNING archive_id";
                        default->"INSERT INTO app.mr_statistics(bah,sjh,pages) VALUES (?,?,1) RETURNING archive_id";
                    };
                    Long linked=jdbc.queryForObject(sql,Long.class,c.bah,c.sjh);
                    long delta=jdbc.queryForObject("SELECT count(*) FROM app.mr_archive",Long.class)-before;
                    var after=resolve(c.bah,c.sjh);
                    assertThat(delta).isBetween(0L,1L);
                    if(linked!=null)assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_archive WHERE id=?",Long.class,linked)).isEqualTo(1L);
                    System.out.printf("W1_TRIGGER %s source=%s linked=%s new=%d post=%s%n",c.label,source,id(linked),delta,after.get("resolution_state"));
                    t.setRollbackOnly();
                });
            }
        }
    }
    @Test void statisticsOverwriteAndMixedSourceProjection(){
        tx().executeWithoutResult(t->{
            master(A,"10112233","7654321");
            jdbc.update("INSERT INTO app.mr_patient(archive_id,bah,sjh,name) VALUES (?,?,?,'synthetic-patient')",A,"10112233","7654321");
            jdbc.update("INSERT INTO app.mr_scan(archive_id,bah,sjh,uploadflag) VALUES (?,?,?,1)",A,"10112233","7654321");
            jdbc.update("INSERT INTO app.mr_statistics(archive_id,bah,sjh,patientname,inpatientdepartment,pages) VALUES (?,?,?,'synthetic-name','synthetic-old-dept',7)",A,"10112233","7654321");
            jdbc.update("INSERT INTO app.mr_statistics(archive_id,bah,sjh,patientname,pages) VALUES (?,?,?,'synthetic-new-name',9)",A,"10112234","7654322");
            assertThat(jdbc.queryForMap("SELECT bah,sjh,patient_name,inpatient_department,page_count FROM app.mr_archive WHERE id=?",A))
                .containsEntry("bah","10112234").containsEntry("sjh","7654322").containsEntry("patient_name","synthetic-new-name").containsEntry("inpatient_department","synthetic-old-dept").containsEntry("page_count",9);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_scan WHERE archive_id=? AND bah='10112233'",Long.class,A)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_patient WHERE archive_id=? AND bah='10112233'",Long.class,A)).isEqualTo(1L);
            assertThat(resolve("10112233","7654321").get("resolution_state")).isEqualTo("NO_MATCH");
            assertThat(resolve("10112234","7654322")).containsEntry("archive_id",A);
            System.out.println("W1_OVERWRITE identity_columns=2 mixed_projection=1 old_scan=1 old_patient=1 risk=P0_POTENTIAL_REPRODUCED");
            t.setRollbackOnly();
        });
    }
    @Test void crossSourceConcurrentAutoCreation() throws Exception {
        for(int n=0;n<6;n++){
            String shelf=Integer.toString(8765400+n), alias=n%2==0?shelf:"0"+shelf;
            String bah="10113344";
            var ready=new CountDownLatch(2);var go=new CountDownLatch(1);
            var pool=Executors.newFixedThreadPool(2);
            try{
                var scan=pool.submit(()->tx().execute(t->{
                    jdbc.execute("SET LOCAL lock_timeout='5s'");ready.countDown();await(go);
                    return jdbc.queryForObject("INSERT INTO app.mr_scan(bah,sjh,uploadflag) VALUES (?,?,1) RETURNING archive_id",Long.class,bah,shelf);
                }));
                var box=pool.submit(()->tx().execute(t->{
                    jdbc.execute("SET LOCAL lock_timeout='5s'");ready.countDown();await(go);
                    return jdbc.queryForObject("INSERT INTO app.mr_archive_box_record(bah,sjh,box_no) VALUES (?,?,'synthetic-w1-concurrent') RETURNING archive_id",Long.class,bah,alias);
                }));
                assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue();go.countDown();
                Long s=scan.get(15,TimeUnit.SECONDS),b=box.get(15,TimeUnit.SECONDS);
                long count=jdbc.queryForObject("SELECT count(*) FROM app.mr_archive WHERE app.numeric_code_key(sjh)=?",Long.class,shelf);
                assertThat(s).isNotNull();assertThat(b).isNotNull();
                assertThat(count).isEqualTo(n%2==0?1:2);
                assertThat(Objects.equals(s,b)).isEqualTo(n%2==0);
                assertThat(resolve(bah,shelf).get("resolution_state")).isEqualTo(n%2==0?"UNIQUE_MATCH":"AMBIGUOUS");
                System.out.printf("W1_RACE round=%d alias=%s masters=%d same_target=%s%n",n+1,n%2!=0,count,Objects.equals(s,b));
            }finally{
                go.countDown();pool.shutdownNow();pool.awaitTermination(15,TimeUnit.SECONDS);
                jdbc.update("DELETE FROM app.mr_scan WHERE bah=? AND app.numeric_code_key(sjh)=?",bah,shelf);
                jdbc.update("DELETE FROM app.mr_archive_box_record WHERE bah=? AND app.numeric_code_key(sjh)=?",bah,shelf);
                jdbc.update("DELETE FROM app.mr_archive WHERE bah=? AND app.numeric_code_key(sjh)=?",bah,shelf);
            }
        }
    }
    static void await(CountDownLatch l){try{if(!l.await(5,TimeUnit.SECONDS))throw new IllegalStateException("barrier timeout");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}}
    @Test void ld12FourSourceDeletionAndRollback(){
        tx().executeWithoutResult(t->{
            master(A,"10112233","7654321");
            jdbc.update("INSERT INTO app.mr_patient(archive_id,bah,sjh) VALUES (?,?,?)",A,"10112233","7654321");
            jdbc.update("INSERT INTO app.mr_scan(archive_id,bah,sjh,uploadflag) VALUES (?,?,?,1)",A,"10112233","7654321");
            jdbc.update("INSERT INTO app.mr_statistics(archive_id,bah,sjh,pages) VALUES (?,?,?,1)",A,"10112233","7654321");
            jdbc.update("INSERT INTO app.mr_archive_box_record(archive_id,bah,sjh,box_no) VALUES (?,?,?,'synthetic-w1')",A,"10112233","7654321");
            Object save=t.createSavepoint();
            assertThatThrownBy(()->jdbc.update("DELETE FROM app.mr_archive WHERE id=?",A)).isInstanceOf(org.springframework.dao.DataAccessException.class);
            t.rollbackToSavepoint(save);t.releaseSavepoint(save);
            for(String table:List.of("mr_patient","mr_scan","mr_statistics","mr_archive_box_record"))
                assertThat(jdbc.queryForObject("SELECT count(*) FROM app."+table+" WHERE archive_id=?",Long.class,A)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app.mr_archive WHERE id=?",Long.class,A)).isEqualTo(1L);
            System.out.println("W1_LD12 four_source_rollback=4 master_preserved=1 delete_rejected=1");
            t.setRollbackOnly();
        });
    }
}
